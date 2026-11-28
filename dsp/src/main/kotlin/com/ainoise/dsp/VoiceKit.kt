package com.ainoise.dsp

import kotlin.math.sqrt

/*
 * Piezas comunes de los generadores de escena (ciudad, animales, instrumentos). Aquí no hay audio:
 * solo el suavizado de los mandos y funciones de forma baratas para calcular envolventes por subbloque
 * (sin sin()/cos() de libm en el camino caliente).
 */

/**
 * Canal con intensity y tone suavizados (~0.25 s): al mover los mandos las frecuencias y densidades
 * se deslizan en vez de saltar. L y R ven exactamente los mismos valores suavizados, así que los
 * eventos que comparten semilla siguen sincronizados.
 */
internal abstract class SmoothChannel(sr: Double) : Channel(sr) {
    private var si = 0f
    private var st = 0f
    private var started = false
    private val kPerSample = (1.0 / (0.25 * sr)).toFloat()

    final override fun prepare(n: Int, intensity: Float, tone: Float) {
        val i = intensity.coerceIn(0f, 1f)
        val t = tone.coerceIn(0f, 1f)
        if (!started) {
            si = i
            st = t
            started = true
        } else {
            val k = kPerSample * n
            si += (i - si) * k
            st += (t - st) * k
        }
        step(n, si, st)
    }

    /** Como prepare, pero con intensity y tone ya suavizados y en [0, 1]. */
    protected abstract fun step(n: Int, intensity: Float, tone: Float)
}

/** Campana suave de soporte [0, 1]: (4u(1-u))², pendiente 0 en los dos extremos. */
internal fun bell(u: Float): Float {
    if (u <= 0f || u >= 1f) return 0f
    val v = 4f * u * (1f - u)
    return v * v
}

/** smoothstep(u) para u en [0, 1]. */
internal fun smooth01(u: Float): Float {
    val c = if (u < 0f) 0f else if (u > 1f) 1f else u
    return c * c * (3f - 2f * c)
}

/** cos(2π x) con x en vueltas (cualquier valor): aproximación de Bhaskara, error < 0.002. */
internal fun cosTurn(x: Float): Float {
    var u = x - x.toInt()
    if (u < 0f) u += 1f
    if (u > 0.5f) u = 1f - u
    val th = 6.2831855f * u // [0, π]
    return if (th <= 1.5707964f) bhaskara(th) else -bhaskara(3.1415927f - th)
}

private fun bhaskara(t: Float): Float = (9.869604f - 4f * t * t) / (9.869604f + t * t)

/** Ganancia de panorama de potencia constante: x = 0 todo a la izquierda, x = 1 todo a la derecha. */
internal fun panGain(x: Float, right: Boolean): Float = sqrt(if (right) x else 1f - x)
