package com.ainoise.dsp

import java.util.Arrays
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt

/*
 * Ciudad lejana: un rumor grave continuo (ruido marrón filtrado más un velo de medios apagado) y
 * coches que pasan: oleadas de ruido en banda cuyo filtro sube y baja con una campana de amplitud y que
 * cruzan el estéreo de un lado a otro. Sin bocinas ni sirenas. intensity = densidad de tráfico;
 * tone = cercanía (más brillo y más nivel de los coches).
 * Todos los coches comparten el ruido de excitación (un xorshift por muestra) y cada uno solo cuesta un SVF.
 */

private const val CITY_NOISE = 1.7320508f / 8388608f // (s shr 8) de xorshift32 -> uniforme con varianza unidad
private const val CITY_BED = 0.19f // rumor grave, RMS con tone = 0.5
private const val CITY_WASH = 0.28f // velo de medios
private const val CITY_CARS = 0.087f // coche a plena campana y distancia media
private const val CITY_POOL = 6
private const val CAR_Q = 1.0
private const val CAR_REFRESH = 4 // subbloques entre recálculos del filtro de un coche (el barrido dura segundos)

internal class CityChannel(sr: Double, noiseSeed: Long, eventSeed: Long, private val right: Boolean) : SmoothChannel(sr) {
    private var bedNoise = noiseState(noiseSeed)
    private var carNoise = noiseState(noiseSeed xor 0x2F6B1L)
    private val ev = Rng(eventSeed) // mismo flujo en L y R: mismos coches, distinto ruido
    private val clock = PoissonClock(ev)
    private val drift = Wander(Rng(noiseSeed + 7), 0.04f, 0.15f)
    private val leak = exp(-2.0 * PI * 45.0 / sr).toFloat() // esquina ~45 Hz: el rumor se oye en altavoces pequeños
    private val inGain = (CITY_NOISE * sqrt(1.0 - leak.toDouble() * leak)).toFloat()
    private var z = 0f
    private var lp1 = 0f
    private var lp2 = 0f
    private var w1 = 0f
    private var w2 = 0f
    private var bedA = 0f
    private var washA = 0f
    private var bedG0 = 0f
    private var bedG1 = 0f
    private var washG0 = 0f
    private var washG1 = 0f
    private var carFc = 0f
    private var closeness = 1f
    private var lastTone = -1f
    private var tick = 0

    // coches: arrays planos, un SVF por voz
    private val cOn = BooleanArray(CITY_POOL)
    private var nOn = 0
    private val cP = FloatArray(CITY_POOL) // progreso del paso, 0..1
    private val cDp = FloatArray(CITY_POOL) // progreso por muestra
    private val cFm = FloatArray(CITY_POOL) // factor de frecuencia propio
    private val cAmp = FloatArray(CITY_POOL)
    private val cX0 = FloatArray(CITY_POOL) // posición estéreo al empezar y al acabar el paso
    private val cX1 = FloatArray(CITY_POOL)
    private val cIc1 = FloatArray(CITY_POOL)
    private val cIc2 = FloatArray(CITY_POOL)
    private val cA1 = FloatArray(CITY_POOL)
    private val cA2 = FloatArray(CITY_POOL)
    private val cA3 = FloatArray(CITY_POOL)
    private val cNorm = FloatArray(CITY_POOL) // 1/Q y normalización de potencia del filtro
    private val cG0 = FloatArray(CITY_POOL)
    private val cG1 = FloatArray(CITY_POOL)
    private val coef = Svf()
    private val dBuf = FloatArray(SUB)
    private val nBuf = FloatArray(SUB)

    private fun setCar(v: Int, fc: Double) {
        coef.set(fc, CAR_Q, sr)
        cA1[v] = coef.a1
        cA2[v] = coef.a2
        cA3[v] = coef.a3
        cNorm[v] = (sqrt(CAR_Q * sr / (PI * fc)) * coef.k).toFloat()
    }

    /** Coche nuevo. Saca todos los parámetros aunque no haya voz libre, para que L y R sigan el mismo flujo. */
    private fun trigger() {
        val u1 = ev.nextFloat()
        val u2 = ev.nextFloat()
        val u3 = ev.nextFloat()
        val u4 = ev.nextFloat()
        val u5 = ev.nextFloat()
        val u6 = ev.nextFloat()
        var v = -1
        for (j in 0 until CITY_POOL) if (!cOn[j]) { v = j; break }
        if (v < 0) return
        cOn[v] = true
        nOn++
        cP[v] = 0f
        cDp[v] = (1.0 / ((4.0 + 8.0 * u1) * sr)).toFloat() // 4-12 s
        cFm[v] = 0.7f + 0.7f * u2
        cAmp[v] = 0.35f + 0.65f * u3
        val a = 0.1f + 0.25f * u4
        val b = 0.65f + 0.25f * u5
        if (u6 < 0.5f) {
            cX0[v] = a
            cX1[v] = b
        } else {
            cX0[v] = b
            cX1[v] = a
        }
        cIc1[v] = 0f
        cIc2[v] = 0f
        cG0[v] = 0f
        cG1[v] = 0f
        setCar(v, carFc * cFm[v].toDouble())
    }

