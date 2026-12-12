package com.ainoise.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Generadores procedurales. Cada canal (L/R) es una instancia independiente con su propio ruido,
 * de modo que L y R salen decorrelados. Las modulaciones "compartidas" (rachas, olas, eventos de
 * gotas) se logran creando en los dos canales generadores aleatorios con la misma semilla, que
 * recorren la misma secuencia; el ruido de excitación es siempre distinto.
 *
 * Camino por muestra pensado para ART (no vectoriza e inlinea poco): en Float (salvo la cascada de biquads y
 * los clics del submarino, que van en Double por precisión), estado de los
 * filtros en locales dentro de cada bloque, sin llamadas virtuales ni trascendentes por muestra.
 * Lo que cambia despacio (coeficientes, ganancias) se recalcula en prepare() y las ganancias se
 * interpolan linealmente dentro del subbloque.
 */

internal const val SUB = 64 // los parámetros lentos se actualizan cada SUB muestras
private const val NOISE = 1.7320508f / 8388608f // (s shr 8) de xorshift32 -> uniforme con varianza unidad
private const val BREATH_CTL = 256 // muestras entre objetivos de la respiración

// Niveles de calibración (RMS ≈ 0.2 con intensity = tone = 0.5), medidos a mano con un sondeo de RMS (30 s, semilla fija).
private const val WHITE_LEVEL = 0.2
private const val PINK_LEVEL = 0.135
private const val BROWN_LEVEL = 0.2
private const val RAIN_BED = 0.215
private const val RAIN_DROPS = 0.215
private const val WIND_LEVEL = 0.26
private const val WIND_WHISTLE = 0.2
private const val WAVES_FOAM = 0.9
private const val WAVES_BED = 0.7

internal abstract class Channel(protected val sr: Double) {
    fun process(out: FloatArray, frames: Int, intensity: Float, tone: Float) {
        var pos = 0
        while (pos < frames) {
            val n = min(SUB, frames - pos)
            prepare(n, intensity, tone)
            block(out, pos, n)
            pos += n
        }
    }

    /** Recalcula lo que cambia despacio, una vez por subbloque de n muestras. */
    protected abstract fun prepare(n: Int, intensity: Float, tone: Float)

    /** Escribe las n muestras del subbloque en out[pos until pos + n], ya limitadas (rodilla de softLimit). */
    protected abstract fun block(out: FloatArray, pos: Int, n: Int)
}

internal class StereoGenerator(private val l: Channel, private val r: Channel) : SoundGenerator {
    override fun render(left: FloatArray, right: FloatArray, frames: Int, intensity: Float, tone: Float) {
        l.process(left, frames, intensity, tone)
        r.process(right, frames, intensity, tone)
    }
}

internal fun createGeneratorImpl(type: SoundType, sampleRate: Int, seed: Long): SoundGenerator {
    val sr = sampleRate.toDouble()
    val root = Rng(seed)
    val common = root.nextLong()
    val sl = root.nextLong()
    val sr2 = root.nextLong()
    fun pair(make: (Long, Long, Boolean) -> Channel) = StereoGenerator(make(common, sl, false), make(common, sr2, true))
    return when (type) {
        SoundType.WHITE -> pair { _, own, _ -> WhiteChannel(sr, own) }
        SoundType.PINK -> pair { _, own, _ -> PinkChannel(sr, own) }
        SoundType.BROWN -> pair { _, own, _ -> BrownChannel(sr, own) }
        SoundType.RAIN -> pair { c, own, right -> RainChannel(sr, own, c, right) }
        SoundType.WIND -> pair { c, own, _ -> WindChannel(sr, c, own) }
        SoundType.WAVES -> pair { c, own, right -> WavesChannel(sr, c, own, right) }
        SoundType.UNDERWATER -> pair { c, own, right -> UnderwaterChannel(sr, c, own, right) }
        SoundType.CITY -> pair { c, own, right -> CityChannel(sr, own, c, right) }
        SoundType.CARS -> pair { c, own, right -> CarsChannel(sr, own, c, right) }
        SoundType.CROWD -> pair { _, own, _ -> CrowdChannel(sr, own) }
        SoundType.FOOTSTEPS -> pair { c, own, right -> FootstepsChannel(sr, own, c, right) }
        SoundType.ENGINE -> pair { c, own, right -> EngineChannel(sr, c, own, right) }
        SoundType.BRIDGE -> pair { c, _, right -> BridgeChannel(sr, c, right) }
        SoundType.CRICKETS -> pair { c, _, right -> CricketsChannel(sr, c, right) }
        SoundType.BIRDS -> pair { c, _, right -> BirdsChannel(sr, c, right) }
        SoundType.FROGS -> pair { c, _, right -> FrogsChannel(sr, c, right) }
        SoundType.BOWLS -> pair { c, own, right -> BowlsChannel(sr, own, c, right) }
        SoundType.CHIMES -> pair { c, _, right -> ChimesChannel(sr, c, right) }
        SoundType.PAD -> pair { _, own, _ -> PadChannel(sr, own) }
    }
}

