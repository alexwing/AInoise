package com.ainoise.dsp

import java.util.Arrays
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/*
 * Animales: grillos, pájaros y ranas. Cada voz es un oscilador de fasor (rotación de un par c, s: 4
 * productos por muestra, sin libm) con una envolvente que se calcula una vez por subbloque y se
 * interpola dentro de él. Los parámetros de cada evento (momento, posición, ritmo) salen de un flujo
 * aleatorio compartido por L y R, que por eso ven los mismos animales en el mismo sitio del estéreo;
 * R lleva cada oscilador en cuadratura con L (misma frecuencia, +90°): L y R quedan decorrelados y, a
 * diferencia de desafinar un canal, la suma a mono no bate. Los generadores son dispersos: su nivel se mide
 * en ventanas largas.
 */

private const val CRICKETS = 6
private const val CRICKET_LEVEL = 0.26f // pulso a plena amplitud
private const val PULSE_DUTY = 0.7f // fracción del periodo de pulso con sonido
private const val BIRDS_POOL = 3
private const val BIRD_LEVEL = 0.28f
private const val FROGS = 8
private const val FROG_LEVEL = 0.38f
private const val TWO_PI = 2.0 * PI

/** Suma en d[0 until n] un fasor (c, s en st[0], st[1]; cr, rs = cos y sen del giro por muestra) con ganancia g0 -> g1. harm mezcla el 2º armónico. */
private fun spin(d: FloatArray, n: Int, st: FloatArray, cr: Float, rs: Float, g0: Float, g1: Float, harm: Float) {
    var c = st[0]
    var s = st[1]
    var g = g0
    val gs = (g1 - g0) / n
    for (i in 0 until n) {
        val nc = c * cr - s * rs
        s = s * cr + c * rs
        c = nc
        g += gs
        d[i] += s * (1f + harm * c) * g // c * s es sen(2w) / 2: segundo armónico barato
    }
    val m = c * c + s * s
    val f = 1.5f - 0.5f * m // renormaliza el fasor (m ~ 1)
    st[0] = c * f
    st[1] = s * f
}

internal class CricketsChannel(sr: Double, eventSeed: Long, private val right: Boolean) : SmoothChannel(sr) {
    private val ev = Array(CRICKETS) { Rng(eventSeed + 100L + it) } // un flujo por grillo, igual en L y R
    private val on = BooleanArray(CRICKETS) // en mitad de un gorjeo
    private val wait = FloatArray(CRICKETS) // segundos de silencio que quedan
    private val pp = FloatArray(CRICKETS) // fase del pulso, 0..1
    private val pulse = IntArray(CRICKETS)
    private val pulses = IntArray(CRICKETS) // pulsos del gorjeo actual
    private val chirps = IntArray(CRICKETS) // gorjeos que quedan en la racha
    private val rate = FloatArray(CRICKETS) // pulsos por segundo
    private val freqMul = FloatArray(CRICKETS)
    private val amp = FloatArray(CRICKETS)
    private val gain = FloatArray(CRICKETS) // amplitud x panorama en este canal
    private val cr = FloatArray(CRICKETS)
    private val rs = FloatArray(CRICKETS)
    private val ph = Array(CRICKETS) { FloatArray(2) } // fasor c, s
    private val g0 = FloatArray(CRICKETS)
    private val g1 = FloatArray(CRICKETS)
    private val dBuf = FloatArray(SUB)
    private var lastTone = -1f

    init {
        for (k in 0 until CRICKETS) {
            val r = ev[k]
            rate[k] = 24f + 18f * r.nextFloat()
            freqMul[k] = 0.94f + 0.12f * r.nextFloat()
            amp[k] = 0.55f + 0.45f * r.nextFloat()
            gain[k] = panGain(r.nextFloat(), right)
            wait[k] = r.nextFloat() * 1.5f
            chirps[k] = 3 + (r.nextFloat() * 8).toInt()
            val a = r.nextFloat() * TWO_PI + (if (right) PI / 2 else 0.0)
            ph[k][0] = cos(a).toFloat()
            ph[k][1] = sin(a).toFloat()
        }
    }