    override fun step(n: Int, intensity: Float, tone: Float) {
        if (abs(tone - lastTone) > 0.001f) {
            lastTone = tone
            bedA = onePoleCoef(150.0 * 2.0.pow(1.5 * tone), sr).toFloat()
            washA = onePoleCoef(500.0 * 2.0.pow(2.0 * tone), sr).toFloat()
            carFc = (170.0 * 2.0.pow(1.3 * tone)).toFloat()
            closeness = 0.5f + 0.9f * tone
        }
        val m = drift.advance((n / sr).toFloat())
        val breath = (0.85f + 0.3f * intensity) * (1f + 0.2f * intensity * m)
        bedG0 = bedG1
        bedG1 = CITY_BED * breath
        washG0 = washG1
        washG1 = CITY_BED * CITY_WASH * breath

        clock.begin()
        val rate = (0.06 + 0.5 * intensity) / sr // coches por muestra: 0.06/s .. 0.56/s
        while (true) {
            val at = clock.pop(rate, n)
            if (at < 0) break
            trigger()
        }
        tick++
        for (v in 0 until CITY_POOL) {
            if (!cOn[v]) continue
            val p = cP[v] + n * cDp[v]
            if (p >= 1f) {
                cOn[v] = false
                nOn--
                continue
            }
            cP[v] = p
            val u = if (p < 0.5f) 2f * p else 2f * (1f - p)
            val env = smooth01(u) // campana de amplitud del paso
            if (((tick + v) and (CAR_REFRESH - 1)) == 0) setCar(v, (carFc * cFm[v] * (1f + 1.2f * env)).toDouble()) // el filtro sube y baja con el coche
            val x = cX0[v] + (cX1[v] - cX0[v]) * p
            cG0[v] = cG1[v]
            cG1[v] = CITY_CARS * closeness * cAmp[v] * env * panGain(x, right) * 1.4142f * cNorm[v]
        }
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        val d = dBuf
        if (nOn > 0) {
            val nb = nBuf
            var s = carNoise
            for (i in 0 until n) {
                s = s xor (s shl 13)
                s = s xor (s ushr 17)
                s = s xor (s shl 5)
                nb[i] = (s shr 8).toFloat() * CITY_NOISE
            }
            carNoise = s
            Arrays.fill(d, 0, n, 0f)
            for (v in 0 until CITY_POOL) {
                if (!cOn[v]) continue
                val a1 = cA1[v]
                val a2 = cA2[v]
                val a3 = cA3[v]
                var ic1 = cIc1[v]
                var ic2 = cIc2[v]
                var g = cG0[v]
                val gs = (cG1[v] - g) / n
                for (i in 0 until n) {
                    val v3 = nb[i] - ic2
                    val v1 = a1 * ic1 + a2 * v3
                    val v2 = ic2 + a2 * ic1 + a3 * v3
                    ic1 = 2f * v1 - ic1
                    ic2 = 2f * v2 - ic2
                    g += gs
                    d[i] += v1 * g
                }
                cIc1[v] = ic1
                cIc2[v] = ic2
            }
        } else {
            Arrays.fill(d, 0, n, 0f)
        }
        val leak = leak
        val inGain = inGain
        val bedA = bedA
        val washA = washA
        var z = z
        var lp1 = lp1
        var lp2 = lp2
        var w1 = w1
        var w2 = w2
        var bg = bedG0
        val bgs = (bedG1 - bedG0) / n
        var wg = washG0
        val wgs = (washG1 - washG0) / n
        var s = bedNoise
        for (i in 0 until n) {
            s = s xor (s shl 13)
            s = s xor (s ushr 17)
            s = s xor (s shl 5)
            val x = (s shr 8).toFloat() * CITY_NOISE
            z = leak * z + (s shr 8).toFloat() * inGain
            lp1 += bedA * (z - lp1)
            lp2 += bedA * (lp1 - lp2)
            w1 += washA * (x - w1)
            w2 += washA * (w1 - w2)
            bg += bgs
            wg += wgs
            out[pos + i] = softLimit(lp2 * bg + w2 * wg + d[i])
        }
        this.z = z
        this.lp1 = lp1
        this.lp2 = lp2
        this.w1 = w1
        this.w2 = w2
        bedNoise = s
    }
}
