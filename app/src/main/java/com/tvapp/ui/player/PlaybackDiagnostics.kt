package com.tvapp.ui.player

import android.util.Log
import androidx.media3.common.Player
import com.tvapp.data.stalker.StalkerApiException
import com.tvapp.data.stalker.StalkerAuthException
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class StallRecoveryAction {
    NONE,
    SOFT_RESYNC,
    RETRY_FRESH_LINK,
    REPORT_ERROR
}

/**
 * Pure, unit-testable helpers for ExoPlayer buffering diagnostics, URL redaction,
 * and stall recovery decisions shared across fullscreen playback and live previews.
 */
object PlaybackDiagnostics {
    const val INITIAL_LIVE_TIMEOUT_MS = 12_000L
    const val INITIAL_VOD_TIMEOUT_MS = 22_000L
    const val MIDSTREAM_LIVE_SOFT_STALL_MS = 12_000L
    const val MIDSTREAM_LIVE_HARD_STALL_MS = 24_000L
    const val MIDSTREAM_VOD_SOFT_STALL_MS = 20_000L
    const val MIDSTREAM_VOD_HARD_STALL_MS = 35_000L
    const val HEALTHY_RESET_MS = 30_000L
    const val MAX_SOFT_RECOVERIES = 2
    const val MAX_MIDSTREAM_LINK_RECOVERIES = 3
    private const val MAX_LOG_LINES = 120
    private val logLock = Any()
    private val logBuffer = ArrayDeque<String>(MAX_LOG_LINES)
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun log(tag: String, message: String) {
        synchronized(logLock) {
            val ts = timeFmt.format(Date())
            val formatted = "$ts $tag: $message"
            if (logBuffer.size >= MAX_LOG_LINES) logBuffer.removeFirst()
            logBuffer.addLast(formatted)
        }
        runCatching { Log.w(tag, message) }
    }

    fun recentLogs(limit: Int = MAX_LOG_LINES): List<String> = synchronized(logLock) {
        if (limit <= 0 || logBuffer.isEmpty()) emptyList()
        else logBuffer.takeLast(limit)
    }

    fun clearLogs() = synchronized(logLock) {
        logBuffer.clear()
    }

