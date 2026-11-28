package com.ainoise.app.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import com.ainoise.dsp.AmbientAnalyzer
import com.ainoise.dsp.AmbientSnapshot
import com.ainoise.dsp.Dsp

/**
 * Captura el micrófono (mono float, preferentemente a 16 kHz) en lecturas de ~250 ms y se lo pasa al [AmbientAnalyzer]. El audio no se guarda ni sale
 * del dispositivo: solo se calculan niveles y reparto por bandas.
 *
 * @param onFailed se llama desde el hilo de captura si la lectura falla después de arrancar.
 */
class MicMonitor(
    private val context: Context,
    private val outputPower: (extraAgeMs: Long) -> Float,
    private val onFailed: () -> Unit,
) {
    private var record: AudioRecord? = null
    private var analyzer: AmbientAnalyzer? = null
    private var thread: Thread? = null

    @Volatile private var running = false

    fun snapshot(): AmbientSnapshot = analyzer?.snapshot() ?: AmbientSnapshot()

    /** Devuelve false si no se pudo abrir el micrófono (sin permiso, ocupado, sin soporte). */
    @SuppressLint("MissingPermission") // lo comprueba quien llama (NoiseController)
    @Synchronized
    fun start(): Boolean {
        if (running) return true
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val unprocessed = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        // Sin AGC ni supresión de ruido: UNPROCESSED si el dispositivo lo anuncia y, si falla, VOICE_RECOGNITION.
        val sources = if (unprocessed) {
            listOf(MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.VOICE_RECOGNITION)
        } else {
            listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        }
        for (source in sources) if (startWith(source)) return true
        return false
    }

    @SuppressLint("MissingPermission")
    private fun startWith(source: Int): Boolean {
        for (rate in RATES) {
            val minBytes = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            if (minBytes <= 0) continue
            val readFrames = rate * READ_MS / 1000
            val bytes = maxOf(minBytes, readFrames * 4 * 2) // 2 lecturas de colchón (float = 4 bytes)
            val rec = try {
                AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(bytes)
                    .build()
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord a $rate Hz no disponible", e)
                continue
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                continue
            }
            try {
                rec.startRecording()
            } catch (e: Exception) {
                Log.w(TAG, "startRecording falló", e)
                rec.release()
                continue
            }
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) { // micrófono ocupado o silenciado por el sistema
                rec.release()
                continue
            }
            val an = Dsp.createAnalyzer(rec.sampleRate) // tasa real de captura
            record = rec
            analyzer = an
            running = true
            thread = Thread({ capture(rec, an, readFrames) }, "AInoise-mic").also { it.start() }
            return true
        }
        return false
    }

    @Synchronized
    fun stop() {
        running = false
        thread?.let { runCatching { it.join(JOIN_TIMEOUT_MS) } }
        thread = null
        analyzer = null
        record = null
    }

    private fun capture(rec: AudioRecord, an: AmbientAnalyzer, readFrames: Int) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val buf = FloatArray(readFrames)
        var failed = false
        try {
            while (running) {
                val n = rec.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                if (n < 0) {
                    Log.e(TAG, "AudioRecord.read falló: $n")
                    failed = true
                    break
                }
                if (n > 0) an.process(buf, n, outputPower(READ_MS / 2L)) // potencia de lo que sonaba a mitad de la lectura
            }
        } catch (e: Exception) {
            Log.e(TAG, "Fallo en el hilo de captura", e)
            failed = true
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
        if (failed && running) {
            running = false
            onFailed()
        }
    }

    private companion object {
        const val TAG = "MicMonitor"
        const val READ_MS = 250 // lecturas grandes: el hilo despierta 4 veces por segundo
        const val JOIN_TIMEOUT_MS = 500L

        // 16 kHz basta para niveles y reparto grave/medio/agudo y es lo más barato; el resto, por si el dispositivo no lo da.
        val RATES = intArrayOf(16_000, 48_000, 44_100)
    }
}
