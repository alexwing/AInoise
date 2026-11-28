package com.ainoise.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** FFT radix-2 in situ, tamaño potencia de 2, con tablas precalculadas. */
internal class Fft(val size: Int) {
    private val cosT = DoubleArray(size / 2) { cos(2.0 * PI * it / size) }
    private val sinT = DoubleArray(size / 2) { -sin(2.0 * PI * it / size) }
    private val rev = IntArray(size)

    init {
        require(size >= 2 && size and (size - 1) == 0) { "size debe ser potencia de 2" }
        var bits = 0
        while (1 shl bits < size) bits++
        for (i in 0 until size) rev[i] = Integer.reverse(i) ushr (32 - bits)
    }

    fun transform(re: DoubleArray, im: DoubleArray) {
        for (i in 0 until size) {
            val j = rev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= size) {
            val half = len / 2
            val step = size / len
            var start = 0
            while (start < size) {
                var k = 0
                for (j in start until start + half) {
                    val wr = cosT[k]
                    val wi = sinT[k]
                    val xr = re[j + half] * wr - im[j + half] * wi
                    val xi = re[j + half] * wi + im[j + half] * wr
                    re[j + half] = re[j] - xr
                    im[j + half] = im[j] - xi
                    re[j] += xr
                    im[j] += xi
                    k += step
                }
                start += len
            }
            len *= 2
        }
    }
}
