package com.ainoise.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Submarino: rumor grave estable (banda ~100-250 Hz centrada en 160 Hz con tone 0.5), un residuo
 * grave débil y clics diminutos de 1 ms con subida o bajada de tono. Las cifras objetivo salen de
 * la referencia medida con analyzeWav (ver la descripción en AnalyzeWav.kt).
 */

private const val UNDER_HP_HZ = 115.8 // paso alto de 4 polos: corte de la banda por abajo
private const val UNDER_PEAK_HZ = 143.3 // realce de 125-160 Hz de la referencia
private const val UNDER_PEAK_DB = 6.9
private const val UNDER_PEAK_Q = 2.4
private const val UNDER_LP_HZ = 283.0 // paso bajo de 4 polos: corte de la banda por arriba
private const val UNDER_LP2_HZ = 937.0 // dos paso bajo de 2 polos: caída por encima de 500 Hz
private const val UNDER_LP2_Q = 0.866
private const val UNDER_LP3_HZ = 780.0
private const val UNDER_RES_HZ = 45.6 // residuo grave: resonancia hacia 40 Hz
private const val UNDER_RES_Q = 1.7
private const val UNDER_RES2_HZ = 195.6
private const val UNDER_BODY_RMS = 0.165 // RMS del rumor con intensity = 0.5 y tone = 0.5
private const val UNDER_RES_RMS = 0.069 // RMS del residuo grave (razón de potencias del ajuste)
private const val UNDER_CORR = 0.33 // fracción de varianza común a L y R (correlación resultante)
private const val UNDER_TONE_OCT = 3.0 // escala de la banda 2^((tone - 0.5) * 3): 0.35x en tone 0, 2.83x en tone 1
private const val UNDER_DRIFT_DB = 1.5 // deriva lenta máxima con intensity = 1
private const val CLICK_POOL = 12
private const val CLICK_END = 1e-4
private const val CLICK_LEVEL = 0.14 // amplitud de un clic con intensity = 0.5
private const val CLICK_RATE = 30.0 // clics/s con intensity = 1 (9/s con 0.5)
private const val CLICK_F_LO = 330.0
private const val CLICK_F_HI = 1200.0
private const val CLICK_SWEEP = 0.15 // variación relativa de tono de un clic durante su vida
private const val GRID = 2048 // puntos para la varianza de la respuesta de los filtros
private const val DECIM = 2 // el rumor queda por debajo de ~1 kHz: se sintetiza a fs / 2 y se sube con interpolación lineal (la fase y el reparto de muestras de block() solo valen para 2)
private const val NOISE = 1.7320508f / 8388608f // (s shr 8) de xorshift32 -> uniforme con varianza unidad

private const val Q1 = 0.5411961 // Butterworth de 4º orden: dos secciones
private const val Q2 = 1.3065630

/**
 * Sección biquad RBJ en forma directa I (el tono suavizado cambia los coeficientes cada bloque y
 * así no hay golpes). Estado en Double: con polos a 40-120 Hz y fs de 24 a 48 kHz, Float pierde precisión de más.
 */
private class UnderSection {
    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    fun setLowpass(fc: Double, q: Double, sr: Double) {
        val w = 2.0 * PI * fc / sr
        val c = cos(w)
        val al = sin(w) / (2.0 * q)
        val a0 = 1.0 + al
        set((1.0 - c) / 2.0, 1.0 - c, (1.0 - c) / 2.0, a0, -2.0 * c, 1.0 - al)
    }

    fun setHighpass(fc: Double, q: Double, sr: Double) {
        val w = 2.0 * PI * fc / sr
        val c = cos(w)
        val al = sin(w) / (2.0 * q)
        val a0 = 1.0 + al
        set((1.0 + c) / 2.0, -(1.0 + c), (1.0 + c) / 2.0, a0, -2.0 * c, 1.0 - al)
    }

    /** Realce (o recorte) paramétrico de db decibelios en fc. */
    fun setPeaking(fc: Double, db: Double, q: Double, sr: Double) {
        val a = 10.0.pow(db / 40.0)
        val w = 2.0 * PI * fc / sr
        val c = cos(w)
        val al = sin(w) / (2.0 * q)
        set(1.0 + al * a, -2.0 * c, 1.0 - al * a, 1.0 + al / a, -2.0 * c, 1.0 - al / a)
    }

