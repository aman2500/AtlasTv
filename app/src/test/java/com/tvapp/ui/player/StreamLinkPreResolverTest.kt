package com.tvapp.ui.player

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamLinkPreResolverTest {

    @Test
    fun consumeIsSingleUseAndRespectsTtl() = runTest {
        var now = 1_000L
        val pre = StreamLinkPreResolver(ttlMs = 45_000L, clockMs = { now })

        pre.putForTest("MOVIE:42:0:0", "http://cdn.local/movie42.mp4")
        assertEquals("http://cdn.local/movie42.mp4", pre.consume("MOVIE:42:0:0"))
        // Single-use: second consume returns null so retries fetch a fresh link
        assertNull(pre.consume("MOVIE:42:0:0"))

        pre.putForTest("MOVIE:99:0:0", "http://cdn.local/movie99.mp4")
        now += 50_000L
        assertNull(pre.consume("MOVIE:99:0:0"))
    }

    @Test
    fun scheduleCachesUrlAndCancelsSupersededJob() = runTest {
        var resolvedCount = 0
        val pre = StreamLinkPreResolver(ttlMs = 45_000L)

        pre.schedule(this, "MOVIE:1:0:0", debounceMs = 500L) {
            resolvedCount++
            "http://cdn.local/1.mp4"
        }
        pre.schedule(this, "MOVIE:2:0:0", debounceMs = 100L) {
            resolvedCount++
            "http://cdn.local/2.mp4"
        }
        delay(250L)

        assertNull(pre.consume("MOVIE:1:0:0"))
        assertEquals("http://cdn.local/2.mp4", pre.consume("MOVIE:2:0:0"))
        assertEquals(1, resolvedCount)
    }
}
