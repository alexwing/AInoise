package com.ainoise.dsp

import java.util.Arrays
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Nave estelar (estilo Star Trek, sin samples): zumbido del núcleo warp (ENGINE) y pitidos del puente de
 * mando (BRIDGE). ENGINE es casi tonal: parciales armónicos de un fasor cada uno, con pares desafinados
 * débiles para los batidos lentos, un retumbe de ~300 Hz y un siseo que barre. L y R van en cuadratura en
 * cada parcial (no desafinados: si lo estuvieran, la suma a mono batiría). BRIDGE son eventos dispersos:
 * notas senoidales con glissando, y en R la misma nota en cuadratura con L, para que L y R no se parezcan.
 */

private const val ENG_PARTIALS = 7 // 5 armónicos y 2 pares desafinados (de los armónicos 1 y 2)
private const val ENG_LEVEL = 0.2f // a calibrar: RMS ≈ 0.2 con intensity 0.5
private const val ENG_RUMBLE = 0.15f // a calibrar: retumbe de ~300 Hz
private const val ENG_HISS = 0.03f // a calibrar: siseo de refrigerante
private const val ENG_TWO_PI = 2.0 * PI

/**
 * Motor de núcleo warp. La fundamental va de 48 a 90 Hz según tone; intensity sube el nivel. L y R comparten
 * frecuencias, desafinaciones y respiración; R va en cuadratura con L en cada parcial (como los animales):
 * así L y R quedan decorrelados y la suma a mono no bate.
 */
internal class EngineChannel(sr: Double, commonSeed: Long, ownSeed: Long, private val right: Boolean) : SmoothChannel(sr) {
    private val rng = Rng(commonSeed) // fases, desafinaciones y respiración: iguales en L y R
    private val harm = IntArray(ENG_PARTIALS) { if (it < 5) it + 1 else it - 4 }
    private val off = FloatArray(ENG_PARTIALS) // desafinación en Hz respecto al armónico
    private val amp = FloatArray(ENG_PARTIALS) // 1/n para los armónicos; 0.1/n para los pares
    private val cr = FloatArray(ENG_PARTIALS)
    private val rs = FloatArray(ENG_PARTIALS)
    private val st = FloatArray(2 * ENG_PARTIALS) // fasor (c, s) de cada parcial
    private val g0 = FloatArray(ENG_PARTIALS)
    private val g1 = FloatArray(ENG_PARTIALS)
    private val breathRate = (0.08 + 0.12 * rng.nextFloat()) // respiración de amplitud, 0.08-0.2 Hz
    private var breathPh = rng.nextFloat().toDouble()
    private val wSweep = Wander(Rng(ownSeed + 5), 0.03f, 0.08f) // barrido lento del siseo, propio de cada canal
    private val hiss = Svf()
    private var hg0 = 0f
    private var hg1 = 0f
    private var fBase = 48.0
    private var lastTone = -1f
    private val rumA = onePoleCoef(300.0, sr).toFloat()
    private var rum1 = 0f
    private var rum2 = 0f
    private var rg0 = 0f
    private var rg1 = 0f
    private var noise = noiseState(ownSeed + 7)
    private val dBuf = FloatArray(SUB)
    private val nBuf = FloatArray(SUB)

    init {
        for (j in 0 until 5) {
            off[j] = rng.range(-0.3f, 0.3f)
            amp[j] = 1f / (j + 1)
        }
        for (j in 5 until ENG_PARTIALS) {
            val delta = (0.2f + 0.6f * rng.nextFloat()) * (if (rng.nextFloat() < 0.5f) -1f else 1f)
            off[j] = off[harm[j] - 1] + delta
            amp[j] = 0.1f / harm[j]
        }
        for (j in 0 until ENG_PARTIALS) {
            val a = rng.nextFloat() * ENG_TWO_PI
            val c = cos(a).toFloat()
            val s = sin(a).toFloat()
            st[2 * j] = if (right) -s else c // R = L desplazada 90 grados
            st[2 * j + 1] = if (right) c else s
        }
    }

