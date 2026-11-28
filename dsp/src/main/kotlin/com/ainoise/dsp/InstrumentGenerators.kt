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
 * Instrumentos: cuencos tibetanos, campanillas de viento y un pad ambiental.
 * Cuencos y campanillas son síntesis modal: cada parcial es un resonador de dos polos sobre el círculo
 * unidad (y = k y1 - y2: un producto por muestra, sin libm) y la caída, el ataque y el batido se
 * aplican como ganancia por subbloque, interpolada dentro de él. El pad son osciladores del mismo
 * tipo, con la forma de onda enriquecida por un polinomio (armónicos 2 y 3) y pesos de nota que derivan despacio.
 * Los eventos (momento, nota, posición) salen de un flujo compartido por L y R. En las campanillas R lleva
 * cada parcial en cuadratura con L (misma frecuencia, +90°): decorrelaciona sin que la suma a mono bata.
 * En los cuencos R está desafinado unas décimas de Hz respecto a L (batido lento, buscado) y el pad usa
 * semillas propias por canal.
 */

private const val TWO_PI = 2.0 * PI
private const val MODAL_END = 5e-4f // por debajo de esta envolvente del fundamental la voz se libera (-66 dB)
private const val T60_LN = 6.9078 // ln(1000): -60 dB

/** Banco de voces modales: pool voces de `parts` parciales cada una. Sin reservas fuera de la construcción. */
internal class ModalBank(private val pool: Int, private val parts: Int) {
    private val size = pool * parts
    private val on = BooleanArray(pool)
    private val age = IntArray(pool)
    private val atk = IntArray(pool)
    private val y1 = FloatArray(size)
    private val y2 = FloatArray(size)
    private val kk = FloatArray(size)
    private val amp = FloatArray(size)
    private val env = FloatArray(size)
    private val decay = FloatArray(size) // pérdida de envolvente por muestra (ln)
    private val bDepth = FloatArray(size)
    private val bPh = FloatArray(size)
    private val bInc = FloatArray(size) // ciclos de batido por muestra
    private val g0 = FloatArray(size)
    private val g1 = FloatArray(size)
    val buf = FloatArray(SUB)

    /** Primera voz libre, o -1. */
    fun claim(): Int {
        for (v in 0 until pool) if (!on[v]) return v
        return -1
    }

    fun setPartial(
        v: Int, j: Int, hz: Double, phase: Double, sr: Double, amplitude: Float, t60: Float,
        beatHz: Float, beatDepth: Float, beatPhase: Float,
    ) {
        val i = v * parts + j
        val w = TWO_PI * hz / sr
        kk[i] = (2.0 * cos(w)).toFloat()
        y1[i] = sin(phase).toFloat()
        y2[i] = sin(phase - w).toFloat()
        amp[i] = amplitude
        env[i] = 1f
        decay[i] = (T60_LN / (t60 * sr)).toFloat()
        bDepth[i] = beatDepth
        bPh[i] = beatPhase
        bInc[i] = (beatHz / sr).toFloat()
        g0[i] = 0f
        g1[i] = 0f
    }

    fun start(v: Int, attackSamples: Int) {
        on[v] = true
        age[v] = 0
        atk[v] = attackSamples
    }

    /** Avanza n muestras la envolvente de cada parcial (ataque suave, caída exponencial, batido). */
    fun step(n: Int) {
        for (v in 0 until pool) {
            if (!on[v]) continue
            age[v] += n
            val a = if (age[v] >= atk[v]) 1f else smooth01(age[v].toFloat() / atk[v])
            for (j in 0 until parts) {
                val i = v * parts + j
                env[i] *= expSmall(-decay[i] * n)
                bPh[i] += bInc[i] * n
                g0[i] = g1[i]
                g1[i] = amp[i] * env[i] * a * (1f + bDepth[i] * cosTurn(bPh[i]))
            }
            if (env[v * parts] < MODAL_END) on[v] = false
        }
    }

