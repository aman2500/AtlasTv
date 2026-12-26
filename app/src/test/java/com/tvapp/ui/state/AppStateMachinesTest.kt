package com.tvapp.ui.state

import androidx.media3.common.Format
import com.tvapp.data.local.CategoryType
import com.tvapp.data.local.MediaItemEntity
import com.tvapp.domain.runSuspendCatching
import com.tvapp.ui.components.PinTarget
import com.tvapp.ui.navigation.TvDestination
import com.tvapp.ui.player.PlaybackDiagnostics
import com.tvapp.ui.player.PlaybackRequest
import com.tvapp.ui.player.StallRecoveryAction
import com.tvapp.ui.player.VideoFormatSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppStateMachinesTest {

    @Test
    fun playbackStateExposesConsistentDerivedFieldsAndRetryCap() {
        assertNull(PlaybackState.Idle.activeRequest)
        assertNull(PlaybackState.Idle.activeStreamUrl)
        assertEquals(0, PlaybackState.Idle.activeAttempt)

        val req = PlaybackRequest(itemType = "MOVIE", itemId = "m1", title = "Matrix", isLive = false)
        val resolving = PlaybackState.Resolving(req, attempt = 0)
        assertEquals(req, resolving.activeRequest)
        assertNull(resolving.activeStreamUrl)
        assertTrue(PlaybackState.shouldAutoRetry(resolving.activeAttempt))

        val ready = PlaybackState.Ready(req, "https://cdn.test/m1.m3u8", attempt = 1)
        assertEquals("https://cdn.test/m1.m3u8", ready.activeStreamUrl)
        assertFalse(PlaybackState.shouldAutoRetry(ready.activeAttempt))

        val demo = PlaybackState.Demo(req)
        assertEquals("demo://m1", demo.activeStreamUrl)
        assertEquals(0, demo.activeAttempt)

        val err = PlaybackState.Error(req, "timeout", attempt = 1)
        assertEquals("timeout", err.message)
        assertNull(err.activeStreamUrl)
        assertFalse(PlaybackState.shouldAutoRetry(err.activeAttempt))
    }

    @Test
    fun seriesDetailStateTransitionsExposeActiveSeriesCleanly() {
        val item = MediaItemEntity(
            profileId = 1L,
            type = CategoryType.SERIES,
            id = "s1",
            categoryId = "20",
            name = "Severance",
            cleanName = "Severance",
            description = "",
            year = "2022",
            rating = "8.7",
            durationMinutes = 50,
            posterUrl = "",
            cmd = "/media/1.mpg",
            isSeries = true,
            genresStr = "Drama"
        )
        assertNull(SeriesDetailState.Closed.activeSeries)
        assertEquals(item, SeriesDetailState.LoadingSeasons(item).activeSeries)
        val loaded = SeriesDetailState.Loaded(item, emptyList(), 0, emptyList(), isLoadingEpisodes = true)
        assertEquals(item, loaded.activeSeries)
        assertTrue(loaded.isLoadingEpisodes)
    }

    @Test
    fun activeModalEnforcesMutuallyExclusiveStates() {
        val target = PinTarget(
            entityType = "CHANNEL",
            entityId = "10",
            title = "ESPN",
            subtitle = "Live",
            isCurrentlyPinned = false
        )
        val modals: List<ActiveModal> = listOf(
            ActiveModal.None,
            ActiveModal.PinMenu(target),
            ActiveModal.QuickSearch(TvDestination.MOVIES),
            ActiveModal.ExitConfirm,
            ActiveModal.PhoneQr
        )
        assertEquals(5, modals.size)
        assertTrue(modals[1] is ActiveModal.PinMenu)
        assertEquals(TvDestination.MOVIES, (modals[2] as ActiveModal.QuickSearch).section)
    }

    @Test
    fun runSuspendCatchingRethrowsCancellationExceptionAndWrapsOtherErrors() = runBlocking {
        var caughtCancellation = false
        try {
            runSuspendCatching<Unit> {
                throw CancellationException("stop now")
            }
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue("CancellationException must be rethrown", caughtCancellation)

        val err = runSuspendCatching<String> {
            throw IllegalStateException("boom")
        }
        assertTrue(err.isFailure)
        assertEquals("boom", err.exceptionOrNull()?.message)
    }

    @Test
    fun videoFormatSanitizerClearsBogusIptvFrameRatesAndBitrates() {
        val noVal = Format.NO_VALUE.toFloat()
        // Bogus 90 kHz MPEG clock reported as 90000 fps must be cleared
        assertEquals(noVal, VideoFormatSanitizer.sanitizeFrameRate(90000.0f), 0.0f)
        assertEquals(noVal, VideoFormatSanitizer.sanitizeFrameRate(Float.NaN), 0.0f)
        assertEquals(noVal, VideoFormatSanitizer.sanitizeFrameRate(Float.POSITIVE_INFINITY), 0.0f)
        // Normal TV frame rates stay untouched
        assertEquals(59.94f, VideoFormatSanitizer.sanitizeFrameRate(59.94f), 0.001f)
        assertEquals(25.0f, VideoFormatSanitizer.sanitizeFrameRate(25.0f), 0.001f)
        assertEquals(120.0f, VideoFormatSanitizer.sanitizeFrameRate(120.0f), 0.001f)

        // Operating rate clamping
        assertEquals(-1f, VideoFormatSanitizer.sanitizeOperatingRate(90000.0f, -1f), 0.0f)
        assertEquals(-1f, VideoFormatSanitizer.sanitizeOperatingRate(Float.NaN, -1f), 0.0f)
        assertEquals(60f, VideoFormatSanitizer.sanitizeOperatingRate(60f, -1f), 0.0f)

        // Bogus 95+ Mbps header bitrate on 720p/1080p streams is cleared; 4K is preserved
        assertTrue(VideoFormatSanitizer.shouldClearBitrate(1280, 720, 95_820_000))
        assertTrue(VideoFormatSanitizer.shouldClearBitrate(1920, 1080, 95_820_000))
        assertFalse(VideoFormatSanitizer.shouldClearBitrate(1280, 720, 6_000_000))
        assertFalse(VideoFormatSanitizer.shouldClearBitrate(3840, 2160, 95_820_000))
    }

    @Test
    fun playbackDiagnosticsRedactsTokensAndDecidesStallRecoveryActions() {
        assertEquals("<empty>", PlaybackDiagnostics.redactStreamUrl("   "))
        assertEquals(
            "http://cdn.test:9207/live/709.ts",
            PlaybackDiagnostics.redactStreamUrl("http://user:pass@cdn.test:9207/live/709.ts?token=secret&play_token=abc")
        )
        assertEquals(
            "https://cdn.test/movie/index.m3u8",
            PlaybackDiagnostics.redactStreamUrl("https://cdn.test/movie/index.m3u8?auth=123")
        )

        // Initial live timeouts
        assertEquals(
            StallRecoveryAction.NONE,
            PlaybackDiagnostics.decideStallAction(true, true, false, 11_000L, 0, 0, 1, 0)
        )
        assertEquals(
            StallRecoveryAction.RETRY_FRESH_LINK,
            PlaybackDiagnostics.decideStallAction(true, true, false, 12_000L, 0, 0, 1, 0)
        )
        assertEquals(
            StallRecoveryAction.REPORT_ERROR,
            PlaybackDiagnostics.decideStallAction(true, true, false, 12_000L, 0, 1, 1, 0)
        )

        // Initial VOD timeouts
        assertEquals(
            StallRecoveryAction.NONE,
            PlaybackDiagnostics.decideStallAction(false, false, false, 18_000L, 0, 0, 1, 0)
        )
        assertEquals(
            StallRecoveryAction.RETRY_FRESH_LINK,
            PlaybackDiagnostics.decideStallAction(false, false, false, 22_000L, 0, 0, 1, 0)
        )

        // Mid-stream stall ladder (Live: 12s soft / 24s hard; VOD: 20s soft / 35s hard)
        assertEquals(
            StallRecoveryAction.NONE,
            PlaybackDiagnostics.decideStallAction(true, true, true, 11_000L, 0, 0, 1, 0)
        )
        assertEquals(
            StallRecoveryAction.SOFT_RESYNC,
            PlaybackDiagnostics.decideStallAction(true, true, true, 12_000L, 0, 0, 1, 0)
        )
        assertEquals(
            StallRecoveryAction.RETRY_FRESH_LINK,
            PlaybackDiagnostics.decideStallAction(true, true, true, 24_000L, 0, 0, 1, 0)
        )
        assertEquals(
            StallRecoveryAction.NONE,
            PlaybackDiagnostics.decideStallAction(false, false, true, 15_000L, 0, 0, 1, 0)
        )
        assertEquals(
            StallRecoveryAction.SOFT_RESYNC,
            PlaybackDiagnostics.decideStallAction(false, false, true, 20_000L, 0, 0, 1, 0)
        )
        assertEquals(
            StallRecoveryAction.RETRY_FRESH_LINK,
            PlaybackDiagnostics.decideStallAction(false, false, true, 20_000L, 2, 0, 1, 2)
        )
        assertEquals(
            StallRecoveryAction.REPORT_ERROR,
            PlaybackDiagnostics.decideStallAction(false, false, true, 20_000L, 2, 0, 1, 3)
        )

        // In-memory ring buffer caps at 120 lines and returns latest entries
        PlaybackDiagnostics.clearLogs()
        repeat(130) { i ->
            PlaybackDiagnostics.log("TvAppPlayer", "event-$i")
        }
        assertEquals(120, PlaybackDiagnostics.recentLogs().size)
        val tail = PlaybackDiagnostics.recentLogs(5)
        assertEquals(5, tail.size)
        assertTrue(tail.first().endsWith("TvAppPlayer: event-125"))
        assertTrue(tail.last().endsWith("TvAppPlayer: event-129"))
        PlaybackDiagnostics.clearLogs()
    }
}
