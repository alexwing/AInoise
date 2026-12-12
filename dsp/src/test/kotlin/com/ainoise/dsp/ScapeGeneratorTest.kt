package com.ainoise.dsp

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Los tipos de escena: ciudad (y sus coches, murmullo y pasos), motor y puente de nave, grillos, pájaros, ranas, cuencos, campanillas y pad. */
class ScapeGeneratorTest {
    private val newTypes = listOf(
        SoundType.CITY, SoundType.CARS, SoundType.CROWD, SoundType.FOOTSTEPS, SoundType.ENGINE, SoundType.BRIDGE,
        SoundType.CRICKETS, SoundType.BIRDS, SoundType.FROGS, SoundType.BOWLS, SoundType.CHIMES, SoundType.PAD,
    )

    private fun monoOf(s: Stereo): FloatArray = FloatArray(s.l.size) { 0.5f * (s.l[it] + s.r[it]) }

    /** Porcentaje (0..1) de la potencia total entre lo (incl.) y hi (excl.), con espectro de 8192 puntos. */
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

    private fun centroid(x: FloatArray): Double {
        val spec = avgPowerSpectrum(x, 8192)
        val binHz = SR / 8192.0
        var num = 0.0
        var den = 0.0
        for (j in spec.indices) {
            num += j * binHz * spec[j]
            den += spec[j]
        }
        return num / den
    }

    private fun cv(w: DoubleArray): Double {
        val m = w.average()
        return sqrt(w.map { (it - m) * (it - m) }.average()) / m
    }

    /** Espectro de la envolvente rectificada (1 kHz de muestreo) y Hz por bin. */
    private fun envSpectrum(x: FloatArray): Pair<DoubleArray, Double> {
        val env = FloatArray(x.size / 48) { j -> var m = 0f; for (k in 0 until 48) m += abs(x[j * 48 + k]); m / 48 }
        return Pair(avgPowerSpectrum(env, 1024), 1000.0 / 1024)
    }

    /** Frecuencia del bin de máxima potencia entre lo y hi. */
    private fun peakHz(spec: DoubleArray, binHz: Double, lo: Double, hi: Double): Double {
        var best = -1
        for (j in spec.indices) {
            val f = j * binHz
            if (f in lo..hi && (best < 0 || spec[j] > spec[best])) best = j
        }
        return best * binHz
    }

    private fun mono(type: SoundType, seconds: Int, i: Float, t: Float, seed: Long = 3L): FloatArray =
        monoOf(renderGen(type, seconds, i, t, seed))

    // --- ciudad ---

    @Test
    fun cityRumbleIsLow() {
        val x = mono(SoundType.CITY, 60, 0.5f, 0.5f)
        val low = share(x, 0.0, 500.0)
        assertTrue(low >= 0.8, "ciudad: energía < 500 Hz = $low")
        val c = centroid(x)
        assertTrue(c < 400.0, "centroide ciudad = $c Hz")
    }

    @Test
    fun cityToneBringsItCloser() {
        val far = centroid(mono(SoundType.CITY, 40, 0.5f, 0f))
        val near = centroid(mono(SoundType.CITY, 40, 0.5f, 1f))
        assertTrue(near > 2 * far, "centroide ciudad tone 1 = $near, tone 0 = $far")
    }

    @Test
    fun cityTrafficAddsMidEnergy() {
        // los coches son oleadas de ruido en banda: con más tráfico crece la energía de 250-1500 Hz
        fun band(i: Float): Double {
            val x = mono(SoundType.CITY, 60, i, 0.5f)
            return share(x, 250.0, 1500.0) * rms(x) * rms(x)
        }
        val sparse = band(0f)
        val busy = band(1f)
        assertTrue(busy > 1.5 * sparse, "energía 250-1500 Hz: tráfico denso $busy, ligero $sparse")
    }