/**
 * Deriva de amplitud lenta de los ruidos de color: 0.05-0.2 Hz, hasta ±4 dB con intensity = 1.
 * Se mueve tan despacio que su objetivo se renueva cada BREATH_CTL muestras; entre medias la
 * ganancia sigue una rampa, así que los bloques solo leen g0 (inicio) y g1 (final).
 */
private class Breath(seed: Long, private val sr: Double) {
    private val w = Wander(Rng(seed), 0.05f, 0.2f)
    private var slope = 0f // variación por muestra hasta el próximo objetivo
    private var left = 0 // muestras que quedan hasta renovar el objetivo

    @JvmField var g0 = 1f
    @JvmField var g1 = 1f

    fun step(n: Int, intensity: Float) {
        g0 = g1
        if (left <= 0) {
            val m = w.advance((BREATH_CTL / sr).toFloat())
            slope = (expSmall(0.46051702f * intensity * m) - g0) / BREATH_CTL // 10^(4 dB x intensity x m / 20)
            left = BREATH_CTL
        }
        g1 = g0 + slope * n
        left -= n
    }
}

private class WhiteChannel(sr: Double, seed: Long) : Channel(sr) {
    private var state = noiseState(seed)
    private val breath = Breath(seed xor 0x1234, sr)
    private var lp = 0f
    private var a = 0f
    private var mode = 0 // 0 plano, 1 paso bajo (oscuro), 2 quita graves (brillante)
    private var comp = 1f
    private var lastTone = Float.NaN

    override fun prepare(n: Int, intensity: Float, tone: Float) {
        breath.step(n, intensity)
        if (tone == lastTone) return
        lastTone = tone
        if (tone < 0.5f) {
            val fc = 2000.0 * 12.0.pow(tone * 2.0) // 2 kHz .. abierto en tone = 0.5
            if (fc >= 0.45 * sr) {
                mode = 0
                comp = 1f
            } else {
                mode = 1
                val ca = onePoleCoef(fc, sr)
                a = ca.toFloat()
                comp = sqrt((2.0 - ca) / ca).toFloat() // conserva la potencia
            }
        } else if (tone > 0.5f) {
            val fc = 100.0 * 15.0.pow((tone - 0.5) * 2.0) // 100 Hz .. 1.5 kHz
            mode = 2
            val ca = onePoleCoef(fc, sr)
            a = ca.toFloat()
            comp = (1.0 / sqrt(1.0 - 2.0 * ca + ca / (2.0 - ca))).toFloat()
        } else {
            mode = 0
            comp = 1f
        }
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        val k = comp * WHITE_LEVEL.toFloat()
        val gs = (breath.g1 - breath.g0) * k / n
        var g = breath.g0 * k
        val a = a
        var lp = lp
        var s = state
        val end = pos + n
        when (mode) {
            1 -> for (i in pos until end) {
                s = s xor (s shl 13)
                s = s xor (s ushr 17)
                s = s xor (s shl 5)
                lp += a * ((s shr 8).toFloat() * NOISE - lp)
                g += gs
                val o = lp * g
                out[i] = softLimit(o)
            }
            2 -> for (i in pos until end) {
                s = s xor (s shl 13)
                s = s xor (s ushr 17)
                s = s xor (s shl 5)
                val x = (s shr 8).toFloat() * NOISE
                lp += a * (x - lp)
                g += gs
                val o = (x - lp) * g
                out[i] = softLimit(o)
            }
            else -> for (i in pos until end) {
                s = s xor (s shl 13)
                s = s xor (s ushr 17)
                s = s xor (s shl 5)
                g += gs
                val o = (s shr 8).toFloat() * NOISE * g
                out[i] = softLimit(o)
            }
        }
        this.lp = lp
        state = s
    }
}

