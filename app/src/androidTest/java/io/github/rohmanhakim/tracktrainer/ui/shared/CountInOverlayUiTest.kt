package io.github.rohmanhakim.tracktrainer.ui.shared

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import io.github.rohmanhakim.tracktrainer.countin.CountInState
import io.github.rohmanhakim.tracktrainer.countin.CountInTrigger
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * T03 structural (on-device) checks for the count-in overlay: it appears only while
 * counting, clears instantly on cancel, and fades out on `Go`. Timing/feel
 * (P4-3 ±30 ms sync) and rotation/orientation are verified manually by the owner.
 *
 * The frame clock is driven MANUALLY (`mainClock.autoAdvance = false`): while counting
 * the overlay's visual clock recomposes every frame by design, which would never let
 * the test rule reach "idle" (ComposeNotIdleException on assert).
 */
class CountInOverlayUiTest {

    // v1 createComposeRule is deprecated (v2 uses StandardTestDispatcher); kept for its
    // Unconfined/immediate-execution behavior these frame-clock assertions were written for.
    @Suppress("DEPRECATION")
    @get:Rule
    val rule = createComposeRule()

    @Before
    fun manualClock() {
        rule.mainClock.autoAdvance = false
    }

    private fun counting(started: Boolean = true) = CountInState.Counting(
        trigger = CountInTrigger.PLAY_AT_0000,
        tickIndex = -1,
        count = 4,
        subdivision = false,
        periodMs = 500f,
        speed = 1f,
        startWallNanos = if (started) 0L else null,
        // Ticks far in the past so the first numeral is immediately "heard" (latency 0).
        tickWallNanos = listOf(0L, 1L, 2L, 3L),
        resumeWallNanos = 3L,
    )

    @Test
    fun overlayHiddenWhenIdle() {
        rule.setContent {
            CountInOverlay(state = CountInState.Idle, latencyNanos = 0, nudgeMs = 0)
        }
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithTag(COUNT_IN_OVERLAY_TAG).assertDoesNotExist()
    }

    @Test
    fun overlayShownWhileCounting() {
        val state = mutableStateOf<CountInState>(counting())
        rule.setContent {
            CountInOverlay(state = state.value, latencyNanos = 0, nudgeMs = 0)
        }
        rule.mainClock.advanceTimeBy(100) // compose + start the frame loop
        rule.onNodeWithTag(COUNT_IN_OVERLAY_TAG).assertIsDisplayed()
    }

    @Test
    fun overlayClearsInstantlyOnCancel() {
        val state = mutableStateOf<CountInState>(counting())
        rule.setContent {
            CountInOverlay(state = state.value, latencyNanos = 0, nudgeMs = 0)
        }
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithTag(COUNT_IN_OVERLAY_TAG).assertIsDisplayed()

        // Cancel → Idle: the overlay must disappear immediately (no lingering scrim).
        state.value = CountInState.Idle
        rule.mainClock.advanceTimeBy(50) // apply the recomposition + cancel the loop
        rule.onNodeWithTag(COUNT_IN_OVERLAY_TAG).assertDoesNotExist()
    }

    @Test
    fun overlayFadesOutOnGoAndClears() {
        // The fade is measured on the SHARED clock (elapsedRealtime base). Under the
        // manual test clock real time barely moves, so inject a clock that advances
        // ~16 ms (one frame) per loop sample — fake time then tracks advanceTimeBy.
        var fakeNow = 0L
        val state = mutableStateOf<CountInState>(counting())
        rule.setContent {
            CountInOverlay(
                state = state.value,
                latencyNanos = 0,
                nudgeMs = 0,
                clockNanos = { fakeNow += 16_000_000L; fakeNow },
            )
        }
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithTag(COUNT_IN_OVERLAY_TAG).assertIsDisplayed()

        // Go = final tick; the overlay fades over GO_FADE then clears (Go persists).
        state.value = CountInState.Go
        rule.mainClock.advanceTimeBy(100) // early in the fade, still present
        rule.onNodeWithTag(COUNT_IN_OVERLAY_TAG).assertExists()

        rule.mainClock.advanceTimeBy(300) // past the 250 ms fade
        rule.onNodeWithTag(COUNT_IN_OVERLAY_TAG).assertDoesNotExist()
    }

    @Test
    fun numeralUsesSharedClockBase() {
        // Regression (owner-observed on the Redmi, scrim-only): visuals must sample the
        // SAME clock base as the click schedule (elapsedRealtimeNanos). The frame clock
        // (nanoTime-based, excludes deep sleep) would leave effectiveNow far behind a
        // schedule built on the shared base → no numeral. [base] sits well above
        // nanoTime-since-boot, so only the shared-clock path can show "4" here.
        val base = System.nanoTime() + 100_000_000_000_000L // +100 000 s
        val state = mutableStateOf<CountInState>(
            CountInState.Counting(
                trigger = CountInTrigger.PLAY_AT_0000,
                tickIndex = -1,
                count = 4,
                subdivision = false,
                periodMs = 500f,
                speed = 1f,
                startWallNanos = base,
                tickWallNanos = listOf(
                    base,
                    base + 500_000_000L,
                    base + 1_000_000_000L,
                    base + 1_500_000_000L,
                ),
                resumeWallNanos = base + 1_500_000_000L,
            ),
        )
        rule.setContent {
            CountInOverlay(
                state = state.value,
                latencyNanos = 0,
                nudgeMs = 0,
                clockNanos = { base },
            )
        }
        rule.mainClock.advanceTimeBy(100)
        // idx 0 → numeral = count - 0 = "4".
        rule.onNodeWithText("4").assertExists()
    }
}