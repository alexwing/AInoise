package com.ainoise.app.audio

import com.ainoise.dsp.LayerConfig
import com.ainoise.dsp.Mix
import com.ainoise.dsp.SoundType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlLogicTest {
    private val base = Mix(
        "m",
        listOf(LayerConfig("a", SoundType.RAIN, 0.5f, 0.5f, 0.5f), LayerConfig("b", SoundType.WIND, 0.3f, 0.4f, 0.6f)),
        masterVolume = 0.8f,
    )

    private fun tweak(change: (LayerConfig) -> LayerConfig) = base.copy(layers = base.layers.map { if (it.id == "b") change(it) else it })

    @Test
    fun noPreviousMixCountsAsChanged() {
        assertTrue(mixChangedAppreciably(null, base))
    }

    @Test
    fun identicalMixIsNotChanged() {
        assertFalse(mixChangedAppreciably(base, base.copy()))
    }

    @Test
    fun smallDriftBelowThresholdIsIgnored() {
        assertFalse(mixChangedAppreciably(base, tweak { it.copy(volume = it.volume + 0.005f) }))
        assertFalse(mixChangedAppreciably(base, base.copy(masterVolume = 0.805f)))
    }

    @Test
    fun anyParameterAtThresholdCounts() {
        assertTrue(mixChangedAppreciably(base, tweak { it.copy(volume = it.volume + 0.02f) }))
        assertTrue(mixChangedAppreciably(base, tweak { it.copy(intensity = it.intensity - 0.02f) }))
        assertTrue(mixChangedAppreciably(base, tweak { it.copy(tone = it.tone + 0.02f) }))
        assertTrue(mixChangedAppreciably(base, base.copy(masterVolume = 0.7f)))
    }

    @Test
    fun structuralChangesCount() {
        assertTrue(mixChangedAppreciably(base, tweak { it.copy(muted = true) }))
        assertTrue(mixChangedAppreciably(base, tweak { it.copy(type = SoundType.WAVES) }))
        assertTrue(mixChangedAppreciably(base, base.copy(layers = base.layers.drop(1))))
        assertTrue(mixChangedAppreciably(base, tweak { it.copy(id = "z") }))
    }

    @Test
    fun nameDoesNotCount() {
        assertFalse(mixChangedAppreciably(base, base.copy(name = "otra")))
    }

    @Test
    fun fadeGainIsFlatThenLinearToZero() {
        assertEquals(1f, SleepTimer.fadeGain(10 * 60_000L), 0f)
        assertEquals(1f, SleepTimer.fadeGain(SleepTimer.FADE_MS), 0f)
        assertEquals(0.5f, SleepTimer.fadeGain(SleepTimer.FADE_MS / 2), 1e-6f)
        assertEquals(0f, SleepTimer.fadeGain(0L), 0f)
        assertEquals(0f, SleepTimer.fadeGain(-5L), 0f)
    }

    @Test
    fun remainingNeverNegative() {
        assertEquals(4_000L, SleepTimer.remainingMs(10_000L, 6_000L))
        assertEquals(0L, SleepTimer.remainingMs(10_000L, 12_000L))
    }

    @Test
    fun formatRoundsUpAndSwitchesToHours() {
        assertEquals("00:00", SleepTimer.format(0L))
        assertEquals("00:01", SleepTimer.format(1L))
        assertEquals("05:09", SleepTimer.format(5 * 60_000L + 9_000L))
        assertEquals("1:05:09", SleepTimer.format(3_600_000L + 5 * 60_000L + 9_000L))
        assertEquals("2:00:00", SleepTimer.format(120 * 60_000L))
    }

    @Test
    fun options() {
        assertEquals(listOf(0, 15, 30, 45, 60, 90, 120), SleepTimer.OPTIONS_MIN)
    }

    private fun named(vararg n: String) = n.map { Mix(it, emptyList()) }

    @Test
    fun adjacentMixWrapsAroundBothWays() {
        val all = named("u1", "u2", "f1")
        assertEquals("u2", adjacentMix("u1", all, 1)?.name)
        assertEquals("u1", adjacentMix("f1", all, 1)?.name)
        assertEquals("f1", adjacentMix("u1", all, -1)?.name)
        assertEquals("u1", adjacentMix("u2", all, -1)?.name)
    }

    @Test
    fun adjacentMixStartsAtFirstWhenCurrentIsUnknown() {
        val all = named("u1", "f1")
        assertEquals("u1", adjacentMix("sin guardar", all, 1)?.name)
        assertEquals("u1", adjacentMix("sin guardar", all, -1)?.name)
        assertEquals(null, adjacentMix("x", emptyList(), 1))
        assertEquals("solo", adjacentMix("solo", named("solo"), 1)?.name)
    }

    @Test
    fun minutesLeftRoundsUp() {
        assertEquals(0, SleepTimer.minutesLeft(0L))
        assertEquals(1, SleepTimer.minutesLeft(1L))
        assertEquals(1, SleepTimer.minutesLeft(60_000L))
        assertEquals(2, SleepTimer.minutesLeft(60_001L))
        assertEquals(23, SleepTimer.minutesLeft(22 * 60_000L + 30_000L))
    }

    @Test
    fun republishDelayLandsOnMinuteChange() {
        for (r in listOf(1L, 30_000L, 60_000L, 60_001L, 90_000L, 120_000L, 1_385_000L)) {
            val d = SleepTimer.untilMinuteChangeMs(r)
            assertTrue(d in 1..60_000L)
            assertEquals(SleepTimer.minutesLeft(r) - 1, SleepTimer.minutesLeft(r - d))
        }
    }
}
