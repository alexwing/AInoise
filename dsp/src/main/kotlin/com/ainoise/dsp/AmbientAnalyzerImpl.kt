package com.ainoise.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/*
 * Analizador de ambiente con descuento de la propia salida.
 *
 * Modelo: potenciaMic(t) ≈ k·ownPower(t - retardo) + potenciaAmbiente. Se trabaja en "ticks" de
 * 50 ms. k se estima por banda (total, grave, medio, agudo; la propia salida contamina también
 * las shares) de dos formas combinadas:
 *  (a) regresión sobre fluctuaciones rápidas: diferencias entre tramas de 250 ms (5 ticks) de la
 *      potencia del micro y de la salida retardada, con olvido de ~30 s y varios retardos
 *      (0-300 ms); se usa el retardo cuya correlación es mejor. Las fluctuaciones del ambiente no
 *      correlan con las de la salida, así que no sesgan la pendiente.
 *  (b) cota superior: k <= mínimo reciente (10 s) de potenciaMic/ownPower, ambas suavizadas.
 * Hasta que la regresión tiene datos suficientes se parte de la cota (suponer que todo lo que oye
 * el micro es la app), de modo que el arranque nunca realimenta.
 */
private const val TICK_SECONDS = 0.05
private const val FRAME_TICKS = 5
private val LAGS = intArrayOf(0, 1, 2, 3, 4, 5, 6) // 0-300 ms
private const val RING = 64
private const val SMOOTH_SECONDS = 1.0
private const val FORGET_SECONDS = 30.0
private const val CONF_TICKS = 200.0 // ~10 s de datos para fiarse de la regresión
private const val CAP_TICKS = 200 // 10 s de historia para la cota
private const val MARGIN = 1.25
private const val POWER_FLOOR = 1e-9 // -90 dBFS
private const val OWN_MIN = 1e-7
private const val BIG_K = 1e6

private class Biquad(private val b0: Double, private val b1: Double, private val b2: Double, private val a1: Double, private val a2: Double) {
    private var z1 = 0.0
    private var z2 = 0.0

    fun tick(x: Double): Double {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }

    fun reset() {
        z1 = 0.0
        z2 = 0.0
    }

    companion object {
        /** Butterworth de 2.º orden (RBJ). */
        fun make(fc: Double, sr: Double, high: Boolean): Biquad {
            val w = 2.0 * PI * min(fc, 0.45 * sr) / sr
            val alpha = sin(w) / (2.0 * 0.70710678)
            val c = cos(w)
            val a0 = 1 + alpha
            val b0: Double
            val b1: Double
            if (high) {
                b0 = (1 + c) / 2 / a0
                b1 = -(1 + c) / a0
            } else {
                b0 = (1 - c) / 2 / a0
                b1 = (1 - c) / a0
            }
            return Biquad(b0, b1, b0, -2 * c / a0, (1 - alpha) / a0)
        }
    }
}

internal class AmbientAnalyzerImpl(private val sampleRate: Int) : AmbientAnalyzer {
    private val sr = sampleRate.toDouble()
    private val tickLen = (sr * TICK_SECONDS).toInt()

    // divisor de bandas Linkwitz-Riley de 4.º orden (<250 Hz, 250 Hz-2 kHz, >2 kHz)
    private val low = arrayOf(Biquad.make(250.0, sr, false), Biquad.make(250.0, sr, false))
    private val midHp = arrayOf(Biquad.make(250.0, sr, true), Biquad.make(250.0, sr, true))
    private val midLp = arrayOf(Biquad.make(2000.0, sr, false), Biquad.make(2000.0, sr, false))
    private val high = arrayOf(Biquad.make(2000.0, sr, true), Biquad.make(2000.0, sr, true))

    // acumuladores del tick en curso: 0 total, 1 grave, 2 medio, 3 agudo
    private val acc = DoubleArray(4)
    private var ownAcc = 0.0
    private var count = 0

    // historial por tick
    private val micRing = Array(4) { DoubleArray(RING) }
    private val ownRing = DoubleArray(RING)
    private var tickIdx = 0

    // regresión por retardo: sxx[l], sxy[s][l]; syyTot[l] para elegir retardo
    private val sxx = DoubleArray(LAGS.size)
    private val sxy = Array(4) { DoubleArray(LAGS.size) }
    private val syy = DoubleArray(LAGS.size)
    private var nEff = 0.0
    private var bestLag = 4
    private val forget = exp(-TICK_SECONDS / FORGET_SECONDS)

    // suavizado de 1 s
    private val smooth = DoubleArray(4)
    private var smoothOwn = 0.0
    private var smoothInit = false
    private val smoothA = 1.0 - exp(-TICK_SECONDS / SMOOTH_SECONDS)

    // historial de cocientes para la cota
    private val ratioHist = Array(4) { DoubleArray(CAP_TICKS) { Double.MAX_VALUE } }
    private var ratioPos = 0

    @Volatile
    private var snap = AmbientSnapshot()

    override fun process(mic: FloatArray, frames: Int, ownOutputPower: Float) {
        for (i in 0 until frames) {
            val x = mic[i].toDouble()
            val lo = low[1].tick(low[0].tick(x))
            val mi = midLp[1].tick(midLp[0].tick(midHp[1].tick(midHp[0].tick(x))))
            val hi = high[1].tick(high[0].tick(x))
            acc[0] += x * x
            acc[1] += lo * lo
            acc[2] += mi * mi
            acc[3] += hi * hi
            ownAcc += ownOutputPower.toDouble()
            if (++count >= tickLen) {
                onTick()
                acc.fill(0.0)
                ownAcc = 0.0
                count = 0
            }
        }
    }

