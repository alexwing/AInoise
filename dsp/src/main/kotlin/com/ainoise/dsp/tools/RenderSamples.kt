package com.ainoise.dsp.tools

import com.ainoise.dsp.Dsp
import com.ainoise.dsp.LayerConfig
import com.ainoise.dsp.Mix
import com.ainoise.dsp.Presets
import com.ainoise.dsp.SoundType
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.sqrt

private const val SAMPLE_RATE = 48000
private const val SECONDS = 20
private const val CHUNK = 480

/** Escribe WAV estéreo de 16 bits (48 kHz, 20 s) por cada tipo de sonido y cada preset, para escucharlos en el PC. */
fun main(args: Array<String>) {
    val outDir = File(args.firstOrNull() ?: "build/renders")
    outDir.mkdirs()
    for (type in SoundType.values()) {
        val mix = Mix(type.label, listOf(LayerConfig("l", type, volume = 1f)), masterVolume = 1f)
        render(mix, File(outDir, "tipo_${type.name.lowercase()}.wav"))
    }
    for ((i, preset) in Presets.all.withIndex()) {
        val slug = preset.name.lowercase().map { if (it.isLetterOrDigit()) it else '_' }.joinToString("")
        render(preset, File(outDir, "preset_${i + 1}_$slug.wav"))
    }
}

private fun render(mix: Mix, file: File) {
    val engine = Dsp.createMixEngine(SAMPLE_RATE)
    engine.setMix(mix)
    val total = SAMPLE_RATE * SECONDS
    val pcm = ShortArray(total * 2)
    val l = FloatArray(CHUNK)
    val r = FloatArray(CHUNK)
    var peak = 0f
    var sumSq = 0.0
    var done = 0
    while (done < total) {
        engine.render(l, r, CHUNK)
        for (i in 0 until CHUNK) {
            pcm[(done + i) * 2] = toPcm(l[i])
            pcm[(done + i) * 2 + 1] = toPcm(r[i])
            peak = maxOf(peak, abs(l[i]), abs(r[i]))
            sumSq += l[i] * l[i] + r[i] * r[i]
        }
        done += CHUNK
    }
    writeWav(file, pcm)
    val rms = sqrt(sumSq / (2.0 * total))
    println("%-40s pico %.3f  rms %.3f".format(file.name, peak, rms))
}

private fun toPcm(x: Float): Short = (x.coerceIn(-1f, 1f) * 32767f).toInt().toShort()

private fun writeWav(file: File, pcm: ShortArray) {
    val dataBytes = pcm.size * 2
    RandomAccessFile(file, "rw").use { f ->
        f.setLength(0)
        val b = java.nio.ByteBuffer.allocate(44 + dataBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2)
            .putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 4).putShort(4).putShort(16)
        b.put("data".toByteArray()).putInt(dataBytes)
        for (s in pcm) b.putShort(s)
        f.write(b.array())
    }
}
