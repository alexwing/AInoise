package com.ainoise.dsp

/**
 * Contrato entre el módulo DSP (Kotlin puro, sin Android) y la app.
 *
 * Convenciones:
 *  - Audio estéreo en dos FloatArray (left/right), muestras en [-1, 1].
 *  - Todos los parámetros de usuario están normalizados en [0, 1].
 *  - Nada de lo que se llama desde el hilo de audio (render) puede reservar memoria.
 */

/** Familias de sonido. La afinidad dice qué banda del ruido ambiente enmascara mejor cada una. */
enum class SoundType(
    val label: String,
    val lowAffinity: Float,
    val midAffinity: Float,
    val highAffinity: Float,
) {
    WHITE("Ruido blanco", 0.2f, 0.4f, 0.4f),
    PINK("Ruido rosa", 0.4f, 0.4f, 0.2f),
    BROWN("Ruido marrón", 0.8f, 0.2f, 0.0f),
    RAIN("Lluvia", 0.1f, 0.4f, 0.5f),
    WIND("Viento", 0.4f, 0.5f, 0.1f),
    WAVES("Olas", 0.4f, 0.4f, 0.2f),
    UNDERWATER("Submarino", 0.7f, 0.3f, 0.0f),
    CITY("Ciudad", 0.6f, 0.35f, 0.05f),
    CARS("Coches lejanos", 0.55f, 0.35f, 0.1f),
    CROWD("Murmullo de gente", 0.25f, 0.6f, 0.15f),
    FOOTSTEPS("Pasos", 0.6f, 0.3f, 0.1f),
    ENGINE("Motor de nave", 0.8f, 0.2f, 0.0f),
    BRIDGE("Puente de mando", 0.0f, 0.35f, 0.65f),
    CRICKETS("Grillos", 0.0f, 0.2f, 0.8f),
    BIRDS("Pájaros", 0.0f, 0.4f, 0.6f),
    FROGS("Ranas", 0.2f, 0.7f, 0.1f),
    BOWLS("Cuencos", 0.3f, 0.6f, 0.1f),
    CHIMES("Campanillas", 0.0f, 0.4f, 0.6f),
    PAD("Pad ambiental", 0.5f, 0.45f, 0.05f),
}

/** Intervalo [min, max] dentro de [0, 1] entre el que el modo adaptativo puede mover un parámetro. */
data class ParamRange(val min: Float, val max: Float) {
    init {
        require(min in 0f..1f && max in 0f..1f && min <= max) { "ParamRange inválido: $min..$max" }
    }

    fun lerp(t: Float): Float = min + (max - min) * t.coerceIn(0f, 1f)
    fun clamp(v: Float): Float = v.coerceIn(min, max)
}

/**
 * Una capa de la mezcla.
 *  - volume: ganancia de la capa (0 = silencio, 1 = máximo). Curva perceptual a cargo del mezclador.
 *  - intensity: actividad del sonido (densidad de gotas, fuerza de las rachas, ritmo de las olas;
 *    en los ruidos de color, cantidad de modulación lenta).
 *  - tone: "frecuencia" (0 = oscuro/grave, 1 = brillante/agudo).
 *  - *Range: límites entre los que el modo adaptativo mueve cada parámetro.
 *  - adaptive: si la capa participa en el modo adaptativo; si no, usa siempre sus valores manuales.
 */
data class LayerConfig(
    val id: String,
    val type: SoundType,
    val volume: Float = 0.5f,
    val intensity: Float = 0.5f,
    val tone: Float = 0.5f,
    val volumeRange: ParamRange = ParamRange(0.15f, 0.9f),
    val intensityRange: ParamRange = ParamRange(0.2f, 0.9f),
    val toneRange: ParamRange = ParamRange(0.3f, 0.7f),
    val adaptive: Boolean = true,
    val muted: Boolean = false,
)

data class Mix(
    val name: String,
    val layers: List<LayerConfig>,
    val masterVolume: Float = 0.8f,
)

