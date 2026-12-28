package com.tvapp.ui.player

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.net.SocketTimeoutException

class MediaStreamCacheTest {

    @Test
    fun computeDiskCacheBytesCapsAt400MbWith500MbReserve() {
        val mb = 1024L * 1024L
        // Plenty of free space -> full 400 MB cap
        assertEquals(400L * mb, MediaStreamCache.computeDiskCacheBytes(4096L * mb))
        assertEquals(400L * mb, MediaStreamCache.computeDiskCacheBytes(900L * mb))
        // Medium free space -> leaves 500 MB free
        assertEquals(200L * mb, MediaStreamCache.computeDiskCacheBytes(700L * mb))
        // Tight Fire Stick (< 564 MB free) -> safely disables disk cache
        assertEquals(0L, MediaStreamCache.computeDiskCacheBytes(550L * mb))
        assertEquals(0L, MediaStreamCache.computeDiskCacheBytes(300L * mb))
    }

    @Test
    fun stableCacheKeyStripsEphemeralQueryTokens() {
        val url1 = "http://cdn.example.com:9078/abc123/seg_042.ts?play_token=aaa&expires=111"
        val url2 = "http://cdn.example.com:9078/abc123/seg_042.ts?play_token=bbb&expires=999"
        assertEquals(
            "http://cdn.example.com:9078/abc123/seg_042.ts",
            MediaStreamCache.stableCacheKey(url1)
        )
        assertEquals(
            MediaStreamCache.stableCacheKey(url1),
            MediaStreamCache.stableCacheKey(url2)
        )
    }

    @Test
    fun shouldBypassDiskCacheSkipsManifestsAndKeysButCachesSegments() {
        // Manifests, playlists, and encryption keys must always hit the network fresh
        assertTrue(MediaStreamCache.shouldBypassDiskCache("http://cdn.example.com:9322/86e4228d/index.m3u8?token=abc"))
        assertTrue(MediaStreamCache.shouldBypassDiskCache("http://cdn.example.com:9322/86e4228d/tracks-v1a1/mono.m3u8?token=abc"))
        assertTrue(MediaStreamCache.shouldBypassDiskCache("https://cdn.example.com/vod/stream.mpd?sig=123"))
        assertTrue(MediaStreamCache.shouldBypassDiskCache("https://cdn.example.com/vod/enc.key?token=xyz"))
        assertTrue(MediaStreamCache.shouldBypassDiskCache("https://cdn.example.com/vod/video.ism/Manifest"))
        assertTrue(MediaStreamCache.shouldBypassDiskCache("http://cdn.example.com/play/12345?format=m3u8&token=xyz"))
        assertTrue(MediaStreamCache.shouldBypassDiskCache("file:///storage/emulated/0/video.mp4"))

        // Actual media segments and progressive VOD files should use disk cache
        assertFalse(MediaStreamCache.shouldBypassDiskCache("http://cdn.example.com:9322/86e4228d/tracks-v1a1/seg_042.ts?token=abc"))
        assertFalse(MediaStreamCache.shouldBypassDiskCache("http://cdn.example.com/hls/m3u8_v1/seg_042.m4s?token=abc"))
        assertFalse(MediaStreamCache.shouldBypassDiskCache("http://cdn.example.com:9078/vod/file_991.mp4?play_token=abc"))
        assertFalse(MediaStreamCache.shouldBypassDiskCache("http://cdn.example.com:9078/vod/file_991.mkv?play_token=abc"))
    }

    @Test
    fun shouldEvictOnPlaybackErrorTargetsCorruptedOrStaleChunksOnly() {
        assertTrue(
            MediaStreamCache.shouldEvictOnPlaybackError(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                null
            )
        )
        assertTrue(
            MediaStreamCache.shouldEvictOnPlaybackError(
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                EOFException("Unexpected end of stream")
            )
        )
        assertFalse(
            MediaStreamCache.shouldEvictOnPlaybackError(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                SocketTimeoutException("Read timed out")
            )
        )
    }
}
