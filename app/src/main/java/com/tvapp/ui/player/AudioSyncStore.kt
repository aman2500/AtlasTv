package com.tvapp.ui.player

import android.content.Context

/**
 * Persists the user's TV/sound-system A/V lip-sync offset (in milliseconds, clamped to -500..+500
 * in 50 ms steps).
 *
 * Sign convention (matches VLC / Kodi / TiviMate):
 * - Negative (e.g. -100 ms): audio was arriving late (lips ahead of sound) -> shift audio earlier
 *   by delaying video rendering by +100 ms.
 * - Positive (e.g. +100 ms): audio was arriving early -> advance video by 100 ms.
 */
object AudioSyncOffset {
    const val MIN_MS = -500
    const val MAX_MS = 500
    const val STEP_MS = 50

    fun clamp(ms: Int): Int {
        val snapped = (ms / STEP_MS) * STEP_MS
        return snapped.coerceIn(MIN_MS, MAX_MS)
    }

    /**
     * Converts user-facing audio sync offset into the video presentation delay in microseconds.
     * Negative audio offset (-100 ms = audio earlier) -> positive video delay (+100_000 us).
     */
    fun toVideoDelayUs(audioOffsetMs: Int): Long = -clamp(audioOffsetMs).toLong() * 1_000L

    fun formatShort(audioOffsetMs: Int): String = when {
        audioOffsetMs > 0 -> "+${audioOffsetMs}ms"
        else -> "${audioOffsetMs}ms"
    }

    fun formatDescription(audioOffsetMs: Int): String = when {
        audioOffsetMs < 0 -> "${audioOffsetMs} ms (Audio earlier)"
        audioOffsetMs > 0 -> "+$audioOffsetMs ms (Audio later)"
        else -> "0 ms (Default)"
    }
}

class AudioSyncStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        if (!initialized.getAndSet(true)) {
            liveOffsetMs.set(AudioSyncOffset.clamp(prefs.getInt(KEY_OFFSET_MS, 0)))
        }
    }

    fun getOffsetMs(): Int {
        val value = AudioSyncOffset.clamp(prefs.getInt(KEY_OFFSET_MS, 0))
        liveOffsetMs.set(value)
        return value
    }

    fun setOffsetMs(offsetMs: Int): Int {
        val clamped = AudioSyncOffset.clamp(offsetMs)
        liveOffsetMs.set(clamped)
        prefs.edit().putInt(KEY_OFFSET_MS, clamped).apply()
        return clamped
    }

    companion object {
        private const val PREFS_NAME = "tvapp_audio_sync"
        private const val KEY_OFFSET_MS = "audio_sync_offset_ms"
        private val initialized = java.util.concurrent.atomic.AtomicBoolean(false)
        private val liveOffsetMs = java.util.concurrent.atomic.AtomicInteger(0)

        /** Thread-safe live offset read directly from ExoPlayer's video renderer thread. */
        fun currentLiveOffsetMs(): Int = liveOffsetMs.get()
    }
}
