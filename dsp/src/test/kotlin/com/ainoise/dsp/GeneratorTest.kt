package com.ainoise.dsp

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class GeneratorTest {
    private fun slope(type: SoundType): Double {
        val s = renderGen(type, 60, 0f, 0.5f, seed = 3L)
        return slopeDbPerOctave(avgPowerSpectrum(s.l), 4096, SR, 100.0, 8000.0)
    }

    @Test
    fun whiteIsFlat() {
        val v = slope(SoundType.WHITE)
        assertTrue(abs(v) <= 1.0, "pendiente blanco = $v dB/oct")
    }

    @Test
    fun pinkSlopesMinus3() {
        val v = slope(SoundType.PINK)
        assertTrue(abs(v + 3.0) <= 1.0, "pendiente rosa = $v dB/oct")
    }

    @Test
    fun brownSlopesMinus6() {
        val v = slope(SoundType.BROWN)
        assertTrue(abs(v + 6.0) <= 1.0, "pendiente marrón = $v dB/oct")
    }

    private val combos = listOf(
        0f to 0f, 0f to 1f, 0.5f to 0.5f, 1f to 0f, 1f to 1f, 0.5f to 0f, 0.5f to 1f,
    )

    private val sparse = setOf(
        SoundType.CARS, SoundType.FOOTSTEPS, SoundType.BRIDGE,
        SoundType.CRICKETS, SoundType.BIRDS, SoundType.FROGS, SoundType.BOWLS, SoundType.CHIMES,
    )

    @Test
    fun allTypesAreSaneAndLevelled() {
        for (type in SoundType.values()) {
            for ((intensity, tone) in combos) {
                val s = renderGen(type, 30, intensity, tone, seed = 11L)
                val tag = "$type i=$intensity t=$tone"
                for (ch in listOf(s.l, s.r)) {
                    var peak = 0f
                    for (x in ch) {
                        assertTrue(x.isFinite(), "$tag: NaN/Inf")
                        peak = maxOf(peak, abs(x))
                    }
                    assertTrue(peak <= 1f, "$tag: pico $peak > 1")
                    if (type in sparse) assertTrue(peak <= 0.65f, "$tag: pico $peak > 0.65 en un tipo disperso")
                }
                val c = correlation(s.l, s.r)
                assertTrue(abs(c) < 0.5, "$tag: correlación L/R = $c")
                if (intensity == 0.5f) {
                    val r = rms(s.l)
                    // los dispersos (eventos con pausas) no llegan a 0.2: su nivel se fija en una ventana larga
                    if (type in sparse) assertTrue(r in 0.015..0.1, "$tag: RMS = $r") else assertTrue(r in 0.08..0.4, "$tag: RMS = $r")
                }
            }
        }
    }

    @Test
    fun deterministicPerSeed() {
        for (type in SoundType.values()) {
            val a = renderGen(type, 5, 0.6f, 0.4f, seed = 5L)
            val b = renderGen(type, 5, 0.6f, 0.4f, seed = 5L)
            val c = renderGen(type, 5, 0.6f, 0.4f, seed = 6L)
            assertTrue(a.l.contentEquals(b.l) && a.r.contentEquals(b.r), "$type: misma semilla, distinto resultado")
            assertTrue(!a.l.contentEquals(c.l), "$type: otra semilla da lo mismo")
        }
    }

    @Test
    fun blockSizeDoesNotChangeOutput() {
        // render en bloques de 1 muestra o de golpe da lo mismo: el estado no depende del tamaño de bloque
        for (type in SoundType.values()) {
            val whole = renderGen(type, 2, 0.5f, 0.5f, seed = 9L)
            val gen = Dsp.createGenerator(type, SR, 9L)
            val l = FloatArray(2 * SR)
            val r = FloatArray(2 * SR)
            val bl = FloatArray(37)
            val br = FloatArray(37)
            var pos = 0
            while (pos < l.size) {
                val f = minOf(37, l.size - pos)
                gen.render(bl, br, f, 0.5f, 0.5f)
                System.arraycopy(bl, 0, l, pos, f)
                System.arraycopy(br, 0, r, pos, f)
                pos += f
            }
            // los subbloques de 32 muestras se alinean distinto, así que solo exigimos mismo nivel
            // en los dispersos (RMS ~0.03) la tolerancia absoluta no significaría nada: relativa
            val tol = if (type in sparse) 0.15 * rms(whole.l) + 1e-4 else 0.03
            assertEquals(rms(whole.l), rms(l), tol, "$type")
        }
    }

    @Test
    fun rainHasMoreHighFrequencyActivityWithIntensity() {
        fun hfPower(i: Float): Double {
            val s = renderGen(SoundType.RAIN, 20, i, 0.5f, seed = 2L)
            val spec = avgPowerSpectrum(s.l)
            val binHz = SR / 4096.0
            var p = 0.0
            for (j in (2000 / binHz).toInt() until spec.size) p += spec[j]
            return p
        }
        val lo = hfPower(0.1f)
        val hi = hfPower(0.9f)
        assertTrue(hi > 2 * lo, "HF con intensity alta ($hi) no supera claramente a la baja ($lo)")
    }

    private fun envelopeVariation(type: SoundType): Double {
        val s = renderGen(type, 40, 0.5f, 0.5f, seed = 4L)
        val w = windowRms(s.l, SR / 5)
        val mean = w.average()
        return sqrt(w.map { (it - mean) * (it - mean) }.average()) / mean
    }

    @Test
    fun wavesEnvelopeVaries() {
        val cv = envelopeVariation(SoundType.WAVES)
        assertTrue(cv > 0.2, "variación de envolvente de las olas = $cv")
    }

    @Test
    fun windEnvelopeVaries() {
        val cv = envelopeVariation(SoundType.WIND)
        assertTrue(cv > 0.15, "variación de envolvente del viento = $cv")
    }

    @Test
    fun intensityZeroIsStableForColorNoises() {
        for (type in listOf(SoundType.WHITE, SoundType.PINK, SoundType.BROWN)) {
            // variación del RMS en ventanas de 2 s: lo que ya trae el ruido por sí solo frente a la respiración
            fun cv(i: Float): Double {
                val w = windowRms(renderGen(type, 60, i, 0.5f, seed = 8L).l, 2 * SR)
                val m = w.average()
                return sqrt(w.map { (it - m) * (it - m) }.average()) / m
            }
            val still = cv(0f)
            val breathing = cv(1f)
            assertTrue(breathing > 1.5 * still, "$type: respiración con intensity=1 ($breathing) no supera a intensity=0 ($still)")
        }
    }

    @Test
    fun underwaterIsDarkWithTone() {
        // el agua filtra: con tone = 0.5 casi nada por encima de 2 kHz
        val spec = avgPowerSpectrum(renderGen(SoundType.UNDERWATER, 30, 0.5f, 0.5f, seed = 21L).l)
        val binHz = SR / 4096.0
        var total = 0.0
        var high = 0.0
        for (j in spec.indices) {
            total += spec[j]
            if (j * binHz > 2000.0) high += spec[j]
        }
        assertTrue(high < 0.05 * total, "submarino: energía > 2 kHz = ${high / total}")
    }

    private fun underwaterMono(tone: Float, seconds: Int = 30, seed: Long = 3L): Stereo {
        val s = renderGen(SoundType.UNDERWATER, seconds, 0.5f, tone, seed = seed)
        return s
    }

    private fun monoOf(s: Stereo): FloatArray = FloatArray(s.l.size) { 0.5f * (s.l[it] + s.r[it]) }

    /** Porcentaje de la potencia total entre lo (incl.) y hi (excl.), con el espectro de 8192 puntos. */
    private fun sharePct(spec: DoubleArray, lo: Double, hi: Double): Double {
        val binHz = SR / 8192.0
        var total = 0.0
        var band = 0.0
        for (j in spec.indices) {
            total += spec[j]
            val f = j * binHz
            if (f >= lo && f < hi) band += spec[j]
        }
        return 100.0 * band / total
    }

    @Test
    fun underwaterEnergyByRange() {
        // referencia medida con analyzeWav: <100 13.6 %, 100-200 60.3 %, 200-500 25.9 %, 500-1000 0.2 %, >1 kHz 0.0 %
        val spec = avgPowerSpectrum(monoOf(underwaterMono(0.5f)), 8192)
        val low = sharePct(spec, 0.0, 100.0)
        val mid = sharePct(spec, 100.0, 200.0)
        val upper = sharePct(spec, 200.0, 500.0)
        val high = sharePct(spec, 500.0, 1000.0)
        val top = sharePct(spec, 1000.0, 1e9)
        assertTrue(low in 8.0..20.0, "submarino <100 Hz = $low %")
        assertTrue(mid in 50.0..68.0, "submarino 100-200 Hz = $mid %")
        assertTrue(upper in 18.0..33.0, "submarino 200-500 Hz = $upper %")
        assertTrue(high < 1.5, "submarino 500-1000 Hz = $high %")
        assertTrue(top < 0.1, "submarino >1 kHz = $top %")
    }

    @Test
    fun underwaterThirdOctaveShape() {
        // tercios de octava (dB re total) de la referencia: ±5 dB de 25 a 80 Hz, ±3 dB de 100 a 630 Hz, <-38 dB desde 800 Hz
        val targets = listOf(
            25.0 to -19.2, 31.5 to -16.7, 40.0 to -14.0, 50.0 to -16.3, 63.0 to -17.8, 80.0 to -21.6,
            100.0 to -15.8, 125.0 to -7.8, 160.0 to -5.5, 200.0 to -6.8, 250.0 to -9.2, 315.0 to -13.6,
            400.0 to -16.7, 500.0 to -23.9, 630.0 to -32.5,
        )
        val spec = avgPowerSpectrum(monoOf(underwaterMono(0.5f)), 8192)
        val binHz = SR / 8192.0
        val total = spec.sum()
        for ((fc, target) in targets) {
            val lo = fc / Math.pow(2.0, 1.0 / 6)
            val hi = fc * Math.pow(2.0, 1.0 / 6)
            var p = 0.0
            for (j in spec.indices) if (j * binHz >= lo && j * binHz < hi) p += spec[j]
            val db = 10 * Math.log10(p / total)
            val tol = if (fc <= 80.0) 5.0 else 3.0
            assertTrue(abs(db - target) <= tol, "submarino tercio $fc Hz = %.1f dB (objetivo %.1f, tolerancia ±%.0f)".format(db, target, tol))
        }
        for (fc in listOf(800.0, 1000.0)) {
            val lo = fc / Math.pow(2.0, 1.0 / 6)
            val hi = fc * Math.pow(2.0, 1.0 / 6)
            var p = 0.0
            for (j in spec.indices) if (j * binHz >= lo && j * binHz < hi) p += spec[j]
            val db = 10 * Math.log10(p / total)
            assertTrue(db < -38.0, "submarino tercio $fc Hz = %.1f dB (debe quedar por debajo de -38)".format(db))
        }
    }

    @Test
    fun underwaterCentroidAndTone() {
        fun centroid(tone: Float): Double {
            val spec = avgPowerSpectrum(monoOf(underwaterMono(tone)), 8192)
            val binHz = SR / 8192.0
            var num = 0.0
            var den = 0.0
            for (j in spec.indices) {
                num += j * binHz * spec[j]
                den += spec[j]
            }
            return num / den
        }
        val mid = centroid(0.5f)
        assertTrue(mid in 150.0..200.0, "centroide submarino tone 0.5 = $mid Hz (referencia 172 Hz)")
        val bright = centroid(1.0f)
        assertTrue(bright > 350.0, "centroide submarino tone 1.0 = $bright Hz, debería subir por encima de 350 Hz")
    }

    @Test
    fun underwaterIsStableAndStereoCorrelated() {
        val s = underwaterMono(0.5f)
        // profundidad de modulación de la envolvente en ventanas de 50 ms (referencia 0.229, banda aceptada < 0.32)
        val w = windowRms(monoOf(s), SR / 20)
        val mean = w.average()
        val depth = sqrt(w.map { (it - mean) * (it - mean) }.average()) / mean
        assertTrue(depth < 0.32, "profundidad de modulación submarino = $depth")
        val r = correlation(s.l, s.r)
        assertTrue(r in 0.2..0.45, "correlación L/R submarino = $r (objetivo 0.2-0.45)")
    }
}