    override fun step(n: Int, intensity: Float, tone: Float) {
        val dt = n / sr
        fBase = 48.0 + 42.0 * tone
        for (j in 0 until ENG_PARTIALS) {
            val w = ENG_TWO_PI * (fBase * harm[j] + off[j]) / sr
            cr[j] = cos(w).toFloat()
            rs[j] = sin(w).toFloat()
        }
        breathPh += dt * breathRate
        if (breathPh >= 1.0) breathPh -= 1.0
        val bf = 1f - 0.1f * (0.5f - 0.5f * cosTurn(breathPh.toFloat())) // profundidad ~10 %
        val level = ENG_LEVEL * (0.6f + 0.8f * intensity) * bf
        for (j in 0 until ENG_PARTIALS) {
            g0[j] = g1[j]
            g1[j] = level * amp[j]
        }
        val m = wSweep.advance(dt.toFloat()).toDouble()
        val fh = 500.0 * 2.0.pow(1.2 * m) // 200-1150 Hz
        hiss.set(fh, 1.0, sr)
        hg0 = hg1
        hg1 = (ENG_HISS * (0.2f + 0.8f * intensity) * (sqrt(sr / (PI * fh)) * hiss.k)).toFloat()
        rg0 = rg1
        rg1 = ENG_RUMBLE * (0.5f + 0.5f * intensity)
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        val nb = nBuf
        var s = noise
        for (i in 0 until n) {
            s = s xor (s shl 13)
            s = s xor (s ushr 17)
            s = s xor (s shl 5)
            nb[i] = (s shr 8).toFloat() * NOISE_UNIT
        }
        noise = s
        val d = dBuf
        Arrays.fill(d, 0, n, 0f)
        for (j in 0 until ENG_PARTIALS) {
            var c = st[2 * j]
            var sn = st[2 * j + 1]
            val rc = cr[j]
            val rsn = rs[j]
            var g = g0[j]
            val gs = (g1[j] - g0[j]) / n
            for (i in 0 until n) {
                val nc = c * rc - sn * rsn
                sn = sn * rc + c * rsn
                c = nc
                g += gs
                d[i] += sn * g
            }
            val f = 1.5f - 0.5f * (c * c + sn * sn) // renormaliza el fasor
            st[2 * j] = c * f
            st[2 * j + 1] = sn * f
        }
        var r1 = rum1
        var r2 = rum2
        var h1 = hiss.ic1
        var h2 = hiss.ic2
        val ha1 = hiss.a1
        val ha2 = hiss.a2
        val ha3 = hiss.a3
        var rg = rg0
        val rgs = (rg1 - rg0) / n
        var hg = hg0
        val hgs = (hg1 - hg0) / n
        for (i in 0 until n) {
            val x = nb[i]
            r1 += rumA * (x - r1)
            r2 += rumA * (r1 - r2)
            val v3 = x - h2
            val v1 = ha1 * h1 + ha2 * v3
            val v2 = h2 + ha2 * h1 + ha3 * v3
            h1 = 2f * v1 - h1
            h2 = 2f * v2 - h2
            rg += rgs
            hg += hgs
            out[pos + i] = softLimit(d[i] + r2 * rg + v1 * hg)
        }
        rum1 = r1
        rum2 = r2
        hiss.ic1 = h1
        hiss.ic2 = h2
    }
}

private const val NOISE_UNIT = 1.7320508f / 8388608f // (s shr 8) de xorshift32 -> uniforme con varianza unidad
private const val BR_NOTES = 16
private const val BR_LEVEL = 0.5f // a calibrar: amplitud de una nota a intensity 0.5
private const val BR_ATTACK = 0.005 // s
private const val BR_RELEASE = 0.04 // s
private const val BR_ECHO_FB = 0.4f // realimentación del eco: 2-3 repeticiones decrecientes
private const val BR_ECHO_WET = 0.5f

/**
 * Pitidos del puente: cada evento es una nota, un 'bip-bip' o un trino ascendente. Las notas son senoides
 * con glissando de ±5-15 %, ataque de 5 ms y relajación de 40 ms. El registro sube con tone (1.2-3.2 kHz).
 * Un eco suave (180-320 ms) y un paso bajo de 4.5 kHz redondean el sonido. El eco va en un buffer
 * preasignado en el constructor.
 */
internal class BridgeChannel(sr: Double, eventSeed: Long, private val right: Boolean) : SmoothChannel(sr) {
    private val ev = Rng(eventSeed) // mismo flujo en L y R: mismos pitidos
    private var clk = 0.0
    private var untilEvent = ev.range(0.3f, 1.5f).toDouble() // un pitido pronto
    private var lastTone = -1f
    private var reg = 1200.0
    private val used = BooleanArray(BR_NOTES)
    private val start = DoubleArray(BR_NOTES)
    private val dur = DoubleArray(BR_NOTES)
    private val f0 = DoubleArray(BR_NOTES)
    private val glide = DoubleArray(BR_NOTES)
    private val amp = FloatArray(BR_NOTES)
    private val cr = FloatArray(BR_NOTES)
    private val rs = FloatArray(BR_NOTES)
    private val ph = FloatArray(2 * BR_NOTES)
    private val g0 = FloatArray(BR_NOTES)
    private val g1 = FloatArray(BR_NOTES)
    private val lpA = onePoleCoef(4500.0, sr).toFloat()
    private val eA = onePoleCoef(3000.0, sr).toFloat()
    private val delay = (sr * (0.18 + 0.14 * ev.nextFloat())).toInt() // 180-320 ms, igual en L y R
    private val buf = FloatArray((sr * 0.33).toInt() + 2)
    private var wPos = 0
    private var lb = 0f
    private var el = 0f
    private val dBuf = FloatArray(SUB)