    /** Suma las voces activas en buf[0 until n]. */
    fun render(n: Int) {
        val d = buf
        Arrays.fill(d, 0, n, 0f)
        for (v in 0 until pool) {
            if (!on[v]) continue
            for (j in 0 until parts) {
                val i = v * parts + j
                if (amp[i] == 0f) continue
                val k = kk[i]
                var a1 = y1[i]
                var a2 = y2[i]
                var g = g0[i]
                val gs = (g1[i] - g) / n
                for (x in 0 until n) {
                    val y = k * a1 - a2
                    a2 = a1
                    a1 = y
                    g += gs
                    d[x] += y * g
                }
                y1[i] = a1
                y2[i] = a2
            }
        }
    }
}

private val PENTA = doubleArrayOf(1.0, 9.0 / 8.0, 5.0 / 4.0, 3.0 / 2.0, 5.0 / 3.0)

private const val BOWL_PARTS = 4
private const val BOWL_LEVEL = 0.26f
private val BOWL_RATIO = doubleArrayOf(1.0, 2.71, 5.12, 8.0) // parciales inarmónicos de un cuenco cantor
private val BOWL_AMP = floatArrayOf(1f, 0.45f, 0.2f, 0.08f)

internal class BowlsChannel(sr: Double, ownSeed: Long, eventSeed: Long, private val right: Boolean) : SmoothChannel(sr) {
    private val own = Rng(ownSeed)
    private val ev = Rng(eventSeed) // mismo flujo en L y R: mismos golpes
    private val bank = ModalBank(5, BOWL_PARTS)
    private var wait = ev.range(0.4f, 2.5f)
    private var last = -1
    private val dir = if (right) -1.0 else 1.0 // L sube y R baja: batido L/R de ~0.3-0.8 Hz

    private fun strike(tone: Float) {
        val uDeg = ev.nextFloat()
        val uOct = ev.nextFloat()
        val uT = ev.nextFloat()
        val uPan = ev.nextFloat()
        val uAmp = ev.nextFloat()
        val uBeat = ev.nextFloat()
        var deg = (uDeg * PENTA.size).toInt().coerceAtMost(PENTA.size - 1)
        if (deg == last) deg = (deg + 1) % PENTA.size
        last = deg
        val v = bank.claim()
        if (v < 0) return
        val f = 160.0 * 2.0.pow(1.3 * tone) * PENTA[deg] * (if (uOct > 0.7f) 2.0 else 1.0)
        val pg = panGain(uPan, right)
        val t60 = 10f + 10f * uT
        for (j in 0 until BOWL_PARTS) {
            val hz = f * BOWL_RATIO[j] * (1.0 + dir * (0.001 + 0.0015 * own.nextFloat()))
            val amp = if (hz < 0.45 * sr) BOWL_AMP[j] * pg * (0.6f + 0.4f * uAmp) * BOWL_LEVEL else 0f
            val beat = (0.2f + 0.8f * uBeat) * (1f + 0.3f * j) * (0.8f + 0.4f * own.nextFloat()) // batido lento: 0.15-1.4 Hz
            bank.setPartial(v, j, hz, own.nextFloat() * TWO_PI, sr, amp, t60 / (1f + 0.8f * j), beat, 0.75f - 0.1f * j, own.nextFloat())
        }
        bank.start(v, (0.04 * sr).toInt())
    }

    override fun step(n: Int, intensity: Float, tone: Float) {
        wait -= (n / sr).toFloat()
        if (wait <= 0f) {
            strike(tone)
            wait = (13f - 7f * intensity) + (7f - 3f * intensity) * ev.nextFloat() // un golpe cada 13-20 s (intensity 0) .. 6-10 s (intensity 1)
        }
        bank.step(n)
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        bank.render(n)
        val d = bank.buf
        for (i in 0 until n) out[pos + i] = softLimit(d[i])
    }
}

private const val CHIME_PARTS = 3
private const val CHIME_POOL = 10
private const val CHIME_LEVEL = 0.25f
private val CHIME_RATIO = doubleArrayOf(1.0, 2.756, 5.404) // barra metálica libre
private val CHIME_AMP = floatArrayOf(1f, 0.55f, 0.25f)
private val CHIME_T60 = floatArrayOf(1f, 0.55f, 0.3f)
private val CHIME_SCALE = doubleArrayOf(1.0, 9.0 / 8.0, 5.0 / 4.0, 3.0 / 2.0, 5.0 / 3.0, 2.0, 9.0 / 4.0, 5.0 / 2.0, 3.0, 10.0 / 3.0)

