package com.tvapp.ui.player

import androidx.media3.common.C
import com.tvapp.data.stalker.StalkerApiException
import com.tvapp.data.stalker.StalkerAuthException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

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

    @Test
    fun retryBackoffMsDelaysLiveEncoderRebootsButRefreshes403Immediately() {
        // Expired token (401/403) -> immediate refresh on first retry, 1.5s breather on second+
        assertEquals(0L, PlaybackDiagnostics.retryBackoffMs(isLive = true, httpStatus = 403, causeName = null, retryIndex = 0))
        assertEquals(0L, PlaybackDiagnostics.retryBackoffMs(isLive = false, httpStatus = 401, causeName = null, retryIndex = 0))
        assertEquals(1_500L, PlaybackDiagnostics.retryBackoffMs(isLive = false, httpStatus = 403, causeName = null, retryIndex = 1))
        // Live TV encoder reboot (404 / PlaylistStuckException) -> 1.5s -> 3.5s -> 5.5s
        assertEquals(1_500L, PlaybackDiagnostics.retryBackoffMs(isLive = true, httpStatus = 404, causeName = null, retryIndex = 0))
        assertEquals(3_500L, PlaybackDiagnostics.retryBackoffMs(isLive = true, httpStatus = 404, causeName = null, retryIndex = 1))
        assertEquals(5_500L, PlaybackDiagnostics.retryBackoffMs(isLive = true, httpStatus = null, causeName = "PlaylistStuckException", retryIndex = 2))
        // VOD 404 -> no live encoder backoff
        assertEquals(0L, PlaybackDiagnostics.retryBackoffMs(isLive = false, httpStatus = 404, causeName = null, retryIndex = 0))
    }

    @Test
    fun transientResolveErrorRetriesNetworkAndApiBlipsButNotAuthOrCancel() {
        assertTrue(PlaybackDiagnostics.isTransientResolveError(SocketTimeoutException("Read timed out")))
        assertTrue(PlaybackDiagnostics.isTransientResolveError(StalkerApiException("Empty create_link response")))
        assertFalse(PlaybackDiagnostics.isTransientResolveError(StalkerAuthException("Invalid MAC")))
        assertFalse(PlaybackDiagnostics.isTransientResolveError(CancellationException("User navigated away")))
    }

    @Test
    fun playerFactorySeparatesLiveVsVodRetriesAndMinimalHeaders() {
        assertEquals(PlayerFactory.LIVE_MIN_LOADABLE_RETRIES, PlayerFactory.loadableRetryCount(isLive = true))
        assertEquals(PlayerFactory.VOD_MIN_LOADABLE_RETRIES, PlayerFactory.loadableRetryCount(isLive = false))
        assertTrue(PlayerFactory.loadableRetryCount(isLive = true) < PlayerFactory.loadableRetryCount(isLive = false))

        assertEquals(C.TIME_UNSET, PlayerFactory.retryDelayOverrideMs(403, 1))
        assertEquals(2_000L, PlayerFactory.retryDelayOverrideMs(429, 1))
        assertEquals(4_000L, PlayerFactory.retryDelayOverrideMs(429, 2))
        assertEquals(8_000L, PlayerFactory.retryDelayOverrideMs(429, 6))
        assertNull(PlayerFactory.retryDelayOverrideMs(503, 1))

        val minimal = PlayerFactory.minimalStreamHeaders(
            mapOf(
                "User-Agent" to "MAG200-Test",
                "X-User-Agent" to "Model: MAG424",
                "Cookie" to "mac=00:1A:79:AA:BB:CC; token=secret",
                "Referer" to "https://portal.example.com/"
            )
        )
        assertEquals(mapOf("User-Agent" to "MAG200-Test"), minimal)
    }
}
