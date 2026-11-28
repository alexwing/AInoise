package com.ainoise.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.ainoise.app.AInoiseApp
import com.ainoise.app.R
import com.ainoise.app.data.mixNameTexts
import com.ainoise.app.data.reservedMixNames
import com.ainoise.app.data.resolveMixName
import com.ainoise.dsp.AdaptationSettings
import com.ainoise.dsp.LayerConfig
import com.ainoise.dsp.Mix
import com.ainoise.dsp.SoundType

/** Estado de la pantalla: observa y reenvía a [com.ainoise.app.audio.NoiseController] (que vive más que la actividad). */
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val controller = (app as AInoiseApp).controller

    val isPlaying = controller.isPlaying
    val interrupted = controller.interrupted
    val baseMix = controller.baseMix
    val effectiveMix = controller.effectiveMix
    val settings = controller.settings
    val ambient = controller.ambient
    val drive = controller.drive
    val micActive = controller.micActive
    val micMessage = controller.micMessage
    val userMixes = controller.userMixes
    val error = controller.error
    val uiVisible = controller.uiVisibleFlow
    val timerMinutes = controller.timerMinutes
    val timerEndsAt = controller.timerEndsAt

    fun readSpectrum(bands: FloatArray) = controller.readSpectrum(bands)
    fun hasMicPermission() = controller.hasMicPermission()
    fun isFactoryName(name: String) = controller.isFactoryName(name)

    fun togglePlay() = controller.togglePlay()
    fun clearError() = controller.clearError()
    fun setMasterVolume(v: Float) = controller.setMasterVolume(v)
    fun addLayer(type: SoundType) = controller.addLayer(type)
    fun removeLayer(id: String) = controller.removeLayer(id)
    fun updateLayer(id: String, change: (LayerConfig) -> LayerConfig) = controller.updateLayer(id, change)
    fun loadMix(mix: Mix) = controller.loadMix(mix)

    /** Carga una mezcla vacía con nombre libre para empezar de cero en el editor. */
    fun newMix() {
        val taken = userMixes.value.map { it.name }.toSet()
        val context = getApplication<Application>()
        val name = resolveMixName(context.getString(R.string.mix_new_name), context.reservedMixNames(), taken, context.mixNameTexts())
        controller.loadMix(Mix(name, emptyList()))
    }

    fun saveCurrentAs(name: String) = controller.saveCurrentAs(name)
    fun renameUserMix(old: String, new: String) = controller.renameUserMix(old, new)
    fun deleteUserMix(name: String) = controller.deleteUserMix(name)
    fun updateSettings(change: (AdaptationSettings) -> AdaptationSettings) = controller.updateSettings(change)
    fun onMicPermissionResult() = controller.onMicPermissionResult()
    fun setSleepTimer(minutes: Int) = controller.setSleepTimer(minutes)
}
