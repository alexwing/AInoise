package com.ainoise.dsp

import java.util.Arrays
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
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
private const val CRICKET_LEVEL = 0.06f // amplitud de un grillo a plena intensidad
private const val BIRDS_POOL = 3
private const val BIRD_LEVEL = 0.28f
private const val FROGS = 8
private const val FROG_LEVEL = 0.64f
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

/**
 * Como spin, pero cada pulso de rana es un estallido: st[2] es la envolvente del pulso (1 al empezar, decae
 * por muestra con `decay`) y st[3] la rampa de ataque (sube `att` por muestra hasta 1, así que el pulso nace
 * sin chasquido). El fasor no se reinicia: solo cambia la envolvente. Sin reservas de memoria.
 */
private fun pulseSpin(d: FloatArray, n: Int, st: FloatArray, cr: Float, rs: Float, decay: Float, att: Float, g0: Float, g1: Float, mul: Float) {
    var c = st[0]
    var s = st[1]
    var pe = st[2]
    var ramp = st[3]
    var g = g0
    val gs = (g1 - g0) / n
    for (i in 0 until n) {
        val nc = c * cr - s * rs
        s = s * cr + c * rs
        c = nc
        pe *= decay
        if (pe < 1e-5f) pe = 0f // corta la cola antes de los denormales
        ramp += att
        if (ramp > 1f) ramp = 1f
        g += gs
        d[i] += s * pe * ramp * g * mul
    }
    val m = c * c + s * s
    val f = 1.5f - 0.5f * m // renormaliza el fasor como spin (m ~ 1)
    st[0] = c * f
    st[1] = s * f
    st[2] = pe
    st[3] = ramp
}

/*
 * Grillos arborícolas (Oecanthus): trino continuo, senoide casi pura con modulación de amplitud suave a la
 * tasa de pulso (40-55 Hz, profundidad 0.6-0.8), sin clics. Referencias: O. pini, 45 pulsos/s a 3,5 kHz;
 * O. laricis, 37 p/s a 3,4 kHz; O. henryi, portadora 2,8 kHz (rango 2,4-3,3 kHz). Frases de 3-9 s con fade
 * de 0.4-0.8 s y pausas de 1.5-5 s entre frases. Cada grillo lleva un destune de ±3 %.
 */
internal class CricketsChannel(sr: Double, eventSeed: Long, private val right: Boolean) : SmoothChannel(sr) {
    private val ev = Array(CRICKETS) { Rng(eventSeed + 100L + it) } // un flujo por grillo, igual en L y R
    private val on = BooleanArray(CRICKETS) // en una frase
    private val wait = FloatArray(CRICKETS) // segundos de silencio que quedan
    private val t = FloatArray(CRICKETS) // segundos desde el inicio de la frase
    private val dur = FloatArray(CRICKETS) // duración de la frase
    private val fade = FloatArray(CRICKETS) // duración del fade in y del fade out
    private val amHz = FloatArray(CRICKETS) // tasa de la modulación de amplitud
    private val amDepth = FloatArray(CRICKETS)
    private val amPh = FloatArray(CRICKETS) // fase de la modulación, en vueltas
    private val freqMul = FloatArray(CRICKETS) // destune de ±3 %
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
            amHz[k] = 40f + 15f * r.nextFloat()
            amDepth[k] = 0.6f + 0.2f * r.nextFloat()
            amPh[k] = r.nextFloat()
            freqMul[k] = 0.97f + 0.06f * r.nextFloat()
            amp[k] = 0.55f + 0.45f * r.nextFloat()
            gain[k] = panGain(r.nextFloat(), right)
            wait[k] = r.nextFloat() * 1.5f // el grillo 0 siempre canta en los primeros 1.5 s
            val a = r.nextFloat() * TWO_PI + (if (right) PI / 2 else 0.0)
            ph[k][0] = cos(a).toFloat()
            ph[k][1] = sin(a).toFloat()
        }
    }

    override fun step(n: Int, intensity: Float, tone: Float) {
        val dt = (n / sr).toFloat()
        if (abs(tone - lastTone) > 0.001f) {
            lastTone = tone
            val base = 2800.0 + 700.0 * tone // portadora: 2,8 kHz (O. henryi) a 3,5 kHz (O. pini)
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
                        t[k] = 0f
                        dur[k] = 3f + 6f * r.nextFloat()
                        fade[k] = 0.4f + 0.4f * r.nextFloat()
                    } else {
                        wait[k] = 0.5f + r.nextFloat()
                    }
                }
                continue
            }
            if (k >= singing && dur[k] - t[k] > fade[k]) dur[k] = t[k] + fade[k] // al bajar intensity, fade out
            t[k] += dt
            if (t[k] >= dur[k]) {
                on[k] = false
                wait[k] = 1.5f + 3.5f * r.nextFloat() // pausa entre frases
                g1[k] = 0f
                continue
            }
            amPh[k] += dt * amHz[k]
            if (amPh[k] >= 1f) amPh[k] -= 1f
            val env = smooth01(t[k] / fade[k]) * smooth01((dur[k] - t[k]) / fade[k])
            val am = 1f - amDepth[k] * (0.5f - 0.5f * cosTurn(amPh[k]))
            g1[k] = level * amp[k] * gain[k] * env * am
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
private const val FROG_LP_HZ = 2750.0 // paso bajo: coro lejano y suave
private const val FROG_ATTACK_S = 0.001 // ataque de cada pulso

