package com.tvapp.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackDiagnosticsTest {

    @Test
    fun slowTricklingVodNeverTriggersSoftResync() {
        val action = PlaybackDiagnostics.decideStallAction(
            isLive = false,
            isDynamic = false,
            hasStarted = true,
            stalledMs = 25_000L,
            softRecoveryCount = 0,
            attempt = 0,
            maxAutoRetries = 2,
            midStreamLinkRecoveries = 0,
            isReceivingData = true
        )
        assertEquals(StallRecoveryAction.NONE, action)
    }

    @Test
    fun deadVodConnectionTriggersSoftResyncThenFreshLink() {
        val soft = PlaybackDiagnostics.decideStallAction(
            isLive = false,
            isDynamic = false,
            hasStarted = true,
            stalledMs = PlaybackDiagnostics.MIDSTREAM_VOD_SOFT_STALL_MS,
            softRecoveryCount = 0,
            attempt = 0,
            maxAutoRetries = 2,
            midStreamLinkRecoveries = 0,
            isReceivingData = false
        )
        assertEquals(StallRecoveryAction.SOFT_RESYNC, soft)

        val freshLink = PlaybackDiagnostics.decideStallAction(
            isLive = false,
            isDynamic = false,
            hasStarted = true,
            stalledMs = PlaybackDiagnostics.MIDSTREAM_VOD_HARD_STALL_MS,
            softRecoveryCount = PlaybackDiagnostics.MAX_SOFT_RECOVERIES,
            attempt = 0,
            maxAutoRetries = 2,
            midStreamLinkRecoveries = 0,
            isReceivingData = false
        )
        assertEquals(StallRecoveryAction.RETRY_FRESH_LINK, freshLink)
    }

    @Test
    fun bufferingStatusLabelHighlightsSlowUpstreamServer() {
        val slow = PlaybackDiagnostics.bufferingStatusLabel(
            isResolving = false,
            attempt = 0,
            hasStarted = true,
            stalledMs = 8_000L,
            isRecovering = false,
            bitrateKbps = 492L
        )
        assertEquals("Slow server (492 kbps) — buffering…", slow)

        val fast = PlaybackDiagnostics.bufferingStatusLabel(
            isResolving = false,
            attempt = 0,
            hasStarted = true,
            stalledMs = 8_000L,
            isRecovering = false,
            bitrateKbps = 15_000L
        )
        assertEquals("Rebuffering stream…", fast)
    }

    @Test
    fun nonRetryableHttpStatusesFailFastForFreshLink() {
        assertEquals(true, PlayerFactory.isNonRetryableHttpStatus(401))
        assertEquals(true, PlayerFactory.isNonRetryableHttpStatus(403))
        assertEquals(true, PlayerFactory.isNonRetryableHttpStatus(404))
        assertEquals(true, PlayerFactory.isNonRetryableHttpStatus(410))
        assertEquals(false, PlayerFactory.isNonRetryableHttpStatus(500))
        assertEquals(false, PlayerFactory.isNonRetryableHttpStatus(502))
        assertEquals(false, PlayerFactory.isNonRetryableHttpStatus(503))
    }
}
