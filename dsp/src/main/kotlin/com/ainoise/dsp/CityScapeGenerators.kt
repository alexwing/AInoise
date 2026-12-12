package com.ainoise.dsp

import java.util.Arrays
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/*
 * Escena urbana lejana: coches que pasan (CARS), murmullo de gente (CROWD) y pasos de alguien que camina
 * cerca (FOOTSTEPS). Como en CityGenerator, los eventos (cuándo pasa un coche, cuándo empieza un tramo de
 * marcha) salen de un flujo aleatorio que comparten L y R, y el ruido de excitación es propio de cada canal.
 * CARS y FOOTSTEPS son dispersos (su nivel se mide en ventanas largas); CROWD es continuo.
 */

private const val CS_NOISE = 1.7320508f / 8388608f // (s shr 8) de xorshift32 -> uniforme con varianza unidad

// --- coches lejanos ---
private const val CARS_POOL = 2
private const val CARS_Q = 0.8
private const val CARS_LEVEL = 0.11f // a calibrar: coche a plena campana
private const val CARS_RUMBLE = 0.6f // a calibrar: retumbe grave del motor

/**
 * Coches que pasan por delante a distancia. Cada paso dura 3-7 s: un paso-banda de ruido (fc 350-900 Hz
 * según tone, Q 0.8) baja su fc un 12-18 % de la aproximación al alejamiento (Doppler) y una campana de
 * amplitud lo sube y lo baja; el retumbe del motor es ruido paso-bajo de 90-200 Hz. El panorama cruza de
 * un lado a otro. Los coches llegan con Poisson (media 14 s con intensity 0 y 3 s con intensity 1); por
 * encima de intensity 0.6 pueden solaparse dos. El primer coche llega en 0.3-1.5 s para que el arranque
 * se oiga siempre.
 */
internal class CarsChannel(sr: Double, noiseSeed: Long, eventSeed: Long, private val right: Boolean) : SmoothChannel(sr) {
    private var noise = noiseState(noiseSeed)
    private val ev = Rng(eventSeed) // mismo flujo en L y R: mismos coches
    private var untilNext = ev.range(0.3f, 1.5f).toDouble()
    private var lastTone = -1f
    private var fcBase = 350.0
    private var rumbleA = 0f
    private var nOn = 0
    private val on = BooleanArray(CARS_POOL)
    private val elapsed = DoubleArray(CARS_POOL)
    private val dur = DoubleArray(CARS_POOL)
    private val fcRel = FloatArray(CARS_POOL) // factor de frecuencia propio del coche
    private val dop = FloatArray(CARS_POOL) // caída relativa de fc entre aproximación y alejamiento
    private val amp = FloatArray(CARS_POOL)
    private val x0 = FloatArray(CARS_POOL)
    private val x1 = FloatArray(CARS_POOL)
    private val a1 = FloatArray(CARS_POOL)
    private val a2 = FloatArray(CARS_POOL)
    private val a3 = FloatArray(CARS_POOL)
    private val ic1 = FloatArray(CARS_POOL)
    private val ic2 = FloatArray(CARS_POOL)
    private val g0 = FloatArray(CARS_POOL)
    private val g1 = FloatArray(CARS_POOL)
    private val coef = Svf()
    private var eg0 = 0f
    private var eg1 = 0f
    private var re1 = 0f
    private var re2 = 0f
    private val dBuf = FloatArray(SUB)
    private val nBuf = FloatArray(SUB)