    private fun set(nb0: Double, nb1: Double, nb2: Double, a0: Double, na1: Double, na2: Double) {
        b0 = nb0 / a0
        b1 = nb1 / a0
        b2 = nb2 / a0
        a1 = na1 / a0
        a2 = na2 / a0
    }

    /** Filtra buf[0 until n] en el sitio, con coeficientes y estado en locales. */
    fun processBlock(buf: DoubleArray, n: Int) {
        val b0 = b0
        val b1 = b1
        val b2 = b2
        val a1 = a1
        val a2 = a2
        var x1 = x1
        var x2 = x2
        var y1 = y1
        var y2 = y2
        var i = 0
        val even = n and 1.inv()
        while (i < even) { // de dos en dos: los registros se renombran en vez de moverse
            val xa = buf[i]
            val xb = buf[i + 1]
            val ya = b0 * xa + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            val yb = b0 * xb + b1 * xa + b2 * x1 - a1 * ya - a2 * y1
            buf[i] = ya
            buf[i + 1] = yb
            x2 = xa
            x1 = xb
            y2 = ya
            y1 = yb
            i += 2
        }
        if (i < n) {
            val x = buf[i]
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y
            buf[i] = y
        }
        this.x1 = x1
        this.x2 = x2
        this.y1 = y1
        this.y2 = y2
    }

    /** |H(f)|² de la sección a la frecuencia f (Hz). */
    fun power(f: Double, sr: Double): Double {
        val w = 2.0 * PI * f / sr
        val c1 = cos(w)
        val s1 = -sin(w) // e^{-jw}
        val c2 = cos(2 * w)
        val s2 = -sin(2 * w)
        val nr = b0 + b1 * c1 + b2 * c2
        val ni = b1 * s1 + b2 * s2
        val dr = 1.0 + a1 * c1 + a2 * c2
        val di = a1 * s1 + a2 * s2
        return (nr * nr + ni * ni) / (dr * dr + di * di)
    }
}

/** Varianza de salida de ruido blanco unitario a través de una cascada: media de |H|² sobre [0, fs/2]. */
private fun cascadeVariance(stages: Array<UnderSection>, sr: Double): Double {
    var sum = 0.0
    for (k in 1..GRID) {
        val f = k * (sr / 2) / GRID
        var p = 1.0
        for (st in stages) p *= st.power(f, sr)
        sum += p
    }
    return sum / GRID
}

/** Un canal del submarino. L y R comparten parte del excitador y todos los eventos de clic. */
internal class UnderwaterChannel(sr: Double, commonSeed: Long, ownSeed: Long, private val right: Boolean) : Channel(sr) {
    private var bodyCommon = noiseState(commonSeed + 1) // xorshift32: L y R arrancan de la misma semilla en el flujo común
    private var bodyOwn = noiseState(ownSeed)
    private var resCommon = noiseState(commonSeed + 2)
    private var resOwn = noiseState(ownSeed + 2)
    private val drift = Wander(Rng(commonSeed + 3), 0.02f, 0.08f) // deriva lenta: igual en L y R
    private val ev = Rng(commonSeed + 10) // eventos de clic: mismos en L y R, paneo distinto
    private val clock = PoissonClock(ev)
    private val srLow = sr / DECIM // frecuencia a la que corren los filtros del rumor
    private var lowPrev = 0.0 // última muestra a fs / DECIM
    private var phase = 0 // 0: la próxima salida pide una muestra nueva
    private val shareCommon = (NOISE * sqrt(UNDER_CORR)).toDouble()
    private val shareOwn = (NOISE * sqrt(1.0 - UNDER_CORR)).toDouble()

    private val body = Array(7) { UnderSection() } // HP, HP, realce, LP, LP, LP2, LP3
    private val res = arrayOf(UnderSection(), UnderSection()) // LP resonante, LP
    private val bodyVar: Double
    private val resVar: Double
    private var lastTone = Double.NaN
    private var lastIntensity = Double.NaN
    private var bodyGain = 0.0
    private var resGain = 0.0
    private var tScale = 1.0

    private var driftG0 = 1.0
    private var driftG1 = 1.0
    private var clickGain = 1.0
    private var pClick = 0.0

