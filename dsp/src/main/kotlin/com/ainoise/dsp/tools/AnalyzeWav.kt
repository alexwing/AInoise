package com.ainoise.dsp.tools

import com.ainoise.dsp.Fft
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.system.exitProcess

// Analisis de WAV: formato y niveles, espectro, envolvente, transitorios, estereo y no estacionariedad.
// Salida solo ASCII. Uso: tarea :dsp:analyzeWav con -Pfiles="ruta1;ruta2".

private const val MAX_SECONDS = 60.0
private const val SPEC_SIZE = 8192
private const val SPEC_HALF = SPEC_SIZE / 2
private const val SLOPE_LO = 100.0
private const val SLOPE_HI = 5000.0
private const val TONE_MIN_DB = 8.0
private const val TONE_MAX = 12
private const val TONE_LOCAL = 3
private const val ENV_WINDOW_S = 0.05
private const val LONG_WINDOW_S = 2.0
private const val TR_SIZE = 512
private const val TR_HOP = 128
private const val TR_LO = 300.0
private const val TR_HI = 3000.0
private const val TR_TRIGGER = 4.0
private const val TR_END = 2.0
private const val TR_REFRACTORY_S = 0.030
private const val TR_MEDIAN_S = 1.0
private const val TR_TOP = 20
private const val EPS = 1e-12
private val LN2 = ln(2.0)

/** Centros nominales de tercio de octava, 25 Hz a 16 kHz. */
private val BAND_CENTERS = doubleArrayOf(
    25.0, 31.5, 40.0, 50.0, 63.0, 80.0, 100.0, 125.0, 160.0, 200.0,
    250.0, 315.0, 400.0, 500.0, 630.0, 800.0, 1000.0, 1250.0, 1600.0, 2000.0,
    2500.0, 3150.0, 4000.0, 5000.0, 6300.0, 8000.0, 10000.0, 12500.0, 16000.0,
)
private val ENERGY_LABELS = arrayOf("<100 Hz", "100-200 Hz", "200-500 Hz", "500-1000 Hz", "1-2 kHz", "2-5 kHz", ">5 kHz")
private val ENERGY_EDGES = doubleArrayOf(0.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, Double.POSITIVE_INFINITY)
private val MOD_RANGES = arrayOf(0.05 to 0.2, 0.2 to 1.0, 1.0 to 4.0, 4.0 to Double.POSITIVE_INFINITY)
private val MOD_LABELS = arrayOf("0.05-0.2 Hz", "0.2-1 Hz", "1-4 Hz", "4-10 Hz")
private val SPLIT_BANDS = listOf(
    Triple("<200 Hz", 0.0, 200.0),
    Triple("200-1000 Hz", 200.0, 1000.0),
    Triple(">1000 Hz", 1000.0, Double.POSITIVE_INFINITY),
)

private class Fmt(val tag: Int, val channels: Int, val rate: Int, val blockAlign: Int, val bits: Int)

/** Muestras normalizadas a [-1, 1) del tramo analizado (hasta 60 s). totalFrames es la duracion completa. */
private class Wav(
    val isFloat: Boolean,
    val bits: Int,
    val channels: Int,
    val sampleRate: Int,
    val totalFrames: Long,
    val left: DoubleArray,
    val right: DoubleArray?,
)

private class Spec(val avg: DoubleArray, val frames: Int, val centroidMean: Double, val centroidSd: Double)
/** FFT completa de un tramo para filtrar por bandas. fade = muestras de fundido en cada borde (recortadas al salir). */
private class FullSpec(val re: DoubleArray, val im: DoubleArray, val n: Int, val fade: Int)
private class EnvStats(val depth: Double, val dist: DoubleArray)
private class Event(val onset: Int, val end: Int, val ratio: Double)

fun main(args: Array<String>) {
    if (args.isEmpty()) {
        System.err.println("Uso: analyzeWav <fichero.wav> [mas ficheros...]")
        exitProcess(2)
    }
    var failed = false
    for (path in args) {
        try {
            println(analyze(File(path)))
        } catch (e: Exception) {
            failed = true
            println("=== $path ===")
            println("ERROR: ${e.message ?: e.javaClass.simpleName}")
        }
    }
    if (failed) exitProcess(1)
}

