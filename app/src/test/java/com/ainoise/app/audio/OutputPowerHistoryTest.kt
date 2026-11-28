package com.ainoise.app.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class OutputPowerHistoryTest {
    private val ms = 1_000_000L

    @Test
    fun emptyHistoryGivesZero() {
        assertEquals(0f, OutputPowerHistory(8).at(1_000 * ms), 0f)
    }

    @Test
    fun returnsLatestEntryNotAfterTheQuery() {
        val h = OutputPowerHistory(8)
        h.record(100 * ms, 0.1f)
        h.record(200 * ms, 0.2f)
        h.record(300 * ms, 0.3f)
        assertEquals(0.2f, h.at(250 * ms), 0f)
        assertEquals(0.2f, h.at(200 * ms), 0f)
        assertEquals(0.3f, h.at(10_000 * ms), 0f)
    }

    @Test
    fun queryBeforeFirstEntryGivesZero() {
        val h = OutputPowerHistory(8)
        h.record(100 * ms, 0.5f)
        assertEquals(0f, h.at(99 * ms), 0f)
    }

    @Test
    fun ringOverwritesOldestAndKeepsRecent() {
        val h = OutputPowerHistory(4)
        for (i in 1..10) h.record(i * 100 * ms, i.toFloat())
        assertEquals(10f, h.at(1_000 * ms), 0f)
        assertEquals(8f, h.at(850 * ms), 0f)
        assertEquals(7f, h.at(700 * ms), 0f) // la más antigua que aún cabe
        assertEquals(0f, h.at(600 * ms), 0f) // ya pisada
    }

    @Test
    fun delayedLookupFindsWhatWasRenderedDelayAgo() {
        val h = OutputPowerHistory(64)
        for (i in 0 until 40) h.record(i * 85 * ms, if (i < 35) 0.01f else 0.5f) // un bloque cada 85 ms
        val now = 39 * 85 * ms
        assertEquals(0.5f, h.at(now), 0f)
        assertEquals(0.01f, h.at(now - 500 * ms), 0f) // lo que suena ahora se renderizó hace ~500 ms
    }

    @Test
    fun delayFromBufferWhenNoTimestamp() {
        assertEquals(500L, OutputDelay.estimateMs(24_000, 48_000))
    }

    @Test
    fun delayRefinedByQueuedFrames() {
        assertEquals(250L, OutputDelay.estimateMs(24_000, 48_000, 12_000))
        assertEquals(0L, OutputDelay.estimateMs(24_000, 48_000, 0))
    }

    @Test
    fun implausibleQueuedFallsBackToBuffer() {
        assertEquals(500L, OutputDelay.estimateMs(24_000, 48_000, -10))
        assertEquals(500L, OutputDelay.estimateMs(24_000, 48_000, 1_000_000))
    }

    @Test
    fun delayIsClamped() {
        assertEquals(OutputDelay.MAX_MS, OutputDelay.estimateMs(480_000, 48_000))
        assertEquals(0L, OutputDelay.estimateMs(24_000, 0))
    }
}
