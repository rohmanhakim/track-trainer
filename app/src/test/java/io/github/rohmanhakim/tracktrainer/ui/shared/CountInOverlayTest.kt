package io.github.rohmanhakim.tracktrainer.ui.shared

import io.github.rohmanhakim.tracktrainer.countin.CountInState
import io.github.rohmanhakim.tracktrainer.countin.CountInTrigger
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * T03 unit acceptance for the visual-clock mapping: given a wall time + the T01/T02 tick
 * schedule + latency/nudge, [mapToVisuals] must pick the right numeral (countdown N…1) and
 * ring progress, with the documented latency-compensation direction (flip when the click is
 * *heard*, nudge > 0 = show later) and the prep/boundary cases.
 */
class CountInOverlayTest {

    private companion object {
        const val NS_PER_MS = 1_000_000L
        const val COUNT = 4

        /** 4 ticks at 120 BPM (500 ms), anchored at wall time 0; resume = final tick. */
        val TICKS_NS = listOf(0L, 500L * NS_PER_MS, 1000L * NS_PER_MS, 1500L * NS_PER_MS)
        const val RESUME_NS = 1500L * NS_PER_MS
    }

    /** Builds a `Counting` state with a fixed schedule (optionally still in prep). */
    private fun counting(started: Boolean = true) = CountInState.Counting(
        trigger = CountInTrigger.PLAY_AT_0000,
        tickIndex = -1,
        count = COUNT,
        subdivision = false,
        periodMs = 500f,
        speed = 1f,
        startWallNanos = if (started) 0L else null,
        tickWallNanos = TICKS_NS,
        resumeWallNanos = RESUME_NS,
    )

    // --- no latency / nudge ----------------------------------------------------

    @Test
    fun beforeFirstTick_noNumeral_ringAtZero() {
        val v = mapToVisuals(nowNanos = -1L, state = counting(), latencyNanos = 0, nudgeMs = 0)
        assertEquals(-1, v.numeralIndex)
        assertEquals(0f, v.ringProgress)
    }

    @Test
    fun onFirstTick_showsCount() {
        val v = mapToVisuals(nowNanos = TICKS_NS[0], state = counting(), latencyNanos = 0, nudgeMs = 0)
        assertEquals(0, v.numeralIndex) // numeral = count - numeralIndex = 4
    }

    @Test
    fun betweenTicks_holdsLastHeardTick() {
        val v = mapToVisuals(nowNanos = 749L * NS_PER_MS, state = counting(), latencyNanos = 0, nudgeMs = 0)
        assertEquals(1, v.numeralIndex) // second tick (500 ms) has passed, third hasn't
    }

    @Test
    fun ringInterpolatesBetweenFirstAndFinalTick() {
        // midway (750 ms) between 0 and resume (1500 ms) → 0.5
        val v = mapToVisuals(nowNanos = 750L * NS_PER_MS, state = counting(), latencyNanos = 0, nudgeMs = 0)
        assertEquals(0.5f, v.ringProgress, 1e-4f)
    }

    @Test
    fun finalTick_showsOne_ringFull() {
        val v = mapToVisuals(nowNanos = RESUME_NS, state = counting(), latencyNanos = 0, nudgeMs = 0)
        assertEquals(COUNT - 1, v.numeralIndex) // numeral = 4 - 3 = 1
        assertEquals(1f, v.ringProgress, 1e-4f)
    }

    @Test
    fun afterFinalTick_clampsRingAtOne() {
        val v = mapToVisuals(nowNanos = RESUME_NS + 1_000L * NS_PER_MS, state = counting(), latencyNanos = 0, nudgeMs = 0)
        assertEquals(COUNT - 1, v.numeralIndex)
        assertEquals(1f, v.ringProgress, 1e-4f)
    }

    // --- latency compensation: flip when the click is heard ---------------------

    @Test
    fun latencyShiftsFlipLaterByLatency() {
        val latency = 100L * NS_PER_MS
        // First tick is written at 0, heard at 100 ms → no numeral at 99 ms, numeral at 100 ms.
        val before = mapToVisuals(nowNanos = latency - 1, state = counting(), latencyNanos = latency, nudgeMs = 0)
        assertEquals(-1, before.numeralIndex)
        val at = mapToVisuals(nowNanos = latency, state = counting(), latencyNanos = latency, nudgeMs = 0)
        assertEquals(0, at.numeralIndex)
    }

    @Test
    fun latencyOnLaterTick_heardExactlyWritePlusLatency() {
        val latency = 100L * NS_PER_MS
        // Tick 2 written at 1000 ms, heard at 1100 ms.
        val before = mapToVisuals(nowNanos = 1000L * NS_PER_MS + latency - 1, state = counting(), latencyNanos = latency, nudgeMs = 0)
        assertEquals(1, before.numeralIndex)
        val at = mapToVisuals(nowNanos = 1000L * NS_PER_MS + latency, state = counting(), latencyNanos = latency, nudgeMs = 0)
        assertEquals(2, at.numeralIndex)
    }

    // --- nudge sign: positive = show later -------------------------------------

    @Test
    fun positiveNudgeDelaysFlip() {
        val nudge = 50
        // First tick heard at now=0 (no latency); +50 ms nudge → flip at now=50 ms.
        val before = mapToVisuals(nowNanos = 0L, state = counting(), latencyNanos = 0, nudgeMs = nudge)
        assertEquals(-1, before.numeralIndex)
        val at = mapToVisuals(nowNanos = 50L * NS_PER_MS, state = counting(), latencyNanos = 0, nudgeMs = nudge)
        assertEquals(0, at.numeralIndex)
    }

    @Test
    fun negativeNudgeAdvancesFlip() {
        // -50 ms nudge → flip 50 ms EARLIER than the write instant.
        val at = mapToVisuals(nowNanos = -50L * NS_PER_MS, state = counting(), latencyNanos = 0, nudgeMs = -50)
        assertEquals(0, at.numeralIndex)
    }

    // --- prep window ------------------------------------------------------------

    @Test
    fun prepWindow_notStarted_reportsNotStarted() {
        val v = mapToVisuals(nowNanos = -1L, state = counting(started = false), latencyNanos = 0, nudgeMs = 0)
        assertEquals(-1, v.numeralIndex)
        assertEquals(0f, v.ringProgress)
        assertEquals(false, v.started)
    }

    @Test
    fun prepWindow_startedFlagSetWhenBurstRunning() {
        val v = mapToVisuals(nowNanos = TICKS_NS[1], state = counting(started = true), latencyNanos = 0, nudgeMs = 0)
        assertEquals(true, v.started)
    }
}