    override fun step(n: Int, intensity: Float, tone: Float) {
        val dt = n / sr
        clk += dt
        if (abs(tone - lastTone) > 0.001f) {
            lastTone = tone
            reg = 1200.0 * 2.7.pow(tone.toDouble()) // 1.2 kHz .. 3.2 kHz
        }
        untilEvent -= dt
        if (untilEvent <= 0.0) {
            event(intensity)
            untilEvent = -ln(1.0 - ev.nextFloat().toDouble()) * (10.0 - 8.0 * intensity)
        }
        for (j in 0 until BR_NOTES) {
            g0[j] = g1[j]
            if (!used[j]) {
                g1[j] = 0f
                continue
            }
            val t = clk - start[j]
            if (t < 0.0) {
                g1[j] = 0f
                continue
            }
            if (t >= dur[j]) {
                used[j] = false
                g1[j] = 0f
                continue
            }
            val f = f0[j] * (1.0 + glide[j] * t / dur[j])
            val w = ENG_TWO_PI * f / sr
            cr[j] = cos(w).toFloat()
            rs[j] = sin(w).toFloat()
            val env = minOf(1.0, t / BR_ATTACK) * minOf(1.0, (dur[j] - t) / BR_RELEASE)
            g1[j] = amp[j] * env.toFloat()
        }
    }

    /** Un evento: una nota (50 %), un 'bip-bip' (30 %) o un trino ascendente de cinco notas (20 %). Siempre saca los mismos números. */
    private fun event(intensity: Float) {
        val kind = ev.nextFloat()
        val u1 = ev.nextFloat()
        val u2 = ev.nextFloat()
        val u3 = ev.nextFloat()
        val u4 = ev.nextFloat()
        val u5 = ev.nextFloat()
        val u6 = ev.nextFloat()
        val f = reg * (0.95 + 0.1 * u1)
        val a = BR_LEVEL * (0.8f + 0.2f * intensity) * (0.7f + 0.3f * u6) * panGain(0.15f + 0.7f * u5, right)
        val gl = (0.05 + 0.1 * u2) * (if (u4 < 0.5f) -1.0 else 1.0)
        if (kind < 0.5f) {
            note(clk, 0.06 + 0.14 * u3, f, gl, a)
        } else if (kind < 0.8f) {
            val d1 = 0.06 + 0.04 * u3
            val d2 = 0.06 + 0.04 * u2
            note(clk, d1, f, gl, a)
            note(clk + d1 + 0.08, d2, f * (if (u4 < 0.5f) 1.2 else 0.83), gl, a)
        } else {
            for (k in 0 until 5) note(clk + 0.04 * k, 0.045, f * 1.06.pow(k.toDouble()), 0.0, a)
        }
    }

    private fun note(at: Double, d: Double, freq: Double, gl: Double, a: Float) {
        var j = -1
        for (k in 0 until BR_NOTES) if (!used[k]) { j = k; break }
        if (j < 0) return // sin hueco: se descarta igual en L y R
        used[j] = true
        start[j] = at
        dur[j] = d
        f0[j] = freq
        glide[j] = gl
        amp[j] = a
        // R arranca en cuadratura con L: L y R no se parecen aunque compartan nota
        ph[2 * j] = if (right) 0f else 1f
        ph[2 * j + 1] = if (right) 1f else 0f
        g0[j] = 0f
        g1[j] = 0f
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        val d = dBuf
        Arrays.fill(d, 0, n, 0f)
        for (j in 0 until BR_NOTES) {
            if (g0[j] == 0f && g1[j] == 0f) continue
            var c = ph[2 * j]
            var sn = ph[2 * j + 1]
            val rc = cr[j]
            val rsn = rs[j]
            var g = g0[j]
            val gs = (g1[j] - g0[j]) / n
            for (i in 0 until n) {
                val nc = c * rc - sn * rsn
                sn = sn * rc + c * rsn
                c = nc
                g += gs
                d[i] += sn * g
            }
            val f = 1.5f - 0.5f * (c * c + sn * sn)
            ph[2 * j] = c * f
            ph[2 * j + 1] = sn * f
        }
        var l = lb
        var e = el
        var w = wPos
        val size = buf.size
        for (i in 0 until n) {
            l += lpA * (d[i] - l)
            var r = w - delay
            if (r < 0) r += size
            val echo = buf[r]
            e += eA * (echo - e)
            buf[w] = l + BR_ECHO_FB * e
            out[pos + i] = softLimit(l + BR_ECHO_WET * echo)
            w++
            if (w == size) w = 0
        }
        lb = l
        el = e
        wPos = w
    }
}