    override fun step(n: Int, intensity: Float, tone: Float) {
        val dt = n / sr
        if (abs(tone - lastTone) > 0.001f) {
            lastTone = tone
            fcBase = 350.0 * 2.5714.pow(tone.toDouble()) // 350 Hz .. 900 Hz
            rumbleA = onePoleCoef(90.0 + 110.0 * tone, sr).toFloat()
        }
        untilNext -= dt
        if (untilNext <= 0.0) {
            trigger(intensity)
            untilNext = -ln(1.0 - ev.nextFloat().toDouble()) * (14.0 - 11.0 * intensity)
        }
        var eng = 0f
        for (v in 0 until CARS_POOL) {
            g0[v] = g1[v]
            if (!on[v]) {
                g1[v] = 0f
                continue
            }
            elapsed[v] += dt
            val p = (elapsed[v] / dur[v]).toFloat()
            if (p >= 1f) {
                on[v] = false
                nOn--
                g1[v] = 0f
                continue
            }
            val env = bell(p)
            val fc = fcBase * fcRel[v] * (1.0 - dop[v] * p)
            coef.set(fc, CARS_Q, sr)
            a1[v] = coef.a1
            a2[v] = coef.a2
            a3[v] = coef.a3
            val norm = (sqrt(CARS_Q * sr / (PI * fc)) * coef.k).toFloat()
            val pg = panGain(x0[v] + (x1[v] - x0[v]) * p, right)
            g1[v] = CARS_LEVEL * amp[v] * env * pg * norm
            eng += CARS_RUMBLE * amp[v] * env * pg
        }
        eg0 = eg1
        eg1 = eng
    }

    /** Coche nuevo: saca siempre los seis números para que L y R sigan el mismo flujo, incluso si se descarta. */
    private fun trigger(intensity: Float) {
        val u1 = ev.nextFloat()
        val u2 = ev.nextFloat()
        val u3 = ev.nextFloat()
        val u4 = ev.nextFloat()
        val u5 = ev.nextFloat()
        val u6 = ev.nextFloat()
        val u7 = ev.nextFloat()
        if (nOn >= (if (intensity > 0.6f) 2 else 1)) return
        var v = -1
        for (j in 0 until CARS_POOL) if (!on[j]) { v = j; break }
        if (v < 0) return
        on[v] = true
        nOn++
        elapsed[v] = 0.0
        dur[v] = 3.0 + 4.0 * u1
        fcRel[v] = 0.85f + 0.3f * u2
        dop[v] = 0.12f + 0.06f * u3
        amp[v] = 0.5f + 0.5f * u4
        // el coche cruza el estéreo de un lado al otro: de 0.10-0.25 a 0.75-0.90, o al revés
        val near = 0.1f + 0.15f * u5
        val far = 0.75f + 0.15f * u6
        x0[v] = if (u7 < 0.5f) near else far
        x1[v] = if (u7 < 0.5f) far else near
        ic1[v] = 0f
        ic2[v] = 0f
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        val nb = nBuf
        var s = noise
        for (i in 0 until n) {
            s = s xor (s shl 13)
            s = s xor (s ushr 17)
            s = s xor (s shl 5)
            nb[i] = (s shr 8).toFloat() * CS_NOISE
        }
        noise = s
        val d = dBuf
        Arrays.fill(d, 0, n, 0f)
        for (v in 0 until CARS_POOL) {
            if (g0[v] == 0f && g1[v] == 0f) continue
            val aa1 = a1[v]
            val aa2 = a2[v]
            val aa3 = a3[v]
            var i1 = ic1[v]
            var i2 = ic2[v]
            var g = g0[v]
            val gs = (g1[v] - g0[v]) / n
            for (i in 0 until n) {
                val v3 = nb[i] - i2
                val v1 = aa1 * i1 + aa2 * v3
                val v2 = i2 + aa2 * i1 + aa3 * v3
                i1 = 2f * v1 - i1
                i2 = 2f * v2 - i2
                g += gs
                d[i] += v1 * g
            }
            ic1[v] = i1
            ic2[v] = i2
        }
        var e1 = re1
        var e2 = re2
        val ra = rumbleA
        var eg = eg0
        val egs = (eg1 - eg0) / n
        for (i in 0 until n) {
            e1 += ra * (nb[i] - e1)
            e2 += ra * (e1 - e2)
            eg += egs
            out[pos + i] = softLimit(d[i] + e2 * eg)
        }
        re1 = e1
        re2 = e2
    }
}

