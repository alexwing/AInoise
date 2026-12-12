package com.ainoise.dsp

/** Punto de entrada del módulo: la app solo crea objetos a través de aquí. */
object Dsp {
    fun createGenerator(type: SoundType, sampleRate: Int, seed: Long): SoundGenerator =
        createGeneratorImpl(type, sampleRate, seed)

    fun createMixEngine(sampleRate: Int, seed: Long = 0x5EEDL): MixEngine =
        MixEngineImpl(sampleRate, seed)

    fun createAnalyzer(sampleRate: Int): AmbientAnalyzer =
        AmbientAnalyzerImpl(sampleRate)

    fun createAdaptation(): AdaptationController =
        AdaptationControllerImpl()
}

/** Mezclas predefinidas que la app ofrece de fábrica. Los ids de capa son estables. */
object Presets {
    private fun layer(
        id: String,
        type: SoundType,
        volume: Float,
        intensity: Float,
        tone: Float,
        volumeRange: ParamRange = ParamRange(0.15f, 0.9f),
        intensityRange: ParamRange = ParamRange(0.2f, 0.9f),
        toneRange: ParamRange = ParamRange(0.3f, 0.7f),
    ) = LayerConfig(
        id = id,
        type = type,
        volume = volume,
        intensity = intensity,
        tone = tone,
        volumeRange = volumeRange,
        intensityRange = intensityRange,
        toneRange = toneRange,
    )

