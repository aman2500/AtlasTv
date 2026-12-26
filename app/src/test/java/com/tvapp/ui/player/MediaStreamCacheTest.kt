package com.tvapp.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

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
        val url1 = "http://93.93.11.209:9078/abc123/seg_042.ts?play_token=aaa&expires=111"
        val url2 = "http://93.93.11.209:9078/abc123/seg_042.ts?play_token=bbb&expires=999"
        assertEquals(
            "http://93.93.11.209:9078/abc123/seg_042.ts",
            MediaStreamCache.stableCacheKey(url1)
        )
        assertEquals(
            MediaStreamCache.stableCacheKey(url1),
            MediaStreamCache.stableCacheKey(url2)
        )
    }
}