private fun analyze(file: File): String {
    val w = readWav(file)
    val fs = w.sampleRate.toDouble()
    val n = w.left.size
    val right = w.right
    val mono = if (right == null) w.left else DoubleArray(n) { 0.5 * (w.left[it] + right[it]) }
    val monoSpec = fullSpec(mono, fs)
    val sb = StringBuilder()
    sb.ln("=== ${file.path} ===")
    reportFormat(sb, w, mono, fs)
    reportSpectrum(sb, mono, fs)
    reportEnvelope(sb, mono, monoSpec, fs)
    reportTransients(sb, mono, fs)
    if (right != null) reportStereo(sb, w.left, right, fs)
    reportNonStationary(sb, mono, fs)
    return sb.toString()
}

// ---------- Lector WAV ----------

private fun readWav(file: File): Wav {
    return RandomAccessFile(file, "r").use { raf ->
        val len = raf.length()
        require(len >= 12) { "fichero demasiado corto para WAV" }
        val head = readAt(raf, 0, 12)
        require(ascii(head, 0) == "RIFF" && ascii(head, 8) == "WAVE") { "no es RIFF/WAVE" }

        var fmtChunk: Fmt? = null
        var dataPos = -1L
        var dataLen = 0L
        var pos = 12L
        while (pos + 8 <= len && (fmtChunk == null || dataPos < 0)) {
            val hdr = readAt(raf, pos, 8)
            val id = ascii(hdr, 0)
            val size = ByteBuffer.wrap(hdr, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
            val body = pos + 8
            when (id) {
                "fmt " -> fmtChunk = parseFmt(readAt(raf, body, min(size, 40L).toInt()))
                "data" -> if (dataPos < 0) {
                    dataPos = body
                    dataLen = min(size, len - body)
                }
            }
            pos = body + size + (size and 1L)
        }
        val f = requireNotNull(fmtChunk) { "no hay chunk fmt" }
        require(dataPos >= 0) { "no hay chunk data" }
        require(f.channels in 1..2) { "solo mono o estereo (canales: ${f.channels})" }
        val isFloat = f.tag == 3
        require((f.tag == 1 && (f.bits == 16 || f.bits == 24)) || (isFloat && f.bits == 32)) {
            "formato no soportado (tag ${f.tag}, ${f.bits} bits)"
        }
        val bps = f.bits / 8
        require(f.rate > 0 && f.blockAlign == f.channels * bps) { "cabecera fmt inconsistente" }
        val totalFrames = dataLen / f.blockAlign
        require(totalFrames > 0) { "chunk data sin muestras" }

        val n = min(totalFrames, (MAX_SECONDS * f.rate).toLong()).toInt()
        val left = DoubleArray(n)
        val right = if (f.channels == 2) DoubleArray(n) else null
        val chunk = 4096
        val buf = ByteArray(chunk * f.blockAlign)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        raf.seek(dataPos)
        var done = 0
        while (done < n) {
            val m = min(chunk, n - done)
            raf.readFully(buf, 0, m * f.blockAlign)
            for (i in 0 until m) {
                for (c in 0 until f.channels) {
                    val v = sampleAt(bb, (i * f.channels + c) * bps, f)
                    if (c == 0) left[done + i] = v else right!![done + i] = v
                }
            }
            done += m
        }
        Wav(isFloat, f.bits, f.channels, f.rate, totalFrames, left, right)
    }
}

private fun readAt(raf: RandomAccessFile, pos: Long, n: Int): ByteArray {
    val b = ByteArray(n)
    raf.seek(pos)
    raf.readFully(b)
    return b
}

private fun ascii(b: ByteArray, off: Int): String = String(b, off, 4, Charsets.US_ASCII)

private fun parseFmt(b: ByteArray): Fmt {
    require(b.size >= 16) { "chunk fmt demasiado corto" }
    val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
    var tag = bb.getShort(0).toInt() and 0xFFFF
    if (tag == 0xFFFE) {
        // WAVE_FORMAT_EXTENSIBLE: el tipo real son los 2 primeros bytes del subformato GUID.
        require(b.size >= 26) { "chunk fmt extensible demasiado corto" }
        tag = bb.getShort(24).toInt() and 0xFFFF
    }
    return Fmt(
        tag = tag,
        channels = bb.getShort(2).toInt() and 0xFFFF,
        rate = bb.getInt(4),
        blockAlign = bb.getShort(12).toInt() and 0xFFFF,
        bits = bb.getShort(14).toInt() and 0xFFFF,
    )
}

private fun sampleAt(bb: ByteBuffer, o: Int, f: Fmt): Double = when {
    f.tag == 3 -> bb.getFloat(o).toDouble()
    f.bits == 16 -> bb.getShort(o) / 32768.0
    else -> {
        val v = (bb.get(o).toInt() and 0xFF) or
            ((bb.get(o + 1).toInt() and 0xFF) shl 8) or
            (bb.get(o + 2).toInt() shl 16)
        v / 8388608.0
    }
}

// ---------- Utilidades ----------

private fun StringBuilder.ln(s: String = "") {
    append(s).append('\n')
}

private fun StringBuilder.section(title: String) {
    ln()
    ln("[$title]")
}

private fun fmtNum(x: Double, decimals: Int = 2): String =
    if (x.isNaN()) "n/a" else String.format(Locale.ROOT, "%.${decimals}f", x)

private fun dbAmp(a: Double): String = if (a <= 0.0) "-inf" else fmtNum(20 * log10(a), 2)

private fun dbPow(p: Double): String = if (p <= 0.0) "-inf" else fmtNum(10 * log10(p), 1)

private fun pctOf(v: Double, total: Double): Double = if (total > 0) 100.0 * v / total else 0.0

private fun binHz(k: Int, fs: Double, size: Int = SPEC_SIZE): Double = k * fs / size

private fun hann(n: Int): DoubleArray = DoubleArray(n) { 0.5 - 0.5 * cos(2 * PI * it / n) }

private fun bandLabel(fc: Double): String = if (fc == floor(fc)) fc.toInt().toString() else fmtNum(fc, 1)

private fun median(a: DoubleArray): Double {
    a.sort()
    val m = a.size
    return if (m % 2 == 1) a[m / 2] else 0.5 * (a[m / 2 - 1] + a[m / 2])
}

/**
 * FFT completa de x (zero-padded a potencia de 2) para filtrar por bandas.
 * Fundido de 50 ms en ambos bordes: el escalon circular del borde se correlaciona entre canales
 * y ensucia las bandas vacias (r espurio), asi que se fuerza a cero antes de filtrar.
 */
private fun fullSpec(x: DoubleArray, fs: Double): FullSpec {
    var size = 2
    while (size < x.size) size *= 2
    val fade = min((ENV_WINDOW_S * fs).roundToInt(), x.size / 4)
    val re = DoubleArray(size)
    for (i in x.indices) {
        val g = when {
            i < fade -> 0.5 - 0.5 * cos(PI * i / fade)
            i >= x.size - fade -> 0.5 - 0.5 * cos(PI * (x.size - 1 - i) / fade)
            else -> 1.0
        }
        re[i] = x[i] * g
    }
    val im = DoubleArray(size)
    Fft(size).transform(re, im)
    return FullSpec(re, im, x.size, fade)
}

/**
 * Filtro paso banda [lo, hi) por suma de bins de la FFT completa.
 * Devuelve el tramo sin los fundidos de los bordes (n - 2*fade muestras).
 */
private fun bandPass(s: FullSpec, fs: Double, lo: Double, hi: Double): DoubleArray {
    val size = s.re.size
    val re = s.re.copyOf()
    // ifft(X) = conj(fft(conj(X))) / N; la parte real es real(fft(conj X)) / N.
    val im = DoubleArray(size) { -s.im[it] }
    for (k in 0 until size) {
        val kk = if (k <= size / 2) k else size - k
        val f = binHz(kk, fs, size)
        if (f < lo || f >= hi) {
            re[k] = 0.0
            im[k] = 0.0
        }
    }
    Fft(size).transform(re, im)
    return DoubleArray(s.n - 2 * s.fade) { re[it + s.fade] / size }
}

// ---------- 1. Formato y niveles ----------

private fun reportFormat(sb: StringBuilder, w: Wav, mono: DoubleArray, fs: Double) {
    val n = mono.size
    sb.section("1. Formato y niveles")
    val enc = if (w.isFloat) "float 32 bits" else "PCM ${w.bits} bits"
    sb.ln("Formato: $enc, ${if (w.channels == 2) "estereo" else "mono"}, ${w.sampleRate} Hz")
    sb.ln("Duracion total: ${fmtNum(w.totalFrames / fs, 3)} s")
    val note = if (w.totalFrames > n) " (primeros ${MAX_SECONDS.toInt()} s)" else " (fichero completo)"
    sb.ln("Analizado: ${fmtNum(n / fs, 3)} s$note")
    var sq = 0.0
    var peak = 0.0
    for (v in mono) {
        sq += v * v
        peak = max(peak, abs(v))
    }
    val rms = sqrt(sq / n)
    sb.ln("RMS (mezcla mono): ${dbAmp(rms)} dBFS, lineal ${fmtNum(rms, 5)}")
    sb.ln("Pico (mezcla mono): ${dbAmp(peak)} dBFS, lineal ${fmtNum(peak, 5)}")
    val crest = if (rms > 0 && peak > 0) "${fmtNum(20 * log10(peak / rms), 2)} dB" else "n/a"
    sb.ln("Factor de cresta: $crest")
}

// ---------- 2. Espectro medio ----------

private fun spectrum(x: DoubleArray, fs: Double): Spec {
    val fft = Fft(SPEC_SIZE)
    val win = hann(SPEC_SIZE)
    val avg = DoubleArray(SPEC_HALF + 1)
    val cents = ArrayList<Double>()
    var frames = 0
    var start = 0
    do {
        val re = DoubleArray(SPEC_SIZE)
        val im = DoubleArray(SPEC_SIZE)
        for (i in 0 until SPEC_SIZE) {
            val idx = start + i
            if (idx < x.size) re[i] = x[idx] * win[i]
        }
        fft.transform(re, im)
        var sp = 0.0
        var sfp = 0.0
        for (k in 0..SPEC_HALF) {
            val p = re[k] * re[k] + im[k] * im[k]
            avg[k] += p
            sp += p
            sfp += p * binHz(k, fs)
        }
        if (sp > 0) cents.add(sfp / sp)
        frames++
        start += SPEC_HALF
    } while (start + SPEC_SIZE <= x.size)
    for (k in avg.indices) avg[k] /= frames
    var cm = Double.NaN
    var csd = Double.NaN
    if (cents.isNotEmpty()) {
        var s = 0.0
        for (c in cents) s += c
        cm = s / cents.size
        var v = 0.0
        for (c in cents) v += (c - cm) * (c - cm)
        csd = sqrt(v / cents.size)
    }
    return Spec(avg, frames, cm, csd)
}

private fun reportSpectrum(sb: StringBuilder, mono: DoubleArray, fs: Double) {
    sb.section("2. Espectro medio (FFT $SPEC_SIZE, Hann, solape 50 %)")
    val s = spectrum(mono, fs)
    val avg = s.avg
    val total = avg.sum()
    sb.ln("Tramas: ${s.frames}")
    sb.ln("Bandas de tercio de octava (dB relativo a la potencia total):")
    val cells = ArrayList<String>()
    var anyStar = false
    val ratio = 2.0.pow(1.0 / 6)
    for (fc in BAND_CENTERS) {
        val lo = fc / ratio
        val hi = fc * ratio
        var bp = 0.0
        var cnt = 0
        for (k in 0..SPEC_HALF) {
            val f = binHz(k, fs)
            if (f >= lo && f < hi) {
                bp += avg[k]
                cnt++
            }
        }
        var mark = ""
        if (cnt == 0) {
            // Banda mas estrecha que la resolucion: se usa el bin mas cercano al centro.
            val k = (fc * SPEC_SIZE / fs).roundToInt()
            if (k > SPEC_HALF) {
                cells.add("${bandLabel(fc)} Hz: n/a")
                continue
            }
            bp = avg[k]
            mark = "*"
            anyStar = true
        }
        val lvl = if (total > 0) dbPow(bp / total) else "-inf"
        cells.add("${bandLabel(fc)} Hz$mark: $lvl dB")
    }
    cells.chunked(4).forEach { row ->
        sb.ln("  " + row.joinToString("   ") { it.padEnd(22) }.trimEnd())
    }
    if (anyStar) sb.ln("  * banda mas estrecha que la resolucion de FFT: se usa el bin mas cercano")

    val pct = DoubleArray(ENERGY_LABELS.size)
    for (k in 0..SPEC_HALF) {
        val f = binHz(k, fs)
        for (i in ENERGY_LABELS.indices) {
            if (f >= ENERGY_EDGES[i] && f < ENERGY_EDGES[i + 1]) {
                pct[i] += avg[k]
                break
            }
        }
    }
    sb.ln("Energia por rango (% del total):")
    sb.ln("  " + ENERGY_LABELS.indices.joinToString(" | ") {
        "${ENERGY_LABELS[it]} ${fmtNum(pctOf(pct[it], total), 1)}"
    })
    sb.ln("Centroide espectral medio: ${fmtNum(s.centroidMean, 1)} Hz (desv. tipica entre tramas: ${fmtNum(s.centroidSd, 1)} Hz)")
    sb.section("3. Pendiente espectral")
    val slope = slopeDbPerOctave(avg, fs)
    sb.ln("Pendiente ${SLOPE_LO.toInt()}-${SLOPE_HI.toInt()} Hz (minimos cuadrados sobre densidad por bin): ${fmtNum(slope, 2)} dB/octava")
    sb.section("4. Picos tonales")
    sb.ln("Componentes >= ${fmtNum(TONE_MIN_DB, 0)} dB sobre la mediana de +-1/3 octava (max $TONE_MAX):")
    val peaks = tonalPeaks(avg, fs)
    if (peaks.isEmpty()) sb.ln("  ninguno")
    peaks.forEachIndexed { i, (k, prom) ->
        sb.ln("  ${i + 1}. ${fmtNum(binHz(k, fs), 1)} Hz  prominencia ${fmtNum(prom, 1)} dB")
    }
}

private fun slopeDbPerOctave(avg: DoubleArray, fs: Double): Double {
    var m = 0
    var sx = 0.0
    var sy = 0.0
    var sxx = 0.0
    var sxy = 0.0
    for (k in 1..SPEC_HALF) {
        val f = binHz(k, fs)
        if (f < SLOPE_LO || f > SLOPE_HI || avg[k] <= 0) continue
        val x = ln(f) / LN2
        val y = 10 * log10(avg[k])
        m++
        sx += x
        sy += y
        sxx += x * x
        sxy += x * y
    }
    if (m < 2) return Double.NaN
    return (m * sxy - sx * sy) / (m * sxx - sx * sx)
}

/** Maximos locales (+-3 bins) con prominencia >= 8 dB sobre la mediana de +-1/3 octava. Devuelve (bin, prominencia dB). */
private fun tonalPeaks(avg: DoubleArray, fs: Double): List<Pair<Int, Double>> {
    val kLo = max(1, ceil(25.0 * SPEC_SIZE / fs).toInt())
    val kHi = min(SPEC_HALF, floor(16000.0 * SPEC_SIZE / fs).toInt())
    val ratio = 2.0.pow(1.0 / 3)
    val found = ArrayList<Pair<Int, Double>>()
    for (k in kLo..kHi) {
        if (avg[k] <= 0) continue
        var isMax = true
        for (j in max(0, k - TONE_LOCAL)..min(SPEC_HALF, k + TONE_LOCAL)) {
            if (j != k && avg[j] > avg[k]) {
                isMax = false
                break
            }
        }
        if (!isMax) continue
        val jLo = ceil(k / ratio).toInt()
        val jHi = min(SPEC_HALF, floor(k * ratio).toInt())
        val nb = ArrayList<Double>()
        for (j in jLo..jHi) {
            if (j != k && avg[j] > 0) nb.add(10 * log10(avg[j]))
        }
        if (nb.isEmpty()) continue
        nb.sort()
        val med = if (nb.size % 2 == 1) nb[nb.size / 2] else 0.5 * (nb[nb.size / 2 - 1] + nb[nb.size / 2])
        val prom = 10 * log10(avg[k]) - med
        if (prom >= TONE_MIN_DB) found.add(k to prom)
    }
    return found.sortedByDescending { it.second }.take(TONE_MAX)
}

// ---------- 5. Envolvente ----------

/** Estadisticas de envolvente: RMS en ventanas de 50 ms (sin solape), Hann sobre la envolvente AC. */
private fun envelopeStats(x: DoubleArray, fs: Double): EnvStats? {
    val win = max(1, (ENV_WINDOW_S * fs).roundToInt())
    val m = x.size / win
    if (m < 8) return null
    val e = DoubleArray(m) { i ->
        var s = 0.0
        for (j in 0 until win) {
            val v = x[i * win + j]
            s += v * v
        }
        sqrt(s / win)
    }
    var mean = 0.0
    for (v in e) mean += v
    mean /= m
    if (mean <= 0) return null
    var vs = 0.0
    for (v in e) vs += (v - mean) * (v - mean)
    val depth = sqrt(vs / m) / mean

    val envFs = fs / win
    var size = 2
    while (size < 2 * m) size *= 2
    val re = DoubleArray(size)
    val im = DoubleArray(size)
    for (i in 0 until m) re[i] = (e[i] - mean) * (0.5 - 0.5 * cos(2 * PI * i / (m - 1)))
    Fft(size).transform(re, im)
    val energy = DoubleArray(MOD_RANGES.size)
    for (k in 1..size / 2) {
        val f = binHz(k, envFs, size)
        val p = re[k] * re[k] + im[k] * im[k]
        for (r in MOD_RANGES.indices) {
            val (lo, hi) = MOD_RANGES[r]
            if (f >= lo && f < hi) {
                energy[r] += p
                break
            }
        }
    }
    val sum = energy.sum()
    val dist = DoubleArray(energy.size) { pctOf(energy[it], sum) }
    return EnvStats(depth, dist)
}

private fun envLines(sb: StringBuilder, name: String, st: EnvStats?) {
    if (st == null) {
        sb.ln("  $name: n/a (senal demasiado corta o en silencio)")
        return
    }
    sb.ln("  $name: profundidad ${fmtNum(st.depth, 3)} (${fmtNum(100 * st.depth, 1)} %)")
    sb.ln("    reparto de energia de modulacion (% de 0.05-10 Hz): " +
        MOD_LABELS.indices.joinToString(" | ") { "${MOD_LABELS[it]} ${fmtNum(st.dist[it], 1)}" })
}

/** Bandas por debajo de WEAK_BAND_DB respecto al total se marcan como debiles: el valor se imprime igual. */
private const val WEAK_BAND_DB = -50.0
private val WEAK_BAND_RATIO = 10.0.pow(WEAK_BAND_DB / 10)
private const val WEAK_MARK = " [banda debil: por debajo de -50 dB]"

private fun meanSquare(x: DoubleArray): Double {
    var s = 0.0
    for (v in x) s += v * v
    return s / x.size
}

/** Nivel de la banda en dB respecto a la energia total del canal, y si es debil. */
private fun bandLevelText(band: DoubleArray, totalMs: Double): String {
    val ratio = meanSquare(band) / totalMs
    return "nivel ${dbPow(ratio)} dB re total" + if (ratio < WEAK_BAND_RATIO) WEAK_MARK else ""
}

private fun reportEnvelope(sb: StringBuilder, mono: DoubleArray, monoSpec: FullSpec, fs: Double) {
    sb.section("5. Envolvente (RMS en ventanas de 50 ms)")
    envLines(sb, "Completa", envelopeStats(mono, fs))
    val totalMs = meanSquare(mono)
    for ((name, lo, hi) in SPLIT_BANDS) {
        val band = bandPass(monoSpec, fs, lo, hi)
        envLines(sb, "Banda $name (${bandLevelText(band, totalMs)}; sin 50 ms de bordes)", envelopeStats(band, fs))
    }
}

// ---------- 6. Transitorios ----------

private fun framePower(x: DoubleArray, t: Int, fft: Fft, win: DoubleArray): DoubleArray {
    val re = DoubleArray(TR_SIZE)
    val im = DoubleArray(TR_SIZE)
    val s = t * TR_HOP
    for (i in 0 until TR_SIZE) re[i] = x[s + i] * win[i]
    fft.transform(re, im)
    return DoubleArray(TR_SIZE / 2 + 1) { re[it] * re[it] + im[it] * im[it] }
}

/**
 * Frecuencia dominante (pico parabolico) de la trama t. Solo cuenta un maximo local real
 * dentro de 300-3000 Hz (sin contar los bins del borde); si no lo hay, devuelve null.
 */
private fun dominantFreq(x: DoubleArray, t: Int, fs: Double, fft: Fft, win: DoubleArray): Double? {
    val p = framePower(x, t, fft, win)
    val kLo = ceil(TR_LO * TR_SIZE / fs).toInt()
    val kHi = min(TR_SIZE / 2 - 1, floor(TR_HI * TR_SIZE / fs).toInt())
    var best = -1
    for (j in max(kLo, 1)..kHi) {
        if (p[j] > p[j - 1] && p[j] >= p[j + 1] && (best < 0 || p[j] > p[best])) best = j
    }
    if (best < 0) return null
    val a = p[best - 1]
    val b = p[best]
    val c = p[best + 1]
    val den = a - 2 * b + c
    // Con maximo local el corrimiento real esta en [-0.5, 0.5]; el clamp cubre el caso degenerado.
    val delta = if (den < 0.0) (0.5 * (a - c) / den).coerceIn(-0.5, 0.5) else 0.0
    return (best + delta) * fs / TR_SIZE
}

private fun reportTransients(sb: StringBuilder, mono: DoubleArray, fs: Double) {
    sb.section("6. Transitorios (STFT $TR_SIZE, salto $TR_HOP, energia ${TR_LO.toInt()}-${TR_HI.toInt()} Hz)")
    val frames = if (mono.size < TR_SIZE) 0 else (mono.size - TR_SIZE) / TR_HOP + 1
    if (frames < 4) {
        sb.ln("n/a (senal demasiado corta)")
        return
    }
    val fft = Fft(TR_SIZE)
    val win = hann(TR_SIZE)
    val kLo = ceil(TR_LO * TR_SIZE / fs).toInt()
    val kHi = min(TR_SIZE / 2, floor(TR_HI * TR_SIZE / fs).toInt())
    val e = DoubleArray(frames)
    for (t in 0 until frames) {
        val p = framePower(mono, t, fft, win)
        var s = 0.0
        for (k in kLo..kHi) s += p[k]
        e[t] = s
    }
    // Mediana movil centrada de 1 s (con suelo para no dividir por cero en silencio).
    val half = max(1, (TR_MEDIAN_S * fs / TR_HOP / 2).roundToInt())
    val base = DoubleArray(frames) { t ->
        max(median(e.copyOfRange(max(0, t - half), min(frames - 1, t + half) + 1)), EPS)
    }
    // Eventos: subida por encima de 4x la mediana, cierre al volver a 2x; refractario de 30 ms desde el inicio.
    val refr = ceil(TR_REFRACTORY_S * fs / TR_HOP).toInt()
    val events = ArrayList<Event>()
    var inEvent = false
    var onset = 0
    var nextAllowed = 0
    var peakRatio = 0.0
    for (t in 0 until frames) {
        val r = e[t] / base[t]
        if (inEvent) {
            if (r <= TR_END) {
                events.add(Event(onset, t, peakRatio))
                inEvent = false
            } else if (r > peakRatio) {
                peakRatio = r
            }
        } else if (r > TR_TRIGGER && t >= nextAllowed) {
            inEvent = true
            onset = t
            nextAllowed = t + refr
            peakRatio = r
        }
    }
    if (inEvent) events.add(Event(onset, frames, peakRatio))

    val seconds = mono.size / fs
    sb.ln("Eventos: ${events.size} (${fmtNum(events.size / seconds, 2)} por segundo; umbral ${TR_TRIGGER.toInt()}x mediana movil 1 s; refractario 30 ms)")
    if (events.isEmpty()) {
        sb.ln("  sin eventos")
        return
    }
    val durMs = DoubleArray(events.size) { (events[it].end - events[it].onset) * TR_HOP * 1000.0 / fs }
    val dMed = median(durMs.copyOf())
    val sorted = durMs.sortedArray()
    val p90 = sorted[ceil(0.9 * sorted.size).toInt() - 1]
    sb.ln("Duracion (ms hasta volver a 2x la mediana): mediana ${fmtNum(dMed, 1)} | p90 ${fmtNum(p90, 1)}")

    val top = events.sortedByDescending { it.ratio }.take(TR_TOP)
    var up = 0
    var down = 0
    var flat = 0
    var noPeak = 0
    var fMin = Double.POSITIVE_INFINITY
    var fMax = Double.NEGATIVE_INFINITY
    for (ev in top) {
        val f0 = dominantFreq(mono, ev.onset, fs, fft, win)
        val f1 = dominantFreq(mono, max(ev.onset, ev.end - 1), fs, fft, win)
        if (f0 == null || f1 == null) {
            noPeak++
            continue
        }
        when {
            f1 > f0 -> up++
            f1 < f0 -> down++
            else -> flat++
        }
        fMin = min(fMin, min(f0, f1))
        fMax = max(fMax, max(f0, f1))
    }
    val counted = up + down + flat
    val nTop = top.size
    sb.ln("Top $nTop eventos mas fuertes (ranking por pico E/mediana), frecuencia dominante inicio vs final:")
    if (counted == 0) {
        sb.ln("  n/a (ningun evento con maximo local en 300-3000 Hz)")
    } else {
        val c = counted.toDouble()
        sb.ln("  suben ${fmtNum(100 * up / c, 1)} % | bajan ${fmtNum(100 * down / c, 1)} % | sin cambio ${fmtNum(100 * flat / c, 1)} % (base: $counted eventos)")
        sb.ln("  rango de frecuencia dominante: ${fmtNum(fMin, 0)} - ${fmtNum(fMax, 0)} Hz")
    }
    if (noPeak > 0) sb.ln("  $noPeak de $nTop eventos sin maximo local en banda: excluidos de los porcentajes")
}

// ---------- 7. Estereo ----------

private fun pearson(a: DoubleArray, b: DoubleArray): Double {
    var ma = 0.0
    var mb = 0.0
    for (i in a.indices) {
        ma += a[i]
        mb += b[i]
    }
    ma /= a.size
    mb /= b.size
    var sab = 0.0
    var saa = 0.0
    var sbb = 0.0
    for (i in a.indices) {
        val da = a[i] - ma
        val db = b[i] - mb
        sab += da * db
        saa += da * da
        sbb += db * db
    }
    return if (saa > 0 && sbb > 0) sab / sqrt(saa * sbb) else Double.NaN
}

private fun reportStereo(sb: StringBuilder, l: DoubleArray, r: DoubleArray, fs: Double) {
    sb.section("7. Estereo (correlacion L/R)")
    sb.ln("Global: r = ${fmtNum(pearson(l, r), 3)}")
    val ls = fullSpec(l, fs)
    val rs = fullSpec(r, fs)
    val lTot = meanSquare(l)
    val rTot = meanSquare(r)
    for ((name, lo, hi) in SPLIT_BANDS) {
        val bl = bandPass(ls, fs, lo, hi)
        val br = bandPass(rs, fs, lo, hi)
        val weak = meanSquare(bl) < lTot * WEAK_BAND_RATIO || meanSquare(br) < rTot * WEAK_BAND_RATIO
        sb.ln("Banda $name: r = ${fmtNum(pearson(bl, br), 3)}" + if (weak) WEAK_MARK else "")
    }
}

// ---------- 8. No estacionariedad lenta ----------

private fun reportNonStationary(sb: StringBuilder, mono: DoubleArray, fs: Double) {
    sb.section("8. No estacionariedad lenta (RMS en ventanas de 2 s)")
    val win = max(1, (LONG_WINDOW_S * fs).roundToInt())
    val m = mono.size / win
    if (m < 2) {
        sb.ln("n/a (menos de dos ventanas de 2 s)")
        return
    }
    val rms = DoubleArray(m) { i ->
        var s = 0.0
        for (j in 0 until win) {
            val v = mono[i * win + j]
            s += v * v
        }
        sqrt(s / win)
    }
    var mx = 0.0
    var mn = Double.POSITIVE_INFINITY
    var silent = 0
    for (v in rms) {
        mx = max(mx, v)
        if (v > 0) mn = min(mn, v) else silent++
    }
    if (mn == Double.POSITIVE_INFINITY || mx <= 0) {
        sb.ln("n/a (senal en silencio)")
        return
    }
    sb.ln("Ventanas: $m (silencio digital: $silent)")
    sb.ln("RMS minimo ${dbAmp(mn)} dBFS, maximo ${dbAmp(mx)} dBFS")
    sb.ln("Cociente max/min: ${fmtNum(20 * log10(mx / mn), 2)} dB")
}