/*
 * Ranas (Pelophylax perezi; ranita meridional, Hyla meridionalis): el croar es un tren de pulsos, 3-9 pulsos
 * a 20-38 pulsos/s (periodo 26-50 ms), y cada pulso es un estallido amortiguado de 3-6 ms que excita dos
 * formantes: f1 en 380-900 Hz según la rana y el tone (0.75-1.25x), f2 = 2.2-2.6 f1 al 40 %. Las llamadas
 * caen un 5-12 % de tono, llevan una envolvente que sube y baja, y un 30 % son un glup de 1-2 pulsos más
 * grave. Pausas de 1.5-7 s entre llamadas y turnos para que no croen a la vez.
 */
internal class FrogsChannel(sr: Double, eventSeed: Long, private val right: Boolean) : SmoothChannel(sr) {
    private val ev = Array(FROGS) { Rng(eventSeed + 200L + it) } // un flujo por rana, igual en L y R
    private val calling = BooleanArray(FROGS)
    private val timer = FloatArray(FROGS) // segundos de silencio que quedan
    private val total = IntArray(FROGS) // pulsos de la llamada
    private val emitted = IntArray(FROGS) // pulsos ya emitidos
    private val rate = FloatArray(FROGS) // pulsos por segundo
    private val pp = FloatArray(FROGS) // fase del pulso, 0..1
    private val glide = FloatArray(FROGS) // caída de tono a lo largo de la llamada
    private val callMul = FloatArray(FROGS) // 1, o 0.7 en el glup
    private val fBase = FloatArray(FROGS)
    private val f2Ratio = FloatArray(FROGS)
    private val decay = FloatArray(FROGS) // factor por muestra de la envolvente del pulso
    private val amp = FloatArray(FROGS)
    private val gain = FloatArray(FROGS) // amplitud x panorama en este canal
    private val cr1 = FloatArray(FROGS)
    private val rs1 = FloatArray(FROGS)
    private val cr2 = FloatArray(FROGS)
    private val rs2 = FloatArray(FROGS)
    private val p1 = Array(FROGS) { FloatArray(4) } // fasor c, s; envolvente del pulso; rampa de ataque
    private val p2 = Array(FROGS) { FloatArray(4) }
    private val g0 = FloatArray(FROGS)
    private val g1 = FloatArray(FROGS)
    private val dBuf = FloatArray(SUB)
    private val att = (1.0 / (FROG_ATTACK_S * sr)).toFloat()
    private val lpA = onePoleCoef(FROG_LP_HZ, sr).toFloat()
    private var lpY = 0f

