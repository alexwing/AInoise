package com.ainoise.dsp

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Lazo cerrado completo: mezclador real -> micrófono simulado (√k · salida retardada 200 ms +
 * ambiente) -> analizador -> adaptación -> setMix. k es el acoplamiento en potencia altavoz->micro.
 */
class FeedbackTest {
    private class Trace(val t: DoubleArray, val drive: FloatArray, val level: FloatArray, val raw: FloatArray, val ambientDb: DoubleArray)

    private fun simulate(
        seconds: Int,
        k: Double,
        ambientDb: (Double) -> Double,
        base: Mix,
        settings: AdaptationSettings = AdaptationSettings(enabled = true),
        seed: Long = 42L,
    ): Trace {
        val engine = Dsp.createMixEngine(SR, seed)
        val analyzer = Dsp.createAnalyzer(SR)
        val adaptation = Dsp.createAdaptation()
        val rng = Rng(seed * 31 + 7)
        val block = 480 // 10 ms
        val delay = (0.2 * SR).toInt()
        val hist = FloatArray(delay + block) // mono (potencia conservada) de la salida
        var hp = 0
        val l = FloatArray(block)
        val r = FloatArray(block)
        val mic = FloatArray(block)
        val sqrtK = sqrt(k).toFloat()
        engine.setMix(adaptation.apply(base, AmbientSnapshot(), settings))
        val steps = seconds * 100
        val t = DoubleArray(steps / 10)
        val drive = FloatArray(steps / 10)
        val level = FloatArray(steps / 10)
        val raw = FloatArray(steps / 10)
        val amb = DoubleArray(steps / 10)
        for (step in 0 until steps) {
            val time = step * 0.01
            engine.render(l, r, block)
            val power = engine.outputPower()
            val ambAmp = 10.0.pow(ambientDb(time) / 20.0).toFloat() * 1.7320508f
            for (i in 0 until block) {
                // salida retardada 200 ms: leemos la posición escrita hace `delay` muestras
                val old = hist[(hp + i) % hist.size] // el anillo mide delay+block: lo que hay ahí tiene `delay` muestras
                mic[i] = sqrtK * old + ambAmp * rng.nextSigned()
            }
            for (i in 0 until block) hist[(hp + i) % hist.size] = (l[i] + r[i]) * 0.70710678f
            hp = (hp + block) % hist.size
            analyzer.process(mic, block, power)
            if (step % 10 == 9) {
                val snap = analyzer.snapshot()
                val d = adaptation.update(snap, 0.1f, settings)
                engine.setMix(adaptation.apply(base, snap, settings))
                val idx = step / 10
                t[idx] = time
                drive[idx] = d
                level[idx] = snap.levelDb
                raw[idx] = snap.rawLevelDb
                amb[idx] = ambientDb(time)
            }
        }
        return Trace(t, drive, level, raw, amb)
    }

    private val masking = Presets.all.first { it.name == "Enmascarar voces" }
    private val shore = Presets.all.first { it.name == "Orilla del mar" }

    private fun dump(name: String, tr: Trace, every: Int = 50) {
        val sb = StringBuilder()
        for (i in tr.t.indices step every) {
            sb.append("%6.1f s  ambiente %6.1f  level %6.1f  raw %6.1f  drive %.3f\n".format(tr.t[i], tr.ambientDb[i], tr.level[i], tr.raw[i], tr.drive[i]))
        }
        java.io.File("build/feedback_$name.txt").apply { parentFile.mkdirs(); writeText(sb.toString()) }
    }

    @Test
    fun silentRoomWithStrongCouplingDoesNotScale() {
        // salida llegando al micro a -10 dB de su nivel (k = 0.1), ambiente casi mudo
        for (mix in listOf(masking, shore)) {
            for (k in listOf(0.1, 0.3)) for (seed in listOf(42L, 7L)) {
            val tr = simulate(150, k, { -85.0 }, mix, seed = seed)
            dump("silencio_${mix.name.take(5)}_${k}_$seed", tr)
            val max = tr.drive.max()
            assertTrue(max < 0.2f, "${mix.name}: drive máximo $max con ambiente mudo y k=$k seed=$seed")
            }
        }
    }

    @Test
    fun ambientStepRaisesAndReleasesDrive() {
        val s = AdaptationSettings(enabled = true)
        for (k in listOf(0.01, 0.1)) {
            val tr = simulate(180, k, { t -> if (t in 50.0..110.0) -25.0 else -60.0 }, masking, s)
            dump("escalon_k$k", tr)
            val before = tr.drive.filterIndexed { i, _ -> tr.t[i] in 30.0..50.0 }.max()
            val during = tr.drive.filterIndexed { i, _ -> tr.t[i] in 95.0..110.0 }.average()
            val after = tr.drive.filterIndexed { i, _ -> tr.t[i] in 165.0..180.0 }.average()
            assertTrue(before < 0.2f, "k=$k: drive antes del escalón $before")
            assertTrue(during > 0.6 * s.sensitivity, "k=$k: drive con ambiente fuerte $during")
            assertTrue(after < 0.3, "k=$k: el drive no vuelve a bajar: $after")
        }
    }

    @Test
    fun withoutCouplingLevelFollowsAmbient() {
        val amb = { t: Double -> if (t < 60.0) -50.0 else -35.0 }
        val tr = simulate(150, 0.0, amb, masking)
        dump("k0", tr)
        for (i in tr.t.indices) {
            val t = tr.t[i]
            val settled = (t in 30.0..60.0) || t >= 90.0
            if (settled) {
                assertTrue(abs(tr.level[i] - tr.ambientDb[i]) <= 3f, "t=$t: levelDb ${tr.level[i]} frente a ambiente ${tr.ambientDb[i]}")
            }
        }
    }
}
