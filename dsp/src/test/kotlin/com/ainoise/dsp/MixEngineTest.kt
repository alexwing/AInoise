package com.ainoise.dsp

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MixEngineTest {
    private val block = 480

    private fun renderSeconds(engine: MixEngine, seconds: Double, into: FloatArray? = null, offset: Int = 0): Int {
        val frames = (seconds * SR).toInt()
        val l = FloatArray(block)
        val r = FloatArray(block)
        var done = 0
        while (done < frames) {
            val f = minOf(block, frames - done)
            engine.render(l, r, f)
            if (into != null) System.arraycopy(l, 0, into, offset + done, f)
            done += f
        }
        return frames
    }

    @Test
    fun emptyMixIsSilence() {
        val e = Dsp.createMixEngine(SR)
        e.setMix(Mix("vacía", emptyList()))
        val out = FloatArray(SR)
        renderSeconds(e, 1.0, out)
        assertTrue(out.all { it == 0f })
        assertEquals(0f, e.outputPower())
    }

    @Test
    fun twelveLayersAtFullVolumeNeverExceedOne() {
        val e = Dsp.createMixEngine(SR)
        val types = SoundType.values()
        val layers = (0 until 12).map { LayerConfig("l$it", types[it % types.size], volume = 1f, intensity = 1f, tone = 0.3f) }
        e.setMix(Mix("todo", layers, masterVolume = 1f))
        val l = FloatArray(block)
        val r = FloatArray(block)
        var peak = 0f
        repeat(10 * SR / block) {
            e.render(l, r, block)
            for (i in 0 until block) {
                assertTrue(l[i].isFinite() && r[i].isFinite())
                peak = maxOf(peak, abs(l[i]), abs(r[i]))
            }
        }
        assertTrue(peak <= 1f, "pico $peak")
        assertTrue(peak > 0.5f, "la suma debería llegar alto, pico $peak")
    }

    @Test
    fun changingTheMixDoesNotJump() {
        val e = Dsp.createMixEngine(SR)
        val base = LayerConfig("a", SoundType.PINK, volume = 0.4f)
        e.setMix(Mix("m", listOf(base)))
        val pre = FloatArray(3 * SR)
        renderSeconds(e, 1.0)
        renderSeconds(e, 3.0, pre) // tramo estable
        fun maxStep(x: FloatArray, from: Int = 1, to: Int = x.size): Float {
            var m = 0f
            for (i in from until to) m = maxOf(m, abs(x[i] - x[i - 1]))
            return m
        }
        val normalBefore = maxStep(pre)
        // cambio brusco de volumen y tono, e incorporación de una capa nueva
        e.setMix(Mix("m", listOf(base.copy(volume = 0.9f, tone = 0.9f), LayerConfig("b", SoundType.PINK, volume = 0.7f))))
        val post = FloatArray(2 * SR)
        renderSeconds(e, 2.0, post)
        val settled = FloatArray(2 * SR)
        renderSeconds(e, 1.0)
        renderSeconds(e, 2.0, settled)
        val normalAfter = maxStep(settled)
        val reference = maxOf(normalBefore, normalAfter)
        assertTrue(maxStep(post) <= reference * 1.3f, "salto ${maxStep(post)} frente a lo normal $reference")
        assertTrue(maxStep(post, 1, 480) <= reference * 1.3f, "primeras muestras tras el cambio: ${maxStep(post, 1, 480)} frente a $reference")
    }

    @Test
    fun removingALayerEndsInSilence() {
        val e = Dsp.createMixEngine(SR)
        e.setMix(Mix("m", listOf(LayerConfig("a", SoundType.PINK, volume = 0.8f), LayerConfig("b", SoundType.RAIN, volume = 0.8f))))
        renderSeconds(e, 2.0)
        e.setMix(Mix("m", emptyList()))
        renderSeconds(e, 0.5) // fundido de 300 ms
        val out = FloatArray(SR)
        renderSeconds(e, 1.0, out)
        assertTrue(out.all { it == 0f }, "no queda silencio tras el fundido")
        assertEquals(0f, out.max())
    }

    @Test
    fun mutedLayerFadesOutAndBack() {
        val e = Dsp.createMixEngine(SR)
        val layer = LayerConfig("a", SoundType.PINK, volume = 0.8f)
        e.setMix(Mix("m", listOf(layer)))
        renderSeconds(e, 1.0)
        e.setMix(Mix("m", listOf(layer.copy(muted = true))))
        renderSeconds(e, 0.5)
        val silent = FloatArray(SR / 2)
        renderSeconds(e, 0.5, silent)
        assertTrue(silent.all { it == 0f })
        e.setMix(Mix("m", listOf(layer)))
        renderSeconds(e, 0.6)
        val back = FloatArray(SR)
        renderSeconds(e, 1.0, back)
        assertTrue(rms(back) > 0.05)
    }

    @Test
    fun fadeInIsGradual() {
        val e = Dsp.createMixEngine(SR)
        e.setMix(Mix("m", listOf(LayerConfig("a", SoundType.PINK, volume = 1f)), masterVolume = 1f))
        val out = FloatArray(SR)
        renderSeconds(e, 1.0, out)
        val early = rms(out, 0, SR / 50) // primeros 20 ms
        val late = rms(out, SR / 2, SR)
        assertTrue(early < late * 0.3, "la capa nueva no entra con fundido: $early frente a $late")
    }

    @Test
    fun volumeFollowsSquaredCurve() {
        fun level(v: Float): Double {
            val e = Dsp.createMixEngine(SR)
            e.setMix(Mix("m", listOf(LayerConfig("a", SoundType.WHITE, volume = v, intensity = 0f)), masterVolume = 1f))
            renderSeconds(e, 1.0)
            val out = FloatArray(2 * SR)
            renderSeconds(e, 2.0, out)
            return rms(out)
        }
        val half = level(0.5f)
        val full = level(1f)
        assertEquals(0.25, half / full, 0.03)
    }

    @Test
    fun brownSpectrumHasMoreBass() {
        val e = Dsp.createMixEngine(SR)
        e.setMix(Mix("m", listOf(LayerConfig("a", SoundType.BROWN, volume = 1f, intensity = 0f))))
        renderSeconds(e, 3.0)
        val bands = FloatArray(16)
        e.readSpectrum(bands)
        assertTrue(bands.all { it in 0f..1f })
        val bass = bands.take(5).average()
        val treble = bands.takeLast(5).average()
        assertTrue(bass > treble + 0.1, "graves $bass frente a agudos $treble")
    }

    @Test
    fun outputPowerTracksRms() {
        val e = Dsp.createMixEngine(SR)
        e.setMix(Mix("m", listOf(LayerConfig("a", SoundType.WHITE, volume = 1f, intensity = 0f)), masterVolume = 1f))
        renderSeconds(e, 2.0)
        val p = e.outputPower().toDouble()
        assertEquals(0.04, p, 0.008)
    }
}