private class PinkChannel(sr: Double, seed: Long) : Channel(sr) {
    private var state = noiseState(seed)
    private val breath = Breath(seed xor 0x1234, sr)
    private var b0 = 0f
    private var b1 = 0f
    private var b2 = 0f
    private var b3 = 0f
    private var b4 = 0f
    private var b5 = 0f
    private var b6 = 0f
    private var lp = 0f
    private val tiltA = onePoleCoef(1000.0, sr).toFloat()
    private var tilt = 1f // 1 + w: < 1 oscurece, > 1 aclara
    private var comp = 1f
    private var lastTone = Float.NaN

    override fun prepare(n: Int, intensity: Float, tone: Float) {
        breath.step(n, intensity)
        if (tone == lastTone) return
        lastTone = tone
        val w = if (tone < 0.5f) -(0.5 - tone) * 1.6 else (tone - 0.5) * 2.0
        // la mitad de la potencia del rosa queda por encima de ~1 kHz
        val hi = 1.0 + w
        tilt = hi.toFloat()
        comp = (1.0 / sqrt(0.5 + 0.5 * hi * hi)).toFloat()
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        val k = comp * PINK_LEVEL.toFloat()
        val gs = (breath.g1 - breath.g0) * k / n
        var g = breath.g0 * k
        val tiltA = tiltA
        val tilt = tilt
        var b0 = b0
        var b1 = b1
        var b2 = b2
        var b3 = b3
        var b4 = b4
        var b5 = b5
        var b6 = b6
        var lp = lp
        var s = state
        val end = pos + n
        for (i in pos until end) {
            s = s xor (s shl 13)
            s = s xor (s ushr 17)
            s = s xor (s shl 5)
            val x = (s shr 8).toFloat() * (NOISE * 0.5f)
            // Paul Kellet, versión refinada
            b0 = 0.99886f * b0 + x * 0.0555179f
            b1 = 0.99332f * b1 + x * 0.0750759f
            b2 = 0.96900f * b2 + x * 0.1538520f
            b3 = 0.86650f * b3 + x * 0.3104856f
            b4 = 0.55000f * b4 + x * 0.5329522f
            b5 = -0.7616f * b5 - x * 0.0168980f
            val p = b0 + b1 + b2 + b3 + b4 + b5 + b6 + x * 0.5362f
            b6 = x * 0.115926f
            lp += tiltA * (p - lp)
            g += gs
            val o = (lp + (p - lp) * tilt) * g // inclina: agudos por encima de ~1 kHz x tilt
            out[i] = softLimit(o)
        }
        this.b0 = b0
        this.b1 = b1
        this.b2 = b2
        this.b3 = b3
        this.b4 = b4
        this.b5 = b5
        this.b6 = b6
        this.lp = lp
        state = s
    }
}

private class BrownChannel(sr: Double, seed: Long) : Channel(sr) {
    private var state = noiseState(seed)
    private val breath = Breath(seed xor 0x1234, sr)
    private val leak: Float
    private val inGain: Float // entero del RNG -> excitación con la varianza que deja la salida en 1
    private var z = 0f // integrador con fuga, ya normalizado
    private var lp = 0f
    private var a = 0f
    private var mode = 0 // 0 abierto, 1 paso bajo, 2 realce de agudos
    private var lift = 0f
    private val liftA = onePoleCoef(800.0, sr).toFloat()
    private var lastTone = Float.NaN

    init {
        val l = exp(-2.0 * PI * 20.0 / sr) // esquina ~20 Hz
        leak = l.toFloat()
        inGain = (NOISE * sqrt(1.0 - l * l)).toFloat() // incluye la conversión del entero de xorshift32
    }