    override fun step(n: Int, intensity: Float, tone: Float) {
        val dt = (n / sr).toFloat()
        if (abs(tone - lastTone) > 0.001f) {
            lastTone = tone
            val base = 3800.0 + 1700.0 * tone // portadora de los grillos
            for (k in 0 until CRICKETS) {
                val w = TWO_PI * base * freqMul[k] / sr
                cr[k] = cos(w).toFloat()
                rs[k] = sin(w).toFloat()
            }
        }
        val singing = 0.6f + 5.4f * intensity // cuántos grillos pueden cantar
        val level = CRICKET_LEVEL * (0.55f + 0.9f * intensity)
        for (k in 0 until CRICKETS) {
            val r = ev[k]
            g0[k] = g1[k]
            if (!on[k]) {
                g1[k] = 0f
                wait[k] -= dt
                if (wait[k] <= 0f) {
                    if (k < singing) {
                        on[k] = true
                        pp[k] = 0f
                        pulse[k] = 0
                        pulses[k] = 3 + (r.nextFloat() * 3).toInt()
                    } else {
                        wait[k] = 0.5f + r.nextFloat()
                    }
                }
                continue
            }
            pp[k] += dt * rate[k]
            if (pp[k] >= 1f) {
                pp[k] -= 1f
                pulse[k]++
                if (pulse[k] >= pulses[k]) {
                    on[k] = false
                    chirps[k]--
                    if (chirps[k] <= 0) {
                        chirps[k] = 3 + (r.nextFloat() * 8).toInt()
                        wait[k] = 1.5f + 4.5f * r.nextFloat() // pausa larga entre rachas
                    } else {
                        wait[k] = 0.25f + 0.6f * r.nextFloat()
                    }
                    g1[k] = 0f
                    continue
                }
            }
            val env = if (pp[k] < PULSE_DUTY) bell(pp[k] / PULSE_DUTY) else 0f
            val swell = 0.6f + 0.4f * (pulse[k] + 1) / pulses[k] // el gorjeo crece
            g1[k] = level * amp[k] * gain[k] * env * swell
        }
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        val d = dBuf
        Arrays.fill(d, 0, n, 0f)
        for (k in 0 until CRICKETS) {
            if (g0[k] == 0f && g1[k] == 0f) continue
            spin(d, n, ph[k], cr[k], rs[k], g0[k], g1[k], 0f)
        }
        for (i in 0 until n) out[pos + i] = softLimit(d[i])
    }
}

private const val BIRD_MIN_HZ = 1600f
private const val BIRD_MAX_HZ = 6500f

internal class BirdsChannel(sr: Double, eventSeed: Long, private val right: Boolean) : SmoothChannel(sr) {
    private val ev = Rng(eventSeed) // mismo flujo en L y R: mismos cantos
    private val clock = PoissonClock(ev)
    private var intro = ev.range(0.3f, 2f) // primer canto, para que no arranque en silencio
    private var tone = 0.5f

    // una voz = una frase: varias notas silbadas con pausas
    private val on = BooleanArray(BIRDS_POOL)
    private val inNote = BooleanArray(BIRDS_POOL)
    private val notes = IntArray(BIRDS_POOL) // notas ya emitidas
    private val total = IntArray(BIRDS_POOL)
    private val style = IntArray(BIRDS_POOL) // 0 repite, 1 escalera, 2 libre
    private val fb = FloatArray(BIRDS_POOL) // altura base de la frase
    private val baseDur = FloatArray(BIRDS_POOL)
    private val baseSweep = FloatArray(BIRDS_POOL) // octavas
    private val amp = FloatArray(BIRDS_POOL)
    private val gain = FloatArray(BIRDS_POOL)
    private val prog = FloatArray(BIRDS_POOL) // progreso de la nota
    private val dp = FloatArray(BIRDS_POOL)
    private val pause = FloatArray(BIRDS_POOL)
    private val f0 = FloatArray(BIRDS_POOL)
    private val f1 = FloatArray(BIRDS_POOL)
    private val trillHz = FloatArray(BIRDS_POOL)
    private val trillDepth = FloatArray(BIRDS_POOL)
    private val trillPh = FloatArray(BIRDS_POOL)
    private val cr = FloatArray(BIRDS_POOL)
    private val rs = FloatArray(BIRDS_POOL)
    private val ph = Array(BIRDS_POOL) { FloatArray(2) }
    private val g0 = FloatArray(BIRDS_POOL)
    private val g1 = FloatArray(BIRDS_POOL)
    private val dBuf = FloatArray(SUB)