internal class ChimesChannel(sr: Double, eventSeed: Long, private val right: Boolean) : SmoothChannel(sr) {
    private val ev = Rng(eventSeed) // mismo flujo en L y R: mismas rachas y notas
    private val clock = PoissonClock(ev)
    private val bank = ModalBank(CHIME_POOL, CHIME_PARTS)
    private var intro = ev.range(0.3f, 1.5f) // primera racha, para que no arranque en silencio
    private var gustLeft = 0f
    private var gustLen = 1f
    private var noteRate = 2f
    private var noteWait = 0f
    private var degree = 4

    private fun startGust() {
        val u1 = ev.nextFloat()
        val u2 = ev.nextFloat()
        if (gustLeft > 0f) return // ya hay racha: la nueva se descarta
        gustLen = 0.6f + 6f * u1 * u1
        gustLeft = gustLen
        noteRate = 1.2f + 2.3f * u2
        noteWait = 0f
    }

    private fun strike(tone: Float) {
        val uStep = ev.nextFloat()
        val uAmp = ev.nextFloat()
        val uPan = ev.nextFloat()
        val uT = ev.nextFloat()
        val u0 = ev.nextFloat()
        val u1 = ev.nextFloat()
        val u2 = ev.nextFloat()
        degree = (degree + (uStep * 7f).toInt() - 3).coerceIn(0, CHIME_SCALE.size - 1)
        val v = bank.claim()
        if (v < 0) return
        val f = 392.0 * 2.0.pow(1.1 * tone) * CHIME_SCALE[degree]
        val swell = 0.45f + 0.55f * bell(1f - gustLeft / gustLen) // las rachas crecen y se apagan
        val pg = panGain(uPan, right) * swell * (0.45f + 0.55f * uAmp)
        val t60 = 1.2f + 1.8f * uT
        for (j in 0 until CHIME_PARTS) {
            val hz = f * CHIME_RATIO[j]
            val amp = if (hz < 0.45 * sr) CHIME_AMP[j] * pg * CHIME_LEVEL else 0f
            val ph = (if (j == 0) u0 else if (j == 1) u1 else u2) * TWO_PI + (if (right) PI / 2 else 0.0)
            bank.setPartial(v, j, hz, ph, sr, amp, t60 * CHIME_T60[j], 0f, 0f, 0f)
        }
        bank.start(v, (0.006 * sr).toInt())
    }

    override fun step(n: Int, intensity: Float, tone: Float) {
        val dt = (n / sr).toFloat()
        if (intro > 0f) {
            intro -= dt
            if (intro <= 0f) startGust()
        }
        clock.begin()
        val rate = (0.02 + 0.22 * intensity) / sr // rachas por muestra
        while (true) {
            val at = clock.pop(rate, n)
            if (at < 0) break
            startGust()
        }
        if (gustLeft > 0f) {
            gustLeft -= dt
            noteWait -= dt
            if (noteWait <= 0f && gustLeft > 0f) {
                strike(tone)
                noteWait = -ln(1f - ev.nextFloat()) / noteRate
            }
        }
        bank.step(n)
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        bank.render(n)
        val d = bank.buf
        for (i in 0 until n) out[pos + i] = softLimit(d[i])
    }
}

private const val PAD_NOTES = 6
private const val PAD_ROOT_HZ = 130.8 // do3: la nota 0.5x (65 Hz) es el suelo del acorde
private const val PAD_LEVEL = 0.135f
private const val PAD_RENORM = 512 // subbloques entre renormalizaciones de la amplitud de los resonadores
private val PAD_RATIO = doubleArrayOf(0.5, 1.0, 1.5, 2.0, 2.25, 3.0)
private val PAD_BASE = floatArrayOf(0.6f, 1f, 0.7f, 0.5f, 0.3f, 0.3f) // peso de cada nota sin deriva
private val PAD_SWING = floatArrayOf(0.2f, 0.25f, 0.5f, 0.7f, 1f, 1f) // cuánto deriva cada nota