    init {
        for (k in 0 until FROGS) {
            val r = ev[k]
            fBase[k] = 380f + 520f * r.nextFloat()
            f2Ratio[k] = 2.2f + 0.4f * r.nextFloat()
            decay[k] = exp(-1.0 / ((0.003 + 0.003 * r.nextFloat()) * sr)).toFloat() // tau 3-6 ms
            amp[k] = 0.5f + 0.5f * r.nextFloat()
            gain[k] = panGain(r.nextFloat(), right)
            timer[k] = 0.2f + 1.6f * r.nextFloat() // la rana 0 empieza en los primeros 2 s
            val a = r.nextFloat() * TWO_PI + (if (right) PI / 2 else 0.0)
            p1[k][0] = cos(a).toFloat()
            p1[k][1] = sin(a).toFloat()
            p2[k][0] = p1[k][0]
            p2[k][1] = p1[k][1]
        }
    }

    private fun startCall(k: Int, tone: Float) {
        val r = ev[k]
        calling[k] = true
        if (r.nextFloat() < 0.3f) {
            total[k] = 1 + (r.nextFloat() * 2f).toInt() // glup
            callMul[k] = 0.7f
        } else {
            total[k] = 3 + (r.nextFloat() * 7f).toInt() // llamada: 3-9 pulsos
            callMul[k] = 1f
        }
        rate[k] = 20f + 18f * r.nextFloat()
        glide[k] = 0.05f + 0.07f * r.nextFloat()
        emitted[k] = 0
        pp[k] = 0f
        // turnos: toda rana en silencio empieza al menos 1 s después de que termine esta llamada
        val len = total[k] / rate[k]
        for (j in 0 until FROGS) if (j != k && !calling[j] && timer[j] < len + 1f) timer[j] = len + 1f + 0.5f * ev[j].nextFloat()
        onset(k, tone)
    }

    /** Arranca un pulso: la frecuencia baja con el avance de la llamada y la envolvente del pulso vuelve a 1. */
    private fun onset(k: Int, tone: Float) {
        emitted[k]++
        val u = (emitted[k] - 1).toFloat() / total[k]
        val f = fBase[k] * (0.75f + 0.5f * tone) * callMul[k] * (1f - glide[k] * u)
        val w1 = TWO_PI * f / sr
        cr1[k] = cos(w1).toFloat()
        rs1[k] = sin(w1).toFloat()
        val w2 = w1 * f2Ratio[k]
        cr2[k] = cos(w2).toFloat()
        rs2[k] = sin(w2).toFloat()
        p1[k][2] = 1f
        p1[k][3] = 0f
        p2[k][2] = 1f
        p2[k][3] = 0f
    }

    override fun step(n: Int, intensity: Float, tone: Float) {
        val dt = (n / sr).toFloat()
        val choir = 1.5f + 6.5f * intensity // tamaño del coro
        val level = FROG_LEVEL * (0.6f + 0.8f * intensity)
        for (k in 0 until FROGS) {
            g0[k] = g1[k]
            if (!calling[k]) {
                g1[k] = 0f
                timer[k] -= dt
                if (timer[k] <= 0f) {
                    if (k < choir) startCall(k, tone) else timer[k] = 0.5f + ev[k].nextFloat()
                }
                continue
            }
            pp[k] += dt * rate[k]
            if (pp[k] >= 1f) {
                pp[k] -= 1f
                if (emitted[k] >= total[k]) {
                    calling[k] = false
                    g1[k] = 0f
                    timer[k] = FROG_GAP_MIN + 5.5f * ev[k].nextFloat()
                    continue
                }
                onset(k, tone)
            }
            val u = (emitted[k] - 1 + pp[k]) / total[k] // avance de la llamada, 0..1
            val hump = 0.6f + 0.4f * (0.5f - 0.5f * cosTurn(u)) // sube y baja sin apagarse del todo
            g1[k] = level * amp[k] * gain[k] * hump
        }
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        val d = dBuf
        Arrays.fill(d, 0, n, 0f)
        for (k in 0 until FROGS) {
            if (g0[k] == 0f && g1[k] == 0f) continue
            pulseSpin(d, n, p1[k], cr1[k], rs1[k], decay[k], att, g0[k], g1[k], 1f)
            pulseSpin(d, n, p2[k], cr2[k], rs2[k], decay[k], att, g0[k], g1[k], 0.4f)
        }
        var y = lpY
        for (i in 0 until n) {
            y += lpA * (d[i] - y)
            out[pos + i] = softLimit(y)
        }
        lpY = y
    }
}