// --- murmullo de gente ---
private const val CROWD_VOICES = 10
private const val CROWD_LEVEL = 0.18f // a calibrar: RMS ≈ 0.15-0.2 a intensity 0.5
private const val CROWD_BED = 0.02f // lecho rosado muy suave, a calibrar
private const val CROWD_LP = 3500.0 // paso bajo de la suma

/**
 * Murmullo de multitud lejana sin palabras: 6-10 voces, cada una una sierra a f0 100-250 Hz (o ruido pulsado
 * en una de cada tres) filtrada por dos formantes cuyas frecuencias vagan despacio. Cada voz tiene su
 * envolvente de sílabas de 3-6 Hz irregular y pausas de respiración de 0.3-1.2 s. Las voces salen de la
 * semilla de cada canal, así que L y R no comparten nada y se decorrelan. tone desplaza formantes y registro.
 */
internal class CrowdChannel(sr: Double, seed: Long) : SmoothChannel(sr) {
    private var noise = noiseState(seed)
    private val rng = Rng(seed + 1)
    private val reg = FloatArray(CROWD_VOICES) // factor de registro de cada voz, 0.8-1.2
    private val ph = FloatArray(CROWD_VOICES) // fase de la sierra, en vueltas
    private val pinc = FloatArray(CROWD_VOICES)
    private val rate = FloatArray(CROWD_VOICES) // sílabas por segundo, 3-6 Hz
    private val sPh = FloatArray(CROWD_VOICES) // fase de la sílaba, 0..1
    private val envS = FloatArray(CROWD_VOICES) // envolvente de la voz, suavizada
    private val timer = FloatArray(CROWD_VOICES) // segundos que quedan de habla o de respiración
    private val breathing = BooleanArray(CROWD_VOICES)
    private val noisy = BooleanArray(CROWD_VOICES) // voces soplosas: fuente de ruido
    private val wPitch = Array(CROWD_VOICES) { Wander(Rng(seed + 100L + it), 0.2f, 0.5f) }
    private val wVib = Array(CROWD_VOICES) { Wander(Rng(seed + 200L + it), 0.3f, 0.8f) }
    private val wF1 = Array(CROWD_VOICES) { Wander(Rng(seed + 300L + it), 0.1f, 0.3f) }
    private val wF2 = Array(CROWD_VOICES) { Wander(Rng(seed + 400L + it), 0.1f, 0.3f) }
    private val f1 = Array(CROWD_VOICES) { Svf() }
    private val f2 = Array(CROWD_VOICES) { Svf() }
    private val g0 = FloatArray(CROWD_VOICES)
    private val g1 = FloatArray(CROWD_VOICES)
    private val fa1 = FloatArray(CROWD_VOICES)
    private val fa2 = FloatArray(CROWD_VOICES)
    private val fa3 = FloatArray(CROWD_VOICES)
    private val fi1 = FloatArray(CROWD_VOICES)
    private val fi2 = FloatArray(CROWD_VOICES)
    private val ga1 = FloatArray(CROWD_VOICES)
    private val ga2 = FloatArray(CROWD_VOICES)
    private val ga3 = FloatArray(CROWD_VOICES)
    private val gi1 = FloatArray(CROWD_VOICES)
    private val gi2 = FloatArray(CROWD_VOICES)
    private var fk = 1.0
    private var regHz = 170.0
    private var lastTone = -1f
    private var lpA = onePoleCoef(CROWD_LP, sr).toFloat()
    private var lp1 = 0f
    private var lp2 = 0f
    private val bedA1 = onePoleCoef(150.0, sr).toFloat()
    private val bedA2 = onePoleCoef(700.0, sr).toFloat()
    private val bedA3 = onePoleCoef(3000.0, sr).toFloat()
    private var bl1 = 0f
    private var bl2 = 0f
    private var bl3 = 0f
    private val dBuf = FloatArray(SUB)
    private val nBuf = FloatArray(SUB)

