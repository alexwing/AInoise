package com.ainoise.app.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.ainoise.app.AInoiseApp
import com.ainoise.app.MainActivity
import com.ainoise.app.R
import com.ainoise.app.data.mixDisplayName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Servicio en primer plano que mantiene vivo el audio con la pantalla apagada. No genera audio: de eso
 * se encarga [NoiseController]; aquí solo se gestionan la notificación, los tipos de FGS y el wake lock.
 *
 * Tipos de FGS: `mediaPlayback` siempre; `microphone` si hay RECORD_AUDIO y modo adaptativo activo (desde API 30),
 * y se conserva también en pausa: desde Android 14 el tipo micrófono solo se puede añadir con la app visible, y
 * si al pausar se perdiera, reanudar desde los cascos con la pantalla apagada ya no podría recuperarlo. En pausa
 * el micrófono está cerrado; solo se mantiene el tipo declarado. Si el sistema rechaza el tipo, se queda en
 * `mediaPlayback` y el controlador lo refleja en su estado.
 *
 * La [MediaSession] (activa mientras el servicio vive, también en pausa) enruta los botones multimedia de los
 * cascos y alimenta la notificación [Notification.MediaStyle].
 */
class NoiseService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var controller: NoiseController
    private var wakeLock: PowerManager.WakeLock? = null
    private var stopping = false
    private var noisyRegistered = false
    private lateinit var session: MediaSession
    private var sessionTitle: String? = null
    private var fgTypes = 0 // tipos con los que está en primer plano ahora (0 = aún no)

    // Auriculares desconectados: se pausa en vez de dejar que el ruido salte al altavoz.
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) controller.pause()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        controller = (application as AInoiseApp).controller
        controller.serviceAlive = true
        createChannel()
        val noise = controller // dentro del apply, «controller» sería el de la MediaSession
        session = MediaSession(this, TAG).apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = noise.resume()
                override fun onPause() = noise.pause()
                override fun onStop() = stopAll()
                override fun onSkipToNext() = noise.skipMix(1)
                override fun onSkipToPrevious() = noise.skipMix(-1)
                override fun onCustomAction(action: String, extras: Bundle?) {
                    if (action == CUSTOM_STOP) stopAll()
                }
            })
            isActive = true
        }
        scope.launch {
            combine<Any, Unit>(
                controller.isPlaying,
                controller.wantsMic,
                controller.micActive,
                controller.interrupted,
                controller.baseMix.map { it.name }.distinctUntilChanged(),
                controller.settings.map { it.enabled }.distinctUntilChanged(),
            ) { }.collect { refreshForeground() }
        }
        // Temporizador: se republica la notificación solo cuando cambia el minuto que se muestra (no cada segundo).
        scope.launch {
            controller.timerEndsAt.collectLatest { endsAt ->
                refreshForeground()
                while (endsAt > 0L) {
                    val remaining = endsAt - SystemClock.elapsedRealtime()
                    if (remaining <= 0L) break
                    delay(SleepTimer.untilMinuteChangeMs(remaining))
                    refreshForeground()
                }
            }
        }
        scope.launch { controller.serviceStop.collect { stopAll() } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        // Arranque por startForegroundService (ACTION_SYNC) o servicio recién recreado sin primer plano aún: startForeground
        // obligatorio, con caída controlada. Las acciones de la notificación llegan por startService con el FGS ya activo.
        val needsForeground = action == ACTION_SYNC || fgTypes == 0
        if (needsForeground) refreshForeground(force = true)
        when (action) {
            ACTION_PLAY -> controller.resume()
            ACTION_PAUSE -> controller.pause()
            ACTION_NEXT -> controller.skipMix(1)
            ACTION_PREVIOUS -> controller.skipMix(-1)
            ACTION_STOP -> stopAll()
        }
        if (!needsForeground) refreshForeground() // ruta no forzada: solo notify() si los tipos no cambian
        return START_NOT_STICKY
    }

    /** Para la reproducción y el servicio (botón «Parar» o temporizador cumplido). */
    private fun stopAll() {
        stopping = true
        controller.serviceAlive = false
        controller.pause()
        releaseWakeLock()
        unregisterNoisy()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        session.isActive = false
        session.release()
        releaseWakeLock()
        unregisterNoisy()
        controller.onServiceDestroyed()
        super.onDestroy()
    }

    /**
     * [force]: llamada tras un startForegroundService, que obliga a llamar a startForeground. Si no, y los tipos no
     * cambian, solo se actualiza la notificación: no se vuelve a pedir el tipo `microphone` (que en segundo plano
     * podría rechazarse) cuando ya se tiene.
     */
    private fun refreshForeground(force: Boolean = false) {
        if (stopping) return
        val playing = controller.isPlaying.value
        val interrupted = playing && controller.interrupted.value
        updateSession(sounding = playing && !interrupted)
        val holdMic = controller.settings.value.enabled && controller.hasMicPermission()
        val hasMicType = fgTypes and MIC_TYPE != 0
        val micType = holdMic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            (hasMicType || controller.wantsMic.value) // en pausa se conserva, pero no se pide de nuevo
        val notification = buildNotification(playing, interrupted)

        var micOk = holdMic && Build.VERSION.SDK_INT < Build.VERSION_CODES.R // antes de API 30 el micrófono no necesita tipo de FGS
        var started = false
        if (micType) {
            started = updateForeground(notification, MEDIA_TYPE or MIC_TYPE, force)
            micOk = started
        }
        if (!started) started = updateForeground(notification, MEDIA_TYPE, force)
        if (!started) started = tryMinimalForeground()
        if (!started) {
            // Sin primer plano el sistema acabaría matando la app por no cumplir el plazo de startForeground.
            stopping = true
            controller.serviceAlive = false
            stopSelf()
            return
        }

        if (playing && !interrupted) acquireWakeLock() else releaseWakeLock()
        if (playing) registerNoisy() else unregisterNoisy()
        controller.onServiceForeground(micOk)
    }

    private fun updateForeground(notification: Notification, type: Int, force: Boolean): Boolean {
        if (!force && fgTypes == type) {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notification)
            return true
        }
        return tryStartForeground(notification, type)
    }

    private fun tryStartForeground(notification: Notification, type: Int): Boolean =
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            fgTypes = type
            true
        } catch (e: Exception) { // SecurityException, ForegroundServiceStartNotAllowedException...
            Log.w(TAG, "startForeground(tipo=$type) rechazado", e)
            false
        }

    /** Último recurso: notificación mínima y startForeground sin tipo explícito (usa los del manifiesto). */
    private fun tryMinimalForeground(): Boolean =
        try {
            val n = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.app_name))
                .build()
            // Tipo explícito: sin él se usarían los del manifiesto, micrófono incluido.
            ServiceCompat.startForeground(this, NOTIFICATION_ID, n, MEDIA_TYPE)
            fgTypes = MEDIA_TYPE
            true
        } catch (e: Exception) {
            Log.e(TAG, "startForeground mínimo también rechazado", e)
            false
        }

    private fun registerNoisy() {
        if (noisyRegistered) return
        ContextCompat.registerReceiver(
            this, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_EXPORTED, // lo emite el sistema; no se puede marcar como no exportado
        )
        noisyRegistered = true
    }

    private fun unregisterNoisy() {
        if (!noisyRegistered) return
        noisyRegistered = false
        runCatching { unregisterReceiver(noisyReceiver) }
    }

    private fun acquireWakeLock() {
        val wl = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AInoise:playback")
            .also { it.setReferenceCounted(false); wakeLock = it }
        if (!wl.isHeld) wl.acquire(WAKE_LOCK_TIMEOUT_MS)
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
    }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.notif_channel_description)
                setShowBadge(false)
            },
        )
    }

    /** Estado de reproducción y metadatos de la sesión; los botones del sistema (Android 13+) salen de sus acciones. */
    private fun updateSession(sounding: Boolean) {
        val title = mixDisplayName(controller.baseMix.value.name)
        if (title != sessionTitle) {
            sessionTitle = title
            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, getString(R.string.app_name))
                    .build(), // sin duración: no hay barra de progreso
            )
        }
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(SESSION_ACTIONS)
                .addCustomAction(
                    PlaybackState.CustomAction.Builder(CUSTOM_STOP, getString(R.string.action_stop), R.drawable.ic_media_stop).build(),
                )
                .setState(
                    if (sounding) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                    if (sounding) 1f else 0f,
                )
                .build(),
        )
    }

    private fun buildNotification(playing: Boolean, interrupted: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val sounding = playing && !interrupted // coherente con el PlaybackState: en pausa por otra app se ofrece «play»
        val toggle = if (sounding) {
            action(R.drawable.ic_media_pause, getString(R.string.action_pause), ACTION_PAUSE, 2)
        } else {
            action(R.drawable.ic_media_play, getString(R.string.action_resume), ACTION_PLAY, 2)
        }
        var state = when {
            !playing -> getString(R.string.status_paused)
            interrupted -> getString(R.string.status_paused_other_app)
            controller.micActive.value -> getString(R.string.status_playing_adaptive)
            else -> getString(R.string.status_playing)
        }
        val endsAt = controller.timerEndsAt.value
        if (playing && endsAt > 0L) {
            val minutes = SleepTimer.minutesLeft(endsAt - SystemClock.elapsedRealtime())
            if (minutes >= 1) state = getString(R.string.status_with_timer_minutes, state, minutes)
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(mixDisplayName(controller.baseMix.value.name))
            .setContentText(state)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(action(R.drawable.ic_media_previous, getString(R.string.action_previous), ACTION_PREVIOUS, 1))
            .addAction(toggle)
            .addAction(action(R.drawable.ic_media_next, getString(R.string.action_next), ACTION_NEXT, 3))
            .addAction(action(R.drawable.ic_media_stop, getString(R.string.action_stop), ACTION_STOP, 4))
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2),
            )
            .build()
    }

    private fun action(icon: Int, title: String, action: String, requestCode: Int) =
        Notification.Action.Builder(Icon.createWithResource(this, icon), title, actionIntent(action, requestCode)).build()

    /**
     * PendingIntent inmutable hacia este mismo servicio. La notificación solo existe con el FGS activo, así que basta
     * `getService`: no obliga a llamar a startForeground (y a volver a pedir el tipo `microphone`) en cada pulsación.
     */
    private fun actionIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this, requestCode,
            Intent(this, NoiseService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    companion object {
        private const val TAG = "NoiseService"
        private const val CHANNEL_ID = "playback"
        private const val NOTIFICATION_ID = 1
        private const val WAKE_LOCK_TIMEOUT_MS = 12 * 60 * 60 * 1000L

        private const val ACTION_SYNC = "com.ainoise.app.SYNC"
        private const val ACTION_PLAY = "com.ainoise.app.PLAY"
        private const val ACTION_PAUSE = "com.ainoise.app.PAUSE"
        private const val ACTION_STOP = "com.ainoise.app.STOP"
        private const val ACTION_NEXT = "com.ainoise.app.NEXT"
        private const val ACTION_PREVIOUS = "com.ainoise.app.PREVIOUS"
        private const val CUSTOM_STOP = "com.ainoise.app.session.STOP"

        private const val SESSION_ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS

        private const val MEDIA_TYPE = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        private const val MIC_TYPE = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE

        /** Arranca el servicio en primer plano; si el sistema no lo permite (app en segundo plano) el audio sigue sin él. */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context, Intent(context, NoiseService::class.java).setAction(ACTION_SYNC),
                )
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo arrancar el servicio en primer plano", e)
            }
        }
    }
}
