package com.ainoise.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.media.AudioTimestamp
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.ainoise.dsp.MixEngine

/**
 * Saca el audio del [MixEngine] por un AudioTrack en streaming (float estéreo) desde un hilo propio.
 * Cada llamada a [start] crea una sesión nueva; [stop] hace un fundido corto y libera todo.
 * Modo de bajo consumo: buffer profundo de ~500 ms y bloques grandes; las rampas de ganancia (pausa, parada, ducking)
 * van por el volumen del track para que se oigan enseguida pese al colchón.
 *
 * Los callbacks se llaman siempre en el hilo principal:
 * @param onFocusLost se pierde el foco de audio para siempre.
 * @param onInterrupted pérdida transitoria del foco (true) o recuperación (false).
 * @param onFailed el hilo de audio murió sin que nadie lo pidiera (error de escritura o de render).
 */
class AudioEngine(
    context: Context,
    private val mixEngine: MixEngine,
    private val onFocusLost: () -> Unit,
    private val onInterrupted: (Boolean) -> Unit,
    private val onFailed: () -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(ATTRIBUTES)
        .setOnAudioFocusChangeListener(::onFocusChange)
        .build()

    @Volatile private var session: Session? = null

    /**
     * Potencia de la salida que está sonando ahora (la renderizada hace «retardo de salida» ms, que con el buffer profundo
     * son ~500 ms), y no la del último bloque renderizado. [extraAgeMs] retrocede más, p. ej. al centro de una lectura del
     * micrófono. 0 con el motor parado, en pausa o interrumpido. Seguro desde cualquier hilo.
     */
    fun outputPowerDelayed(extraAgeMs: Long = 0L): Float = session?.powerAgo(extraAgeMs) ?: 0f

    @Synchronized
    fun start(): Boolean {
        if (session != null) return true
        // Un único hilo puede llamar a MixEngine.render: esperamos a que acabe el fundido de la sesión anterior.
        lastThread?.let { runCatching { it.join(JOIN_TIMEOUT_MS) } }
        if (audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            Log.w(TAG, "Foco de audio denegado")
            return false
        }
        val s = try {
            Session()
        } catch (e: Exception) {
            Log.e(TAG, "No se pudo crear el AudioTrack", e)
            audioManager.abandonAudioFocusRequest(focusRequest)
            return false
        }
        session = s
        lastThread = s.thread
        s.thread.start()
        return true
    }

    /** Fundido de salida y liberación del AudioTrack (lo hace el propio hilo de audio, sin bloquear a quien llama). */
    @Synchronized
    fun stop() {
        session?.finish()
        session = null
        audioManager.abandonAudioFocusRequest(focusRequest)
    }

    private fun onFocusChange(change: Int) {
        val s = synchronized(this) { session } ?: return
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                s.setTarget(GAIN_FULL)
                onInterrupted(false)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> s.setTarget(GAIN_DUCKED)
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                s.setTarget(GAIN_PAUSED)
                onInterrupted(true)
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                stop()
                onFocusLost()
            }
        }
    }

    /** Salida del hilo sin haberlo pedido: se descarta la sesión y se avisa al controlador. */
    private fun sessionDied(dead: Session) {
        synchronized(this) {
            if (session !== dead) return // ya se había parado a propósito
            session = null
            audioManager.abandonAudioFocusRequest(focusRequest)
        }
        onFailed()
    }

    @Volatile
    private var lastThread: Thread? = null

    private inner class Session {
        private val track: AudioTrack
        private val frames = BLOCK_FRAMES
        private val left = FloatArray(frames)
        private val right = FloatArray(frames)
        private val interleaved = FloatArray(frames * 2)
        private val lock = Object()
        private val history = OutputPowerHistory()
        private val rate = mixEngine.sampleRate
        private val timestamp = AudioTimestamp()
        private var writtenFrames = 0L
        private var lastRefineNanos = 0L

        @Volatile private var delayMs = 0L
        @Volatile private var targetGain = GAIN_FULL
        @Volatile private var finishing = false

        val thread: Thread

        init {
            val rate = mixEngine.sampleRate
            val minBytes = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
            // ~500 ms de colchón (deep buffer): el hilo despierta pocas veces por segundo. La latencia no importa aquí.
            val bytes = maxOf(minBytes * 4, (rate * BUFFER_SECONDS).toInt() * FRAME_BYTES, frames * FRAME_BYTES * 2)
            track = AudioTrack.Builder()
                .setAudioAttributes(ATTRIBUTES)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bytes)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_POWER_SAVING)
                .build()
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                throw IllegalStateException("AudioTrack sin inicializar")
            }
            delayMs = OutputDelay.estimateMs(track.bufferSizeInFrames, rate) // el buffer realmente concedido
            thread = Thread({ run() }, "AInoise-audio")
        }

        /** Potencia que sale ahora por el altavoz; 0 si esta sesión no está sonando. */
        fun powerAgo(extraAgeMs: Long): Float {
            if (finishing || targetGain == 0f) return 0f
            val ageNanos = (delayMs + extraAgeMs) * 1_000_000L
            return history.at(SystemClock.elapsedRealtimeNanos() - ageNanos)
        }

        /** Afina el retardo con tramas escritas menos presentadas; como mucho una vez por segundo. */
        private fun refineDelay(nowNanos: Long) {
            if (nowNanos - lastRefineNanos < REFINE_INTERVAL_NANOS) return
            lastRefineNanos = nowNanos
            val queued = if (track.getTimestamp(timestamp)) {
                val presented = timestamp.framePosition + (System.nanoTime() - timestamp.nanoTime) * rate / 1_000_000_000L
                writtenFrames - presented
            } else {
                null
            }
            delayMs = OutputDelay.estimateMs(track.bufferSizeInFrames, rate, queued)
        }

        fun setTarget(gain: Float) {
            targetGain = gain
            synchronized(lock) { lock.notifyAll() }
        }

        fun finish() {
            finishing = true
            synchronized(lock) { lock.notifyAll() }
        }

        /** Renderiza un bloque y lo escribe (bloqueante). false si la escritura falló. */
        private fun renderAndWrite(): Boolean {
            mixEngine.render(left, right, frames)
            val power = mixEngine.outputPower()
            var j = 0
            for (i in 0 until frames) {
                interleaved[j++] = left[i]
                interleaved[j++] = right[i]
            }
            val written = track.write(interleaved, 0, interleaved.size, AudioTrack.WRITE_BLOCKING)
            if (written < 0) {
                Log.e(TAG, "AudioTrack.write falló: $written")
                return false
            }
            // El instante es el de entrada en el buffer (la escritura bloquea hasta que hay hueco), no el de render.
            writtenFrames += written / 2
            val now = SystemClock.elapsedRealtimeNanos()
            history.record(now, power)
            refineDelay(now)
            return true
        }

        /**
         * Rampa de la ganancia con el volumen del propio track: con medio segundo de audio ya escrito, una ganancia
         * aplicada a las muestras tardaría medio segundo en oírse; el volumen del track actúa sobre lo que ya está en cola.
         */
        private fun ramp(from: Float, to: Float) {
            for (i in 1..RAMP_STEPS) {
                track.setVolume(from + (to - from) * i / RAMP_STEPS)
                Thread.sleep(RAMP_STEP_MS)
            }
        }

        private fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            var volume = 0f
            var playing = false
            try {
                track.setVolume(0f)
                while (true) {
                    val target = if (finishing) 0f else targetGain
                    if (target == 0f) {
                        // Silencio: fundido corto por volumen y se aparca el track tirando lo que quedaba en cola.
                        if (playing) {
                            ramp(volume, 0f)
                            volume = 0f
                            track.pause()
                            track.flush()
                            playing = false
                        }
                        if (finishing) break
                        synchronized(lock) {
                            while (!finishing && targetGain == 0f) lock.wait()
                        }
                        continue
                    }
                    if (!playing) {
                        // Se rellena un colchón con el volumen a 0 antes de arrancar para que la rampa de entrada no vacíe el buffer.
                        for (k in 0 until PREFILL_BLOCKS) if (!renderAndWrite()) return
                        track.play()
                        playing = true
                    }
                    if (volume != target) {
                        ramp(volume, target)
                        volume = target
                        continue // el objetivo pudo cambiar durante la rampa
                    }
                    if (!renderAndWrite()) break
                }
            } catch (e: InterruptedException) {
                // salida pedida
            } catch (e: Exception) {
                Log.e(TAG, "Fallo en el hilo de audio", e)
            } finally {
                runCatching { track.stop() }
                track.release()
                if (!finishing) mainHandler.post { sessionDied(this) }
            }
        }
    }

    private companion object {
        const val TAG = "AudioEngine"
        const val BLOCK_FRAMES = 4096 // ~85 ms a 48 kHz: ~12 despertares por segundo
        const val FRAME_BYTES = 2 * 4 // estéreo float
        const val BUFFER_SECONDS = 0.5f
        const val REFINE_INTERVAL_NANOS = 1_000_000_000L
        const val PREFILL_BLOCKS = 2
        const val RAMP_STEPS = 6
        const val RAMP_STEP_MS = 10L // fundido de ~60 ms
        const val JOIN_TIMEOUT_MS = 500L
        const val GAIN_FULL = 1f
        const val GAIN_DUCKED = 0.25f
        const val GAIN_PAUSED = 0f

        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }
}