    override fun prepare(n: Int, intensity: Float, tone: Float) {
        breath.step(n, intensity)
        if (tone == lastTone) return
        lastTone = tone
        if (tone < 0.5f) {
            val fc = 200.0 * 120.0.pow(tone * 2.0)
            if (fc >= 0.45 * sr) {
                mode = 0
            } else {
                mode = 1
                a = onePoleCoef(fc, sr).toFloat()
            }
        } else if (tone > 0.5f) {
            mode = 2
            lift = ((tone - 0.5) * 2.0 * 3.0).toFloat()
        } else {
            mode = 0
        }
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        val gs = (breath.g1 - breath.g0) * BROWN_LEVEL.toFloat() / n
        var g = breath.g0 * BROWN_LEVEL.toFloat()
        val leak = leak
        val inGain = inGain
        var z = z
        var lp = lp
        var s = state
        val end = pos + n
        when (mode) {
            1 -> {
                val a = a
                for (i in pos until end) {
                    s = s xor (s shl 13)
                    s = s xor (s ushr 17)
                    s = s xor (s shl 5)
                    z = leak * z + (s shr 8).toFloat() * inGain
                    lp += a * (z - lp)
                    g += gs
                    val o = lp * g
                    out[i] = softLimit(o)
                }
            }
            2 -> {
                val liftA = liftA
                val lift = lift
                for (i in pos until end) {
                    s = s xor (s shl 13)
                    s = s xor (s ushr 17)
                    s = s xor (s shl 5)
                    z = leak * z + (s shr 8).toFloat() * inGain
                    lp += liftA * (z - lp)
                    g += gs
                    val o = (z + lift * (z - lp)) * g
                    out[i] = softLimit(o)
                }
            }
            else -> for (i in pos until end) {
                s = s xor (s shl 13)
                s = s xor (s ushr 17)
                s = s xor (s shl 5)
                z = leak * z + (s shr 8).toFloat() * inGain
                g += gs
                val o = z * g
                out[i] = softLimit(o)
            }
        }
        this.z = z
        this.lp = lp
        state = s
    }
}

private const val POOL = 48

private class RainChannel(sr: Double, noiseSeed: Long, eventSeed: Long, private val right: Boolean) : Channel(sr) {
    private var bedNoise = noiseState(noiseSeed)
    private var dropNoise = noiseState(noiseSeed xor 0x5DEECE66DL) // reparte semillas a las voces
    private val ev = Rng(eventSeed) // mismo flujo en L y R: mismas gotas, distinto ruido
    private val clock = PoissonClock(ev)
    private var hp = 0f
    private var lp1 = 0f
    private var lp2 = 0f
    private val hpA = onePoleCoef(400.0, sr).toFloat()
    private var lpA = 0f
    private var bedGain = 0f
    private var dropGain = 0f
    private var pTrig = 0.0 // gotas por muestra
    private var lowProb = 0.0
    private var lastI = Float.NaN
    private var lastT = Float.NaN

    // gotas: un SVF por voz en arrays planos; act lista las activas. El bucle es voz por fuera, muestra por dentro.
    private val active = BooleanArray(POOL)
    private val act = IntArray(POOL)
    private var nAct = 0
    private val vDelay = IntArray(POOL) // muestra del subbloque en la que arranca la voz
    private val vNoise = IntArray(POOL) // xorshift32 de cada voz
    private val run = IntArray(POOL) // voces que ya sonaban al empezar el bloque
    private val vIc1 = FloatArray(POOL)
    private val vIc2 = FloatArray(POOL)
    private val vA1 = FloatArray(POOL)
    private val vA2 = FloatArray(POOL)
    private val vA3 = FloatArray(POOL)
    private val vGain = FloatArray(POOL) // amplitud de la gota x 1/Q (paso banda normalizado)
    private val env = FloatArray(POOL)
    private val dec = FloatArray(POOL)
    private val coef = Svf()
    private val dBuf = FloatArray(SUB)

    override fun prepare(n: Int, intensity: Float, tone: Float) {
        if (intensity == lastI && tone == lastT) return
        lastI = intensity
        lastT = tone
        val fc = 4000.0 + 8000.0 * tone
        val a = onePoleCoef(fc, sr)
        lpA = a.toFloat()
        val b = 1.0 - a
        val b2 = b * b
        val d = 1.0 - b2
        val lpPower = a * a * a * a * (1.0 + b2) / (d * d * d) // dos polos iguales
        bedGain = (RAIN_BED * (0.6 + 0.8 * intensity) / sqrt(lpPower)).toFloat()
        val rate = 5.0 * 80.0.pow(intensity.toDouble()) // 5/s .. 400/s
        pTrig = rate / sr
        dropGain = (RAIN_DROPS * (45.0 / rate).pow(0.25)).toFloat()
        lowProb = if (intensity > 0.5f) (intensity - 0.5) * 0.4 else 0.0
    }

