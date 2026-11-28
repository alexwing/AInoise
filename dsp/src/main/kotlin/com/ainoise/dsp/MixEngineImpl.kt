package com.ainoise.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

private const val MAX_LAYERS = 12
private const val MAX_SLOTS = 24 // capas activas + capas que aún salen con fundido
private const val BLOCK = 64
private const val RING = 2048
private const val PARAM_SECONDS = 0.05f
private const val FADE_SECONDS = 0.3f
private const val POWER_SECONDS = 0.3f
private const val SNAP = 1e-6f // distancia a la que el suavizado se pega al objetivo

/**
 * Mezclador. setMix (cualquier hilo) crea los generadores y publica una instantánea inmutable en un
 * campo volátil; render (hilo de audio) la reconcilia con sus ranuras preasignadas sin reservar
 * memoria ni tomar locks. Una ranura se empareja por identidad del generador: mismo id y mismo
 * tipo reutilizan el generador, así que cambiar un parámetro no reinicia el sonido.
 */
internal class MixEngineImpl(override val sampleRate: Int, private val seed: Long) : MixEngine {
    private class Spec(
        val gen: SoundGenerator,
        val volume: Float,
        val intensity: Float,
        val tone: Float,
        val muted: Boolean,
    )

    private class Snapshot(val specs: Array<Spec>, val master: Float)

    private class Slot {
        var gen: SoundGenerator? = null
        var fadeOn = false
        var fade = 0f
        var gain = 0f
        var targetGain = 0f
        var intensity = 0f
        var tone = 0f
        var targetIntensity = 0f
        var targetTone = 0f
        val bufL = FloatArray(BLOCK)
        val bufR = FloatArray(BLOCK)
        var seen = false
        var k0 = 0f // ganancia total (capa x fundido) al empezar el bloque
        var kStep = 0f // y lo que sube por muestra
    }

    // lado setMix
    private val setLock = Any()
    private val known = HashMap<String, Pair<SoundType, SoundGenerator>>()
    private var created = 0L

    @Volatile
    private var published: Snapshot? = null

    // lado audio
    private var applied: Snapshot? = null
    private val slots = Array(MAX_SLOTS) { Slot() }
    private val live = Array(MAX_SLOTS) { slots[it] } // capas que suenan en el bloque en curso
    private var used = 0 // las ranuras a partir de aquí nunca se han ocupado: el bucle de bloque no las mira
    private val paramCoefBlock = 1f - exp(-BLOCK / (PARAM_SECONDS * sampleRate))
    private val powerCoefBlock = 1f - exp(-BLOCK / (POWER_SECONDS * sampleRate))

    @Volatile
    private var power = 0f
    private val ringL = FloatArray(RING)
    private val ringR = FloatArray(RING)

    @Volatile
    private var ringPos = 0

    override fun setMix(mix: Mix) {
        synchronized(setLock) {
            val specs = ArrayList<Spec>(MAX_LAYERS)
            val keep = HashMap<String, Pair<SoundType, SoundGenerator>>()
            for (layer in mix.layers) {
                if (specs.size >= MAX_LAYERS || keep.containsKey(layer.id)) continue
                val old = known[layer.id]
                val pair = if (old != null && old.first == layer.type) old else {
                    Pair(layer.type, Dsp.createGenerator(layer.type, sampleRate, seed + 0x9E3779B97F4A7C15uL.toLong() * (++created)))
                }
                keep[layer.id] = pair
                specs.add(
                    Spec(
                        pair.second,
                        layer.volume.coerceIn(0f, 1f),
                        layer.intensity.coerceIn(0f, 1f),
                        layer.tone.coerceIn(0f, 1f),
                        layer.muted,
                    ),
                )
            }
            known.clear()
            known.putAll(keep)
            published = Snapshot(specs.toTypedArray(), mix.masterVolume.coerceIn(0f, 1f))
        }
    }

    private fun reconcile(snap: Snapshot) {
        for (s in slots) s.seen = false
        for (spec in snap.specs) {
            var slot: Slot? = null
            for (s in slots) if (s.gen === spec.gen) { slot = s; break }
            if (slot == null) {
                for (j in slots.indices) if (slots[j].gen == null) { slot = slots[j]; if (j >= used) used = j + 1; break }
                if (slot == null) continue
                slot.gen = spec.gen
                slot.fade = 0f // entra con fundido
                slot.gain = spec.volume * spec.volume * snap.master
                slot.intensity = spec.intensity
                slot.tone = spec.tone
            }
            slot.seen = true
            slot.fadeOn = !spec.muted
            slot.targetGain = spec.volume * spec.volume * snap.master
            slot.targetIntensity = spec.intensity
            slot.targetTone = spec.tone
        }
        for (s in slots) if (s.gen != null && !s.seen) s.fadeOn = false
    }

    override fun render(left: FloatArray, right: FloatArray, frames: Int) {
        val snap = published
        if (snap !== applied && snap != null) {
            reconcile(snap)
            applied = snap
        }
        var pos = 0
        while (pos < frames) {
            val n = min(BLOCK, frames - pos)
            mixBlock(left, right, pos, n)
            pos += n
        }
    }

