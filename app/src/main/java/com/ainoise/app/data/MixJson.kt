package com.ainoise.app.data

import com.ainoise.dsp.AdaptationSettings
import com.ainoise.dsp.LayerConfig
import com.ainoise.dsp.Mix
import com.ainoise.dsp.ParamRange
import com.ainoise.dsp.SoundType
import org.json.JSONArray
import org.json.JSONObject

/** Serialización JSON (org.json) de mezclas y ajustes. Tolerante: lo que falte o sea inválido toma el valor por defecto. */
object MixJson {
    fun toJson(range: ParamRange): JSONObject =
        JSONObject().put("min", range.min.toDouble()).put("max", range.max.toDouble())

    fun toJson(layer: LayerConfig): JSONObject = JSONObject()
        .put("id", layer.id)
        .put("type", layer.type.name)
        .put("volume", layer.volume.toDouble())
        .put("intensity", layer.intensity.toDouble())
        .put("tone", layer.tone.toDouble())
        .put("volumeRange", toJson(layer.volumeRange))
        .put("intensityRange", toJson(layer.intensityRange))
        .put("toneRange", toJson(layer.toneRange))
        .put("adaptive", layer.adaptive)
        .put("muted", layer.muted)

    fun toJson(mix: Mix): JSONObject = JSONObject()
        .put("name", mix.name)
        .put("masterVolume", mix.masterVolume.toDouble())
        .put("layers", JSONArray().also { arr -> mix.layers.forEach { arr.put(toJson(it)) } })

    fun toJson(mixes: List<Mix>): JSONArray = JSONArray().also { arr -> mixes.forEach { arr.put(toJson(it)) } }

    fun toJson(s: AdaptationSettings): JSONObject = JSONObject()
        .put("enabled", s.enabled)
        .put("sensitivity", s.sensitivity.toDouble())
        .put("quietDb", s.quietDb.toDouble())
        .put("loudDb", s.loudDb.toDouble())
        .put("attackSeconds", s.attackSeconds.toDouble())
        .put("releaseSeconds", s.releaseSeconds.toDouble())

    fun rangeFromJson(o: JSONObject?, default: ParamRange): ParamRange {
        if (o == null) return default
        val a = o.optDouble("min", default.min.toDouble()).toFloat().coerceIn(0f, 1f)
        val b = o.optDouble("max", default.max.toDouble()).toFloat().coerceIn(0f, 1f)
        return ParamRange(minOf(a, b), maxOf(a, b))
    }

    /** null si la capa no tiene id o su tipo ya no existe. */
    fun layerFromJson(o: JSONObject): LayerConfig? {
        val id = o.optString("id", "").ifEmpty { return null }
        val type = SoundType.entries.firstOrNull { it.name == o.optString("type") } ?: return null
        val d = LayerConfig(id, type)
        return LayerConfig(
            id = id,
            type = type,
            volume = o.optDouble("volume", d.volume.toDouble()).toFloat().coerceIn(0f, 1f),
            intensity = o.optDouble("intensity", d.intensity.toDouble()).toFloat().coerceIn(0f, 1f),
            tone = o.optDouble("tone", d.tone.toDouble()).toFloat().coerceIn(0f, 1f),
            volumeRange = rangeFromJson(o.optJSONObject("volumeRange"), d.volumeRange),
            intensityRange = rangeFromJson(o.optJSONObject("intensityRange"), d.intensityRange),
            toneRange = rangeFromJson(o.optJSONObject("toneRange"), d.toneRange),
            adaptive = o.optBoolean("adaptive", d.adaptive),
            muted = o.optBoolean("muted", d.muted),
        )
    }

    fun mixFromJson(o: JSONObject): Mix {
        val arr = o.optJSONArray("layers")
        val layers = buildList {
            if (arr != null) for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { layerFromJson(it) }?.let(::add)
        }
        return Mix(
            name = o.optString("name", "Mezcla"),
            layers = layers,
            masterVolume = o.optDouble("masterVolume", 0.8).toFloat().coerceIn(0f, 1f),
        )
    }

    fun mixesFromJson(arr: JSONArray): List<Mix> =
        buildList { for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { add(mixFromJson(it)) } }

    fun settingsFromJson(o: JSONObject): AdaptationSettings {
        val d = AdaptationSettings()
        return AdaptationSettings(
            enabled = o.optBoolean("enabled", d.enabled),
            sensitivity = o.optDouble("sensitivity", d.sensitivity.toDouble()).toFloat().coerceIn(0f, 1f),
            quietDb = o.optDouble("quietDb", d.quietDb.toDouble()).toFloat(),
            loudDb = o.optDouble("loudDb", d.loudDb.toDouble()).toFloat(),
            attackSeconds = o.optDouble("attackSeconds", d.attackSeconds.toDouble()).toFloat(),
            releaseSeconds = o.optDouble("releaseSeconds", d.releaseSeconds.toDouble()).toFloat(),
        )
    }
}
