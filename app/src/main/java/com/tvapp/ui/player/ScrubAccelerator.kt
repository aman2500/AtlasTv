package com.tvapp.ui.player

/**
 * Pure, unit-testable scrub acceleration state & step calculator for D-pad / media-key seeking.
 *
 * Behavior:
 * - Resets immediately to 10s when changing direction (prevents overshooting when nudging back).
 * - Throttles held-button auto-repeats (`repeatCount > 0`) to a steady ~8 steps/sec cadence so
 *   holding Left/Right feels smooth and readable across Google TV and Fire TV remotes.
 * - Escalates smoothly across duration-aware gears: 10s -> 30s -> 1m -> 2m (25m+) -> 5m (75m+).
 */
data class ScrubState(
    val direction: Int = 0,
    val consecutiveSteps: Int = 0,
    val lastEventWallMs: Long = 0L,
    val lastStepMs: Long = 10_000L
)

data class ScrubStepResult(
    val applied: Boolean,
    val stepMs: Long,
    val nextState: ScrubState
)

object ScrubAccelerator {
    const val ACCEL_WINDOW_MS = 1_200L
    const val HOLD_REPEAT_THROTTLE_MS = 120L
    const val COMMIT_DEBOUNCE_MS = 550L

    private const val STEP_10S = 10_000L
    private const val STEP_30S = 30_000L
    private const val STEP_1M = 60_000L
    private const val STEP_2M = 120_000L
    private const val STEP_5M = 300_000L

    private const val DURATION_UNLOCK_2M_MS = 25L * 60_000L
    private const val DURATION_UNLOCK_5M_MS = 75L * 60_000L

    fun onScrubInput(
        current: ScrubState,
        direction: Int,
        repeatCount: Int,
        nowWallMs: Long,
        durationMs: Long
    ): ScrubStepResult {
        val dir = if (direction >= 0) 1 else -1
        val elapsed = (nowWallMs - current.lastEventWallMs).coerceAtLeast(0L)

        // Throttle OS key auto-repeat while holding Left/Right, but never drop deliberate taps.
        if (repeatCount > 0 && current.direction == dir && current.lastEventWallMs > 0L && elapsed < HOLD_REPEAT_THROTTLE_MS) {
            return ScrubStepResult(applied = false, stepMs = 0L, nextState = current)
        }

        val continuingSameDirection = current.direction == dir &&
            current.lastEventWallMs > 0L &&
            elapsed <= ACCEL_WINDOW_MS

        val nextCount = if (continuingSameDirection) current.consecutiveSteps + 1 else 1
        val stepMs = stepSizeMs(nextCount, durationMs)
        return ScrubStepResult(
            applied = true,
            stepMs = stepMs,
            nextState = ScrubState(
                direction = dir,
                consecutiveSteps = nextCount,
                lastEventWallMs = nowWallMs,
                lastStepMs = stepMs
            )
        )
    }

    fun stepSizeMs(consecutiveSteps: Int, durationMs: Long): Long {
        val maxAllowed = when {
            durationMs <= 0L -> STEP_2M
            durationMs >= DURATION_UNLOCK_5M_MS -> STEP_5M
            durationMs >= DURATION_UNLOCK_2M_MS -> STEP_2M
            else -> STEP_1M
        }
        val raw = when {
            consecutiveSteps <= 3 -> STEP_10S
            consecutiveSteps <= 6 -> STEP_30S
            consecutiveSteps <= 10 -> STEP_1M
            consecutiveSteps <= 15 -> STEP_2M
            else -> STEP_5M
        }
        return raw.coerceAtMost(maxAllowed)
    }

    /**
     * Compact step-rate label for the seek HUD when acceleration is above the base 10s gear.
     */
    fun formatStepBadge(stepMs: Long): String? = when {
        stepMs <= STEP_10S -> null
        stepMs < STEP_1M -> "${stepMs / 1000L}s steps"
        else -> "${stepMs / 60_000L}m steps"
    }
}
