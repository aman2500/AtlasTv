package com.tvapp.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrubAcceleratorTest {

    @Test
    fun rampsAcrossDurationAwareGearsForLongMovie() {
        val movieDurationMs = 150L * 60_000L // 2h 30m
        var state = ScrubState()
        var now = 1_000L
        val steps = mutableListOf<Long>()
        repeat(18) {
            val res = ScrubAccelerator.onScrubInput(
                current = state,
                direction = +1,
                repeatCount = 0,
                nowWallMs = now,
                durationMs = movieDurationMs
            )
            assertTrue(res.applied)
            steps.add(res.stepMs)
            state = res.nextState
            now += 200L
        }
        // Steps 1-3: 10s, 4-6: 30s, 7-10: 1m, 11-15: 2m, 16+: 5m
        assertEquals(10_000L, steps[0])
        assertEquals(10_000L, steps[2])
        assertEquals(30_000L, steps[3])
        assertEquals(30_000L, steps[5])
        assertEquals(60_000L, steps[6])
        assertEquals(60_000L, steps[9])
        assertEquals(120_000L, steps[10])
        assertEquals(120_000L, steps[14])
        assertEquals(300_000L, steps[15])
        assertEquals(300_000L, steps[17])
    }

    @Test
    fun capsTopGearForShortEpisodes() {
        val sitcomDurationMs = 22L * 60_000L // 22 min
        assertEquals(60_000L, ScrubAccelerator.stepSizeMs(consecutiveSteps = 20, durationMs = sitcomDurationMs))

        val dramaDurationMs = 50L * 60_000L // 50 min
        assertEquals(120_000L, ScrubAccelerator.stepSizeMs(consecutiveSteps = 20, durationMs = dramaDurationMs))
    }

    @Test
    fun reversingDirectionImmediatelyResetsToFine10sSteps() {
        val dur = 120L * 60_000L
        var state = ScrubState()
        var now = 1_000L
        // Ramp up forward to 1m steps
        repeat(8) {
            val res = ScrubAccelerator.onScrubInput(state, +1, 0, now, dur)
            state = res.nextState
            now += 150L
        }
        assertEquals(60_000L, state.lastStepMs)

        // Immediately nudge backward -> drops straight back to 10s for accurate landing
        val reverse = ScrubAccelerator.onScrubInput(state, -1, 0, now + 100L, dur)
        assertTrue(reverse.applied)
        assertEquals(10_000L, reverse.stepMs)
        assertEquals(1, reverse.nextState.consecutiveSteps)
        assertEquals(-1, reverse.nextState.direction)
    }

    @Test
    fun throttlesFastHoldRepeatsWithoutDroppingManualTaps() {
        val dur = 90L * 60_000L
        val first = ScrubAccelerator.onScrubInput(ScrubState(), +1, repeatCount = 0, nowWallMs = 1_000L, durationMs = dur)
        assertTrue(first.applied)

        // OS key repeat 50ms later is throttled
        val fastRepeat = ScrubAccelerator.onScrubInput(first.nextState, +1, repeatCount = 1, nowWallMs = 1_050L, durationMs = dur)
        assertFalse(fastRepeat.applied)

        // OS key repeat at 120ms is accepted
        val steadyRepeat = ScrubAccelerator.onScrubInput(first.nextState, +1, repeatCount = 2, nowWallMs = 1_120L, durationMs = dur)
        assertTrue(steadyRepeat.applied)
        assertEquals(2, steadyRepeat.nextState.consecutiveSteps)

        // Deliberate manual tap (repeatCount == 0) is never throttled even at 50ms
        val manualTap = ScrubAccelerator.onScrubInput(first.nextState, +1, repeatCount = 0, nowWallMs = 1_050L, durationMs = dur)
        assertTrue(manualTap.applied)
        assertEquals(2, manualTap.nextState.consecutiveSteps)
    }

    @Test
    fun formatStepBadgeOnlyShowsWhenAccelerated() {
        assertNull(ScrubAccelerator.formatStepBadge(10_000L))
        assertEquals("30s steps", ScrubAccelerator.formatStepBadge(30_000L))
        assertEquals("1m steps", ScrubAccelerator.formatStepBadge(60_000L))
        assertEquals("2m steps", ScrubAccelerator.formatStepBadge(120_000L))
        assertEquals("5m steps", ScrubAccelerator.formatStepBadge(300_000L))
    }
}
