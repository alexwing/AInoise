package com.ainoise.app.ui

import com.ainoise.dsp.LayerConfig
import com.ainoise.dsp.Mix
import com.ainoise.dsp.SoundType
import kotlin.math.roundToInt

// Lógica pura (sin Compose) de la pantalla de mezclas: colores, textos resumen y estado respecto a lo guardado.
// Los colores son enteros ARGB para poder probarlos en JVM.

/** Color de una mezcla vacía. */
const val EMPTY_MIX_COLOR = 0xFF2A3142.toInt()

/** Opacidad del velo oscuro que va bajo el texto de las tarjetas. */
const val TEXT_SCRIM_ALPHA = 0.45f

/** Color del texto sobre las tarjetas. */
const val CARD_TEXT_COLOR = 0xFFF2F4F8.toInt()

/** Color base de cada sonido: apagados y de poco brillo, para usarse de noche. */
fun soundColor(type: SoundType): Int = when (type) {
    SoundType.RAIN -> 0xFF4A6178
    SoundType.WAVES -> 0xFF1F7A80
    SoundType.WIND -> 0xFF5F7D68
    SoundType.UNDERWATER -> 0xFF173F73
    SoundType.BROWN -> 0xFF6B4A2A
    SoundType.PINK -> 0xFF84506E
    SoundType.WHITE -> 0xFF7B8392
    SoundType.CITY -> 0xFF5E6474
    SoundType.CARS -> 0xFF8E4A3C
    SoundType.CROWD -> 0xFF4B4E8C
    SoundType.FOOTSTEPS -> 0xFF7A6A55
    SoundType.ENGINE -> 0xFF3B4A55
    SoundType.BRIDGE -> 0xFF3D8FA8
    SoundType.CRICKETS -> 0xFF2F4D37
    SoundType.BIRDS -> 0xFF7D8B3F
    SoundType.FROGS -> 0xFF3E7A4E
    SoundType.BOWLS -> 0xFF8A6A34
    SoundType.CHIMES -> 0xFF8C9AAE
    SoundType.PAD -> 0xFF6A4C8A
}.toInt()

/** Capas que cuentan para el aspecto de la mezcla, con su peso (volumen). Las silenciadas no cuentan salvo que todas lo estén. */
private fun weightedLayers(mix: Mix): List<Pair<LayerConfig, Float>> {
    val audible = mix.layers.filterNot { it.muted }.ifEmpty { mix.layers }
    val total = audible.sumOf { it.volume.toDouble() }
    return audible.map { it to if (total > 1e-4) it.volume else 1f }
}

/** Sonido que más pesa en la mezcla (el de mayor volumen; en empate, el primero), o null si está vacía. */
fun dominantType(mix: Mix): SoundType? = weightedLayers(mix).maxByOrNull { it.second }?.first?.type

/** Media de los colores de las capas ponderada por volumen. */
fun blendMixColor(mix: Mix): Int {
    val layers = weightedLayers(mix)
    if (layers.isEmpty()) return EMPTY_MIX_COLOR
    val total = layers.sumOf { it.second.toDouble() }
    var r = 0.0
    var g = 0.0
    var b = 0.0
    for ((layer, w) in layers) {
        val c = soundColor(layer.type)
        r += (c shr 16 and 0xFF) * w
        g += (c shr 8 and 0xFF) * w
        b += (c and 0xFF) * w
    }
    return rgb((r / total).roundToInt(), (g / total).roundToInt(), (b / total).roundToInt())
}

/**
 * "Lluvia · Ruido marrón": los sonidos distintos de la mezcla, de más a menos volumen. Los textos llegan resueltos
 * ([emptyText] para la mezcla vacía y [label] para cada tipo) porque esta lógica no depende de `Context`.
 */
fun mixSoundsSummary(mix: Mix, emptyText: String, label: (SoundType) -> String): String {
    if (mix.layers.isEmpty()) return emptyText
    return weightedLayers(mix).sortedByDescending { it.second }.map { label(it.first.type) }.distinct().joinToString(" · ")
}

private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

/** Desplaza [color] hacia [target] (0 = igual, 1 = target). */
fun shiftColor(color: Int, target: Int, amount: Float): Int {
    fun ch(shift: Int): Int {
        val a = color shr shift and 0xFF
        val b = target shr shift and 0xFF
        return (a + (b - a) * amount).roundToInt()
    }
    return rgb(ch(16), ch(8), ch(0))
}

/** Color que se ve al poner el velo oscuro de [TEXT_SCRIM_ALPHA] sobre [color]. */
fun underScrim(color: Int): Int = shiftColor(color, 0xFF000000.toInt(), TEXT_SCRIM_ALPHA)

private fun luminance(color: Int): Double {
    fun lin(shift: Int): Double {
        val c = (color shr shift and 0xFF) / 255.0
        return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
    }
    return 0.2126 * lin(16) + 0.7152 * lin(8) + 0.0722 * lin(0)
}

/** Relación de contraste WCAG entre dos colores (1 a 21). */
fun contrastRatio(a: Int, b: Int): Double {
    val la = luminance(a)
    val lb = luminance(b)
    return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
}

/** Cómo está la mezcla actual respecto a lo guardado: [reference] es la versión guardada o de fábrica con ese nombre. */
data class MixStatus(val reference: Mix?, val isUser: Boolean, val current: Mix) {
    /** No existe ninguna mezcla guardada ni de fábrica con ese nombre. */
    val unsaved get() = reference == null

    /** Existe con ese nombre pero se ha tocado. */
    val modified get() = reference != null && reference != current

    /** Hay algo que guardar. */
    val dirty get() = unsaved || modified
}

fun mixStatus(current: Mix, userMixes: List<Mix>, factory: List<Mix>): MixStatus {
    val user = userMixes.firstOrNull { it.name == current.name }
    return MixStatus(user ?: factory.firstOrNull { it.name == current.name }, isUser = user != null, current = current)
}
