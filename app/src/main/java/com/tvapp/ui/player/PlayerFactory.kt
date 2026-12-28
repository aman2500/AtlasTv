package com.tvapp.ui.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import okhttp3.OkHttpClient

/**
 * Shared ExoPlayer builder for both fullscreen playback and Live TV / Sports previews.
 * Using a unified resilient LoadControl + 6-retry error policy ensures that promoted
 * live previews immediately inherit full jitter protection without player recreation.
 */
@OptIn(UnstableApi::class)
object PlayerFactory {
    // 10.5s live edge target (~60% more jitter headroom on bumpy HD/sports streams while staying near-live)
    const val LIVE_TARGET_OFFSET_MS = 10_500L
    const val LIVE_MIN_OFFSET_MS = 4_000L
    const val LIVE_MAX_OFFSET_MS = 30_000L

    const val LIVE_MIN_LOADABLE_RETRIES = 3
    const val VOD_MIN_LOADABLE_RETRIES = 6

    fun create(
        context: Context,
        httpClient: OkHttpClient,
        streamHeadersProvider: () -> Map<String, String>,
        useVodDiskCache: Boolean,
        isLive: Boolean = !useVodDiskCache,
        handleAudioFocus: Boolean = true,
        audioSyncOffsetMsProvider: () -> Int = { 0 }
    ): ExoPlayer {
        val dynamicClient = httpClient.newBuilder()
            .addInterceptor { chain ->
                val reqBuilder = chain.request().newBuilder()
                streamHeadersProvider().forEach { (k, v) -> reqBuilder.header(k, v) }
                chain.proceed(reqBuilder.build())
            }
            .build()

        val upstreamFactory = OkHttpDataSource.Factory(dynamicClient)
        val dataSourceFactory = if (useVodDiskCache) {
            MediaStreamCache.buildVodDataSourceFactory(context, upstreamFactory)
        } else {
            upstreamFactory
        }

        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)
            .setMp4ExtractorFlags(Mp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS)
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 45_000,
                /* maxBufferMs = */ 120_000,
                /* bufferForPlaybackMs = */ if (isLive) 1_800 else 1_200,
                /* bufferForPlaybackAfterRebufferMs = */ 4_000
            )
            // Bank up to 120s in memory (plus up to 400 MB on disk for VOD via MediaStreamCache),
            // while capping JVM heap allocation at 64 MB so 192 MB TV heaps never OOM.
            .setTargetBufferBytes(64 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .setBackBuffer(
                /* backBufferDurationMs = */ 15_000,
                /* retainBackBufferFromKeyframe = */ true
            )
            .build()

        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
            .setLoadErrorHandlingPolicy(IptvLoadErrorHandlingPolicy(loadableRetryCount(isLive)))

        // Use USAGE_MEDIA + CONTENT_TYPE_UNKNOWN (matching Media3 AudioAttributes.DEFAULT & YouTube)
        // so Android TV / MediaTek audio HALs don't add extra Cinema/Movie DSP buffer latency.
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_UNKNOWN)
            .build()

        return ExoPlayer.Builder(context)
            .setRenderersFactory(SafeRenderersFactory(context, audioSyncOffsetMsProvider))
            .setLoadControl(loadControl)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, handleAudioFocus)
            .build()
    }

    fun buildMediaItem(streamUrl: String, isLive: Boolean): MediaItem {
        val builder = MediaItem.Builder().setUri(Uri.parse(streamUrl))
        if (isLive) {
            builder.setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(LIVE_TARGET_OFFSET_MS)
                    .setMinOffsetMs(LIVE_MIN_OFFSET_MS)
                    .setMaxOffsetMs(LIVE_MAX_OFFSET_MS)
                    .build()
            )
        }
        return builder.build()
    }

    /**
     * Live TV fails over to a fresh edge link faster (3 segment retries vs 6 for VOD) so dead
     * broadcaster transcoders don't stall for 21s before requesting a fresh stream URL.
     */
    fun loadableRetryCount(isLive: Boolean): Int =
        if (isLive) LIVE_MIN_LOADABLE_RETRIES else VOD_MIN_LOADABLE_RETRIES

    /**
     * Returns true for HTTP status codes that cannot succeed on retry with the same URL/token
     * (e.g. expired Stalker play token -> 401/403, missing segment -> 404/410), so ExoPlayer
     * fails fast and PlayerScreen immediately fetches a fresh stream link in ~0.5s instead of
     * burning 15s retrying a dead token.
     */
    fun isNonRetryableHttpStatus(statusCode: Int): Boolean =
        statusCode == 401 || statusCode == 403 || statusCode == 404 || statusCode == 410

    /**
     * Returns a custom retry delay (ms) for specific HTTP codes, [C.TIME_UNSET] to fail fast,
     * or null to defer to ExoPlayer's default exponential backoff.
     */
    fun retryDelayOverrideMs(statusCode: Int, errorCount: Int): Long? = when {
        isNonRetryableHttpStatus(statusCode) -> C.TIME_UNSET
        statusCode == 429 -> (errorCount.coerceAtLeast(1) * 2_000L).coerceAtMost(8_000L)
        else -> null
    }

    /**
     * Strips portal-specific `Cookie`, `Referer`, and `X-User-Agent` headers, keeping only
     * `User-Agent` as a clean fallback for strict third-party CDNs that reject foreign cookies.
     */
    fun minimalStreamHeaders(fullHeaders: Map<String, String>): Map<String, String> {
        val ua = fullHeaders.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
        return if (!ua.isNullOrBlank()) mapOf("User-Agent" to ua) else emptyMap()
    }
}

@OptIn(UnstableApi::class)
private class IptvLoadErrorHandlingPolicy(
    minLoadableRetryCount: Int = PlayerFactory.VOD_MIN_LOADABLE_RETRIES
) : DefaultLoadErrorHandlingPolicy(minLoadableRetryCount) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        var cur: Throwable? = loadErrorInfo.exception
        while (cur != null) {
            if (cur is HttpDataSource.InvalidResponseCodeException) {
                val override = PlayerFactory.retryDelayOverrideMs(cur.responseCode, loadErrorInfo.errorCount)
                if (override != null) return override
            }
            cur = cur.cause
        }
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}
