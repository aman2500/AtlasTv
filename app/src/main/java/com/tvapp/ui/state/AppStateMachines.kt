package com.tvapp.ui.state

import com.tvapp.data.local.MediaItemEntity
import com.tvapp.data.stalker.StalkerEpisode
import com.tvapp.data.stalker.StalkerSeason
import com.tvapp.ui.components.PinTarget
import com.tvapp.ui.navigation.TvDestination
import com.tvapp.ui.player.PlaybackRequest

/**
 * Explicit playback state machine eliminating split activePlayback / resolvedStreamUrl /
 * isResolvingStream / streamError / recoveryAttempted variables.
 */
sealed interface PlaybackState {
    data object Idle : PlaybackState
    data class Resolving(val request: PlaybackRequest, val attempt: Int = 0) : PlaybackState
    data class Ready(val request: PlaybackRequest, val streamUrl: String, val attempt: Int = 0) : PlaybackState
    data class Demo(val request: PlaybackRequest) : PlaybackState
    data class Error(val request: PlaybackRequest, val message: String, val attempt: Int = 0) : PlaybackState

    val activeRequest: PlaybackRequest?
        get() = when (this) {
            Idle -> null
            is Resolving -> request
            is Ready -> request
            is Demo -> request
            is Error -> request
        }

    val activeStreamUrl: String?
        get() = when (this) {
            is Ready -> streamUrl
            is Demo -> "demo://${request.itemId}"
            else -> null
        }

    val activeAttempt: Int
        get() = when (this) {
            Idle -> 0
            is Resolving -> attempt
            is Ready -> attempt
            is Demo -> 0
            is Error -> attempt
        }

    companion object {
        const val MAX_AUTO_RETRIES = 1

        fun shouldAutoRetry(attempt: Int): Boolean = attempt < MAX_AUTO_RETRIES
    }
}

/**
 * Explicit player UI overlay mode replacing independent showOsd / showPinnedDrawer booleans.
 */
sealed interface PlayerUiMode {
    data object Hidden : PlayerUiMode
    data object TopOsd : PlayerUiMode
    data object PinnedDrawer : PlayerUiMode
    data object AudioSync : PlayerUiMode
    data object ErrorDialog : PlayerUiMode
}

/**
 * Explicit series detail state machine eliminating stale previous-series seasons/episodes leaks.
 */
sealed interface SeriesDetailState {
    data object Closed : SeriesDetailState
    data class LoadingSeasons(val series: MediaItemEntity) : SeriesDetailState
    data class Loaded(
        val series: MediaItemEntity,
        val seasons: List<StalkerSeason>,
        val selectedSeasonIndex: Int,
        val episodes: List<StalkerEpisode>,
        val isLoadingEpisodes: Boolean = false
    ) : SeriesDetailState

    val activeSeries: MediaItemEntity?
        get() = when (this) {
            Closed -> null
            is LoadingSeasons -> series
            is Loaded -> series
        }
}

/**
 * Mutually exclusive modal overlay state replacing overlapping dialog booleans/nullables.
 */
sealed interface ActiveModal {
    data object None : ActiveModal
    data class PinMenu(val target: PinTarget) : ActiveModal
    data class QuickSearch(val section: TvDestination) : ActiveModal
    data object ExitConfirm : ActiveModal
    data object PhoneQr : ActiveModal
}
