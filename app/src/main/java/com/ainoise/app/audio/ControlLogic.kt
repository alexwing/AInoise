package com.ainoise.app.audio

import com.ainoise.dsp.Mix
import java.util.Locale
import kotlin.math.abs

/** Lógica pura del lazo de control y del temporizador (sin Android, para poder probarla en la JVM). */

/**
 * ¿La mezcla efectiva [new] suena distinta a la última aplicada [old]? Sí si cambia la estructura (capas, tipos,
 * silenciadas) o algún parámetro (volumen general, volumen, intensidad, tono) se mueve [threshold] o más.
 * Se compara siempre contra la última mezcla aplicada, no contra la anterior lectura: la deriva lenta acaba pasando el umbral.
 */
fun mixChangedAppreciably(old: Mix?, new: Mix, threshold: Float = MIX_CHANGE_THRESHOLD): Boolean {
    if (old == null) return true
    if (old.layers.size != new.layers.size || moved(old.masterVolume, new.masterVolume, threshold)) return true
    for (i in new.layers.indices) {
        val a = old.layers[i]
        val b = new.layers[i]
        if (a.id != b.id || a.type != b.type || a.muted != b.muted) return true
        if (moved(a.volume, b.volume, threshold) || moved(a.intensity, b.intensity, threshold) || moved(a.tone, b.tone, threshold)) {
            return true
        }
    }
    return false
}

private fun moved(a: Float, b: Float, threshold: Float) = abs(a - b) >= threshold

const val MIX_CHANGE_THRESHOLD = 0.01f

/**
 * Mezcla siguiente ([step] = 1) o anterior (-1) a la llamada [currentName] dentro de [all] (las del usuario seguidas
 * de las de fábrica), de forma circular. Si la actual no está en la lista (p. ej. una mezcla nueva sin guardar) empieza
 * por la primera. null si la lista está vacía.
 */
fun adjacentMix(currentName: String, all: List<Mix>, step: Int): Mix? {
    if (all.isEmpty()) return null
    val i = all.indexOfFirst { it.name == currentName }
    return if (i < 0) all.first() else all[Math.floorMod(i + step, all.size)]
}

/** Opciones y cálculos del temporizador de apagado. */
object SleepTimer {
    /** Minutos elegibles; 0 = apagado. */
    val OPTIONS_MIN = listOf(0, 15, 30, 45, 60, 90, 120)

    /** Duración del fundido final. */
    const val FADE_MS = 30_000L

    /** Factor de volumen [0, 1] cuando faltan [remainingMs]: 1 hasta que empieza el fundido y lineal hasta 0 al cumplirse. */
    fun fadeGain(remainingMs: Long, fadeMs: Long = FADE_MS): Float =
        if (fadeMs <= 0L) (if (remainingMs > 0L) 1f else 0f) else (remainingMs.toFloat() / fadeMs).coerceIn(0f, 1f)

    fun remainingMs(endsAtMs: Long, nowMs: Long): Long = (endsAtMs - nowMs).coerceAtLeast(0L)

    /** "1:05:09" o "05:09"; los segundos se redondean hacia arriba para no mostrar 00:00 con tiempo aún por delante. */
    fun format(remainingMs: Long): String {
        val total = (remainingMs.coerceAtLeast(0L) + 999L) / 1000L
        val h = total / 3600
        val m = total % 3600 / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.getDefault(), "%d:%02d:%02d", h, m, s) else String.format(Locale.getDefault(), "%02d:%02d", m, s)
    }

    /** Minutos que se muestran para el tiempo restante: se redondea hacia arriba (mínimo 1 mientras quede algo). */
    fun minutesLeft(remainingMs: Long): Int = ((remainingMs.coerceAtLeast(0L) + 59_999L) / 60_000L).toInt()

    /** Cuánto falta para que [minutesLeft] cambie de valor: así la notificación se republica solo una vez por minuto. */
    fun untilMinuteChangeMs(remainingMs: Long): Long {
        val r = remainingMs.coerceAtLeast(1L)
        return (r - 1L) % 60_000L + 1L
    }
}