    /** Nueva gota que empieza en la muestra `at` del subbloque. Saca todos los parámetros aunque no haya voz libre. */
    private fun trigger(at: Int) {
        val low = ev.nextFloat() < lowProb
        val u1 = ev.nextFloat()
        val u2 = ev.nextFloat()
        val u3 = ev.nextFloat()
        val u4 = ev.nextFloat()
        val pan = ev.nextFloat() * (PI / 2)
        var v = -1
        for (j in 0 until POOL) if (!active[j]) { v = j; break }
        if (v < 0) return
        val fc = if (low) 200.0 + 400.0 * u1 else 2000.0 + 6000.0 * u1
        val tau = (if (low) 0.008 + 0.012 * u2 else 0.002 + 0.013 * u2)
        val q = if (low) 3.0 else 4.0 + 6.0 * u3
        val a = (0.05 + 0.95 * u4 * u4 * u4) * (if (low) 0.8 else 1.0) // muchas flojas, pocas fuertes
        val pg = if (right) sin(pan) else cos(pan)
        coef.set(fc, q, sr)
        vDelay[v] = at
        dropNoise = dropNoise xor (dropNoise shl 13)
        dropNoise = dropNoise xor (dropNoise ushr 17)
        dropNoise = dropNoise xor (dropNoise shl 5)
        vNoise[v] = dropNoise * -1640531527 // semilla propia de la voz (nunca 0: el factor es impar)
        vIc1[v] = 0f
        vIc2[v] = 0f
        vA1[v] = coef.a1
        vA2[v] = coef.a2
        vA3[v] = coef.a3
        vGain[v] = (a * pg * 1.2).toFloat() * coef.k
        env[v] = 1f
        dec[v] = exp(-1.0 / (tau * sr)).toFloat()
        active[v] = true
        act[nAct++] = v
    }

    /**
     * Suma en dBuf[0 until n] todas las gotas activas. Las que ya venían sonando van de dos en dos: dos
     * recurrencias independientes por muestra, que el procesador solapa (una sola es una cadena de
     * latencia pura). Las que arrancan dentro del bloque, de una en una. Cada voz lleva su xorshift32
     * y solo muere al final del bloque en que su envolvente baja de 0.002 (la cola de más queda a -54 dB).
     */
    private fun drops(n: Int) {
        java.util.Arrays.fill(dBuf, 0, n, 0f)
        var nRun = 0
        for (idx in 0 until nAct) {
            val v = act[idx]
            if (vDelay[v] > 0) one(v, n) else run[nRun++] = v
        }
        var j = 0
        while (j + 1 < nRun) {
            two(run[j], run[j + 1], n)
            j += 2
        }
        if (j < nRun) one(run[j], n)
        var w = 0
        for (idx in 0 until nAct) {
            val v = act[idx]
            if (env[v] < 0.002f) active[v] = false else act[w++] = v
        }
        nAct = w
    }

    private fun one(v: Int, n: Int) {
        val d = dBuf
        val a1 = vA1[v]
        val a2 = vA2[v]
        val a3 = vA3[v]
        val gain = vGain[v]
        val dc = dec[v]
        var ic1 = vIc1[v]
        var ic2 = vIc2[v]
        var e = env[v]
        var s = vNoise[v]
        for (i in vDelay[v] until n) {
            s = s xor (s shl 13)
            s = s xor (s ushr 17)
            s = s xor (s shl 5)
            val x = (s shr 8).toFloat() * NOISE
            val v3 = x - ic2
            val v1 = a1 * ic1 + a2 * v3
            val v2 = ic2 + a2 * ic1 + a3 * v3
            ic1 = 2f * v1 - ic1
            ic2 = 2f * v2 - ic2
            d[i] += v1 * gain * e
            e *= dc
        }
        vDelay[v] = 0
        vIc1[v] = ic1
        vIc2[v] = ic2
        env[v] = e
        vNoise[v] = s
    }

