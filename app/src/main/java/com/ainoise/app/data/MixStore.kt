package com.ainoise.app.data

import android.util.Log
import com.ainoise.dsp.AdaptationSettings
import com.ainoise.dsp.Mix
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Persistencia en JSON dentro de `filesDir`: última mezcla, mezclas del usuario y ajustes. */
class MixStore(private val dir: File) {
    private val lastFile get() = File(dir, "last_mix.json")
    private val userFile get() = File(dir, "user_mixes.json")
    private val settingsFile get() = File(dir, "settings.json")

    fun loadLastMix(): Mix? = read(lastFile)?.let { runCatching { MixJson.mixFromJson(JSONObject(it)) }.getOrNull() }

    fun saveLastMix(mix: Mix) = write(lastFile, MixJson.toJson(mix).toString())

    fun loadUserMixes(): List<Mix> =
        read(userFile)?.let { runCatching { MixJson.mixesFromJson(JSONArray(it)) }.getOrNull() } ?: emptyList()

    fun saveUserMixes(mixes: List<Mix>) = write(userFile, MixJson.toJson(mixes).toString())

    fun loadSettings(): AdaptationSettings =
        read(settingsFile)?.let { runCatching { MixJson.settingsFromJson(JSONObject(it)) }.getOrNull() }
            ?: AdaptationSettings()

    fun saveSettings(settings: AdaptationSettings) = write(settingsFile, MixJson.toJson(settings).toString())

    private fun read(file: File): String? =
        try {
            if (file.exists()) file.readText() else null
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo leer ${file.name}", e)
            null
        }

    /** Escribe a un temporal y renombra, para no dejar un fichero a medias si el proceso muere. */
    private fun write(file: File, text: String) {
        try {
            val tmp = File(dir, file.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo guardar ${file.name}", e)
        }
    }

    private companion object {
        const val TAG = "MixStore"
    }
}