    private fun trigger() {
        val uN = ev.nextFloat()
        val uF = ev.nextFloat()
        val uS = ev.nextFloat()
        val uA = ev.nextFloat()
        val uP = ev.nextFloat()
        val uD = ev.nextFloat()
        val uW = ev.nextFloat()
        val uPh = ev.nextFloat()
        var v = -1
        for (j in 0 until BIRDS_POOL) if (!on[j]) { v = j; break }
        if (v < 0) return
        on[v] = true
        inNote[v] = false
        notes[v] = 0
        total[v] = 3 + (uN * 5).toInt() // 3-7 notas
        fb[v] = ((2300.0 + 2300.0 * tone) * 2.0.pow((uF - 0.5) * 0.7)).toFloat()
        style[v] = (uS * 3).toInt().coerceAtMost(2)
        amp[v] = 0.4f + 0.6f * uA
        gain[v] = panGain(uP, right)
        baseDur[v] = 0.06f + 0.14f * uD
        baseSweep[v] = (uW * 2f - 1f) * 0.8f
        pause[v] = 0f
        trillPh[v] = 0f
        g0[v] = 0f
        g1[v] = 0f
        val a = uPh * TWO_PI + (if (right) PI / 2 else 0.0)
        ph[v][0] = cos(a).toFloat()
        ph[v][1] = sin(a).toFloat()
    }

    private fun startNote(v: Int) {
        val a = ev.nextFloat()
        val b = ev.nextFloat()
        val c = ev.nextFloat()
        val k = notes[v]
        val f: Float
        val sweep: Float
        val dur: Float
        when (style[v]) {
            0 -> {
                f = fb[v] * (1f + 0.04f * (a - 0.5f))
                sweep = baseSweep[v] * (1f + 0.2f * (b - 0.5f))
                dur = baseDur[v] * (1f + 0.2f * (c - 0.5f))
                pause[v] = 0.05f + 0.05f * c
            }
            1 -> {
                f = fb[v] * 2f.pow(0.12f * (k - total[v] / 2))
                sweep = baseSweep[v]
                dur = baseDur[v]
                pause[v] = 0.05f + 0.06f * c
            }
            else -> {
                f = fb[v] * 2f.pow((a - 0.5f) * 0.8f)
                sweep = (b * 2f - 1f) * 0.9f
                dur = 0.05f + 0.18f * c
                pause[v] = 0.04f + 0.1f * a
            }
        }
        val s0 = f.coerceIn(BIRD_MIN_HZ, BIRD_MAX_HZ)
        f0[v] = s0
        f1[v] = (s0 * 2f.pow(sweep)).coerceIn(BIRD_MIN_HZ, BIRD_MAX_HZ)
        dp[v] = (1.0 / (dur * sr)).toFloat()
        prog[v] = 0f
        trillDepth[v] = if (b > 0.75f) 0.03f else 0f
        trillHz[v] = 18f + 20f * a
        inNote[v] = true
        notes[v] = k + 1
    }

    override fun step(n: Int, intensity: Float, tone: Float) {
        this.tone = tone
        val dt = (n / sr).toFloat()
        if (intro > 0f) {
            intro -= dt
            if (intro <= 0f) trigger()
        }
        clock.begin()
        val rate = (0.04 + 0.45 * intensity) / sr // frases por muestra
        while (true) {
            val at = clock.pop(rate, n)
            if (at < 0) break
            trigger()
        }
        for (v in 0 until BIRDS_POOL) {
            if (!on[v]) continue
            g0[v] = g1[v]
            if (!inNote[v]) {
                g1[v] = 0f
                pause[v] -= dt
                if (pause[v] <= 0f) {
                    if (notes[v] >= total[v]) on[v] = false else startNote(v)
                }
                continue
            }
            val p = prog[v] + n * dp[v]
            if (p >= 1f) {
                inNote[v] = false
                g1[v] = 0f
                continue
            }
            prog[v] = p
            var f = f0[v] + (f1[v] - f0[v]) * smooth01(p)
            if (trillDepth[v] > 0f) {
                trillPh[v] += dt * trillHz[v]
                f *= 1f + trillDepth[v] * cosTurn(trillPh[v])
            }
            val w = TWO_PI * f / sr
            cr[v] = cos(w).toFloat()
            rs[v] = sin(w).toFloat()
            g1[v] = BIRD_LEVEL * amp[v] * gain[v] * bell(p)
        }
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        val d = dBuf
        Arrays.fill(d, 0, n, 0f)
        for (v in 0 until BIRDS_POOL) {
            if (!on[v] || (g0[v] == 0f && g1[v] == 0f)) continue
            spin(d, n, ph[v], cr[v], rs[v], g0[v], g1[v], 0.15f)
        }
        for (i in 0 until n) out[pos + i] = softLimit(d[i])
    }
}

private const val FROG_GAP_MIN = 1.5f