    private fun frameMean(a: DoubleArray, end: Int): Double {
        var s = 0.0
        for (j in 0 until FRAME_TICKS) s += a[(end - j) and (RING - 1)]
        return s / FRAME_TICKS
    }

    private fun onTick() {
        val t = tickIdx
        val slot = t and (RING - 1)
        for (s in 0..3) micRing[s][slot] = acc[s] / count
        ownRing[slot] = ownAcc / count
        tickIdx++

        // regresión sobre diferencias de tramas de 250 ms
        val maxLag = LAGS[LAGS.size - 1]
        if (t >= 2 * FRAME_TICKS + maxLag) {
            val dm = DoubleArray(4)
            for (s in 0..3) dm[s] = frameMean(micRing[s], t) - frameMean(micRing[s], t - FRAME_TICKS)
            nEff *= forget
            for (l in LAGS.indices) {
                sxx[l] *= forget
                syy[l] *= forget
                for (s in 0..3) sxy[s][l] *= forget
            }
            val ownNow = ownRing[(t - LAGS[0]) and (RING - 1)]
            if (ownNow > OWN_MIN) {
                nEff += 1.0
                for (l in LAGS.indices) {
                    val e = t - LAGS[l]
                    val dow = frameMean(ownRing, e) - frameMean(ownRing, e - FRAME_TICKS)
                    sxx[l] += dow * dow
                    syy[l] += dm[0] * dm[0]
                    for (s in 0..3) sxy[s][l] += dm[s] * dow
                }
            }
            // mejor retardo con histéresis
            var best = bestLag
            var bestR = corr2(LAGS.indexOf(bestLag))
            for (l in LAGS.indices) {
                val r = corr2(l)
                if (r > bestR * 1.2 + 1e-12) { bestR = r; best = LAGS[l] }
            }
            bestLag = best
        }

        // suavizado con la salida alineada al retardo estimado
        val ownAligned = ownRing[(t - bestLag) and (RING - 1)]
        if (!smoothInit) {
            for (s in 0..3) smooth[s] = micRing[s][slot]
            smoothOwn = ownAligned
            smoothInit = true
        } else {
            for (s in 0..3) smooth[s] += smoothA * (micRing[s][slot] - smooth[s])
            smoothOwn += smoothA * (ownAligned - smoothOwn)
        }

        // cota superior: mínimo reciente de potenciaMic / ownPower (suavizadas)
        val warm = t >= SMOOTH_SECONDS / TICK_SECONDS
        for (s in 0..3) {
            ratioHist[s][ratioPos] = if (warm && smoothOwn > OWN_MIN) smooth[s] / smoothOwn else Double.MAX_VALUE
        }
        ratioPos = (ratioPos + 1) % CAP_TICKS

        publish()
    }

    private fun corr2(l: Int): Double {
        val d = sxx[l] * syy[l]
        return if (d <= 1e-30) 0.0 else sxy[0][l] * sxy[0][l] / d
    }

    /** Acoplamiento estimado para la serie s, combinando regresión y cota. */
    private fun coupling(s: Int): Double {
        var cap = Double.MAX_VALUE
        for (v in ratioHist[s]) if (v < cap) cap = v
        if (cap == Double.MAX_VALUE) return BIG_K
        val l = LAGS.indexOf(bestLag)
        val ridge = nEff * (0.01 * smoothOwn) * (0.01 * smoothOwn)
        val reg = if (sxx[l] + ridge <= 0.0) 0.0 else max(0.0, sxy[s][l] / (sxx[l] + ridge))
        val conf = min(1.0, nEff / CONF_TICKS)
        return conf * min(reg, cap) + (1.0 - conf) * cap
    }

    private fun publish() {
        val own = smoothOwn
        val amb = DoubleArray(4)
        for (s in 0..3) {
            amb[s] = if (own < OWN_MIN) smooth[s] else max(0.0, smooth[s] - MARGIN * coupling(s) * own)
        }
        val level = 10.0 * log10(max(amb[0], POWER_FLOOR))
        val raw = 10.0 * log10(max(smooth[0], POWER_FLOOR))
        val sum = amb[1] + amb[2] + amb[3]
        snap = if (sum > 1e-12) {
            AmbientSnapshot(level.toFloat(), raw.toFloat(), (amb[1] / sum).toFloat(), (amb[2] / sum).toFloat(), (amb[3] / sum).toFloat())
        } else {
            AmbientSnapshot(level.toFloat(), raw.toFloat())
        }
    }

    override fun snapshot(): AmbientSnapshot = snap

    override fun reset() {
        for (f in low + midHp + midLp + high) f.reset()
        acc.fill(0.0)
        ownAcc = 0.0
        count = 0
        for (a in micRing) a.fill(0.0)
        ownRing.fill(0.0)
        tickIdx = 0
        sxx.fill(0.0)
        syy.fill(0.0)
        for (a in sxy) a.fill(0.0)
        nEff = 0.0
        bestLag = 4
        smooth.fill(0.0)
        smoothOwn = 0.0
        smoothInit = false
        for (a in ratioHist) a.fill(Double.MAX_VALUE)
        ratioPos = 0
        snap = AmbientSnapshot()
    }
}
