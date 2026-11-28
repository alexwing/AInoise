package com.ainoise.app.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.ainoise.app.R
import com.ainoise.app.data.MixStore
import com.ainoise.app.data.dedupeMixNames
import com.ainoise.app.data.mixNameTexts
import com.ainoise.app.data.reservedMixNames
import com.ainoise.app.data.resolveMixName
import com.ainoise.dsp.AdaptationSettings
import com.ainoise.dsp.AmbientSnapshot
import com.ainoise.dsp.Dsp
import com.ainoise.dsp.LayerConfig
import com.ainoise.dsp.Mix
import com.ainoise.dsp.MixEngine
import com.ainoise.dsp.Presets
import com.ainoise.dsp.SoundType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Singleton de proceso (lo crea [com.ainoise.app.AInoiseApp]): dueño del motor de mezcla, del audio de
 * salida, del micrófono y del lazo de control adaptativo. Se maneja siempre desde el hilo principal
 * (UI y servicio); los hilos de audio y de captura solo tocan el motor y el analizador.
 */
@OptIn(FlowPreview::class)
class NoiseController(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = MixStore(context.filesDir)

    val mixEngine: MixEngine = Dsp.createMixEngine(SAMPLE_RATE)
    private val adaptation = Dsp.createAdaptation()
    private val engine = AudioEngine(
        context, mixEngine,
        onFocusLost = { pause() },
        onInterrupted = { setInterrupted(it) },
        onFailed = { engineFailed() },
    )

    private val factoryNames = Presets.all.map { it.name }.toSet()

    private var mic: MicMonitor? = null
    private var loopJob: Job? = null

    /** Lo pone el servicio cuando ha quedado en primer plano con el tipo `microphone` (o no hace falta). */
    private var micForegroundOk = false

    /** El micrófono falló o no se pudo abrir: no se reintenta hasta que el usuario reactive el modo adaptativo o pulse play. */
    private var micFailed = false

    @Volatile var serviceAlive = false

    /** Hay interfaz en primer plano (lo notifica la Activity en onStart/onStop). Sin ella el lazo de control no publica nada para pintar. */
    private var uiVisible = false
    private val _uiVisibleFlow = MutableStateFlow(false)
    val uiVisibleFlow: StateFlow<Boolean> = _uiVisibleFlow.asStateFlow()

    // Último análisis del micrófono y su drive; solo se publican en los StateFlow con la interfaz visible.
    private var snapshot = AmbientSnapshot()
    private var driveValue = 0f
    private var lastTickNanos = 0L

    // Temporizador de apagado: vive aquí para que funcione con la pantalla apagada.
    private val _timerMinutes = MutableStateFlow(0)

    /** Minutos elegidos (0 = apagado). */
    val timerMinutes: StateFlow<Int> = _timerMinutes.asStateFlow()

    private val _timerEndsAt = MutableStateFlow(0L)

    /** Instante ([SystemClock.elapsedRealtime]) en que se cumple el temporizador; 0 si no hay. */
    val timerEndsAt: StateFlow<Long> = _timerEndsAt.asStateFlow()

    private var timerJob: Job? = null
    private var fadeGain = 1f
    private val _serviceStop = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emite cuando hay que parar también el servicio (temporizador cumplido). */
    val serviceStop: SharedFlow<Unit> = _serviceStop.asSharedFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _interrupted = MutableStateFlow(false)

    /** Otra app tiene el foco de audio de forma transitoria: el ruido está en pausa y volverá solo. */
    val interrupted: StateFlow<Boolean> = _interrupted.asStateFlow()

    private val _baseMix = MutableStateFlow(store.loadLastMix() ?: Presets.all.first())

    /** La mezcla que edita el usuario. */
    val baseMix: StateFlow<Mix> = _baseMix.asStateFlow()

    private val _effectiveMix = MutableStateFlow(_baseMix.value)
    private var lastEff: Mix = _baseMix.value // última mezcla efectiva entregada al motor (sin el fundido del temporizador)

    /** La que suena de verdad: la base con lo que el modo adaptativo haya movido. */
    val effectiveMix: StateFlow<Mix> = _effectiveMix.asStateFlow()

    private val _settings = MutableStateFlow(
        store.loadSettings().let { if (it.enabled && !hasMicPermission()) it.copy(enabled = false) else it },
    )
    val settings: StateFlow<AdaptationSettings> = _settings.asStateFlow()

    private val _ambient = MutableStateFlow(AmbientSnapshot())
    val ambient: StateFlow<AmbientSnapshot> = _ambient.asStateFlow()

    private val _drive = MutableStateFlow(0f)
    val drive: StateFlow<Float> = _drive.asStateFlow()

    private val _micActive = MutableStateFlow(false)
    val micActive: StateFlow<Boolean> = _micActive.asStateFlow()

    private val _micMessage = MutableStateFlow<Int?>(null)

    /** Recurso de texto de por qué el micrófono no está activo aunque el modo adaptativo esté encendido (null si no hay problema). */
    val micMessage: StateFlow<Int?> = _micMessage.asStateFlow()

    private val _wantsMic = MutableStateFlow(false)

    /** Reproduciendo, con modo adaptativo y permiso de micrófono: el servicio debe declarar el tipo `microphone`. */
    val wantsMic: StateFlow<Boolean> = _wantsMic.asStateFlow()

    private val _userMixes = MutableStateFlow(dedupeMixNames(store.loadUserMixes(), factoryNames, context.mixNameTexts()))
    val userMixes: StateFlow<List<Mix>> = _userMixes.asStateFlow()

    private val _error = MutableStateFlow<Int?>(null)

    /** Recurso de texto del último error para mostrar en la interfaz (se resuelve allí, en el idioma actual). */
    val error: StateFlow<Int?> = _error.asStateFlow()

    init {
        pushMix()
        scope.launch(Dispatchers.IO) { _baseMix.drop(1).debounce(SAVE_DEBOUNCE_MS).collect { store.saveLastMix(it) } }
        scope.launch(Dispatchers.IO) { _settings.drop(1).debounce(SAVE_DEBOUNCE_MS).collect { store.saveSettings(it) } }
        scope.launch(Dispatchers.IO) { _userMixes.drop(1).debounce(SAVE_DEBOUNCE_MS).collect { store.saveUserMixes(it) } }
    }

    fun readSpectrum(bands: FloatArray) = mixEngine.readSpectrum(bands)

    fun clearError() {
        _error.value = null
    }

    // --- Reproducción ---

    fun togglePlay() = if (_isPlaying.value) pause() else play()

    fun play() {
        if (_isPlaying.value) return
        if (!engine.start()) {
            _error.value = R.string.error_audio_start
            return
        }
        micFailed = false
        fadeGain = 1f
        _isPlaying.value = true
        onStateChanged(startService = true)
    }

    fun pause() {
        if (!_isPlaying.value) return
        cancelTimer()
        engine.stop()
        _isPlaying.value = false
        _interrupted.value = false
        onStateChanged(startService = false)
    }

    /**
     * Pulsación explícita de «play» (notificación, cascos): si estaba en pausa por pérdida transitoria del foco,
     * se reinicia el audio para recuperarlo en vez de esperar a que la otra app lo suelte.
     */
    fun resume() {
        if (_isPlaying.value && _interrupted.value) pause()
        play()
    }

    /** Carga y reproduce la mezcla siguiente (1) o anterior (-1): primero las del usuario, luego las de fábrica, en círculo. */
    fun skipMix(step: Int) {
        val next = adjacentMix(_baseMix.value.name, _userMixes.value + Presets.all, step) ?: return
        loadMix(next)
        resume()
    }

    private fun setInterrupted(value: Boolean) {
        if (_isPlaying.value) _interrupted.value = value
    }

    /** El hilo de audio murió solo (fallo del AudioTrack o del render): se pasa a pausa y se avisa. */
    private fun engineFailed() {
        if (!_isPlaying.value) return
        _error.value = R.string.error_audio_stopped
        pause()
    }

    // --- Edición de la mezcla ---

    fun setMasterVolume(v: Float) = editMix { it.copy(masterVolume = v.coerceIn(0f, 1f)) }

    fun addLayer(type: SoundType) = editMix { m ->
        var id: String
        do id = UUID.randomUUID().toString().take(8) while (m.layers.any { it.id == id })
        m.copy(layers = m.layers + LayerConfig(id = id, type = type))
    }

    fun removeLayer(id: String) = editMix { m -> m.copy(layers = m.layers.filterNot { it.id == id }) }

    fun updateLayer(id: String, change: (LayerConfig) -> LayerConfig) =
        editMix { m -> m.copy(layers = m.layers.map { if (it.id == id) change(it) else it }) }

    fun loadMix(mix: Mix) = editMix { mix }

    private fun editMix(change: (Mix) -> Mix) {
        _baseMix.update(change)
        pushMix()
    }

    // --- Mezclas del usuario ---

    fun isFactoryName(name: String) = name in factoryNames

    /** Guarda la mezcla actual con ese nombre (sustituye a una propia del mismo nombre). Devuelve el nombre final. */
    fun saveCurrentAs(name: String): String {
        val finalName = resolveMixName(name, context.reservedMixNames(), emptySet(), context.mixNameTexts()) // mismo nombre propio: se sobrescribe
        val mix = _baseMix.value.copy(name = finalName)
        _userMixes.update { list -> list.filterNot { it.name == finalName } + mix }
        _baseMix.value = mix
        return finalName
    }

    fun renameUserMix(old: String, new: String) {
        val finalName = resolveMixName(new, context.reservedMixNames(), _userMixes.value.map { it.name }.toSet() - old, context.mixNameTexts())
        _userMixes.update { list -> list.map { if (it.name == old) it.copy(name = finalName) else it } }
        if (_baseMix.value.name == old) _baseMix.update { it.copy(name = finalName) }
    }

    fun deleteUserMix(name: String) = _userMixes.update { list -> list.filterNot { it.name == name } }

    // --- Modo adaptativo ---

    fun updateSettings(change: (AdaptationSettings) -> AdaptationSettings) {
        val old = _settings.value
        val new = change(old)
        if (new == old) return
        _settings.value = new
        if (new.enabled != old.enabled) {
            micFailed = false
            micForegroundOk = false
            _micMessage.value = null
            onStateChanged(startService = new.enabled)
        } else {
            pushMix()
        }
    }

    /** La UI avisa tras la respuesta al permiso RECORD_AUDIO. */
    fun onMicPermissionResult() {
        if (!hasMicPermission() && _settings.value.enabled) _settings.update { it.copy(enabled = false) }
        onStateChanged(startService = true)
    }

    fun hasMicPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    // --- Coordinación con el servicio ---

    /** El servicio informa de con qué tipos de FGS ha quedado; solo con `microphone` (desde API 30) se abre el micrófono. */
    fun onServiceForeground(micOk: Boolean) {
        micForegroundOk = micOk
        if (micFailed) {
            // el fallo del micrófono manda: no se borra el mensaje ni se reintenta
        } else if (!micOk && _wantsMic.value) {
            _micMessage.value = R.string.mic_background_blocked
        } else if (micOk) {
            _micMessage.value = null
        }
        reconcileMic()
    }

    fun onServiceDestroyed() {
        serviceAlive = false
        micForegroundOk = false
        reconcileMic()
    }

    private fun onStateChanged(startService: Boolean) {
        val wants = _isPlaying.value && _settings.value.enabled && hasMicPermission()
        _wantsMic.value = wants
        if (!wants) {
            micForegroundOk = false
            _micMessage.value = null
        }
        if (startService && _isPlaying.value && !serviceAlive) NoiseService.start(context)
        reconcileMic()
        pushMix()
    }

    // --- Micrófono y lazo de control ---

    private fun reconcileMic() {
        val want = _wantsMic.value && micForegroundOk && !micFailed
        if (want && mic == null) startMic() else if (!want && mic != null) stopMic()
    }

    private fun startMic() {
        val m = MicMonitor(context, engine::outputPowerDelayed) { scope.launch { onMicFailed() } }
        if (!m.start()) {
            micFailed = true
            _micMessage.value = R.string.mic_open_failed
            return
        }
        mic = m
        adaptation.reset()
        _micActive.value = true
        snapshot = AmbientSnapshot()
        driveValue = 0f
        lastTickNanos = System.nanoTime()
        startLoop()
    }

    /** Lazo del modo adaptativo: ~5 Hz con interfaz visible, 1 Hz sin ella. Solo existe mientras el micrófono está abierto. */
    private fun startLoop() {
        loopJob?.cancel()
        loopJob = scope.launch {
            while (isActive) {
                delay(if (uiVisible) TICK_UI_MS else TICK_BACKGROUND_MS)
                val now = System.nanoTime()
                tick((now - lastTickNanos) / 1e9f)
                lastTickNanos = now
            }
        }
    }

    /** La Activity avisa en onStart (true) y onStop (false). */
    fun setUiVisible(visible: Boolean) {
        if (uiVisible == visible) return
        uiVisible = visible
        _uiVisibleFlow.value = visible
        if (mic == null) return
        if (visible) {
            _ambient.value = snapshot
            _drive.value = driveValue
            pushMix()
        }
        startLoop() // cambia el ritmo sin esperar al tick pendiente
    }

    private fun stopMic() {
        loopJob?.cancel()
        loopJob = null
        mic?.stop()
        mic = null
        adaptation.reset()
        snapshot = AmbientSnapshot()
        driveValue = 0f
        _micActive.value = false
        _ambient.value = AmbientSnapshot()
        _drive.value = 0f
        pushMix()
    }

    private fun onMicFailed() {
        if (mic == null) return
        micFailed = true
        stopMic()
        _micMessage.value = R.string.mic_lost
    }

    private fun tick(dt: Float) {
        val m = mic ?: return
        snapshot = m.snapshot()
        driveValue = adaptation.update(snapshot, dt, _settings.value)
        if (uiVisible) {
            _ambient.value = snapshot
            _drive.value = driveValue
            pushMix()
            return
        }
        // Sin interfaz: nada que pintar. Solo se toca el mezclador, y solo si la mezcla ha cambiado de forma apreciable.
        val eff = computeEffective()
        if (mixChangedAppreciably(lastEff, eff)) {
            lastEff = eff
            applyToEngine()
        }
    }

    private fun computeEffective(): Mix {
        val base = _baseMix.value
        val s = _settings.value
        return if (s.enabled && mic != null) adaptation.apply(base, snapshot, s) else base
    }

    /** Calcula la mezcla efectiva, se la da al motor y la publica. */
    private fun pushMix() {
        val eff = computeEffective()
        lastEff = eff
        applyToEngine()
        _effectiveMix.value = eff
    }

    private fun applyToEngine() {
        val eff = lastEff
        mixEngine.setMix(if (fadeGain < 1f) eff.copy(masterVolume = eff.masterVolume * fadeGain) else eff)
    }

    // --- Temporizador de apagado ---

    /** Programa el apagado en [minutes] min (0 = quitarlo); solo mientras suena. Al final: fundido de 30 s, pausa y parada del servicio. */
    fun setSleepTimer(minutes: Int) {
        if (!_isPlaying.value) return
        cancelTimer()
        if (fadeGain < 1f) {
            fadeGain = 1f // se cancela en pleno fundido: el volumen vuelve
            applyToEngine()
        }
        if (minutes <= 0) return
        val endsAt = SystemClock.elapsedRealtime() + minutes * 60_000L
        _timerMinutes.value = minutes
        _timerEndsAt.value = endsAt
        timerJob = scope.launch {
            delay((endsAt - SleepTimer.FADE_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            while (true) {
                val remaining = endsAt - SystemClock.elapsedRealtime()
                if (remaining <= 0L) break
                fadeGain = SleepTimer.fadeGain(remaining)
                applyToEngine()
                delay(FADE_TICK_MS)
            }
            fadeGain = 0f
            applyToEngine()
            pause() // cancela también el temporizador; fadeGain se restablece al volver a darle a play
            _serviceStop.tryEmit(Unit)
        }
    }

    private fun cancelTimer() {
        timerJob?.cancel()
        timerJob = null
        _timerMinutes.value = 0
        _timerEndsAt.value = 0L
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val TICK_UI_MS = 200L
        const val TICK_BACKGROUND_MS = 1000L
        const val FADE_TICK_MS = 250L
        const val SAVE_DEBOUNCE_MS = 500L
    }
}
