package com.tvapp.ui.player

import androidx.media3.exoplayer.ExoPlayer

/**
 * Tracks all live mini-preview and fullscreen ExoPlayer instances so navigating away,
 * entering fullscreen playback, or backgrounding the app can never leave orphaned audio playing.
 */
object ActivePlayerRegistry {
    data class PreviewMeta(
        val channelId: String,
        val streamUrl: String,
        val isReady: Boolean = false
    )

    private val previewPlayers = mutableSetOf<ExoPlayer>()
    private val previewMeta = mutableMapOf<ExoPlayer, PreviewMeta>()
    private val fullscreenPlayers = mutableSetOf<ExoPlayer>()

    @Synchronized
    fun registerPreview(player: ExoPlayer) {
        previewPlayers.add(player)
    }

    @Synchronized
    fun updatePreviewMeta(player: ExoPlayer, channelId: String, streamUrl: String, isReady: Boolean = false) {
        if (player in previewPlayers) {
            previewMeta[player] = PreviewMeta(channelId, streamUrl, isReady)
        }
    }

    @Synchronized
    fun clearPreviewMeta(player: ExoPlayer) {
        previewMeta.remove(player)
    }

    @Synchronized
    fun isPreview(player: ExoPlayer): Boolean = player in previewPlayers

    @Synchronized
    fun registerFullscreen(player: ExoPlayer) {
        fullscreenPlayers.add(player)
    }

    @Synchronized
    fun unregister(player: ExoPlayer) {
        previewPlayers.remove(player)
        previewMeta.remove(player)
        fullscreenPlayers.remove(player)
    }

    @Synchronized
    fun isRegistered(player: ExoPlayer): Boolean =
        player in previewPlayers || player in fullscreenPlayers

    /**
     * Promotes a ready live preview player directly to fullscreen so the user gets
     * instant video/audio with zero socket teardown, re-resolve, or re-buffering.
     * Any other lingering preview players are stopped and released.
     */
    fun promotePreviewToFullscreen(channelId: String): Pair<ExoPlayer, String>? {
        val promoted: Pair<ExoPlayer, String>?
        val othersToRelease: List<ExoPlayer>
        synchronized(this) {
            val matchEntry = previewMeta.entries.firstOrNull { (p, meta) ->
                p in previewPlayers && meta.channelId == channelId && meta.streamUrl.isNotBlank()
            }
            if (matchEntry != null) {
                val player = matchEntry.key
                val url = matchEntry.value.streamUrl
                previewPlayers.remove(player)
                previewMeta.remove(player)
                fullscreenPlayers.add(player)
                promoted = player to url
            } else {
                promoted = null
            }
            othersToRelease = previewPlayers.toList()
            previewPlayers.clear()
            previewMeta.clear()
        }
        othersToRelease.forEach { stopAndRelease(it) }
        return promoted
    }

    fun stopAndRelease(player: ExoPlayer) {
        unregister(player)
        runCatching {
            player.playWhenReady = false
            player.volume = 0f
        }
        runCatching { player.stop() }
        runCatching { player.clearMediaItems() }
        runCatching { player.release() }
    }

    fun releaseAllPreviews(): Boolean {
        val snapshot = synchronized(this) {
            val copy = previewPlayers.toList()
            previewPlayers.clear()
            previewMeta.clear()
            copy
        }
        snapshot.forEach { stopAndRelease(it) }
        return snapshot.isNotEmpty()
    }

    fun pauseAll() {
        val snapshot = synchronized(this) {
            previewPlayers.toList() + fullscreenPlayers.toList()
        }
        snapshot.forEach { p ->
            runCatching {
                p.playWhenReady = false
                p.pause()
            }
        }
    }

    fun releaseAll() {
        val snapshot = synchronized(this) {
            val copy = previewPlayers.toList() + fullscreenPlayers.toList()
            previewPlayers.clear()
            previewMeta.clear()
            fullscreenPlayers.clear()
            copy
        }
        snapshot.forEach { stopAndRelease(it) }
    }
}
