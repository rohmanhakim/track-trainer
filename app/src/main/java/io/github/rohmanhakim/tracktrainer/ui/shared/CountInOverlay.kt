package io.github.rohmanhakim.tracktrainer.ui.shared

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import io.github.rohmanhakim.tracktrainer.countin.CountInState

/** Test tag for the overlay's root box — lets instrumented tests assert show/hide. */
const val COUNT_IN_OVERLAY_TAG = "countInOverlay"

/** Go fade-out duration (nanos): the overlay clears this long after the final tick. */
private const val GO_FADE_NS = 250_000_000L

/**
 * Visual half of the count-in (T03): dimmed scrim + punch-in numerals + beat-progress
 * ring over the frozen video frame.
 *
 * The overlay is stateless w.r.t. scheduling: it reads [CountInState] plus the
 * latency/nudge inputs and renders. All timing math lives in [mapToVisuals], which
 * is pure and unit-tested separately. Sound (T01) and triggers (T02) are not touched here.
 *
 * Latency compensation (see [mapToVisuals] for the sign convention):
 *   - A click is *written* at [CountInState.Counting.tickWallNanos][i] and *heard*
 *     `latencyNanos` later.
 *   - The numeral flip should coincide with the *heard* click, so we query the schedule
 *     at `effectiveNow = now - latencyNanos - nudgeNs`. Flip tick i when
 *     `effectiveNow >= tickWallNanos[i]`.
 *   - `nudgeMs` > 0 ⇒ "show later" (delays the flip beyond the heard click).
 *
 * Fade-out on [CountInState.Go] (the final tick = resume). [CountInState.Go] persists
 * until the next [CountInController.start], so we fade over a short window and then
 * stay cleared rather than waiting for an Idle that won't come.
 *
 * Clock base: the visuals MUST be sampled on the same clock as the click schedule —
 * `SystemClock.elapsedRealtimeNanos` (02-architecture §3.4). The frame clock
 * (Choreographer / `System.nanoTime`) excludes deep sleep, so after any suspend it
 * lags the schedule by the accumulated sleep time and the numerals/ring never render
 * (observed on-device: scrim only). The frame loop only paces the sampling.
 */