    fun playerStateName(state: Int): String = when (state) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"
        Player.STATE_ENDED -> "ENDED"
        else -> "UNKNOWN($state)"
    }

    /**
     * Strips query parameters (auth/play tokens) and any userinfo before logging stream URLs.
     */
    fun redactStreamUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return "<empty>"
        val parsed = trimmed.toHttpUrlOrNull()
        if (parsed != null) {
            val portSuffix = if ((parsed.scheme == "http" && parsed.port == 80) ||
                (parsed.scheme == "https" && parsed.port == 443)
            ) {
                ""
            } else {
                ":${parsed.port}"
            }
            return "${parsed.scheme}://${parsed.host}$portSuffix${parsed.encodedPath}"
        }
        return trimmed.substringBefore('?').substringBefore('#')
    }

    fun decideStallAction(
        isLive: Boolean,
        isDynamic: Boolean,
        hasStarted: Boolean,
        stalledMs: Long,
        softRecoveryCount: Int,
        attempt: Int,
        maxAutoRetries: Int,
        midStreamLinkRecoveries: Int,
        isReceivingData: Boolean = false
    ): StallRecoveryAction {
        if (!hasStarted) {
            val threshold = if (isLive) INITIAL_LIVE_TIMEOUT_MS else INITIAL_VOD_TIMEOUT_MS
            if (stalledMs < threshold) return StallRecoveryAction.NONE
            return if (attempt < maxAutoRetries) {
                StallRecoveryAction.RETRY_FRESH_LINK
            } else {
                StallRecoveryAction.REPORT_ERROR
            }
        }

        // Never abort an actively trickling VOD download with a mid-stream seek/resync;
        // seeking in place on HLS/MP4 VOD discards the in-flight segment and restarts from byte 0.
        if (!isLive && !isDynamic && isReceivingData) {
            return StallRecoveryAction.NONE
        }

        // Mid-stream stall while playWhenReady == true (only when buffer isn't growing)
        val softMs = if (isLive) MIDSTREAM_LIVE_SOFT_STALL_MS else MIDSTREAM_VOD_SOFT_STALL_MS
        val hardMs = if (isLive) MIDSTREAM_LIVE_HARD_STALL_MS else MIDSTREAM_VOD_HARD_STALL_MS
        if (stalledMs < softMs) return StallRecoveryAction.NONE
        if (softRecoveryCount < MAX_SOFT_RECOVERIES && stalledMs < hardMs) {
            return StallRecoveryAction.SOFT_RESYNC
        }
        return if (midStreamLinkRecoveries < MAX_MIDSTREAM_LINK_RECOVERIES) {
            StallRecoveryAction.RETRY_FRESH_LINK
        } else {
            StallRecoveryAction.REPORT_ERROR
        }
    }

    fun bufferingStatusLabel(
        isResolving: Boolean,
        attempt: Int,
        hasStarted: Boolean,
        stalledMs: Long,
        isRecovering: Boolean,
        bitrateKbps: Long = 0L
    ): String = when {
        isResolving && attempt > 0 -> "Retrying with fresh stream link…"
        isResolving -> "Connecting to stream…"
        isRecovering -> "Reconnecting stream…"
        hasStarted && stalledMs >= 5_000L && bitrateKbps in 1L..1_200L ->
            "Slow server (${formatBandwidth(bitrateKbps)}) — buffering…"
        hasStarted && stalledMs >= 5_000L -> "Rebuffering stream…"
        hasStarted -> "Buffering…"
        else -> "Buffering video…"
    }

    fun formatBandwidth(kbps: Long): String = when {
        kbps <= 0L -> ""
        kbps >= 1_000L -> String.format(Locale.US, "%.1f Mbps", kbps / 1000.0)
        else -> "$kbps kbps"
    }

    /**
     * Returns true when a `create_link` failure is likely transient (timeout, socket blip, or
     * temporary empty/5xx portal response) and worth 1 automatic retry with a fresh handshake.
     */
    fun isTransientResolveError(err: Throwable): Boolean {
        if (err is CancellationException || err is StalkerAuthException) return false
        var cur: Throwable? = err
        while (cur != null) {
            if (cur is IOException || cur is StalkerApiException) return true
            cur = cur.cause
        }
        val msg = err.message.orEmpty()
        return msg.contains("timeout", ignoreCase = true) ||
            msg.contains("HTTP 5", ignoreCase = true) ||
            msg.contains("connection", ignoreCase = true)
    }

    /**
     * Computes a smart delay before requesting a fresh stream link on playback error.
     * - HTTP 401/403 (expired Stalker token): 0ms on first retry (instant token refresh),
     *   then 1.5s on subsequent retries so rate-limited edge servers get a brief breather.
     * - Live TV encoder reboot / transient 404/410/502/503/504 or HLS PlaylistStuckException:
     *   progressive backoff (1.5s -> 3.5s -> 5.5s) so we don't burn all retries in 3s while
     *   the upstream broadcaster's transcoder is restarting.
     */
    fun retryBackoffMs(
        isLive: Boolean,
        httpStatus: Int?,
        causeName: String?,
        retryIndex: Int
    ): Long {
        if (httpStatus == 401 || httpStatus == 403) {
            return if (retryIndex.coerceAtLeast(0) == 0) 0L else 1_500L
        }
        val isEncoderRestart = httpStatus in setOf(404, 410, 502, 503, 504) ||
            (causeName?.contains("PlaylistStuck", ignoreCase = true) == true)
        if (!isLive || !isEncoderRestart) return 0L
        return when (retryIndex.coerceAtLeast(0)) {
            0 -> 1_500L
            1 -> 3_500L
            else -> 5_500L
        }
    }
}