internal class FrogsChannel(sr: Double, eventSeed: Long, private val right: Boolean) : SmoothChannel(sr) {
    private val ev = Array(FROGS) { Rng(eventSeed + 200L + it) }
    private val state = IntArray(FROGS) // 0 callada, 1 croando, 2 pausa entre croares
    private val timer = FloatArray(FROGS) // segundos que quedan de silencio o de pausa
    private val croaks = IntArray(FROGS) // croares que quedan en la llamada
    private val dur = FloatArray(FROGS)
    private val t = FloatArray(FROGS) // progreso del croar, 0..1
    private val amPh = FloatArray(FROGS) // fase de la modulación de amplitud, en vueltas
    private val amHz = FloatArray(FROGS)
    private val fBase = FloatArray(FROGS)
    private val amp = FloatArray(FROGS)
    private val gain = FloatArray(FROGS)
    private val cr = FloatArray(FROGS)
    private val rs = FloatArray(FROGS)
    private val ph = Array(FROGS) { FloatArray(2) }
    private val g0 = FloatArray(FROGS)
    private val g1 = FloatArray(FROGS)
    private val dBuf = FloatArray(SUB)
    private var lastTone = -1f

    init {
        for (k in 0 until FROGS) {
            val r = ev[k]
            fBase[k] = 480f + 420f * r.nextFloat()
            amHz[k] = 22f + 33f * r.nextFloat()
            amp[k] = 0.5f + 0.5f * r.nextFloat()
            gain[k] = panGain(r.nextFloat(), right)
            timer[k] = r.nextFloat() * 4f
            val a = r.nextFloat() * TWO_PI + (if (right) PI / 2 else 0.0)
            ph[k][0] = cos(a).toFloat()
            ph[k][1] = sin(a).toFloat()
        }
    }

    override fun step(n: Int, intensity: Float, tone: Float) {
        val dt = (n / sr).toFloat()
        if (abs(tone - lastTone) > 0.001f) {
            lastTone = tone
            for (k in 0 until FROGS) {
                val w = TWO_PI * fBase[k] * (0.75 + 0.5 * tone) / sr // registro 360-1260 Hz
                cr[k] = cos(w).toFloat()
                rs[k] = sin(w).toFloat()
            }
        }
        val choir = 1.5f + 6.5f * intensity // tamaño del coro
        val level = FROG_LEVEL * (0.6f + 0.8f * intensity)
        for (k in 0 until FROGS) {
            val r = ev[k]
            g0[k] = g1[k]
            when (state[k]) {
                0 -> {
                    g1[k] = 0f
                    timer[k] -= dt
                    if (timer[k] <= 0f) {
                        if (k < choir) {
                            state[k] = 1
                            croaks[k] = 1 + (r.nextFloat() * 3.5f).toInt()
                            dur[k] = 0.09f + 0.14f * r.nextFloat()
                            t[k] = 0f
                            amPh[k] = 0f
                            val call = croaks[k] * (dur[k] + 0.15f)
                            // turnos: las demás esperan a que termine esta llamada
                            for (j in 0 until FROGS) if (j != k && state[j] == 0 && timer[j] < call) timer[j] = call + 0.2f
                        } else {
                            timer[k] = 0.5f + r.nextFloat()
                        }
                    }
                }
                1 -> {
                    t[k] += dt / dur[k]
                    amPh[k] += dt * amHz[k]
                    if (t[k] >= 1f) {
                        croaks[k]--
                        g1[k] = 0f
                        if (croaks[k] <= 0) {
                            state[k] = 0
                            timer[k] = FROG_GAP_MIN + 6.5f * r.nextFloat()
                        } else {
                            state[k] = 2
                            timer[k] = 0.08f + 0.12f * r.nextFloat()
                        }
                    } else {
                        val am = 1f - 0.85f * (0.5f - 0.5f * cosTurn(amPh[k])) // pulsos de 22-55 Hz
                        g1[k] = level * amp[k] * gain[k] * bell(t[k]) * am
                    }
                }
                else -> {
                    g1[k] = 0f
                    timer[k] -= dt
                    if (timer[k] <= 0f) {
                        state[k] = 1
                        dur[k] = 0.09f + 0.14f * r.nextFloat()
                        t[k] = 0f
                        amPh[k] = 0f
                    }
                }
            }
        }
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        val d = dBuf
        Arrays.fill(d, 0, n, 0f)
        for (k in 0 until FROGS) {
            if (g0[k] == 0f && g1[k] == 0f) continue
            spin(d, n, ph[k], cr[k], rs[k], g0[k], g1[k], 0.6f)
        }
        for (i in 0 until n) out[pos + i] = softLimit(d[i])
    }
}