    /** Dos voces que empiezan en la muestra 0 del bloque, en el mismo bucle. */
    private fun two(p: Int, q: Int, n: Int) {
        val d = dBuf
        val pa1 = vA1[p]
        val pa2 = vA2[p]
        val pa3 = vA3[p]
        val pg = vGain[p]
        val pd = dec[p]
        var pi1 = vIc1[p]
        var pi2 = vIc2[p]
        var pe = env[p]
        var ps = vNoise[p]
        val qa1 = vA1[q]
        val qa2 = vA2[q]
        val qa3 = vA3[q]
        val qg = vGain[q]
        val qd = dec[q]
        var qi1 = vIc1[q]
        var qi2 = vIc2[q]
        var qe = env[q]
        var qs = vNoise[q]
        for (i in 0 until n) {
            ps = ps xor (ps shl 13)
            ps = ps xor (ps ushr 17)
            ps = ps xor (ps shl 5)
            qs = qs xor (qs shl 13)
            qs = qs xor (qs ushr 17)
            qs = qs xor (qs shl 5)
            val pv3 = (ps shr 8).toFloat() * NOISE - pi2
            val qv3 = (qs shr 8).toFloat() * NOISE - qi2
            val pv1 = pa1 * pi1 + pa2 * pv3
            val qv1 = qa1 * qi1 + qa2 * qv3
            val pv2 = pi2 + pa2 * pi1 + pa3 * pv3
            val qv2 = qi2 + qa2 * qi1 + qa3 * qv3
            pi1 = 2f * pv1 - pi1
            qi1 = 2f * qv1 - qi1
            pi2 = 2f * pv2 - pi2
            qi2 = 2f * qv2 - qi2
            d[i] += pv1 * pg * pe + qv1 * qg * qe
            pe *= pd
            qe *= qd
        }
        vIc1[p] = pi1
        vIc2[p] = pi2
        env[p] = pe
        vNoise[p] = ps
        vIc1[q] = qi1
        vIc2[q] = qi2
        env[q] = qe
        vNoise[q] = qs
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        clock.begin()
        while (true) {
            val at = clock.pop(pTrig, n)
            if (at < 0) break
            trigger(at)
        }
        val hasDrops = nAct > 0
        if (hasDrops) drops(n)
        val d = dBuf
        val hpA = hpA
        val lpA = lpA
        val bedGain = bedGain
        val dropGain = dropGain
        var hp = hp
        var lp1 = lp1
        var lp2 = lp2
        var s = bedNoise
        val end = pos + n
        if (hasDrops) {
            for (j in 0 until n) {
                s = s xor (s shl 13)
                s = s xor (s ushr 17)
                s = s xor (s shl 5)
                val x = (s shr 8).toFloat() * NOISE
                hp += hpA * (x - hp)
                lp1 += lpA * ((x - hp) - lp1)
                lp2 += lpA * (lp1 - lp2)
                val o = lp2 * bedGain + d[j] * dropGain
                out[pos + j] = softLimit(o)
            }
        } else {
            for (i in pos until end) {
                s = s xor (s shl 13)
                s = s xor (s ushr 17)
                s = s xor (s shl 5)
                val x = (s shr 8).toFloat() * NOISE
                hp += hpA * (x - hp)
                lp1 += lpA * ((x - hp) - lp1)
                lp2 += lpA * (lp1 - lp2)
                val o = lp2 * bedGain
                out[i] = softLimit(o)
            }
        }
        this.hp = hp
        this.lp1 = lp1
        this.lp2 = lp2
        bedNoise = s
    }
}

private class WindChannel(sr: Double, commonSeed: Long, ownSeed: Long) : Channel(sr) {
    private var noise = noiseState(ownSeed)
    private val common = arrayOf(
        Wander(Rng(commonSeed + 1), 0.05f, 0.2f),
        Wander(Rng(commonSeed + 2), 0.12f, 0.35f),
        Wander(Rng(commonSeed + 3), 0.25f, 0.5f),
    )
    private val indep = arrayOf(
        Wander(Rng(ownSeed + 1), 0.05f, 0.25f),
        Wander(Rng(ownSeed + 2), 0.2f, 0.5f),
    )
    private val whistleCommon = Wander(Rng(commonSeed + 4), 0.05f, 0.3f)
    private val whistleOwn = Wander(Rng(ownSeed + 4), 0.05f, 0.3f)
    private val body = Svf()
    private val whistle = Svf()

    // ganancias (ya multiplicadas por 1/Q del filtro) al principio y al final del subbloque
    private var bodyG0 = 0f
    private var bodyG1 = 0f
    private var whG0 = 0f
    private var whG1 = 0f

