package com.ainoise.app.data

import android.content.Context
import androidx.annotation.StringRes
import com.ainoise.app.R
import com.ainoise.dsp.Presets
import com.ainoise.dsp.SoundType

// `:dsp` no puede usar recursos Android: `SoundType.label` y los nombres de `Presets.all` se quedan allí como claves
// estables (las mezclas guardadas y la selección persistida las usan) y aquí se les busca el texto visible.

/** Texto visible de cada tipo de sonido. */
@StringRes
fun soundTypeLabelRes(type: SoundType): Int = when (type) {
    SoundType.WHITE -> R.string.sound_white
    SoundType.PINK -> R.string.sound_pink
    SoundType.BROWN -> R.string.sound_brown
    SoundType.RAIN -> R.string.sound_rain
    SoundType.WIND -> R.string.sound_wind
    SoundType.WAVES -> R.string.sound_waves
    SoundType.UNDERWATER -> R.string.sound_underwater
    SoundType.CITY -> R.string.sound_city
    SoundType.CARS -> R.string.sound_cars
    SoundType.CROWD -> R.string.sound_crowd
    SoundType.FOOTSTEPS -> R.string.sound_footsteps
    SoundType.ENGINE -> R.string.sound_engine
    SoundType.BRIDGE -> R.string.sound_bridge
    SoundType.CRICKETS -> R.string.sound_crickets
    SoundType.BIRDS -> R.string.sound_birds
    SoundType.FROGS -> R.string.sound_frogs
    SoundType.BOWLS -> R.string.sound_bowls
    SoundType.CHIMES -> R.string.sound_chimes
    SoundType.PAD -> R.string.sound_pad
}

/** Texto visible de una mezcla de fábrica a partir de su nombre-clave (`Mix.name` en [Presets.all]); null si no es de fábrica. */
@StringRes
fun factoryMixNameRes(key: String): Int? = when (key) {
    "Lluvia suave" -> R.string.preset_light_rain
    "Lluvia intensa" -> R.string.preset_heavy_rain
    "Orilla del mar" -> R.string.preset_seashore
    "Viento" -> R.string.preset_wind
    "Costa con viento" -> R.string.preset_windy_coast
    "Marrón profundo" -> R.string.preset_deep_brown
    "Rosa para dormir" -> R.string.preset_pink_sleep
    "Enmascarar voces" -> R.string.preset_mask_voices
    "Bajo el agua" -> R.string.preset_underwater
    "Arrecife tranquilo" -> R.string.preset_calm_reef
    "Ciudad lejana" -> R.string.preset_distant_city
    "Lluvia en la ciudad" -> R.string.preset_rain_city
    "Noche de verano" -> R.string.preset_summer_night
    "Amanecer en el bosque" -> R.string.preset_forest_dawn
    "Cuencos" -> R.string.preset_bowls
    "Jardín zen" -> R.string.preset_zen_garden
    "Deriva" -> R.string.preset_drift
    "Ciudad de noche" -> R.string.preset_night_city
    "Plaza con gente" -> R.string.preset_busy_square
    "Puente de mando" -> R.string.preset_starship_bridge
    "Sala de máquinas" -> R.string.preset_engine_room
    else -> null
}

fun Context.soundTypeLabel(type: SoundType): String = getString(soundTypeLabelRes(type))

/** Nombre que se muestra de una mezcla: el localizado si es de fábrica; si es del usuario, el que le puso. */
fun Context.mixDisplayName(name: String): String = factoryMixNameRes(name)?.let(::getString) ?: name

/** Nombres que una mezcla propia no puede usar: las claves de fábrica y su texto en el idioma actual (para no ver dos iguales). */
fun Context.reservedMixNames(): Set<String> =
    Presets.all.flatMapTo(HashSet()) { listOf(it.name, mixDisplayName(it.name)) }

/** Textos que necesita [resolveMixName] para proponer nombres. */
fun Context.mixNameTexts() = MixNameTexts(
    fallback = getString(R.string.mix_default_name),
    withFactorySuffix = { getString(R.string.mix_name_factory_conflict, it) },
)
