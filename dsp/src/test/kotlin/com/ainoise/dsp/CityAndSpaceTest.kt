package com.ainoise.dsp

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertTrue

/** Medidas objetivas de CARS, CROWD, FOOTSTEPS, ENGINE y BRIDGE (escena urbana y nave estelar). */
class CityAndSpaceTest {
    private fun mono(s: Stereo): FloatArray = FloatArray(s.l.size) { 0.5f * (s.l[it] + s.r[it]) }

    /** Porcentaje de la potencia total (0..1) entre lo (incl.) y hi (excl.), con espectro de 8192 puntos. */
    private fun share(x: FloatArray, lo: Double, hi: Double): Double {
        val spec = avgPowerSpectrum(x, 8192)
        val binHz = SR / 8192.0
        var total = 0.0
        var band = 0.0
        for (j in spec.indices) {
            total += spec[j]
            val f = j * binHz
            if (f >= lo && f < hi) band += spec[j]
        }
        return band / total
    }

    /** Envolvente a 1 kHz: media del valor absoluto en bloques de 48 muestras. */
    private fun env1k(x: FloatArray): FloatArray =
        FloatArray(x.size / 48) { j ->
            var m = 0f
            for (k in 0 until 48) m += abs(x[j * 48 + k])
            m / 48
        }

    /** Potencia media de un espectro entre f1 y f2 (Hz), con binHz por bin. */
    private fun bandPower(spec: DoubleArray, binHz: Double, f1: Double, f2: Double): Double {
        var p = 0.0
        var n = 0
        for (j in spec.indices) {
            val f = j * binHz
            if (f >= f1 && f <= f2) {
                p += spec[j]
                n++
            }
        }
        return p / maxOf(n, 1)
    }

