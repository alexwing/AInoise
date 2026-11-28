package com.ainoise.app.ui

import com.ainoise.dsp.LayerConfig
import com.ainoise.dsp.Mix
import com.ainoise.dsp.Presets
import com.ainoise.dsp.SoundType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixLogicTest {
    private fun layer(type: SoundType, volume: Float, muted: Boolean = false) =
        LayerConfig(id = type.name + volume, type = type, volume = volume, muted = muted)

    private fun mix(vararg layers: LayerConfig, name: String = "m") = Mix(name, layers.toList())

    // Textos de prueba ya resueltos: la lógica pura no usa Context.
    private val labels = mapOf(SoundType.RAIN to "Lluvia", SoundType.BROWN to "Ruido marrón")
    private fun summary(m: Mix) = mixSoundsSummary(m, "Mezcla vacía") { labels[it] ?: it.name }

    private fun channel(color: Int, shift: Int) = color shr shift and 0xFF

    @Test
    fun singleLayerTakesItsColor() {
        assertEquals(soundColor(SoundType.RAIN), blendMixColor(mix(layer(SoundType.RAIN, 0.6f))))
    }

    @Test
    fun blendIsWeightedByVolume() {
        val rain = soundColor(SoundType.RAIN)
        val brown = soundColor(SoundType.BROWN)
        val c = blendMixColor(mix(layer(SoundType.RAIN, 0.75f), layer(SoundType.BROWN, 0.25f)))
        val expectedR = (channel(rain, 16) * 0.75 + channel(brown, 16) * 0.25).toInt()
        assertTrue(Math.abs(channel(c, 16) - expectedR) <= 1)
        assertEquals(0xFF, c ushr 24)
    }

    @Test
    fun mutedLayersDoNotCountUnlessAllAre() {
        val m = mix(layer(SoundType.RAIN, 0.5f), layer(SoundType.BROWN, 0.5f, muted = true))
        assertEquals(soundColor(SoundType.RAIN), blendMixColor(m))
        assertEquals(SoundType.RAIN, dominantType(m))
        val allMuted = mix(layer(SoundType.RAIN, 0.5f, muted = true))
        assertEquals(soundColor(SoundType.RAIN), blendMixColor(allMuted))
    }

    @Test
    fun zeroVolumesBlendEvenly() {
        val c = blendMixColor(mix(layer(SoundType.RAIN, 0f), layer(SoundType.BROWN, 0f)))
        val expected = (channel(soundColor(SoundType.RAIN), 0) + channel(soundColor(SoundType.BROWN), 0)) / 2
        assertTrue(Math.abs(channel(c, 0) - expected) <= 1)
    }

    @Test
    fun emptyMixHasNeutralColorAndNoDominant() {
        assertEquals(EMPTY_MIX_COLOR, blendMixColor(mix()))
        assertNull(dominantType(mix()))
        assertEquals("Mezcla vacía", summary(mix()))
    }

    @Test
    fun dominantIsLoudestLayer() {
        assertEquals(SoundType.BROWN, dominantType(mix(layer(SoundType.RAIN, 0.2f), layer(SoundType.BROWN, 0.7f))))
    }

    @Test
    fun summaryListsDistinctTypesLoudestFirst() {
        val m = mix(layer(SoundType.BROWN, 0.2f), layer(SoundType.RAIN, 0.7f))
        assertEquals("Lluvia · Ruido marrón", summary(m))
        val dup = Mix("d", listOf(layer(SoundType.RAIN, 0.4f), layer(SoundType.RAIN, 0.5f).copy(id = "x")))
        assertEquals("Lluvia", summary(dup))
    }

    @Test
    fun everyFactoryMixSummaryIsNonEmpty() {
        Presets.all.forEach { assertTrue(it.name, summary(it).isNotBlank()) }
    }

    @Test
    fun textIsReadableOverEverySoundAndFactoryMix() {
        val lighter = { c: Int -> shiftColor(c, 0xFFFFFFFF.toInt(), 0.12f) } // la parte más clara del degradado de la tarjeta
        val colors = SoundType.entries.map { soundColor(it) } + Presets.all.map { blendMixColor(it) }
        colors.forEach { c ->
            val ratio = contrastRatio(CARD_TEXT_COLOR, underScrim(lighter(c)))
            assertTrue("contraste $ratio sobre ${c.toString(16)}", ratio >= 4.5)
        }
    }

    @Test
    fun contrastRatioBasics() {
        assertEquals(21.0, contrastRatio(0xFFFFFFFF.toInt(), 0xFF000000.toInt()), 0.01)
        assertEquals(1.0, contrastRatio(0xFF123456.toInt(), 0xFF123456.toInt()), 0.0001)
    }

    @Test
    fun statusDistinguishesSavedModifiedAndUnsaved() {
        val factory = Presets.all
        val user = listOf(mix(layer(SoundType.WIND, 0.5f), name = "Mía"))

        val clean = mixStatus(factory[0], user, factory)
        assertFalse(clean.dirty)
        assertFalse(clean.isUser)

        val factoryEdited = mixStatus(factory[0].copy(masterVolume = 0.1f), user, factory)
        assertTrue(factoryEdited.modified)
        assertFalse(factoryEdited.isUser)

        val userClean = mixStatus(user[0], user, factory)
        assertFalse(userClean.dirty)
        assertTrue(userClean.isUser)

        val userEdited = mixStatus(user[0].copy(masterVolume = 0.1f), user, factory)
        assertTrue(userEdited.modified)
        assertTrue(userEdited.isUser)

        val fresh = mixStatus(Mix("Nueva", emptyList()), user, factory)
        assertTrue(fresh.unsaved)
        assertTrue(fresh.dirty)
        assertFalse(fresh.modified)
    }
}