    override fun prepare(n: Int, intensity: Float, tone: Float) {
        val dt = (n / sr).toFloat()
        val mc = 0.5f * common[0].advance(dt) + 0.3f * common[1].advance(dt) + 0.2f * common[2].advance(dt)
        val mi = 0.6f * indep[0].advance(dt) + 0.4f * indep[1].advance(dt)
        // racha en [-1, 1], parcialmente independiente por canal (la suma de paseos rara vez llega a ±1: se realza)
        val m = (1.6f * (0.65f * mc + 0.35f * mi)).coerceIn(-1f, 1f).toDouble()
        val mean = 0.45 + 0.55 * intensity
        val depth = 0.35 + 0.6 * intensity
        val amp = mean * (1.0 + depth * m)
        val fc = 250.0 * 4.0.pow(tone.toDouble()) * 2.0.pow(0.7 * m * (0.3 + 0.7 * intensity))
        val q = 1.8
        body.set(fc, q, sr)
        bodyG0 = bodyG1
        bodyG1 = (WIND_LEVEL * amp * sqrt(q * sr / (PI * fc))).toFloat() * body.k

        val mw = (0.6f * whistleCommon.advance(dt) + 0.4f * whistleOwn.advance(dt)).toDouble()
        val fw = (1100.0 + 1500.0 * tone) * 2.0.pow(0.3 * mw)
        val qw = 30.0
        whistle.set(fw, qw, sr)
        val on = ((intensity - 0.55) / 0.45).coerceIn(0.0, 1.0)
        val sm = on * on * (3.0 - 2.0 * on)
        whG0 = whG1
        whG1 = (WIND_WHISTLE * sm * (0.5 + 0.5 * m).coerceIn(0.0, 1.0) * sqrt(qw * sr / (PI * fw))).toFloat() * whistle.k
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        var s = noise
        val b = body
        val ba1 = b.a1
        val ba2 = b.a2
        val ba3 = b.a3
        var bi1 = b.ic1
        var bi2 = b.ic2
        var gb = bodyG0
        val sb = (bodyG1 - bodyG0) / n
        val end = pos + n
        if (whG0 != 0f || whG1 != 0f) {
            val w = whistle
            val wa1 = w.a1
            val wa2 = w.a2
            val wa3 = w.a3
            var wi1 = w.ic1
            var wi2 = w.ic2
            var gw = whG0
            val sw = (whG1 - whG0) / n
            for (i in pos until end) {
                s = s xor (s shl 13)
                s = s xor (s ushr 17)
                s = s xor (s shl 5)
                val x = (s shr 8).toFloat() * NOISE
                val b3 = x - bi2
                val b1 = ba1 * bi1 + ba2 * b3
                val b2 = bi2 + ba2 * bi1 + ba3 * b3
                bi1 = 2f * b1 - bi1
                bi2 = 2f * b2 - bi2
                val w3 = x - wi2
                val w1 = wa1 * wi1 + wa2 * w3
                val w2 = wi2 + wa2 * wi1 + wa3 * w3
                wi1 = 2f * w1 - wi1
                wi2 = 2f * w2 - wi2
                gb += sb
                gw += sw
                val o = b1 * gb + w1 * gw
                out[i] = softLimit(o)
            }
            w.ic1 = wi1
            w.ic2 = wi2
        } else {
            for (i in pos until end) {
                s = s xor (s shl 13)
                s = s xor (s ushr 17)
                s = s xor (s shl 5)
                val x = (s shr 8).toFloat() * NOISE
                val b3 = x - bi2
                val b1 = ba1 * bi1 + ba2 * b3
                val b2 = bi2 + ba2 * bi1 + ba3 * b3
                bi1 = 2f * b1 - bi1
                bi2 = 2f * b2 - bi2
                gb += sb
                val o = b1 * gb
                out[i] = softLimit(o)
            }
        }
        b.ic1 = bi1
        b.ic2 = bi2
        noise = s
    }
}

/** Una ola: subida lenta, rompiente, y espuma que se retira. Fase y periodo aleatorios. */
private class WaveTrain(private val rng: Rng, startPhase: Float) {
    private var period = 0f
    private var p = startPhase
    private var lastDt = -1f
    private var kEnv = 0.0
    private var kOpen = 0.0
    var env = 0.2
        private set
    var open = 0.2
        private set

    fun step(dt: Float, intensity: Float) {
        if (period == 0f) period = newPeriod(intensity)
        if (dt != lastDt) {
            lastDt = dt
            kEnv = 1.0 - exp(-dt / 0.12)
            kOpen = 1.0 - exp(-dt / 0.15)
        }
        p += dt / period
        if (p >= 1f) {
            p -= 1f
            period = newPeriod(intensity)
        }
        val pb = BREAK
        val tEnv: Double
        val tOpen: Double
        if (p < pb) {
            val r = (p / pb).toDouble()
            tEnv = 0.12 + 0.55 * r.pow(2.2)
            tOpen = 0.15 + 0.35 * r * r * r
        } else {
            val t = (p - pb) * period // segundos desde la rompiente
            tEnv = exp(-t / (0.22 * period).toDouble())
            tOpen = 0.2 + 0.8 * exp(-t / (0.12 * period).toDouble())
        }
        env += (tEnv - env) * kEnv
        open += (tOpen - open) * kOpen
    }