internal class PadChannel(sr: Double, seed: Long) : SmoothChannel(sr) {
    private val k = FloatArray(2 * PAD_NOTES)
    private val sw2 = FloatArray(2 * PAD_NOTES) // sen²(w): amplitud² = invariante / sen²(w)
    private val y1 = FloatArray(2 * PAD_NOTES)
    private val y2 = FloatArray(2 * PAD_NOTES)
    private val drift = Array(PAD_NOTES) { Wander(Rng(seed + 11L + it), 0.015f, 0.05f) } // periodos de 20-65 s
    private val g0 = FloatArray(PAD_NOTES)
    private val g1 = FloatArray(PAD_NOTES)
    private var h2 = 0f
    private var h3 = 0f
    private var tick = 0
    private val dBuf = FloatArray(SUB)

    init {
        val rng = Rng(seed)
        val root = PAD_ROOT_HZ * (1.0 + 0.003 * rng.nextSigned())
        for (j in 0 until PAD_NOTES) {
            for (u in 0..1) {
                val d = (0.0012 + 0.0025 * rng.nextFloat()) * (if (u == 0) -1.0 else 1.0) // coro de unísono: +-2..6 cents
                val w = TWO_PI * root * PAD_RATIO[j] * (1.0 + d) / sr
                val i = 2 * j + u
                k[i] = (2.0 * cos(w)).toFloat()
                sw2[i] = (sin(w) * sin(w)).toFloat()
                val ph = rng.nextFloat() * TWO_PI
                y1[i] = sin(ph).toFloat()
                y2[i] = sin(ph - w).toFloat()
            }
        }
    }

    override fun step(n: Int, intensity: Float, tone: Float) {
        h2 = 0.12f + 0.5f * tone
        h3 = 0.35f * tone * tone
        val comp = 1f / sqrt(1f + 0.25f * h2 * h2 + h3 * h3) // potencia de la forma de onda constante
        val depth = 0.08f + 0.92f * intensity
        val dt = (n / sr).toFloat()
        for (j in 0 until PAD_NOTES) {
            val m = drift[j].advance(dt)
            val w = PAD_BASE[j] * maxOf(0f, 1f + depth * PAD_SWING[j] * m)
            g0[j] = g1[j]
            g1[j] = PAD_LEVEL * comp * w
        }
        if (++tick % PAD_RENORM == 0) {
            for (i in 0 until 2 * PAD_NOTES) {
                val inv = y1[i] * y1[i] + y2[i] * y2[i] - k[i] * y1[i] * y2[i]
                val f = 1f / sqrt(inv / sw2[i])
                y1[i] *= f
                y2[i] *= f
            }
        }
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        val d = dBuf
        Arrays.fill(d, 0, n, 0f)
        val c1 = 1f + 3f * h3
        val c3 = -4f * h3
        val c2 = h2
        val c0 = -0.5f * h2
        for (j in 0 until PAD_NOTES) {
            val ia = 2 * j
            val ib = ia + 1
            val ka = k[ia]
            val kb = k[ib]
            var a1 = y1[ia]
            var a2 = y2[ia]
            var b1 = y1[ib]
            var b2 = y2[ib]
            var g = g0[j]
            val gs = (g1[j] - g) / n
            for (i in 0 until n) {
                val ya = ka * a1 - a2
                a2 = a1
                a1 = ya
                val yb = kb * b1 - b2
                b2 = b1
                b1 = yb
                val qa = ya * ya
                val qb = yb * yb
                g += gs
                d[i] += (ya * (c1 + c3 * qa) + yb * (c1 + c3 * qb) + c2 * (qa + qb) + 2f * c0) * g
            }
            y1[ia] = a1
            y2[ia] = a2
            y1[ib] = b1
            y2[ib] = b2
        }
        for (i in 0 until n) out[pos + i] = softLimit(d[i])
    }
}
