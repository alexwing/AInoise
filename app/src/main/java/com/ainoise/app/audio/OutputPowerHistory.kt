package com.ainoise.app.audio

import kotlin.math.min

/**
 * Historial de la potencia de salida, un valor por bloque con su instante, en un anillo preasignado.
 * Un único escritor (el hilo de audio, sin reservas de memoria) y lectores en otros hilos: el contador volátil
 * se publica después de rellenar la entrada, y las búsquedas recorren las más recientes, que el escritor no pisa.
 * Lógica pura (sin Android) para probarla en la JVM.
 */
class OutputPowerHistory(private val capacity: Int = 512) {
    private val times = LongArray(capacity)
    private val powers = FloatArray(capacity)

    @Volatile private var written = 0L

    fun record(timeNanos: Long, power: Float) {
        val i = (written % capacity).toInt()
        times[i] = timeNanos
        powers[i] = power
        written += 1
    }

    /** Potencia de la entrada más reciente con instante <= [timeNanos]; 0 si no hay ninguna tan antigua. */
    fun at(timeNanos: Long): Float {
        val n = written
        val available = min(n, capacity.toLong()).toInt()
        for (k in 1..available) {
            val i = ((n - k) % capacity).toInt()
            if (times[i] <= timeNanos) return powers[i]
        }
        return 0f
    }
}

/** Retardo entre escribir audio en el track y que suene. */
object OutputDelay {
    const val MAX_MS = 1500L

    /**
     * Retardo en ms. Base: lo que dura el buffer del track. Si hay datos del timestamp ([queuedFrames] = tramas escritas
     * menos presentadas) y son verosímiles (entre 0 y dos buffers), se usan; si no, se queda la base. Acotado a 0..[MAX_MS].
     */
    fun estimateMs(bufferFrames: Int, sampleRate: Int, queuedFrames: Long? = null): Long {
        if (sampleRate <= 0) return 0L
        val frames = if (queuedFrames != null && queuedFrames in 0..bufferFrames.toLong() * 2) queuedFrames else bufferFrames.toLong()
        return (frames * 1000L / sampleRate).coerceIn(0L, MAX_MS)
    }
}
