package com.tvapp.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioSyncOffsetTest {

    @Test
    fun clampsAndSnapsTo50MsSteps() {
        assertEquals(0, AudioSyncOffset.clamp(0))
        assertEquals(-100, AudioSyncOffset.clamp(-100))
        assertEquals(150, AudioSyncOffset.clamp(175))
        assertEquals(-500, AudioSyncOffset.clamp(-900))
        assertEquals(500, AudioSyncOffset.clamp(850))
    }

    @Test
    fun convertsAudioOffsetToVideoDelayMicrosWithCorrectSign() {
        // Audio late (lips ahead) -> user picks -100ms (Earlier) -> delay video by +100,000 us
        assertEquals(100_000L, AudioSyncOffset.toVideoDelayUs(-100))
        // Audio early -> user picks +150ms (Later) -> advance video by -150,000 us
        assertEquals(-150_000L, AudioSyncOffset.toVideoDelayUs(150))
        assertEquals(0L, AudioSyncOffset.toVideoDelayUs(0))
    }

    @Test
    fun formatsLabelsClearly() {
        assertEquals("0ms", AudioSyncOffset.formatShort(0))
        assertEquals("-100ms", AudioSyncOffset.formatShort(-100))
        assertEquals("+150ms", AudioSyncOffset.formatShort(150))
        assertEquals("0 ms (Default)", AudioSyncOffset.formatDescription(0))
        assertEquals("-100 ms (Audio earlier)", AudioSyncOffset.formatDescription(-100))
        assertEquals("+150 ms (Audio later)", AudioSyncOffset.formatDescription(150))
    }
}
