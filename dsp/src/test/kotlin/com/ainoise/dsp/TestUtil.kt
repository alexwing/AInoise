package com.ainoise.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sqrt

const val SR = 48000

class Stereo(val l: FloatArray, val r: FloatArray)

/** Renderiza `seconds` de un generador en bloques de 480 muestras. */
fun renderGen(type: SoundType, seconds: Int, intensity: Float, tone: Float, seed: Long = 1L, sr: Int = SR): Stereo {
    val gen = Dsp.createGenerator(type, sr, seed)
    val n = seconds * sr
    val l = FloatArray(n)
    val r = FloatArray(n)
    val bl = FloatArray(480)
    val br = FloatArray(480)
    var pos = 0
    while (pos < n) {
        val f = minOf(480, n - pos)
        gen.render(bl, br, f, intensity, tone)
        System.arraycopy(bl, 0, l, pos, f)
        System.arraycopy(br, 0, r, pos, f)
        pos += f
    }
    return Stereo(l, r)
}

fun rms(x: FloatArray, from: Int = 0, to: Int = x.size): Double {
    var s = 0.0
    for (i in from until to) s += x[i].toDouble() * x[i]
    return sqrt(s / (to - from))
}

fun correlation(a: FloatArray, b: FloatArray): Double {
    var sab = 0.0
    var saa = 0.0
    var sbb = 0.0
    for (i in a.indices) {
        sab += a[i].toDouble() * b[i]
        saa += a[i].toDouble() * a[i]
        sbb += b[i].toDouble() * b[i]
    }
    return sab / sqrt(saa * sbb + 1e-30)
}

/** RMS en ventanas de `windowSamples`. */
fun windowRms(x: FloatArray, windowSamples: Int): DoubleArray =
    DoubleArray(x.size / windowSamples) { rms(x, it * windowSamples, (it + 1) * windowSamples) }

/** Espectro de potencia medio (promedio de FFT de 4096 con Hann y 50 % de solape). */
fun avgPowerSpectrum(x: FloatArray, size: Int = 4096): DoubleArray {
    val fft = Fft(size)
    val re = DoubleArray(size)
    val im = DoubleArray(size)
    val acc = DoubleArray(size / 2)
    var count = 0
    var pos = 0
    while (pos + size <= x.size) {
        for (i in 0 until size) {
            re[i] = x[pos + i] * (0.5 - 0.5 * cos(2 * PI * i / size))
            im[i] = 0.0
        }
        fft.transform(re, im)
        for (j in acc.indices) acc[j] += re[j] * re[j] + im[j] * im[j]
        count++
        pos += size / 2
    }
    for (j in acc.indices) acc[j] /= count
    return acc
}

/** Pendiente (dB/octava) por regresión sobre la potencia por octavas fraccionarias entre f1 y f2. */
fun slopeDbPerOctave(spec: DoubleArray, size: Int, sr: Int, f1: Double, f2: Double): Double {
    val binHz = sr.toDouble() / size
    val xs = ArrayList<Double>()
    val ys = ArrayList<Double>()
    var lo = f1
    while (lo * Math.pow(2.0, 1.0 / 3) <= f2 * 1.0001) {
        val hi = lo * Math.pow(2.0, 1.0 / 3)
        val j0 = Math.ceil(lo / binHz).toInt()
        val j1 = Math.ceil(hi / binHz).toInt()
        var s = 0.0
        for (j in j0 until j1) s += spec[j]
        val p = s / (j1 - j0) // densidad espectral media
        xs.add(Math.log(Math.sqrt(lo * hi)) / Math.log(2.0))
        ys.add(10 * log10(p))
        lo = hi
    }
    val mx = xs.average()
    val my = ys.average()
    var sxy = 0.0
    var sxx = 0.0
    for (i in xs.indices) {
        sxy += (xs[i] - mx) * (ys[i] - my)
        sxx += (xs[i] - mx) * (xs[i] - mx)
    }
    return sxy / sxx
}

fun dbPower(p: Double): Double = 10 * log10(maxOf(p, 1e-12))
