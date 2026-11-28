package com.ainoise.app.data

import com.ainoise.dsp.AdaptationSettings
import com.ainoise.dsp.LayerConfig
import com.ainoise.dsp.Mix
import com.ainoise.dsp.ParamRange
import com.ainoise.dsp.Presets
import com.ainoise.dsp.SoundType
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class MixJsonTest {
    private fun roundTrip(mix: Mix) = MixJson.mixFromJson(JSONObject(MixJson.toJson(mix).toString()))

    @Test
    fun mixRoundTripKeepsEveryProperty() {
        val mix = Mix(
            name = "Mi mezcla ñandú",
            masterVolume = 0.37f,
            layers = listOf(
                LayerConfig(
                    id = "a1",
                    type = SoundType.RAIN,
                    volume = 0.123f,
                    intensity = 0.456f,
                    tone = 0.789f,
                    volumeRange = ParamRange(0.11f, 0.22f),
                    intensityRange = ParamRange(0.33f, 0.44f),
                    toneRange = ParamRange(0.55f, 0.66f),
                    adaptive = false,
                    muted = true,
                ),
                LayerConfig(id = "b2", type = SoundType.WAVES, volumeRange = ParamRange(0f, 1f)),
            ),
        )
        assertEquals(mix, roundTrip(mix))
    }

    @Test
    fun everySoundTypeSurvives() {
        val mix = Mix("todos", SoundType.entries.mapIndexed { i, t -> LayerConfig("l$i", t) })
        assertEquals(mix, roundTrip(mix))
    }

    @Test
    fun factoryPresetsRoundTrip() {
        Presets.all.forEach { assertEquals(it, roundTrip(it)) }
    }

    @Test
    fun emptyMixRoundTrip() {
        val mix = Mix("vacía", emptyList(), masterVolume = 0f)
        assertEquals(mix, roundTrip(mix))
    }

    @Test
    fun mixListRoundTrip() {
        val list = listOf(Presets.all[0].copy(name = "uno"), Presets.all[1].copy(name = "dos"))
        val back = MixJson.mixesFromJson(JSONArray(MixJson.toJson(list).toString()))
        assertEquals(list, back)
    }

    @Test
    fun settingsRoundTripKeepsEveryProperty() {
        val s = AdaptationSettings(
            enabled = true,
            sensitivity = 0.35f,
            quietDb = -61.5f,
            loudDb = -18.25f,
            attackSeconds = 1.7f,
            releaseSeconds = 42f,
        )
        assertEquals(s, MixJson.settingsFromJson(JSONObject(MixJson.toJson(s).toString())))
    }

    @Test
    fun defaultSettingsRoundTrip() {
        val s = AdaptationSettings()
        assertEquals(s, MixJson.settingsFromJson(JSONObject(MixJson.toJson(s).toString())))
    }

    @Test
    fun missingFieldsFallBackToDefaultsAndBadLayersAreSkipped() {
        val json = JSONObject(
            """{"name":"x","layers":[{"id":"ok","type":"PINK"},{"id":"bad","type":"NOPE"},{"type":"RAIN"}]}""",
        )
        val mix = MixJson.mixFromJson(json)
        assertEquals(listOf(LayerConfig("ok", SoundType.PINK)), mix.layers)
        assertEquals(0.8f, mix.masterVolume)
    }

    @Test
    fun invertedRangeIsReordered() {
        val json = JSONObject("""{"id":"r","type":"WIND","volumeRange":{"min":0.9,"max":0.2}}""")
        assertEquals(ParamRange(0.2f, 0.9f), MixJson.layerFromJson(json)!!.volumeRange)
    }

    @Test
    fun storeSavesAndRestoresFromDisk() {
        val dir = Files.createTempDirectory("ainoise-store").toFile()
        try {
            val store = MixStore(dir)
            assertEquals(null, store.loadLastMix())
            assertEquals(AdaptationSettings(), store.loadSettings())
            assertTrue(store.loadUserMixes().isEmpty())

            val mix = Presets.all[2].copy(name = "guardada")
            val settings = AdaptationSettings(enabled = true, sensitivity = 0.2f)
            store.saveLastMix(mix)
            store.saveSettings(settings)
            store.saveUserMixes(listOf(mix))

            val again = MixStore(dir)
            assertEquals(mix, again.loadLastMix())
            assertEquals(settings, again.loadSettings())
            assertEquals(listOf(mix), again.loadUserMixes())
        } finally {
            dir.deleteRecursively()
        }
    }
}
