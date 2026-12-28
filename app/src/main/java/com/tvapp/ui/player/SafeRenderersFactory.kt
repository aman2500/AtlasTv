package com.tvapp.ui.player

import android.content.Context
import android.media.MediaFormat
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import java.nio.ByteBuffer

/**
 * Pure numeric helpers that sanitize bogus IPTV container metadata (e.g. 90 kHz MPEG clock
 * reported as frameRate = 90000.0 fps or 95+ Mbps header bitrate on a 720p H.264 stream)
 * so hardware decoders like MediaTek's c2.mtk.avc.decoder don't throw CodecException on start().
 */
object VideoFormatSanitizer {
    const val MAX_SANE_FRAME_RATE = 120f
    const val MAX_SANE_HD_BITRATE_BPS = 80_000_000

    fun sanitizeFrameRate(fps: Float): Float =
        if (fps.isNaN() || fps.isInfinite() || fps > MAX_SANE_FRAME_RATE) {
            Format.NO_VALUE.toFloat()
        } else {
            fps
        }

    fun sanitizeOperatingRate(rate: Float, unsetValue: Float): Float =
        if (rate.isNaN() || rate.isInfinite() || rate > MAX_SANE_FRAME_RATE) {
            unsetValue
        } else {
            rate
        }

    fun shouldClearBitrate(width: Int, height: Int, bitrate: Int): Boolean =
        bitrate > MAX_SANE_HD_BITRATE_BPS && width in 1..1920 && height in 1..1080

    @OptIn(UnstableApi::class)
    fun sanitize(format: Format): Format {
        val badFps = format.frameRate.isNaN() ||
            format.frameRate.isInfinite() ||
            format.frameRate > MAX_SANE_FRAME_RATE
        val badAvgBitrate = shouldClearBitrate(format.width, format.height, format.averageBitrate)
        val badPeakBitrate = shouldClearBitrate(format.width, format.height, format.peakBitrate)
        if (!badFps && !badAvgBitrate && !badPeakBitrate) return format

        val builder = format.buildUpon()
        if (badFps) {
            builder.setFrameRate(Format.NO_VALUE.toFloat())
        }
        if (badAvgBitrate) {
            builder.setAverageBitrate(Format.NO_VALUE)
        }
        if (badPeakBitrate) {
            builder.setPeakBitrate(Format.NO_VALUE)
        }
        return builder.build()
    }
}

@OptIn(UnstableApi::class)
class SafeMediaCodecVideoRenderer(
    context: Context,
    codecAdapterFactory: MediaCodecAdapter.Factory,
    mediaCodecSelector: MediaCodecSelector,
    allowedJoiningTimeMs: Long,
    enableDecoderFallback: Boolean,
    eventHandler: Handler,
    eventListener: VideoRendererEventListener,
    maxDroppedFramesToNotify: Int,
    private val audioSyncOffsetMsProvider: () -> Int = { 0 }
) : MediaCodecVideoRenderer(
    context,
    codecAdapterFactory,
    mediaCodecSelector,
    allowedJoiningTimeMs,
    enableDecoderFallback,
    eventHandler,
    eventListener,
    maxDroppedFramesToNotify
) {
    override fun processOutputBuffer(
        positionUs: Long,
        elapsedRealtimeUs: Long,
        codec: MediaCodecAdapter?,
        buffer: ByteBuffer?,
        bufferIndex: Int,
        bufferFlags: Int,
        sampleCount: Int,
        bufferPresentationTimeUs: Long,
        isDecodeOnlyBuffer: Boolean,
        isLastBuffer: Boolean,
        format: Format
    ): Boolean {
        val videoDelayUs = AudioSyncOffset.toVideoDelayUs(audioSyncOffsetMsProvider())
        val adjustedPositionUs = if (videoDelayUs == 0L) {
            positionUs
        } else {
            (positionUs - videoDelayUs).coerceAtLeast(0L)
        }
        return super.processOutputBuffer(
            adjustedPositionUs,
            elapsedRealtimeUs,
            codec,
            buffer,
            bufferIndex,
            bufferFlags,
            sampleCount,
            bufferPresentationTimeUs,
            isDecodeOnlyBuffer,
            isLastBuffer,
            format
        )
    }

    override fun supportsFormat(
        mediaCodecSelector: MediaCodecSelector,
        format: Format
    ): Int = super.supportsFormat(mediaCodecSelector, VideoFormatSanitizer.sanitize(format))

    override fun getCodecOperatingRateV23(
        targetPlaybackSpeed: Float,
        format: Format,
        streamFormats: Array<Format>
    ): Float {
        val safeFormat = VideoFormatSanitizer.sanitize(format)
        val safeStreams = streamFormats.map { VideoFormatSanitizer.sanitize(it) }.toTypedArray()
        val rate = super.getCodecOperatingRateV23(targetPlaybackSpeed, safeFormat, safeStreams)
        return VideoFormatSanitizer.sanitizeOperatingRate(rate, CODEC_OPERATING_RATE_UNSET)
    }

    override fun getMediaFormat(
        format: Format,
        codecMimeType: String,
        codecMaxValues: CodecMaxValues,
        codecOperatingRate: Float,
        deviceNeedsNoPostProcessWorkaround: Boolean,
        tunnelingAudioSessionId: Int
    ): MediaFormat {
        val safeFormat = VideoFormatSanitizer.sanitize(format)
        val safeOpRate = VideoFormatSanitizer.sanitizeOperatingRate(
            codecOperatingRate,
            CODEC_OPERATING_RATE_UNSET
        )
        return super.getMediaFormat(
            safeFormat,
            codecMimeType,
            codecMaxValues,
            safeOpRate,
            deviceNeedsNoPostProcessWorkaround,
            tunnelingAudioSessionId
        )
    }
}

@OptIn(UnstableApi::class)
class SafeRenderersFactory(
    context: Context,
    private val audioSyncOffsetMsProvider: () -> Int = { 0 }
) : DefaultRenderersFactory(context) {
    init {
        setEnableDecoderFallback(true)
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>
    ) {
        out.add(
            SafeMediaCodecVideoRenderer(
                context,
                codecAdapterFactory,
                mediaCodecSelector,
                allowedVideoJoiningTimeMs,
                enableDecoderFallback,
                eventHandler,
                eventListener,
                MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY,
                audioSyncOffsetMsProvider
            )
        )
    }
}