    init {
        for (v in 0 until CROWD_VOICES) {
            reg[v] = 0.8f + 0.4f * rng.nextFloat()
            ph[v] = rng.nextFloat()
            rate[v] = 3f + 3f * rng.nextFloat()
            sPh[v] = rng.nextFloat()
            timer[v] = 0.5f + 2f * rng.nextFloat()
            noisy[v] = v % 3 == 2
        }
    }

    override fun step(n: Int, intensity: Float, tone: Float) {
        val dt = (n / sr).toFloat()
        if (abs(tone - lastTone) > 0.001f) {
            lastTone = tone
            fk = 2.0.pow(0.9 * (tone - 0.5).toDouble()) // formantes: ±0.5 octava con tone
            regHz = 110.0 + 140.0 * tone
        }
        val nAct = 6f + 4f * intensity // voces activas: 6 a 10
        val kS = 1f - exp(-n / (0.006 * sr)).toFloat()
        val level = CROWD_LEVEL * (0.7f + 0.5f * intensity)
        for (v in 0 until CROWD_VOICES) {
            g0[v] = g1[v]
            timer[v] -= dt
            if (timer[v] <= 0f) {
                breathing[v] = !breathing[v]
                timer[v] = if (breathing[v]) 0.3f + 0.9f * rng.nextFloat() else 1.5f + 2.5f * rng.nextFloat()
            }
            sPh[v] += dt * rate[v]
            if (sPh[v] >= 1f) {
                sPh[v] -= 1f
                rate[v] = 3f + 3f * rng.nextFloat()
            }
            val target = if (breathing[v]) 0f else 0.1f + 0.9f * bell(sPh[v])
            envS[v] += (target - envS[v]) * kS
            val w = (nAct - v).coerceIn(0f, 1f)
            val pitch = wPitch[v].advance(dt)
            val vib = wVib[v].advance(dt)
            val f0 = regHz * reg[v] * (1.0 + 0.04 * pitch + 0.02 * vib)
            pinc[v] = (f0 / sr).toFloat()
            val m1 = wF1[v].advance(dt)
            val m2 = wF2[v].advance(dt)
            f1[v].set(560.0 * fk * (1.0 + 0.15 * m1), 4.0, sr)
            f2[v].set(1650.0 * fk * (1.0 + 0.15 * m2), 4.0, sr)
            fa1[v] = f1[v].a1
            fa2[v] = f1[v].a2
            fa3[v] = f1[v].a3
            ga1[v] = f2[v].a1
            ga2[v] = f2[v].a2
            ga3[v] = f2[v].a3
            g1[v] = level * w * envS[v]
        }
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        val nb = nBuf
        var s = noise
        for (i in 0 until n) {
            s = s xor (s shl 13)
            s = s xor (s ushr 17)
            s = s xor (s shl 5)
            nb[i] = (s shr 8).toFloat() * CS_NOISE
        }
        noise = s
        val d = dBuf
        Arrays.fill(d, 0, n, 0f)
        for (v in 0 until CROWD_VOICES) {
            val inc = pinc[v]
            val noisyV = noisy[v]
            val a1 = fa1[v]
            val a2 = fa2[v]
            val a3 = fa3[v]
            val b1 = ga1[v]
            val b2 = ga2[v]
            val b3 = ga3[v]
            var i1 = fi1[v]
            var i2 = fi2[v]
            var j1 = gi1[v]
            var j2 = gi2[v]
            var phv = ph[v]
            var g = g0[v]
            val gs = (g1[v] - g0[v]) / n
            for (i in 0 until n) {
                val x: Float
                if (noisyV) {
                    x = nb[i]
                } else {
                    phv += inc
                    if (phv >= 1f) phv -= 1f
                    x = 2f * phv - 1f
                }
                val p3 = x - i2
                val p1 = a1 * i1 + a2 * p3
                val p2 = i2 + a2 * i1 + a3 * p3
                i1 = 2f * p1 - i1
                i2 = 2f * p2 - i2
                val q3 = x - j2
                val q1 = b1 * j1 + b2 * q3
                val q2 = j2 + b2 * j1 + b3 * q3
                j1 = 2f * q1 - j1
                j2 = 2f * q2 - j2
                g += gs
                d[i] += (0.6f * p1 + 0.4f * q1) * g
            }
            ph[v] = phv
            fi1[v] = i1
            fi2[v] = i2
            gi1[v] = j1
            gi2[v] = j2
        }
        var l1 = lp1
        var l2 = lp2
        var b1 = bl1
        var b2 = bl2
        var b3 = bl3
        val la = lpA
        for (i in 0 until n) {
            l1 += la * (d[i] - l1)
            l2 += la * (l1 - l2)
            val x = nb[i]
            b1 += bedA1 * (x - b1)
            b2 += bedA2 * (x - b2)
            b3 += bedA3 * (x - b3)
            out[pos + i] = softLimit(l2 + CROWD_BED * (b1 + b2 + b3) * 0.5f)
        }
        lp1 = l1
        lp2 = l2
        bl1 = b1
        bl2 = b2
        bl3 = b3
    }
}