    @Test
    fun cityCarsMoveAcrossTheStereoField() {
        // un coche cruza el estéreo: la razón L/R de la energía de 0.5 s cambia de signo a lo largo del tiempo
        val s = renderGen(SoundType.CITY, 90, 0.2f, 0.7f, seed = 5L)
        val wl = windowRms(s.l, SR / 2)
        val wr = windowRms(s.r, SR / 2)
        val ratios = wl.indices.map { 20 * log10(wl[it] / wr[it]) }
        assertTrue(ratios.any { it > 0.8 } && ratios.any { it < -0.8 }, "razón L/R entre ${ratios.min()} y ${ratios.max()} dB")
    }

    // --- grillos ---

    @Test
    fun cricketsSitAround2To4kHz() {
        // O. henryi (2,8 kHz) a O. pini (3,5 kHz): casi toda la energía entre 2.4 y 4 kHz
        val x = mono(SoundType.CRICKETS, 60, 0.5f, 0.5f)
        val band = share(x, 2400.0, 4000.0)
        assertTrue(band >= 0.85, "grillos: energía 2.4-4 kHz = $band")
    }

    @Test
    fun cricketsToneMovesTheCarrier() {
        val lo = centroid(mono(SoundType.CRICKETS, 30, 0.5f, 0f))
        val hi = centroid(mono(SoundType.CRICKETS, 30, 0.5f, 1f))
        assertTrue(lo in 2600.0..3000.0, "portadora tone 0 = $lo Hz")
        assertTrue(hi in 3300.0..3700.0, "portadora tone 1 = $hi Hz")
    }

    @Test
    fun cricketTrillIsAmplitudeModulatedAt35To60Hz() {
        // intensity 0 canta un solo grillo: la envolvente oscila a su tasa de pulso (40-55 Hz)
        val (spec, binHz) = envSpectrum(renderGen(SoundType.CRICKETS, 60, 0f, 0.5f, seed = 11L).l)
        val f = peakHz(spec, binHz, 5.0, 150.0)
        assertTrue(f in 35.0..60.0, "grillo: modulación de amplitud en $f Hz")
    }

    @Test
    fun cricketsAreSoftAt05() {
        // nivel bajo y sin clics: RMS <= 0.05 a intensity 0.5 y pico muy por debajo de 1
        val s = renderGen(SoundType.CRICKETS, 60, 0.5f, 0.5f, seed = 11L)
        assertTrue(rms(s.l) <= 0.05, "grillos: RMS a intensity 0.5 = ${rms(s.l)}")
        assertTrue(s.l.maxOf { abs(it) } <= 0.3f, "grillos: pico ${s.l.maxOf { abs(it) }}")
    }

    @Test
    fun cricketsPauseAndGrowWithIntensity() {
        // a intensity 0 canta un grillo en frases de 3-9 s con pausas: hay ventanas de 50 ms casi mudas
        val few = renderGen(SoundType.CRICKETS, 60, 0f, 0.5f, seed = 11L).l
        val w = windowRms(few, SR / 20)
        val peak = w.max()
        val quiet = w.count { it < 0.05 * peak }.toDouble() / w.size
        assertTrue(quiet > 0.3, "grillos: ventanas casi mudas = $quiet")
        val soft = rms(renderGen(SoundType.CRICKETS, 60, 0.1f, 0.5f, seed = 6L).l)
        val loud = rms(renderGen(SoundType.CRICKETS, 60, 1f, 0.5f, seed = 6L).l)
        assertTrue(loud > 2 * soft, "grillos: RMS con intensity 1 = $loud, con 0.1 = $soft")
    }

    // --- pájaros ---

    @Test
    fun birdsAreWhistles() {
        val x = mono(SoundType.BIRDS, 60, 0.7f, 0.5f)
        val band = share(x, 1800.0, 7000.0)
        assertTrue(band >= 0.9, "pájaros: energía 1.8-7 kHz = $band")
        val lo = centroid(mono(SoundType.BIRDS, 60, 0.7f, 0f))
        val hi = centroid(mono(SoundType.BIRDS, 60, 0.7f, 1f))
        assertTrue(hi > lo + 1500.0, "registro: centroide tone 1 = $hi, tone 0 = $lo")
    }