    /** Tramos (índices de inicio y fin, exclusivo) donde x supera thr. */
    private fun runsAbove(x: DoubleArray, thr: Double): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = -1
        for (k in x.indices) {
            if (x[k] >= thr) {
                if (start < 0) start = k
            } else if (start >= 0) {
                out.add(start until k)
                start = -1
            }
        }
        if (start >= 0) out.add(start until x.size)
        return out
    }

    // --- motor de nave ---

    @Test
    fun engineHasHarmonicPeaksAndMostEnergyBelow1500Hz() {
        val x = mono(renderGen(SoundType.ENGINE, 30, 0.5f, 0.5f, seed = 11L))
        val spec = avgPowerSpectrum(x, 16384)
        val binHz = SR / 16384.0
        val f0 = 48.0 + 42.0 * 0.5 // fundamental nominal con tone 0.5
        for (h in 1..5) {
            val peak = bandPower(spec, binHz, h * f0 - 4.0, h * f0 + 4.0)
            val valley = bandPower(spec, binHz, (h + 0.5) * f0 - 4.0, (h + 0.5) * f0 + 4.0)
            assertTrue(peak > 10 * valley, "motor: armónico $h ($peak) no destaca sobre el valle ($valley)")
        }
        val low = share(x, 0.0, 1500.0)
        assertTrue(low >= 0.95, "motor: energía < 1.5 kHz = $low")
    }

    @Test
    fun engineLevelIsSteadyOverSeconds() {
        // RMS por ventanas de 1 s: ninguna se aparta más de un 20 % de la media (respiración 10 % y batidos suaves),
        // en L y en la suma a mono (L y R van en cuadratura, así que la suma no bate)
        val s = renderGen(SoundType.ENGINE, 30, 0.5f, 0.5f, seed = 11L)
        for ((name, x) in listOf("L" to s.l, "mono" to mono(s))) {
            val w = windowRms(x, SR)
            val mean = w.average()
            val dev = w.maxOf { abs(it - mean) } / mean
            assertTrue(dev < 0.2, "motor ($name): desviación máxima del RMS por segundo = $dev")
        }
    }

    @Test
    fun sparseTypesAreAudibleInTheFirstFiveSecondsForAnySeed() {
        // el arranque no puede caer en silencio: el primer evento llega antes de 2 s
        for (type in listOf(SoundType.CARS, SoundType.FOOTSTEPS, SoundType.BRIDGE)) {
            for (seed in 1L..4L) {
                val x = mono(renderGen(type, 5, 0.5f, 0.5f, seed = seed))
                val peak = x.maxOf { abs(it) }
                assertTrue(peak >= 0.05f, "$type seed $seed: pico en los primeros 5 s = $peak")
            }
        }
    }

    // --- murmullo ---

    @Test
    fun crowdEnergyPeaksBetween150HzAnd3500Hz() {
        val x = mono(renderGen(SoundType.CROWD, 30, 0.5f, 0.5f, seed = 11L))
        val band = share(x, 150.0, 3500.0)
        assertTrue(band > share(x, 0.0, 150.0) && band > share(x, 3500.0, 1e9), "murmullo: banda 150-3500 Hz = $band")
        assertTrue(band >= 0.5, "murmullo: energía 150-3500 Hz = $band")
    }

    @Test
    fun crowdEnvelopeModulatesAtSyllableRate() {
        val e = env1k(mono(renderGen(SoundType.CROWD, 30, 0.5f, 0.5f, seed = 11L)))
        val mean = e.average().toFloat()
        val centred = FloatArray(e.size) { e[it] - mean }
        val spec = avgPowerSpectrum(centred, 1024)
        val binHz = 1000.0 / 1024
        val syll = bandPower(spec, binHz, 2.0, 8.0) * (8.0 - 2.0)
        val all = bandPower(spec, binHz, 0.5, 20.0) * (20.0 - 0.5)
        assertTrue(syll / all >= 0.4, "murmullo: parte de la envolvente en 2-8 Hz = ${syll / all}")
    }

    // --- coches ---

    @Test
    fun carsArePassesWithLongSilencesBetween() {
        val m = mono(renderGen(SoundType.CARS, 90, 0.5f, 0.5f, seed = 11L))
        val w = windowRms(m, SR / 10) // 100 ms
        val peak = w.max()
        val silent = w.count { it < 0.05 * peak }.toDouble() / w.size
        assertTrue(silent >= 0.3, "coches: fracción de silencio = $silent")
        val runs = runsAbove(w, 0.2 * peak).filter { it.last - it.first >= 10 } // pasos de al menos 1 s
        assertTrue(runs.size >= 3, "coches: pasos detectados = ${runs.size}")
        val durations = runs.map { (it.last - it.first + 1) / 10.0 }.sorted()
        val median = durations[durations.size / 2]
        assertTrue(median in 2.0..7.0, "coches: duración mediana de un paso = $median s")
    }

    @Test
    fun carsMoveAcrossTheStereoFieldDuringAPass() {
        // durante un paso la relación L/R cambia: en el primer y último tercio del paso, la diferencia de nivel
        // en dB cambia al menos 4 dB en algún paso
        val s = renderGen(SoundType.CARS, 90, 0.5f, 0.5f, seed = 11L)
        val wl = windowRms(s.l, SR / 10)
        val wr = windowRms(s.r, SR / 10)
        val env = DoubleArray(wl.size) { wl[it] + wr[it] }
        val peak = env.max()
        var maxShift = 0.0
        for (run in runsAbove(env, 0.2 * peak).filter { it.last - it.first >= 20 }) {
            val third = (run.last - run.first + 1) / 3
            fun ratioDb(from: Int, to: Int): Double {
                var l = 0.0
                var r = 0.0
                for (k in from until to) {
                    l += wl[k] * wl[k]
                    r += wr[k] * wr[k]
                }
                return 10 * log10((l + 1e-12) / (r + 1e-12))
            }
            val first = ratioDb(run.first, run.first + third)
            val last = ratioDb(run.last + 1 - third, run.last + 1)
            maxShift = maxOf(maxShift, abs(last - first))
        }
        assertTrue(maxShift >= 4.0, "coches: mayor desplazamiento L/R en un paso = $maxShift dB")
    }

    // --- pasos ---

    @Test
    fun footstepsPulseAtWalkingCadenceAndStopBetweenBouts() {
        val e = env1k(mono(renderGen(SoundType.FOOTSTEPS, 120, 0.5f, 0.5f, seed = 11L)))
        // suavizado de 50 ms para tomar un máximo por golpe
        val sm = FloatArray(e.size)
        var acc = 0f
        for (k in e.indices) {
            acc += e[k]
            if (k >= 50) acc -= e[k - 50]
            sm[k] = acc / 50f
        }
        val top = sm.max()
        val peaks = ArrayList<Int>()
        for (k in 1 until sm.size - 1) {
            if (sm[k] > 0.2f * top && sm[k] >= sm[k - 1] && sm[k] > sm[k + 1] && (peaks.isEmpty() || k - peaks.last() >= 300)) {
                peaks.add(k)
            }
        }
        val gaps = peaks.zipWithNext { a, b -> (b - a) / 1000.0 }
        val cadence = gaps.filter { it < 0.9 }.sorted()
        assertTrue(cadence.size >= 10, "pasos: intervalos de marcha = ${cadence.size}")
        val median = cadence[cadence.size / 2]
        assertTrue(median in 0.47..0.67, "pasos: intervalo mediano = $median s (1.5-2.1 pasos/s)")
        assertTrue(gaps.any { it > 3.0 }, "pasos: no hay silencio de más de 3 s entre tramos")
    }

    // --- puente de mando ---

    @Test
    fun bridgeNotesSitBetween1100And3400Hz() {
        val x = mono(renderGen(SoundType.BRIDGE, 60, 0.5f, 0.5f, seed = 11L))
        val inBand = share(x, 1100.0, 3400.0)
        val below = share(x, 0.0, 4500.0)
        assertTrue(inBand >= 0.5, "puente: energía 1.1-3.4 kHz = $inBand")
        assertTrue(below >= 0.5, "puente: energía < 4.5 kHz = $below")
    }
}