    private fun newPeriod(intensity: Float): Float = (6f + 8f * rng.nextFloat()) * (1f - 0.35f * intensity)

    companion object {
        const val BREAK = 0.45f
    }
}

private class WavesChannel(sr: Double, commonSeed: Long, ownSeed: Long, private val right: Boolean) : Channel(sr) {
    private var noise = noiseState(ownSeed)
    private val trains = arrayOf(WaveTrain(Rng(commonSeed + 1), 0f), WaveTrain(Rng(commonSeed + 2), 0.5f))
    private val pan = arrayOf(Wander(Rng(commonSeed + 3), 0.03f, 0.1f), Wander(Rng(commonSeed + 4), 0.03f, 0.1f))
    private val bedWander = Wander(Rng(ownSeed + 5), 0.05f, 0.2f)
    private val foam = arrayOf(Svf(), Svf())
    private val g0 = FloatArray(2)
    private val g1 = FloatArray(2)
    private var bedG0 = 0f
    private var bedG1 = 0f
    private var lp1 = 0f
    private var lp2 = 0f
    private val bedA = onePoleCoef(250.0, sr).toFloat()

    override fun prepare(n: Int, intensity: Float, tone: Float) {
        val dt = (n / sr).toFloat()
        val fcMax = 800.0 + 5200.0 * tone
        val level = 0.55 + 0.9 * intensity
        for (j in 0..1) {
            trains[j].step(dt, intensity)
            val fc = (fcMax * trains[j].open).coerceAtLeast(120.0)
            foam[j].set(fc, 0.7, sr)
            val th = PI / 4 + (PI / 4) * 0.5 * pan[j].advance(dt)
            val pg = if (right) sin(th) else cos(th)
            g0[j] = g1[j]
            g1[j] = (WAVES_FOAM * level * trains[j].env * pg * 1.4142 * (3000.0 / fc).pow(0.3)).toFloat()
        }
        bedG0 = bedG1
        bedG1 = (WAVES_BED * 1.5 * 10.0.pow(2.0 * bedWander.advance(dt) / 20.0)).toFloat()
    }

    override fun block(out: FloatArray, pos: Int, n: Int) {
        var s = noise
        val fa = foam[0]
        val fb = foam[1]
        val a1a = fa.a1
        val a2a = fa.a2
        val a3a = fa.a3
        val a1b = fb.a1
        val a2b = fb.a2
        val a3b = fb.a3
        var ia1 = fa.ic1
        var ia2 = fa.ic2
        var ib1 = fb.ic1
        var ib2 = fb.ic2
        var ga = g0[0]
        var gb = g0[1]
        val sa = (g1[0] - g0[0]) / n
        val sb = (g1[1] - g0[1]) / n
        var gBed = bedG0
        val sBed = (bedG1 - bedG0) / n
        val bedA = bedA
        var lp1 = lp1
        var lp2 = lp2
        val end = pos + n
        for (i in pos until end) {
            s = s xor (s shl 13)
            s = s xor (s ushr 17)
            s = s xor (s shl 5)
            val xa = (s shr 8).toFloat() * NOISE
            s = s xor (s shl 13)
            s = s xor (s ushr 17)
            s = s xor (s shl 5)
            val xb = (s shr 8).toFloat() * NOISE
            s = s xor (s shl 13)
            s = s xor (s ushr 17)
            s = s xor (s shl 5)
            val x = (s shr 8).toFloat() * NOISE
            val v3a = xa - ia2
            val v1a = a1a * ia1 + a2a * v3a
            val v2a = ia2 + a2a * ia1 + a3a * v3a
            ia1 = 2f * v1a - ia1
            ia2 = 2f * v2a - ia2
            val v3b = xb - ib2
            val v1b = a1b * ib1 + a2b * v3b
            val v2b = ib2 + a2b * ib1 + a3b * v3b
            ib1 = 2f * v1b - ib1
            ib2 = 2f * v2b - ib2
            lp1 += bedA * (x - lp1)
            lp2 += bedA * (lp1 - lp2)
            ga += sa
            gb += sb
            gBed += sBed
            val o = v2a * ga + v2b * gb + lp2 * gBed
            out[i] = softLimit(o)
        }
        fa.ic1 = ia1
        fa.ic2 = ia2
        fb.ic1 = ib1
        fb.ic2 = ib2
        this.lp1 = lp1
        this.lp2 = lp2
        noise = s
    }
}