    // buffers de trabajo del subbloque (Double: la cadena de biquads lo es)
    private val yBuf = DoubleArray(SUB / DECIM + 1) // a fs / DECIM
    private val zBuf = DoubleArray(SUB / DECIM + 1)
    private val cBuf = DoubleArray(SUB)

    // clics: cada voz es un fasor (cos, sin) que gira con un rotador que a su vez gira (el chirp)
    private val cActive = BooleanArray(CLICK_POOL)
    private val cDelay = IntArray(CLICK_POOL) // muestra del subbloque en la que arranca
    private val cCos = DoubleArray(CLICK_POOL)
    private val cSin = DoubleArray(CLICK_POOL)
    private val cRotC = DoubleArray(CLICK_POOL)
    private val cRotS = DoubleArray(CLICK_POOL)
    private val cGlideC = DoubleArray(CLICK_POOL)
    private val cGlideS = DoubleArray(CLICK_POOL)
    private val cEnv = DoubleArray(CLICK_POOL)
    private val cDecay = DoubleArray(CLICK_POOL)
    private val cAmp = DoubleArray(CLICK_POOL) // sin paneo: decide cuándo termina el clic
    private val cPan = DoubleArray(CLICK_POOL)

    init {
        // Varianzas de referencia a tone 0.5 (escala 1): al escalar la banda por s, la varianza crece por s.
        configure(1.0)
        bodyVar = cascadeVariance(body, srLow)
        resVar = cascadeVariance(res, srLow)
        lastTone = Double.NaN
    }

    private fun configure(s: Double) {
        body[0].setHighpass(UNDER_HP_HZ * s, Q1, srLow)
        body[1].setHighpass(UNDER_HP_HZ * s, Q2, srLow)
        body[2].setPeaking(UNDER_PEAK_HZ * s, UNDER_PEAK_DB, UNDER_PEAK_Q, srLow)
        body[3].setLowpass(UNDER_LP_HZ * s, Q1, srLow)
        body[4].setLowpass(UNDER_LP_HZ * s, Q2, srLow)
        body[5].setLowpass(UNDER_LP2_HZ * s, UNDER_LP2_Q, srLow)
        body[6].setLowpass(UNDER_LP3_HZ * s, 0.7071, srLow)
        res[0].setLowpass(UNDER_RES_HZ * s, UNDER_RES_Q, srLow)
        res[1].setLowpass(UNDER_RES2_HZ * s, 0.7071, srLow)
        tScale = s
    }

    override fun prepare(n: Int, intensity: Float, tone: Float) {
        val dt = (n / sr).toFloat()
        val i = intensity.toDouble()
        val tn = tone.toDouble()
        if (tn != lastTone) {
            lastTone = tn
            val s = 2.0.pow((tn - 0.5) * UNDER_TONE_OCT)
            configure(s)
            // varianza ~ s: el nivel se mantiene al cambiar de tono
            bodyGain = UNDER_BODY_RMS / sqrt(bodyVar * s)
            resGain = UNDER_RES_RMS / sqrt(resVar * s)
        }
        driftG0 = driftG1
        driftG1 = expSmall((0.11512925 * UNDER_DRIFT_DB * i * drift.advance(dt)).toFloat()).toDouble() // 10^(dB / 20)
        if (i != lastIntensity) {
            lastIntensity = i
            clickGain = 10.0.pow(16.0 * (i - 0.5) / 20.0)
            pClick = (if (i > 0) CLICK_RATE * i.pow(1.7) else 0.0) / sr
        }
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        val y = yBuf
        val z = zBuf
        val c = cBuf
        // el rumor se sintetiza a fs / DECIM: una muestra nueva por cada DECIM de salida (la salida par la pide: ver phase)
        val m = (n + DECIM - 1 - phase) / DECIM
        val sc = shareCommon.toFloat()
        val so = shareOwn.toFloat()
        var bc = bodyCommon
        var bo = bodyOwn
        var rc = resCommon
        var ro = resOwn
        for (i in 0 until m) {
            bc = bc xor (bc shl 13)
            bc = bc xor (bc ushr 17)
            bc = bc xor (bc shl 5)
            bo = bo xor (bo shl 13)
            bo = bo xor (bo ushr 17)
            bo = bo xor (bo shl 5)
            rc = rc xor (rc shl 13)
            rc = rc xor (rc ushr 17)
            rc = rc xor (rc shl 5)
            ro = ro xor (ro shl 13)
            ro = ro xor (ro ushr 17)
            ro = ro xor (ro shl 5)
            y[i] = (sc * (bc shr 8).toFloat() + so * (bo shr 8).toFloat()).toDouble()
            z[i] = (sc * (rc shr 8).toFloat() + so * (ro shr 8).toFloat()).toDouble()
        }
        bodyCommon = bc
        bodyOwn = bo
        resCommon = rc
        resOwn = ro
        for (st in body) st.processBlock(y, m)
        for (st in res) st.processBlock(z, m)
        val bg = bodyGain
        val rg = resGain
        for (i in 0 until m) y[i] = y[i] * bg + z[i] * rg

        // clics: a fs completa, sumados tal cual
        for (i in 0 until n) c[i] = 0.0
        clock.begin()
        while (true) {
            val at = clock.pop(pClick, n)
            if (at < 0) break
            trigger(at)
        }
        for (v in 0 until CLICK_POOL) if (cActive[v]) renderClick(v, n, c)

        // sube a fs con interpolación lineal (retardo de media muestra baja): par = media con la anterior, impar = la nueva
        var prev = lowPrev
        var ph = phase
        var k = 0
        var d = driftG0
        val ds = (driftG1 - driftG0) / n
        for (i in 0 until n) {
            val v: Double
            if (ph == 0) {
                val cur = y[k++]
                v = 0.5 * (prev + cur)
                prev = cur
                ph = 1
            } else {
                v = prev
                ph = 0
            }
            d += ds
            val o = (v * d + c[i]).toFloat()
            out[pos + i] = softLimit(o)
        }
        lowPrev = prev
        phase = ph
    }