@Composable
fun CountInOverlay(
    state: CountInState,
    latencyNanos: Long,
    nudgeMs: Int,
    modifier: Modifier = Modifier,
    clockNanos: () -> Long = SystemClock::elapsedRealtimeNanos,
) {
    val stateRef = rememberUpdatedState(state)
    // Shared-clock sample, written once per frame by the loop; drives recomposition.
    var visualNow by remember { mutableStateOf(0L) }
    var goStartNanos by remember { mutableStateOf(-1L) }
    var lastVisuals by remember { mutableStateOf<CountInVisuals?>(null) }

    val current = stateRef.value
    val isCounting = current is CountInState.Counting

    // Frame-loop phase: 0 = nothing to animate, 1 = counting, 2 = Go fade-out.
    // Keying the loop on it means ZERO per-vsync work while idle — and keeps
    // Compose test idling resources satisfiable in the idle state (an always-on
    // frame loop is reported as "infinite recomposition" by createComposeRule).
    val loopPhase = when {
        isCounting -> 1
        current is CountInState.Go -> 2
        else -> 0
    }

    // Single frame loop while the overlay has something to animate: pace on vsync,
    // sample the SHARED clock (never the frame time — see class KDoc) — no per-tick
    // delay()/LaunchedEffect chains (drift + jitter). Keyed on loopPhase so
    // Counting→Go→Counting restarts it and Idle cancels it.
    LaunchedEffect(loopPhase) {
        if (loopPhase == 0) return@LaunchedEffect
        while (true) {
            withFrameNanos { } // pace to vsync; the value below comes from clockNanos()
            visualNow = clockNanos()
            when (val now = stateRef.value) {
                is CountInState.Counting -> {
                    goStartNanos = -1L // fresh count: the next Go starts a new fade
                    // Carry Counting visuals so the Go fade-out fades numerals/ring
                    // together with the scrim instead of vanishing instantly.
                    lastVisuals = mapToVisuals(visualNow, now, latencyNanos, nudgeMs)
                }
                is CountInState.Go -> {
                    if (goStartNanos < 0) goStartNanos = visualNow
                    // Fade complete — stop the loop (Go persists until the next start).
                    if (visualNow - goStartNanos >= GO_FADE_NS) break
                }
                else -> break // cancelled to Idle while the loop was running
            }
        }
    }

    // Alpha: 1f while Counting; fade to 0 over GO_FADE after entering Go; 0 while Idle.
    val fadeAlpha = when {
        isCounting -> 1f
        // First Go frame(s): the loop hasn't stamped goStart yet — stay fully visible
        // so the overlay fades smoothly instead of blinking out for a frame.
        current is CountInState.Go && goStartNanos < 0 -> 1f
        current is CountInState.Go -> {
            val elapsed = (visualNow - goStartNanos).coerceAtLeast(0)
            (1f - elapsed.toFloat() / GO_FADE_NS).coerceIn(0f, 1f)
        }
        else -> 0f
    }

    // Nothing to show when idle (or fully faded after Go).
    if (!isCounting && fadeAlpha <= 0f) return@CountInOverlay

    Box(
        modifier = modifier.fillMaxSize().testTag(COUNT_IN_OVERLAY_TAG),
        contentAlignment = Alignment.Center,
    ) {
        // Dimmed scrim over the frozen frame (visible only while counting).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    drawRect(
                        color = Color.Black.copy(alpha = 0.45f * fadeAlpha),
                    )
                },
        )

        // During Go we keep drawing the last Counting visuals so they fade out with
        // the scrim; during Idle lastVisuals is null and nothing is drawn.
        val visuals = lastVisuals

        // Beat-progress ring — sweeps toward the final tick.
        if (visuals != null && visuals.ringProgress > 0f) {
            BeatRing(
                progress = visuals.ringProgress,
                alpha = fadeAlpha,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Punch-in numeral: countdown N…1, one per heard main tick.
        if (visuals != null && visuals.numeralIndex >= 0) {
            val numeral = visuals.count - visuals.numeralIndex
            CountInNumeral(
                value = numeral,
                tickIndex = visuals.numeralIndex,
                alpha = fadeAlpha,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}

/**
 * Pure result of mapping wall-clock time to the overlay's visual state.
 *
 * @param numeralIndex index of the last heard main tick (-1 = none yet).
 * @param count total main ticks; numeral shown = `count - numeralIndex`.
 * @param ringProgress beat-ring progress toward the final tick, 0f..1f.
 * @param started whether the click burst has actually started (startWallNanos != null).
 */
data class CountInVisuals(
    val numeralIndex: Int,
    val count: Int,
    val ringProgress: Float,
    val started: Boolean,
)

/**
 * Pure: maps wall time + the T01/T02 tick schedule to the overlay's visual state.
 *
 * Latency compensation direction (documented here so it is never flipped by mistake):
 *   - `effectiveNow = nowNanos - latencyNanos - nudgeNs` — we pretend "now" is earlier
 *     by the output latency (plus nudge), so a numeral flips when its click is *heard*,
 *     not when it is written.
 *   - `nudgeMs` > 0 ⇒ show later (flip later than the heard click).
 *
 * Boundaries:
 *   - Prep window (startWallNanos == null): tickWallNanos are nominal; numeralIndex
 *     stays -1 until effectiveNow passes the first tick, ringProgress starts at 0.
 *   - Between ticks: numeralIndex holds the last heard tick.
 *   - Final tick: numeralIndex = count - 1 (shows "1"), ringProgress = 1f.
 */
fun mapToVisuals(
    nowNanos: Long,
    state: CountInState.Counting,
    latencyNanos: Long,
    nudgeMs: Int,
): CountInVisuals {
    val nudgeNs = nudgeMs.toLong() * 1_000_000L
    val effectiveNow = nowNanos - latencyNanos - nudgeNs

    val ticks = state.tickWallNanos
    val count = state.count
    val started = state.startWallNanos != null

    // numeralIndex = latest main tick whose heard time has passed.
    var numeralIndex = -1
    for (i in ticks.indices) {
        if (ticks[i] <= effectiveNow) numeralIndex = i else break
    }

    // Ring sweeps from the first tick to the resume instant; 0f before, 1f at resume.
    val ringProgress = if (ticks.isEmpty()) {
        0f
    } else {
        val start = ticks.first()
        val end = state.resumeWallNanos
        val span = (end - start).coerceAtLeast(1)
        ((effectiveNow - start).toDouble() / span).coerceIn(0.0, 1.0).toFloat()
    }

    return CountInVisuals(numeralIndex, count, ringProgress, started)
}

/**
 * Punch-in numeral: countdown N…1, one per heard main tick.
 *
 * The 0.8→1.0 scale + fade "punch" animation from 01 §5.2 is deferred — it needs the
 * `androidx.compose.animation` artifact, which isn't a direct dependency yet. The alpha
 * (parent-driven) still fades the numeral out on `Go`. [tickIndex] is ignored for now but
 * kept in the signature so the animation (when added) can key on it.
 */
@Composable
private fun CountInNumeral(
    value: Int,
    @Suppress("UNUSED_PARAMETER") tickIndex: Int,
    alpha: Float,
    modifier: Modifier = Modifier,
) {
    Text(
        text = value.toString(),
        fontSize = 72.sp,
        fontWeight = FontWeight.Bold,
        color = Color.White.copy(alpha = alpha),
        modifier = modifier
            .alpha(alpha)
            .drawBehind {
                // Subtle glow behind the numeral for legibility over dark video.
                drawCircle(
                    color = Color.White.copy(alpha = 0.15f * alpha),
                    radius = 64.dp.toPx(),
                )
            },
    )
}

/** Beat-progress ring: faint outer ring + colored arc sweeping to the final tick. */
@Composable
private fun BeatRing(
    progress: Float,
    alpha: Float,
    modifier: Modifier = Modifier,
) {
    val boxSize = 96.dp
    // drawBehind goes on the modifier (not the content lambda): DrawScope implements
    // Density, so boxSize.toPx() and the DrawScope member drawArc() resolve inside it.
    Box(
        modifier = modifier
            .size(boxSize)
            .drawBehind {
                val centerPx = boxSize.toPx() / 2f
                val outerRadius = centerPx * 0.9f
                val topLeft = Offset(centerPx - outerRadius, centerPx - outerRadius)
                val arcSize = Size(outerRadius * 2, outerRadius * 2)
                // Faint outer ring (full circle).
                drawArc(
                    color = Color.White.copy(alpha = 0.2f * alpha),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    topLeft = topLeft,
                    size = arcSize,
                    useCenter = false,
                    style = Stroke(width = 4f, cap = StrokeCap.Round),
                )
                // Colored progress arc sweeping clockwise from top.
                drawArc(
                    color = Color.White.copy(alpha = alpha),
                    startAngle = -90f,
                    sweepAngle = 360f * progress,
                    topLeft = topLeft,
                    size = arcSize,
                    useCenter = false,
                    style = Stroke(width = 6f, cap = StrokeCap.Round),
                )
            },
    )
}