    @Test
    fun birdsSpreadAcrossTheStereoField() {
        val s = renderGen(SoundType.BIRDS, 120, 0.9f, 0.5f, seed = 4L)
        val wl = windowRms(s.l, SR / 10)
        val wr = windowRms(s.r, SR / 10)
        val loud = wl.indices.filter { maxOf(wl[it], wr[it]) > 0.003 }
        assertTrue(loud.size > 100, "ventanas con canto = ${loud.size}")
        val left = loud.count { wl[it] > 2 * wr[it] }
        val right = loud.count { wr[it] > 2 * wl[it] }
        assertTrue(left > 0.08 * loud.size && right > 0.08 * loud.size, "cantos muy a la izquierda $left, a la derecha $right de ${loud.size}")
    }

    @Test
    fun birdsSingMoreWithIntensity() {
        fun total(i: Float): Double = (1L..3L).sumOf { rms(renderGen(SoundType.BIRDS, 120, i, 0.5f, seed = it).l) }
        val soft = total(0.1f)
        val busy = total(0.9f)
        assertTrue(busy > 1.5 * soft, "pájaros: RMS con intensity 0.9 = $busy, con 0.1 = $soft")
    }

    // --- ranas ---

    @Test
    fun frogsLiveInTheLowMids() {
        // f1 en 380-900 Hz, f2 ~2.2-2.6 veces mayor y paso bajo a 2.75 kHz: el grueso entre 250 Hz y 3 kHz
        val x = mono(SoundType.FROGS, 60, 0.5f, 0.5f)
        val band = share(x, 250.0, 3000.0)
        assertTrue(band >= 0.9, "ranas: energía 250-3000 Hz = $band")
        val lo = centroid(mono(SoundType.FROGS, 60, 0.5f, 0f))
        val hi = centroid(mono(SoundType.FROGS, 60, 0.5f, 1f))
        assertTrue(hi > 1.3 * lo, "registro: centroide tone 1 = $hi, tone 0 = $lo")
    }

    @Test
    fun frogsCroakInPulses() {
        // cada croar es un tren de pulsos (periodo 22-55 ms): la envolvente tiene su pico entre 18 y 45 Hz
        val (spec, binHz) = envSpectrum(renderGen(SoundType.FROGS, 60, 0.5f, 0.5f, seed = 11L).l)
        val f = peakHz(spec, binHz, 10.0, 60.0)
        assertTrue(f in 18.0..45.0, "ranas: periodicidad de pulsos = $f Hz")
    }

    @Test
    fun frogsRestBetweenCalls() {
        // intensity 0: las ranas se turnan y, entre dos llamadas, la envolvente cae a casi cero al menos 1 s
        val w = windowRms(renderGen(SoundType.FROGS, 120, 0f, 0.5f, seed = 11L).l, SR / 100) // ventanas de 10 ms
        val peak = w.max()
        val runs = ArrayList<Int>()
        var run = 0
        var seenSound = false
        for (v in w) {
            if (v < 0.01 * peak) {
                run++
            } else {
                if (seenSound && run > 0) runs.add(run)
                seenSound = true
                run = 0
            }
        }
        // los huecos entre pulsos de una llamada duran < 60 ms; por encima de 0.2 s son silencios entre llamadas
        val calls = runs.filter { it >= 20 }
        assertTrue(calls.size >= 10, "ranas: solo ${calls.size} silencios entre llamadas")
        val shortest = calls.min() / 100.0
        assertTrue(shortest >= 0.95, "ranas: silencio más corto entre llamadas = $shortest s")
    }

