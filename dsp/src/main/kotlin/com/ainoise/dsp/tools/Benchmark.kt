package com.ainoise.dsp.tools

import com.ainoise.dsp.Dsp
import com.ainoise.dsp.LayerConfig
import com.ainoise.dsp.Mix
import com.ainoise.dsp.Presets
import com.ainoise.dsp.SoundType
import java.util.Random

private const val SAMPLE_RATE = 48000
private const val BLOCK = 1024
private const val WARMUP_SECONDS = 5
private const val MEASURE_SECONDS = 60
private const val SPECTRUM_CALLS = 2000
private const val SPECTRUM_BANDS = 48
private const val OWN_OUTPUT_POWER = 0.01f
private val INTENSITIES = floatArrayOf(0.2f, 0.5f, 1.0f)

/** Bloques necesarios para cubrir `seconds` de audio (redondeado hacia arriba). */
private fun blocksFor(seconds: Int): Int = (SAMPLE_RATE * seconds + BLOCK - 1) / BLOCK

private fun audioSeconds(blocks: Int): Double = blocks.toDouble() * BLOCK / SAMPLE_RATE

/** ms de CPU por segundo de audio, a partir del tiempo medido sobre `blocks` bloques. */
private fun msPerAudioSecond(nanos: Long, blocks: Int): Double =
    (nanos / 1e6) / audioSeconds(blocks)

private class Row(val label: String, val msPerSecond: Double)

/** Medición de un bloque repetido: calienta WARMUP_SECONDS y mide MEASURE_SECONDS. */
private fun benchBlocks(step: () -> Unit): Double {
    repeat(blocksFor(WARMUP_SECONDS)) { step() }
    val blocks = blocksFor(MEASURE_SECONDS)
    val t0 = System.nanoTime()
    repeat(blocks) { step() }
    val nanos = System.nanoTime() - t0
    return msPerAudioSecond(nanos, blocks)
}

private fun benchGenerator(type: SoundType, intensity: Float): Double {
    val gen = Dsp.createGenerator(type, SAMPLE_RATE, seed = 1L)
    val l = FloatArray(BLOCK)
    val r = FloatArray(BLOCK)
    return benchBlocks { gen.render(l, r, BLOCK, intensity, 0.5f) }
}

private fun benchMix(mix: Mix): Double {
    val engine = Dsp.createMixEngine(SAMPLE_RATE)
    engine.setMix(mix)
    val l = FloatArray(BLOCK)
    val r = FloatArray(BLOCK)
    return benchBlocks { engine.render(l, r, BLOCK) }
}

private fun twelveLayerMix(): Mix {
    val layers = SoundType.entries.flatMap { type ->
        listOf("a", "b").map { suffix ->
            LayerConfig("${type.name.lowercase()}_$suffix", type, volume = 0.5f)
        }
    }
    return Mix("12 capas", layers)
}

/** Analizador con ruido blanco mono; el tiempo solo cuenta la llamada a process(). */
private fun benchAnalyzer(): Double {
    val analyzer = Dsp.createAnalyzer(SAMPLE_RATE)
    val rnd = Random(42L)
    val mic = FloatArray(BLOCK)
    fun fill() {
        for (i in 0 until BLOCK) mic[i] = rnd.nextFloat() * 2f - 1f
    }
    repeat(blocksFor(WARMUP_SECONDS)) {
        fill()
        analyzer.process(mic, BLOCK, OWN_OUTPUT_POWER)
    }
    val blocks = blocksFor(MEASURE_SECONDS)
    var spent = 0L
    repeat(blocks) {
        fill()
        val t0 = System.nanoTime()
        analyzer.process(mic, BLOCK, OWN_OUTPUT_POWER)
        spent += System.nanoTime() - t0
    }
    return msPerAudioSecond(spent, blocks)
}

/** Microsegundos por llamada a readSpectrum, con el motor renderizando entre llamadas (no cronometrado). */
private fun benchReadSpectrum(): Double {
    val preset = Presets.all.maxByOrNull { it.layers.size } ?: error("Presets.all vacío")
    val engine = Dsp.createMixEngine(SAMPLE_RATE)
    engine.setMix(preset)
    val l = FloatArray(BLOCK)
    val r = FloatArray(BLOCK)
    val bands = FloatArray(SPECTRUM_BANDS)
    repeat(blocksFor(WARMUP_SECONDS)) {
        engine.render(l, r, BLOCK)
        engine.readSpectrum(bands)
    }
    var spent = 0L
    repeat(SPECTRUM_CALLS) {
        engine.render(l, r, BLOCK)
        val t0 = System.nanoTime()
        engine.readSpectrum(bands)
        spent += System.nanoTime() - t0
    }
    return spent / 1e3 / SPECTRUM_CALLS
}

private fun printTable(title: String, header: String, rows: List<Row>) {
    println()
    println(title)
    println("%-34s %14s %12s".format(header, "ms/s audio", "% núcleo"))
    println("-".repeat(62))
    for (row in rows.sortedByDescending { it.msPerSecond }) {
        println("%-34s %14.3f %12.2f".format(row.label, row.msPerSecond, row.msPerSecond / 10.0))
    }
}

/** -Dbench.only=texto limita las tablas 1 y 2 a las filas cuyo nombre lo contiene (para medir un caso suelto). */
private val ONLY: String? = System.getProperty("bench.only")

private fun keep(label: String): Boolean = ONLY == null || label.contains(ONLY, ignoreCase = true)

fun main() {
    println("Benchmark DSP: 48 kHz, bloques de $BLOCK tramas, calentamiento ${WARMUP_SECONDS} s, medición ${MEASURE_SECONDS} s de audio.")
    val jvmFlags = java.lang.management.ManagementFactory.getRuntimeMXBean().inputArguments.filter { it.startsWith("-XX") }
    println("Modo JVM: " + if (jvmFlags.isEmpty()) "por defecto (C2)" else jvmFlags.joinToString(" ") + " (intérprete + C1, aproxima ART)")

    val generatorRows = ArrayList<Row>()
    for (type in SoundType.entries) {
        for (intensity in INTENSITIES) {
            val label = "%s (intensidad %.1f)".format(type.label, intensity)
            if (keep(label)) generatorRows.add(Row(label, benchGenerator(type, intensity)))
        }
    }
    printTable("1. Generadores por tipo (tono 0.5)", "Generador", generatorRows)

    val presetRows = Presets.all.filter { keep(it.name) }.map { Row(it.name, benchMix(it)) }
    printTable("2. Presets a través de MixEngine", "Preset", presetRows)
    if (ONLY != null) return

    val bigMix = twelveLayerMix()
    val mixRows = listOf(Row("${bigMix.layers.size} capas (2 por tipo, vol 0.5)", benchMix(bigMix)))
    printTable("3. Mezcla de 12 capas", "Mezcla", mixRows)

    val analyzerRows = listOf(Row("AmbientAnalyzer.process (ruido blanco)", benchAnalyzer()))
    printTable("4. Análisis de micrófono", "Componente", analyzerRows)

    val spectrumUs = benchReadSpectrum()
    println()
    println("5. MixEngine.readSpectrum (48 bandas)")
    println("%-34s %14s".format("Llamada", "us/llamada"))
    println("-".repeat(49))
    println("%-34s %14.3f".format("readSpectrum", spectrumUs))
}