    val all: List<Mix> = listOf(
        Mix(
            "Lluvia suave",
            listOf(layer("rain", SoundType.RAIN, 0.6f, 0.3f, 0.45f, ParamRange(0.3f, 0.8f), ParamRange(0.15f, 0.6f))),
        ),
        Mix(
            "Lluvia intensa",
            listOf(
                layer("rain", SoundType.RAIN, 0.7f, 0.85f, 0.55f, ParamRange(0.4f, 0.95f), ParamRange(0.6f, 1f)),
                layer("brown", SoundType.BROWN, 0.25f, 0.3f, 0.4f, ParamRange(0.1f, 0.5f), ParamRange(0.1f, 0.5f)),
            ),
        ),
        Mix(
            "Orilla del mar",
            listOf(
                layer("waves", SoundType.WAVES, 0.7f, 0.5f, 0.55f, ParamRange(0.35f, 0.9f)),
                layer("pink", SoundType.PINK, 0.15f, 0.3f, 0.4f, ParamRange(0.05f, 0.35f)),
            ),
        ),
        Mix(
            "Viento",
            listOf(layer("wind", SoundType.WIND, 0.65f, 0.5f, 0.45f, ParamRange(0.3f, 0.9f))),
        ),
        Mix(
            "Costa con viento",
            listOf(
                layer("waves", SoundType.WAVES, 0.6f, 0.55f, 0.5f, ParamRange(0.3f, 0.85f)),
                layer("wind", SoundType.WIND, 0.4f, 0.6f, 0.5f, ParamRange(0.2f, 0.7f)),
            ),
        ),
        Mix(
            "Marrón profundo",
            listOf(layer("brown", SoundType.BROWN, 0.7f, 0.2f, 0.35f, ParamRange(0.3f, 0.9f), ParamRange(0.1f, 0.5f))),
        ),
        Mix(
            "Rosa para dormir",
            listOf(
                layer("pink", SoundType.PINK, 0.55f, 0.15f, 0.4f, ParamRange(0.25f, 0.8f), ParamRange(0.05f, 0.4f), ParamRange(0.25f, 0.6f)),
                layer("brown", SoundType.BROWN, 0.2f, 0.15f, 0.3f, ParamRange(0.05f, 0.45f), ParamRange(0.05f, 0.4f)),
            ),
            masterVolume = 0.7f,
        ),
        Mix(
            "Enmascarar voces",
            listOf(
                layer("pink", SoundType.PINK, 0.55f, 0.2f, 0.6f, ParamRange(0.3f, 0.9f), ParamRange(0.1f, 0.6f), ParamRange(0.4f, 0.8f)),
                layer("rain", SoundType.RAIN, 0.45f, 0.5f, 0.6f, ParamRange(0.2f, 0.8f), ParamRange(0.3f, 0.8f), ParamRange(0.4f, 0.8f)),
            ),
        ),
        Mix(
            "Bajo el agua",
            listOf(layer("underwater", SoundType.UNDERWATER, 0.8f, 0.5f, 0.5f)),
        ),
        Mix(
            "Arrecife tranquilo",
            listOf(
                layer("underwater", SoundType.UNDERWATER, 0.7f, 0.8f, 0.6f),
                layer("waves", SoundType.WAVES, 0.2f, 0.5f, 0.3f),
            ),
        ),
        Mix(
            "Ciudad lejana",
            listOf(
                layer("city", SoundType.CITY, 0.6f, 0.4f, 0.4f, ParamRange(0.3f, 0.85f)),
                layer("brown", SoundType.BROWN, 0.2f, 0.2f, 0.35f, ParamRange(0.05f, 0.45f), ParamRange(0.1f, 0.5f)),
            ),
        ),
        Mix(
            "Lluvia en la ciudad",
            listOf(
                layer("rain", SoundType.RAIN, 0.55f, 0.45f, 0.5f, ParamRange(0.25f, 0.85f), ParamRange(0.2f, 0.7f)),
                layer("city", SoundType.CITY, 0.4f, 0.35f, 0.35f, ParamRange(0.2f, 0.7f), ParamRange(0.15f, 0.6f)),
            ),
        ),
        Mix(
            "Noche de verano",
            listOf(
                layer("crickets", SoundType.CRICKETS, 0.8f, 0.5f, 0.5f, ParamRange(0.5f, 1f)),
                layer("frogs", SoundType.FROGS, 0.75f, 0.45f, 0.45f, ParamRange(0.45f, 1f)),
                layer("wind", SoundType.WIND, 0.3f, 0.25f, 0.4f, ParamRange(0.1f, 0.5f), ParamRange(0.1f, 0.5f)),
            ),
            masterVolume = 0.9f,
        ),
        Mix(
            "Amanecer en el bosque",
            listOf(
                layer("birds", SoundType.BIRDS, 0.85f, 0.5f, 0.55f, ParamRange(0.5f, 1f)),
                layer("wind", SoundType.WIND, 0.35f, 0.25f, 0.4f, ParamRange(0.1f, 0.55f), ParamRange(0.1f, 0.5f)),
            ),
            masterVolume = 0.85f,
        ),
        Mix(
            "Cuencos",
            listOf(
                layer("bowls", SoundType.BOWLS, 0.9f, 0.5f, 0.45f, ParamRange(0.5f, 1f), ParamRange(0.25f, 0.8f), ParamRange(0.25f, 0.65f)),
                layer("pad", SoundType.PAD, 0.35f, 0.3f, 0.25f, ParamRange(0.15f, 0.55f), ParamRange(0.1f, 0.6f), ParamRange(0.1f, 0.5f)),
            ),
            masterVolume = 0.8f,
        ),
        Mix(
            "Jardín zen",
            listOf(
                layer("chimes", SoundType.CHIMES, 0.85f, 0.5f, 0.5f, ParamRange(0.45f, 1f)),
                layer("wind", SoundType.WIND, 0.35f, 0.3f, 0.4f, ParamRange(0.1f, 0.6f), ParamRange(0.15f, 0.55f)),
                layer("waves", SoundType.WAVES, 0.3f, 0.3f, 0.35f, ParamRange(0.1f, 0.55f), ParamRange(0.15f, 0.5f)),
            ),
            masterVolume = 0.8f,
        ),
        Mix(
            "Deriva",
            listOf(
                layer("pad", SoundType.PAD, 0.6f, 0.5f, 0.45f, ParamRange(0.25f, 0.85f)),
                layer("pink", SoundType.PINK, 0.2f, 0.15f, 0.35f, ParamRange(0.05f, 0.4f), ParamRange(0.05f, 0.4f), ParamRange(0.2f, 0.55f)),
            ),
            masterVolume = 0.7f,
        ),
        Mix(
            "Ciudad de noche",
            listOf(
                layer("city", SoundType.CITY, 0.5f, 0.45f, 0.4f, ParamRange(0.3f, 0.85f)),
                layer("cars", SoundType.CARS, 0.6f, 0.5f, 0.5f, ParamRange(0.3f, 0.85f)),
                layer("crowd", SoundType.CROWD, 0.25f, 0.4f, 0.45f, ParamRange(0.1f, 0.5f)),
                layer("footsteps", SoundType.FOOTSTEPS, 0.35f, 0.4f, 0.4f, ParamRange(0.15f, 0.6f)),
                layer("wind", SoundType.WIND, 0.15f, 0.3f, 0.4f, ParamRange(0.05f, 0.4f), ParamRange(0.1f, 0.5f)),
            ),
            masterVolume = 0.85f,
        ),
        Mix(
            "Plaza con gente",
            listOf(
                layer("crowd", SoundType.CROWD, 0.7f, 0.5f, 0.5f, ParamRange(0.4f, 0.95f)),
                layer("footsteps", SoundType.FOOTSTEPS, 0.45f, 0.45f, 0.4f, ParamRange(0.2f, 0.7f)),
                layer("cars", SoundType.CARS, 0.35f, 0.4f, 0.5f, ParamRange(0.15f, 0.6f)),
                layer("birds", SoundType.BIRDS, 0.2f, 0.4f, 0.55f, ParamRange(0.1f, 0.5f)),
            ),
        ),
        Mix(
            "Puente de mando",
            listOf(
                layer("engine", SoundType.ENGINE, 0.7f, 0.5f, 0.4f, ParamRange(0.5f, 0.9f), ParamRange(0.35f, 0.6f), ParamRange(0.3f, 0.5f)),
                layer("bridge", SoundType.BRIDGE, 0.55f, 0.4f, 0.5f, ParamRange(0.25f, 0.8f)),
                layer("pad", SoundType.PAD, 0.2f, 0.3f, 0.3f, ParamRange(0.1f, 0.4f)),
            ),
        ),
        Mix(
            "Sala de máquinas",
            listOf(
                layer("engine", SoundType.ENGINE, 0.85f, 0.6f, 0.35f, ParamRange(0.6f, 1f), ParamRange(0.45f, 0.8f), ParamRange(0.25f, 0.45f)),
                layer("brown", SoundType.BROWN, 0.3f, 0.3f, 0.3f, ParamRange(0.1f, 0.5f)),
                layer("bridge", SoundType.BRIDGE, 0.2f, 0.3f, 0.5f, ParamRange(0.1f, 0.4f)),
            ),
        ),
    )
}