    @Test
    fun frogChoirGrowsWithIntensity() {
        fun total(i: Float): Double = (1L..3L).sumOf { rms(renderGen(SoundType.FROGS, 90, i, 0.5f, seed = it).l) }
        val small = total(0f)
        val big = total(1f)
        assertTrue(big > 2 * small, "ranas: RMS con coro grande = $big, pequeño = $small")
    }

    // --- cuencos ---

    private fun onsets(x: FloatArray): List<Int> {
        val r = windowRms(x, SR / 20) // el ataque dura 40 ms; el batido (< 3 Hz) sube mucho más despacio
        val top = r.max()
        val out = ArrayList<Int>()
        for (k in 1 until r.size) if (r[k] > 2.5 * r[k - 1] && r[k] > 0.03 * top && (out.isEmpty() || k - out.last() > 100)) out.add(k)
        return out
    }

    @Test
    fun bowlsStrikeEvery6To20Seconds() {
        val slow = onsets(mono(SoundType.BOWLS, 180, 0f, 0.5f, seed = 8L))
        val fast = onsets(mono(SoundType.BOWLS, 180, 1f, 0.5f, seed = 8L))
        assertTrue(slow.size in 8..14, "cuencos intensity 0: ${slow.size} golpes en 180 s (esperados ~11)")
        assertTrue(fast.size in 17..28, "cuencos intensity 1: ${fast.size} golpes en 180 s (esperados ~22)")
        val slowGaps = slow.zipWithNext { a, b -> (b - a) / 20.0 }
        assertTrue(slowGaps.all { it in 12.5..20.5 }, "cuencos intensity 0: separaciones $slowGaps s")
        val fastGaps = fast.zipWithNext { a, b -> (b - a) / 20.0 }
        assertTrue(fastGaps.all { it in 5.5..10.5 }, "cuencos intensity 1: separaciones $fastGaps s")
    }

    @Test
    fun bowlsRingLong() {
        // intensity 0: el segundo golpe no llega antes de 13 s. Dos tramos de 4 s tras el golpe: la caída entre
        // ellos (~4 s de por medio) debe estar entre -30 y -8 dB, lo que corresponde a una caída de 10-20 s (T60)
        for (seed in 8L..10L) {
            val r = windowRms(renderGen(SoundType.BOWLS, 13, 0f, 0.5f, seed = seed).l, SR / 2)
            val k = r.indexOfFirst { it == r.max() }
            assertTrue(k + 17 <= r.size, "seed $seed: el golpe llega demasiado tarde (ventana $k)")
            fun level(from: Int): Double = sqrt((from until from + 8).map { r[it] * r[it] }.average())
            val ratio = level(k + 9) / level(k + 1)
            assertTrue(ratio in 0.03..0.4, "seed $seed: caída entre tramos de 4 s = ${20 * log10(ratio)} dB (esperada -30..-8)")
        }
    }

    @Test
    fun bowlPartialsAreInharmonic() {
        val x = renderGen(SoundType.BOWLS, 12, 0f, 0.5f, seed = 8L).l.copyOf(12 * SR)
        val spec = avgPowerSpectrum(x, 16384)
        val binHz = SR / 16384.0
        fun peakNear(f: Double, tol: Double): Double {
            var m = 0.0
            for (j in spec.indices) if (j * binHz in f * (1 - tol)..f * (1 + tol)) m = maxOf(m, spec[j])
            return m
        }
        var best = 0
        for (j in spec.indices) if (j * binHz in 100.0..1400.0 && spec[j] > spec[best]) best = j
        val f1 = best * binHz
        val p1 = spec[best]
        assertTrue(peakNear(f1 * 2.71, 0.02) > 0.005 * p1, "falta el parcial en 2.71 f1 (f1 = $f1 Hz)")
        assertTrue(peakNear(f1 * 2.0, 0.02) < 0.002 * p1, "hay un 2º armónico exacto en 2 f1 (f1 = $f1 Hz)")
    }

    // --- campanillas ---