    /** Suma en c[delay until n] lo que queda del clic v, avanzando su estado. */
    private fun renderClick(v: Int, n: Int, c: DoubleArray) {
        var i = cDelay[v]
        cDelay[v] = 0
        var cs = cCos[v]
        var sn = cSin[v]
        var rotC = cRotC[v]
        var rotS = cRotS[v]
        val gc = cGlideC[v]
        val gs = cGlideS[v]
        var e = cEnv[v]
        val dec = cDecay[v]
        val amp = cAmp[v]
        val k = amp * cPan[v]
        while (i < n) {
            c[i] += sn * e * k
            val nc = cs * rotC - sn * rotS
            sn = sn * rotC + cs * rotS
            cs = nc
            val nrc = rotC * gc - rotS * gs
            rotS = rotS * gc + rotC * gs
            rotC = nrc
            e *= dec
            i++
            if (e * amp < CLICK_END) {
                cActive[v] = false
                break
            }
        }
        cCos[v] = cs
        cSin[v] = sn
        cRotC[v] = rotC
        cRotS[v] = rotS
        cEnv[v] = e
    }

    private fun trigger(at: Int) {
        val u1 = ev.nextFloat()
        val u2 = ev.nextFloat()
        val u3 = ev.nextFloat()
        val u4 = ev.nextFloat()
        val pan = ev.nextFloat()
        var v = -1
        for (j in 0 until CLICK_POOL) if (!cActive[j]) { v = j; break }
        if (v < 0) return
        val f0 = CLICK_F_LO * (CLICK_F_HI / CLICK_F_LO).pow(u1.toDouble()) * tScale
        val tau = 0.0006 + 0.0009 * u2 // 0.6..1.5 ms
        val dir = if (u4 < 0.5f) -1.0 else 1.0
        val dur = 6.0 * tau * sr
        val w0 = 2.0 * PI * f0 / sr
        val dw = 2.0 * PI * (dir * CLICK_SWEEP * f0 / dur) / sr // el tono varía linealmente: el incremento de fase también
        cDelay[v] = at
        cCos[v] = 1.0
        cSin[v] = 0.0
        cRotC[v] = cos(w0)
        cRotS[v] = sin(w0)
        cGlideC[v] = cos(dw)
        cGlideS[v] = sin(dw)
        cEnv[v] = 1.0
        cAmp[v] = CLICK_LEVEL * clickGain * (0.5 + 0.5 * u3)
        cDecay[v] = exp(-1.0 / (tau * sr))
        cPan[v] = if (right) sqrt(pan.toDouble()) else sqrt(1.0 - pan.toDouble())
        cActive[v] = true
    }
}