// --- pasos ---
private const val FEET_POOL = 12
private const val FEET_LEVEL = 0.3f // a calibrar
private const val FEET_CEIL = 0.6f // techo de salida de los pasos

/**
 * Pasos de alguien que camina cerca sobre suelo duro. Los tramos (5-14 s) van a 1.5-2.1 pasos/s con jitter
 * de ±8 % y pausas de 4-18 s, más cortas y frecuentes con intensity alta. Cada paso son tres voces: un golpe
 * grave (120-250 Hz, decaimiento 40-90 ms), un 'tac' de 1-3 kHz muy corto y una cola breve de ruido. tone
 * es la dureza: suela dura (más tac y cola brillante) frente a moqueta (golpe más largo y oscuro). El
 * caminante cruza el estéreo y su nivel sube y baja a lo largo del tramo.
 */
internal class FootstepsChannel(sr: Double, noiseSeed: Long, eventSeed: Long, private val right: Boolean) : SmoothChannel(sr) {
    private var noise = noiseState(noiseSeed)
    private val ev = Rng(eventSeed) // mismo flujo en L y R: mismos tramos y pasos
    private var pauseLeft = ev.range(0.3f, 1.5f).toDouble() // arranque: el primer tramo llega pronto
    private var inBout = false
    private var boutT = 0.0
    private var boutDur = 1.0
    private var boutRate = 1.8
    private var boutX0 = 0.5f
    private var boutX1 = 0.5f
    private var stepLeft = 0.0
    private var foot = 0
    private var curTone = 0.5f
    private val on = BooleanArray(FEET_POOL)
    private val env = FloatArray(FEET_POOL)
    private val dec = FloatArray(FEET_POOL)
    private val gain = FloatArray(FEET_POOL)
    private val a1 = FloatArray(FEET_POOL)
    private val a2 = FloatArray(FEET_POOL)
    private val a3 = FloatArray(FEET_POOL)
    private val ic1 = FloatArray(FEET_POOL)
    private val ic2 = FloatArray(FEET_POOL)
    private val coef = Svf()
    private val dBuf = FloatArray(SUB)
    private val nBuf = FloatArray(SUB)