    @Test
    fun chimesComeInBursts() {
        val x = renderGen(SoundType.CHIMES, 120, 0.5f, 0.5f, seed = 9L).l
        val c = cv(windowRms(x, SR / 2))
        assertTrue(c > 0.6, "campanillas: variación de envolvente = $c")
        val cen = centroid(x)
        assertTrue(cen in 800.0..3000.0, "campanillas: centroide = $cen Hz")
    }

    @Test
    fun chimesRingForAFewSeconds() {
        // intensity 0 y 40 s: las notas llegan sueltas; tras el pico, en 3.5 s la energía cae al menos 20 dB
        val r = windowRms(renderGen(SoundType.CHIMES, 40, 0f, 0.5f, seed = 10L).l, SR / 10)
        var ok = 0
        var tested = 0
        for (k in 1 until r.size - 36) {
            if (r[k] > 0.5 * r.max() && r[k] >= r[k - 1] && r[k] >= r[k + 1]) {
                tested++
                if (r.slice(k + 31..k + 35).max() < 0.1 * r[k]) ok++
            }
        }
        assertTrue(tested > 0 && ok >= tested / 2, "campanillas: $ok de $tested notas decaen -20 dB en 3.5 s")
    }

    // --- pad ---

    @Test
    fun padIsSteadyLowAndBrightensWithTone() {
        val s = renderGen(SoundType.PAD, 60, 0.5f, 0.5f, seed = 12L)
        assertTrue(cv(windowRms(s.l, 2 * SR)) < 0.2, "pad: variación de nivel (2 s) = ${cv(windowRms(s.l, 2 * SR))}")
        assertTrue(share(monoOf(s), 0.0, 500.0) >= 0.95, "pad: energía < 500 Hz = ${share(monoOf(s), 0.0, 500.0)}")
        val dark = centroid(mono(SoundType.PAD, 30, 0.5f, 0f))
        val bright = centroid(mono(SoundType.PAD, 30, 0.5f, 1f))
        assertTrue(bright > 1.2 * dark, "pad: centroide tone 1 = $bright, tone 0 = $dark")
    }

    @Test
    fun padChordDriftsSlowly() {
        // peso de cada nota (potencia en +-1.5 % de su frecuencia) en dos ventanas de 20 s separadas 60 s
        val ratios = doubleArrayOf(0.5, 1.0, 1.5, 2.0, 2.25, 3.0)
        fun drift(i: Float): Double {
            val x = mono(SoundType.PAD, 100, i, 0.5f, seed = 13L)
            fun powers(from: Int): DoubleArray {
                val spec = avgPowerSpectrum(x.copyOfRange(from * SR, (from + 20) * SR), 65536)
                val binHz = SR / 65536.0
                return DoubleArray(ratios.size) { n ->
                    val f = 130.8 * ratios[n]
                    var p = 0.0
                    for (j in spec.indices) if (j * binHz in f * 0.98..f * 1.02) p += spec[j]
                    10 * log10(p)
                }
            }
            val a = powers(0)
            val b = powers(80)
            return a.indices.maxOf { abs(a[it] - b[it]) }
        }
        val still = drift(0f)
        val moving = drift(1f)
        assertTrue(moving > 4.0, "pad intensity 1: el peso de alguna nota cambia solo $moving dB")
        assertTrue(moving > 1.5 * still, "pad: deriva con intensity 1 = $moving dB, con 0 = $still dB")
    }

    // --- generales ---

    @Test
    fun monoSumDoesNotBeat() {
        // L y R decorrelados por cuadratura (no por desafinación): al sumar a mono no aparece modulación de 10-100 Hz
        fun mod(x: FloatArray): Double {
            val env = FloatArray(x.size / 48) { j -> var m = 0f; for (k in 0 until 48) m += abs(x[j * 48 + k]); m / 48 } // 1 kHz
            val spec = avgPowerSpectrum(env, 1024)
            var band = 0.0
            var total = 0.0
            for (j in 2 until spec.size) {
                total += spec[j]
                if (j * 1000.0 / 1024 in 10.0..100.0) band += spec[j]
            }
            return band / total
        }
        for (type in listOf(SoundType.BIRDS, SoundType.CHIMES)) {
            val s = renderGen(type, 60, 0.7f, 0.5f, seed = 3L)
            val l = mod(s.l)
            val m = mod(monoOf(s))
            assertTrue(m < 1.3 * l, "$type: modulación 10-100 Hz en mono = $m, en L = $l")
        }
    }

