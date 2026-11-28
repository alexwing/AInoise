package com.ainoise.dsp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AdaptationTest {
    private val settings = AdaptationSettings(enabled = true)

    private fun snap(db: Float, low: Float = 1f / 3, mid: Float = 1f / 3, high: Float = 1f / 3) =
        AmbientSnapshot(levelDb = db, rawLevelDb = db, lowShare = low, midShare = mid, highShare = high)

    private fun settle(db: Float, s: AdaptationSettings = settings): Float {
        val c = Dsp.createAdaptation()
        var d = 0f
        repeat(2000) { d = c.update(snap(db), 0.1f, s) }
        return d
    }

    @Test
    fun driveIsMonotonicWithLevel() {
        var prev = -1f
        for (db in -90..0 step 5) {
            val d = settle(db.toFloat())
            assertTrue(d >= prev - 1e-6f, "drive no monótono en $db dB: $d < $prev")
            assertTrue(d in 0f..1f)
            prev = d
        }
        assertEquals(0f, settle(-80f), 1e-4f)
        assertEquals(settings.sensitivity, settle(-10f), 1e-3f)
    }

    @Test
    fun attackAndReleaseAreRespected() {
        val s = settings.copy(attackSeconds = 2f, releaseSeconds = 10f, sensitivity = 1f)
        val c = Dsp.createAdaptation()
        var d = 0f
        repeat(20) { d = c.update(snap(-20f), 0.1f, s) } // 2 s = una constante de tiempo
        assertTrue(d in 0.55f..0.7f, "tras attackSeconds: $d")
        repeat(200) { d = c.update(snap(-20f), 0.1f, s) }
        assertTrue(d > 0.99f)
        val top = d
        repeat(20) { d = c.update(snap(-90f), 0.1f, s) } // 2 s bajando: mucho menos que lo que subió
        assertTrue(d > top * 0.75f, "baja demasiado deprisa: $d")
        repeat(80) { d = c.update(snap(-90f), 0.1f, s) } // 10 s en total
        assertTrue(d in 0.3f..0.45f, "tras releaseSeconds: $d")
    }

    @Test
    fun applyStaysInsideRanges() {
        val layers = SoundType.values().mapIndexed { i, t ->
            LayerConfig(
                "l$i", t, 0.5f, 0.5f, 0.5f,
                volumeRange = ParamRange(0.1f + 0.05f * i, (0.5f + 0.08f * i).coerceAtMost(1f)),
                intensityRange = ParamRange(0.05f * i, (0.4f + 0.1f * i).coerceAtMost(1f)),
                toneRange = ParamRange(0.2f, (0.2f + 0.1f * i + 0.1f).coerceAtMost(1f)),
            )
        }
        val mix = Mix("t", layers)
        for (db in listOf(-90f, -50f, -35f, -20f, 0f)) {
            for (shares in listOf(Triple(1f, 0f, 0f), Triple(0f, 1f, 0f), Triple(0f, 0f, 1f), Triple(0.3f, 0.3f, 0.4f))) {
                val c = Dsp.createAdaptation()
                repeat(500) { c.update(snap(db, shares.first, shares.second, shares.third), 0.1f, settings) }
                val out = c.apply(mix, snap(db, shares.first, shares.second, shares.third), settings)
                for ((a, b) in layers.zip(out.layers)) {
                    assertTrue(b.volume in a.volumeRange.min..a.volumeRange.max, "volumen ${b.volume}")
                    assertTrue(b.intensity in a.intensityRange.min..a.intensityRange.max, "intensidad ${b.intensity}")
                    assertTrue(b.tone in a.toneRange.min..a.toneRange.max, "tono ${b.tone}")
                }
            }
        }
    }

    @Test
    fun nonAdaptiveLayersAreUntouchedAndDisabledReturnsBase() {
        val a = LayerConfig("a", SoundType.PINK, 0.4f, 0.3f, 0.6f, adaptive = false)
        val b = LayerConfig("b", SoundType.RAIN, 0.4f, 0.3f, 0.6f)
        val mix = Mix("t", listOf(a, b))
        val c = Dsp.createAdaptation()
        repeat(500) { c.update(snap(-20f), 0.1f, settings) }
        val out = c.apply(mix, snap(-20f), settings)
        assertEquals(a, out.layers[0])
        assertTrue(out.layers[1].volume != b.volume)
        assertSame(mix, c.apply(mix, snap(-20f), settings.copy(enabled = false)))
    }

    @Test
    fun bandAffinityFavoursLayersThatMaskTheDominantBand() {
        val brown = LayerConfig("b", SoundType.BROWN)
        val rain = LayerConfig("r", SoundType.RAIN)
        val mix = Mix("t", listOf(brown, rain))
        val c = Dsp.createAdaptation()
        val lowHeavy = snap(-40f, 0.8f, 0.15f, 0.05f)
        repeat(500) { c.update(lowHeavy, 0.1f, settings) }
        val out = c.apply(mix, lowHeavy, settings)
        assertTrue(out.layers[0].volume > out.layers[1].volume)
    }
}