/**
 * Generador procedural de una capa. Sin bucles ni muestras pregrabadas: cada bloque se sintetiza.
 * Determinista para una misma semilla. Nivel nominal: RMS ≈ 0.2 con intensity = 0.5; nunca |x| > 1.
 * Excepción: los tipos dispersos (CARS, FOOTSTEPS, BRIDGE, CRICKETS, BIRDS, FROGS, BOWLS, CHIMES) son eventos
 * con pausas y su nivel se fija en una ventana larga (30-60 s): RMS ≈ 0.03 con intensity = 0.5 y picos de
 * hasta ~0.6. Los continuos (CROWD, ENGINE, junto al resto) siguen el nivel nominal RMS ≈ 0.2.
 * L y R deben estar decorrelados (imagen estéreo ancha).
 */
interface SoundGenerator {
    /** Sobrescribe left/right[0 until frames]. Se llama en el hilo de audio: sin reservas de memoria. */
    fun render(left: FloatArray, right: FloatArray, frames: Int, intensity: Float, tone: Float)
}

/**
 * Mezclador. setMix se llama desde cualquier hilo (ritmo de control, ~10 Hz como mucho);
 * render, solo desde el hilo de audio. Los cambios de parámetros se suavizan (sin clics),
 * y las capas que entran o salen hacen fundido.
 */
interface MixEngine {
    val sampleRate: Int

    fun setMix(mix: Mix)

    /** Sobrescribe left/right[0 until frames] con la mezcla final, ya limitada a [-1, 1]. */
    fun render(left: FloatArray, right: FloatArray, frames: Int)

    /** Potencia media (media de x²) de la salida, promediada en ~300 ms. Seguro desde cualquier hilo. */
    fun outputPower(): Float

    /**
     * Rellena `bands` con el espectro reciente de la salida en bandas logarítmicas entre 40 Hz y
     * 16 kHz, cada valor normalizado a [0, 1] (0 = -80 dBFS, 1 = 0 dBFS). Se llama desde el hilo
     * de UI; puede hacer su FFT ahí, pero no bloquear el hilo de audio.
     */
    fun readSpectrum(bands: FloatArray)
}

/**
 * Lo que la app sabe del entorno. levelDb es el nivel del ambiente en dBFS YA descontada la
 * contribución de la propia app. Las shares reparten la energía ambiente en grave (<250 Hz),
 * medio (250 Hz–2 kHz) y agudo (>2 kHz) y suman 1. `labels` queda para un clasificador opcional.
 */
data class AmbientSnapshot(
    val levelDb: Float = -90f,
    val rawLevelDb: Float = -90f,
    val lowShare: Float = 1f / 3f,
    val midShare: Float = 1f / 3f,
    val highShare: Float = 1f / 3f,
    val labels: Map<String, Float> = emptyMap(),
)

/** Analiza el micrófono. Se alimenta desde el hilo de captura. */
interface AmbientAnalyzer {
    /**
     * @param mic bloque mono capturado, [-1, 1]
     * @param ownOutputPower MixEngine.outputPower() durante ese mismo intervalo, para descontar
     *   lo que el micrófono oye de la propia app y que la adaptación no se realimente.
     */
    fun process(mic: FloatArray, frames: Int, ownOutputPower: Float)

    fun snapshot(): AmbientSnapshot

    fun reset()
}

/**
 * Ajustes del modo adaptativo.
 *  - sensitivity: cuánto reacciona (0 = nada, 1 = todo el recorrido min→max).
 *  - quietDb / loudDb: nivel ambiente al que la mezcla está en sus mínimos / en sus máximos.
 *  - attackSeconds / releaseSeconds: lo que tarda en subir / en volver a bajar.
 */
data class AdaptationSettings(
    val enabled: Boolean = false,
    val sensitivity: Float = 0.7f,
    val quietDb: Float = -55f,
    val loudDb: Float = -25f,
    val attackSeconds: Float = 3f,
    val releaseSeconds: Float = 15f,
)

/** Convierte el ambiente en una mezcla efectiva, siempre dentro de los rangos de cada capa. */
interface AdaptationController {
    /** Avanza el estado dtSeconds y devuelve el "drive" global suavizado en [0, 1]. */
    fun update(snapshot: AmbientSnapshot, dtSeconds: Float, settings: AdaptationSettings): Float

    /**
     * Devuelve la mezcla efectiva: en las capas adaptativas, volume/intensity/tone se colocan
     * dentro de sus rangos según el drive y la afinidad de banda de la capa; las no adaptativas
     * quedan igual. Con settings.enabled = false devuelve `base` sin cambios.
     */
    fun apply(base: Mix, snapshot: AmbientSnapshot, settings: AdaptationSettings): Mix

    fun reset()
}
