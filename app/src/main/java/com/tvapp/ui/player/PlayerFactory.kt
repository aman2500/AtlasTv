package com.tvapp.ui.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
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
    private const val LIVE_TARGET_OFFSET_MS = 6_500L
    private const val LIVE_MIN_OFFSET_MS = 3_000L
    private const val LIVE_MAX_OFFSET_MS = 25_000L

    fun create(
        context: Context,
        httpClient: OkHttpClient,
        streamHeadersProvider: () -> Map<String, String>,
        useVodDiskCache: Boolean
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
                /* bufferForPlaybackMs = */ 1_000,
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
            .setLoadErrorHandlingPolicy(IptvLoadErrorHandlingPolicy(6))

        return ExoPlayer.Builder(context)
            .setRenderersFactory(SafeRenderersFactory(context))
            .setLoadControl(loadControl)
            .setMediaSourceFactory(mediaSourceFactory)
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
     * Returns true for HTTP status codes that cannot succeed on retry with the same URL/token
     * (e.g. expired Stalker play token -> 401/403, missing segment -> 404/410), so ExoPlayer
     * fails fast and PlayerScreen immediately fetches a fresh stream link in ~0.5s instead of
     * burning 15s retrying a dead token.
     */
    fun isNonRetryableHttpStatus(statusCode: Int): Boolean =
        statusCode == 401 || statusCode == 403 || statusCode == 404 || statusCode == 410
}

@OptIn(UnstableApi::class)
private class IptvLoadErrorHandlingPolicy(
    minLoadableRetryCount: Int = 6
) : DefaultLoadErrorHandlingPolicy(minLoadableRetryCount) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        var cur: Throwable? = loadErrorInfo.exception
        while (cur != null) {
            if (cur is HttpDataSource.InvalidResponseCodeException &&
                PlayerFactory.isNonRetryableHttpStatus(cur.responseCode)
            ) {
                return C.TIME_UNSET
            }
            cur = cur.cause
        }
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}