    private fun mixBlock(left: FloatArray, right: FloatArray, pos: Int, n: Int) {
        val end = pos + n
        val a = if (n == BLOCK) paramCoefBlock else 1f - exp(-n / (PARAM_SECONDS * sampleRate))
        val fadeStep = n / (FADE_SECONDS * sampleRate)
        // 1) actualiza y sintetiza las capas que suenan; live guarda cuáles
        var nLive = 0
        for (si in 0 until used) {
            val s = slots[si]
            val gen = s.gen ?: continue
            if (!s.fadeOn && s.fade <= 0f) {
                if (!s.seen) s.gen = null // ya salió del todo: libera la ranura
                continue
            }
            val f0 = s.fade
            s.fade = if (s.fadeOn) min(1f, f0 + fadeStep) else maxOf(0f, f0 - fadeStep)
            val g0 = s.gain
            s.gain = approach(g0, s.targetGain, a)
            s.intensity = approach(s.intensity, s.targetIntensity, a)
            s.tone = approach(s.tone, s.targetTone, a)
            if (g0 == 0f && s.gain == 0f) continue // volumen cero: no se oye, no se sintetiza
            gen.render(s.bufL, s.bufR, n, s.intensity, s.tone)
            // rampa lineal de la ganancia total (capa x fundido) a lo largo del bloque
            s.k0 = g0 * f0
            s.kStep = (s.gain * s.fade - s.k0) / n
            live[nLive++] = s
        }
        // 2) acumula todas menos la última; la última se funde con el limitador, la potencia y el anillo
        for (j in 0 until nLive - 1) {
            val s = live[j]
            val bl = s.bufL
            val br = s.bufR
            var k = s.k0
            val kStep = s.kStep
            if (j == 0) {
                for (i in 0 until n) {
                    k += kStep
                    left[pos + i] = bl[i] * k
                    right[pos + i] = br[i] * k
                }
            } else {
                for (i in 0 until n) {
                    k += kStep
                    left[pos + i] += bl[i] * k
                    right[pos + i] += br[i] * k
                }
            }
        }
        var sumSq = 0f
        if (nLive == 0) {
            left.fill(0f, pos, end)
            right.fill(0f, pos, end)
        } else {
            val s = live[nLive - 1]
            val bl = s.bufL
            val br = s.bufR
            var k = s.k0
            val kStep = s.kStep
            val acc = nLive > 1
            for (j in 0 until n) {
                k += kStep
                val i = pos + j
                var l = bl[j] * k
                var r = br[j] * k
                if (acc) {
                    l += left[i]
                    r += right[i]
                }
                l = softLimit(l)
                r = softLimit(r)
                left[i] = l
                right[i] = r
                sumSq += l * l + r * r
            }
        }
        // anillo del espectro: copia en bloque de la salida (la mezcla a mono la hace readSpectrum, en el hilo de UI)
        val wp = ringPos
        val w0 = wp and (RING - 1)
        val first = min(n, RING - w0)
        System.arraycopy(left, pos, ringL, w0, first)
        System.arraycopy(right, pos, ringR, w0, first)
        if (first < n) {
            System.arraycopy(left, pos + first, ringL, 0, n - first)
            System.arraycopy(right, pos + first, ringR, 0, n - first)
        }
        ringPos = wp + n
        val c = if (n == BLOCK) powerCoefBlock else 1f - exp(-n / (POWER_SECONDS * sampleRate))
        var p = power + (0.5f * sumSq / n - power) * c
        if (p < 1e-20f) p = 0f // sin subnormales cuando todo calla
        power = p
    }

    /** Un paso del suavizado hacia target; si ya está a menos de SNAP se pega (evita colas subnormales). */
    private fun approach(cur: Float, target: Float, a: Float): Float {
        val d = target - cur
        return if (d < SNAP && d > -SNAP) target else cur + d * a
    }

    override fun outputPower(): Float = power

    // --- espectro (hilo de UI) ---
    private val fft = Fft(RING)
    private val re = DoubleArray(RING)
    private val im = DoubleArray(RING)
    private val hann = DoubleArray(RING) { 0.5 - 0.5 * cos(2.0 * PI * it / RING) }
    private val specLock = Any()

    override fun readSpectrum(bands: FloatArray) {
        val nb = bands.size
        if (nb == 0) return
        synchronized(specLock) {
            val end = ringPos
            for (i in 0 until RING) {
                val j = (end - RING + i) and (RING - 1)
                re[i] = 0.5f * (ringL[j] + ringR[j]) * hann[i]
                im[i] = 0.0
            }
            fft.transform(re, im)
            val half = RING / 2
            val binHz = sampleRate.toDouble() / RING
            val norm = (RING / 4.0) * (RING / 4.0)
            fun power(j: Int): Double = (re[j] * re[j] + im[j] * im[j]) / norm
            val ratio = (16000.0 / 40.0)
            for (b in 0 until nb) {
                val lo = 40.0 * ratio.pow(b.toDouble() / nb)
                val hi = 40.0 * ratio.pow((b + 1.0) / nb)
                val j0 = Math.ceil(lo / binHz).toInt().coerceAtLeast(1)
                val j1 = Math.ceil(hi / binHz).toInt().coerceAtMost(half)
                val p: Double = if (j1 > j0) {
                    var s = 0.0
                    for (j in j0 until j1) s += power(j)
                    s / (j1 - j0)
                } else {
                    // banda más estrecha que un bin: interpola en la frecuencia central
                    val x = sqrt(lo * hi) / binHz
                    val j = x.toInt().coerceIn(1, half - 1)
                    val t = x - j
                    power(j) * (1 - t) + power(j + 1) * t
                }
                val db = 10.0 * log10(p + 1e-12)
                bands[b] = ((db + 80.0) / 80.0).coerceIn(0.0, 1.0).toFloat()
            }
        }
    }
}