    override fun step(n: Int, intensity: Float, tone: Float) {
        val dt = n / sr
        curTone = tone
        if (!inBout) {
            pauseLeft -= dt
            if (pauseLeft <= 0.0) {
                boutDur = 5.0 + 9.0 * ev.nextFloat()
                boutRate = 1.5 + 0.6 * ev.nextFloat()
                boutX0 = 0.15f + 0.7f * ev.nextFloat()
                boutX1 = 0.15f + 0.7f * ev.nextFloat()
                boutT = 0.0
                stepLeft = 0.0 // el primer paso del tramo suena ya
                inBout = true
            }
        } else {
            boutT += dt
            if (boutT >= boutDur) {
                inBout = false
                pauseLeft = (4.0 + 14.0 * ev.nextFloat()) * (1.2 - 0.4 * intensity)
            } else {
                stepLeft -= dt
                if (stepLeft <= 0.0) {
                    strike()
                    stepLeft += (1.0 / boutRate) * (1.0 + 0.08 * (2.0 * ev.nextFloat() - 1.0))
                }
            }
        }
    }

    /** Un paso: tres voces (golpe, tac y cola) con el panorama y el nivel del caminante en este instante. */
    private fun strike() {
        val uf = ev.nextFloat()
        val ua = ev.nextFloat()
        val ut = ev.nextFloat()
        val ur = ev.nextFloat()
        val tone = curTone.toDouble()
        val p = (boutT / boutDur).toFloat()
        val x = boutX0 + (boutX1 - boutX0) * p
        val lvl = FEET_LEVEL * (0.05f + 0.95f * bell(p)) * (0.8f + 0.4f * ua) * (if (foot == 0) 1f else 0.8f)
        val shift = if (foot == 0) 1.04 else 0.96 // ligera alternancia izquierda/derecha
        foot = 1 - foot
        val pg = panGain(x, right)
        spawn(shift * (120.0 + 130.0 * uf), 2.0, 0.09 - 0.05 * tone, lvl * pg)
        spawn((1000.0 + 2000.0 * ut) * shift, 3.0, 0.002 + 0.002 * tone, lvl * pg * (0.1f + 0.4f * curTone))
        spawn((300.0 + 600.0 * ur) * (0.7 + 0.6 * tone), 1.0, 0.04, lvl * pg * 0.3f)
    }

    private fun spawn(fc: Double, q: Double, tau: Double, g: Float) {
        var v = -1
        for (j in 0 until FEET_POOL) if (!on[j]) { v = j; break }
        if (v < 0) return
        coef.set(fc, q, sr)
        a1[v] = coef.a1
        a2[v] = coef.a2
        a3[v] = coef.a3
        ic1[v] = 0f
        ic2[v] = 0f
        gain[v] = g * (sqrt(q * sr / (PI * fc)) * coef.k).toFloat()
        env[v] = 1f
        dec[v] = exp(-1.0 / (tau * sr)).toFloat()
        on[v] = true
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        val nb = nBuf
        var s = noise
        for (i in 0 until n) {
            s = s xor (s shl 13)
            s = s xor (s ushr 17)
            s = s xor (s shl 5)
            nb[i] = (s shr 8).toFloat() * CS_NOISE
        }
        noise = s
        val d = dBuf
        Arrays.fill(d, 0, n, 0f)
        for (v in 0 until FEET_POOL) {
            if (!on[v]) continue
            val aa1 = a1[v]
            val aa2 = a2[v]
            val aa3 = a3[v]
            var i1 = ic1[v]
            var i2 = ic2[v]
            var e = env[v]
            val dc = dec[v]
            val gg = gain[v]
            for (i in 0 until n) {
                val v3 = nb[i] - i2
                val v1 = aa1 * i1 + aa2 * v3
                val v2 = i2 + aa2 * i1 + aa3 * v3
                i1 = 2f * v1 - i1
                i2 = 2f * v2 - i2
                d[i] += v1 * gg * e
                e *= dc
            }
            ic1[v] = i1
            ic2[v] = i2
            env[v] = e
            if (e < 0.002f) on[v] = false
        }
        // techo blando en 0.6: los golpes más altos se comprimen (el tipo es disperso y su pico no debe pasar de 0.6)
        for (i in 0 until n) out[pos + i] = softLimit(d[i] / FEET_CEIL) * FEET_CEIL
    }
}