    @Test
    fun knobJumpsDoNotClick() {
        for (type in newTypes) {
            var ref = 0f
            for ((i, t) in listOf(0f to 0f, 0.5f to 0.5f, 1f to 1f, 0f to 1f, 1f to 0f)) {
                val s = renderGen(type, 20, i, t, seed = 14L).l
                for (n in 1 until s.size) ref = maxOf(ref, abs(s[n] - s[n - 1]))
            }
            val gen = Dsp.createGenerator(type, SR, 14L)
            val bl = FloatArray(480)
            val br = FloatArray(480)
            var prev = 0f
            var peak = 0f
            val corners = listOf(0f to 0f, 1f to 1f, 0f to 1f, 1f to 0f)
            for (n in 0 until 40 * SR / 480) {
                val (i, t) = corners[(n / 50) % corners.size] // salta de golpe cada 0.5 s
                gen.render(bl, br, 480, i, t)
                for (x in bl) {
                    if (n > 0) peak = maxOf(peak, abs(x - prev))
                    prev = x
                }
            }
            assertTrue(peak <= 1.3f * ref + 0.02f, "$type: salto máximo $peak con los mandos saltando, $ref con ellos quietos")
        }
    }

    @Test
    fun newTypesDoNotAllocateInRender() {
        val bean = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        @Suppress("DEPRECATION")
        val id = Thread.currentThread().id
        for (type in newTypes) {
            val gen = Dsp.createGenerator(type, SR, 15L)
            val l = FloatArray(1024)
            val r = FloatArray(1024)
            repeat(300) { gen.render(l, r, 1024, 0.9f, 0.5f) } // calienta y recorre eventos
            val before = bean.getThreadAllocatedBytes(id)
            repeat(300) { n -> gen.render(l, r, 1000 + n % 24, 0.3f + 0.002f * n, 0.2f + 0.002f * n) }
            val after = bean.getThreadAllocatedBytes(id)
            assertEquals(0L, after - before, "$type reserva ${after - before} bytes en render")
        }
    }

    @Test
    fun factoryPresetsAreComplete() {
        val names = Presets.all.map { it.name }
        assertEquals(21, names.size)
        assertEquals(names.size, names.toSet().size, "nombres repetidos")
        assertEquals(
            listOf(
                "Ciudad lejana", "Lluvia en la ciudad", "Noche de verano", "Amanecer en el bosque", "Cuencos", "Jardín zen", "Deriva",
                "Ciudad de noche", "Plaza con gente", "Puente de mando", "Sala de máquinas",
            ),
            names.drop(10),
        )
        for (mix in Presets.all) {
            assertEquals(mix.layers.size, mix.layers.map { it.id }.toSet().size, "${mix.name}: ids repetidos")
            for (l in mix.layers) {
                assertTrue(l.volume in l.volumeRange.min..l.volumeRange.max, "${mix.name}/${l.id}: volumen fuera de rango")
                assertTrue(l.intensity in l.intensityRange.min..l.intensityRange.max, "${mix.name}/${l.id}: intensity fuera de rango")
                assertTrue(l.tone in l.toneRange.min..l.toneRange.max, "${mix.name}/${l.id}: tone fuera de rango")
            }
        }
        val used = Presets.all.flatMap { m -> m.layers.map { it.type } }.toSet()
        assertTrue(used.containsAll(newTypes), "tipos nuevos sin preset: ${newTypes - used}")
    }
}
