package com.ainoise.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.tan

/** xorshift64*: rápido, determinista y sin reservas. Ningún java.util.Random en el bucle de audio. */
internal class Rng(seed: Long) {
    private var s: Long

    init {
        // splitmix64 para que semillas pequeñas o consecutivas den estados bien repartidos
        var z = seed + -0x61c8864680b583ebL
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        z = z xor (z ushr 31)
        s = if (z == 0L) 0x2545F4914F6CDD1DL else z
    }

    fun nextLong(): Long {
        s = s xor (s ushr 12)
        s = s xor (s shl 25)
        s = s xor (s ushr 27)
        return s * 2685821657736338717L
    }

    /** Uniforme en [0, 1). */
    fun nextFloat(): Float = (nextLong() ushr 40).toInt() * (1f / 16777216f)

    /** Uniforme en [-1, 1). */
    fun nextSigned(): Float = nextFloat() * 2f - 1f

    fun range(a: Float, b: Float): Float = a + (b - a) * nextFloat()
}

/**
 * Estado inicial de un xorshift32 (nunca 0) para el ruido por muestra. El paso va en línea en cada
 * bucle de bloque: s ^= s << 13; s ^= s >>> 17; s ^= s << 5, y la muestra es (s shr 8) * 2^-23 en [-1, 1).
 */
internal fun noiseState(seed: Long): Int {
    val s = Rng(seed).nextLong().toInt()
    return if (s == 0) 0x2545F491 else s
}

/**
 * Proceso de Poisson troceado en bloques: guarda cuántos eventos esperados faltan para el siguiente
 * (exponencial de media 1) y lo gasta a rate eventos por muestra, así que el resultado no depende
 * del tamaño de bloque. Un ln por evento; el RNG es el mismo flujo que luego saca los parámetros
 * del evento, de modo que L y R (misma semilla, mismas llamadas) siguen idénticos.
 */
internal class PoissonClock(private val rng: Rng) {
    private var left = nextWait()
    private var pos = 0.0

    private fun nextWait(): Double = -ln(1.0 - rng.nextFloat().toDouble())

    /** Empieza un bloque. */
    fun begin() {
        pos = 0.0
    }

    /** Muestra del siguiente evento dentro del bloque de n muestras, o -1 si no queda ninguno. */
    fun pop(rate: Double, n: Int): Int {
        if (rate <= 0.0) return -1
        val need = left / rate
        if (pos + need < n) {
            pos += need
            left = nextWait()
            return pos.toInt()
        }
        left -= rate * (n - pos)
        return -1
    }
}

/** e^x para |x| <= 0.5 (error relativo < 2e-5): Taylor de grado 6, sin llamar a libm. */
internal fun expSmall(x: Float): Float =
    1f + x * (1f + x * (0.5f + x * (0.16666667f + x * (0.041666668f + x * (0.008333334f + x * 0.0013888889f)))))

/** Coeficiente de un paso bajo de un polo: y += a * (x - y). */
internal fun onePoleCoef(fc: Double, sampleRate: Double): Double =
    1.0 - exp(-2.0 * PI * fc / sampleRate)

/** Hasta aquí el limitador no toca la señal. */
internal const val KNEE = 0.8f

/**
 * Limitador suave: transparente hasta KNEE y por encima una rodilla que nunca supera 1. La curva es
 * KNEE + 0.2 * R(u), u = (|x| - KNEE) / 0.2 recortada a 3, con R(u) = u (27 + u²) / (27 + 9 u²), la
 * aproximación racional de tanh (exacta en 0 y con pendiente 0 y valor 1 en u = 3; se aparta de tanh
 * como mucho 0.005 de escala completa). Es `inline` y sin llamadas: una llamada dentro de un bucle de
 * muestras obliga al compilador a derramar los registros del bucle aunque la rama sea rara.
 */
@Suppress("NOTHING_TO_INLINE")
internal inline fun softLimit(x: Float): Float {
    val ax = abs(x)
    if (ax <= KNEE) return x
    val u0 = (ax - KNEE) * 5f
    val u = if (u0 > 3f) 3f else u0
    val uu = u * u
    val y = KNEE + 0.2f * (u * (27f + uu) / (27f + 9f * uu))
    return if (x < 0f) -y else y
}

/**
 * Filtro de estado variable TPT (estable con cambios rápidos de frecuencia). Solo guarda estado y
 * coeficientes (Float, campos directos): los bucles de bloque los copian a locales y los devuelven al salir.
 */
internal class Svf {
    @JvmField var ic1 = 0f
    @JvmField var ic2 = 0f
    @JvmField var a1 = 0f
    @JvmField var a2 = 0f
    @JvmField var a3 = 0f

    /** Inversa del Q: multiplica la salida paso banda para que el pico valga 1. */
    @JvmField var k = 1f

    fun set(fc: Double, q: Double, sampleRate: Double) {
        val g = tan(PI * min(fc, 0.45 * sampleRate) / sampleRate)
        val kk = 1.0 / q
        val c1 = 1.0 / (1.0 + g * (g + kk))
        k = kk.toFloat()
        a1 = c1.toFloat()
        a2 = (g * c1).toFloat()
        a3 = (g * g * c1).toFloat()
    }

    fun reset() {
        ic1 = 0f
        ic2 = 0f
    }
}

/**
 * Paseo aleatorio suave en [-1, 1]: valores al azar unidos con smoothstep, un tramo cada 1/f s
 * con f al azar en [fMin, fMax]. Con la misma semilla dos instancias dan la misma secuencia.
 */
internal class Wander(private val rng: Rng, private val fMin: Float, private val fMax: Float) {
    private var a = rng.nextSigned()
    private var b = rng.nextSigned()
    private var pos = rng.nextFloat()
    private var rate = rng.range(fMin, fMax)

    fun advance(dt: Float): Float {
        pos += dt * rate
        while (pos >= 1f) {
            pos -= 1f
            a = b
            b = rng.nextSigned()
            rate = rng.range(fMin, fMax)
        }
        val s = pos * pos * (3f - 2f * pos)
        return a + (b - a) * s
    }
}
