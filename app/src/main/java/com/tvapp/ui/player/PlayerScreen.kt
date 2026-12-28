package com.tvapp.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import com.tvapp.data.local.PinnedItemEntity
import com.tvapp.ui.components.TvPrimaryButton
import com.tvapp.ui.components.TvSecondaryButton
import com.tvapp.ui.state.PlaybackState
import com.tvapp.ui.state.PlayerUiMode
import com.tvapp.ui.theme.TvColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

data class PlaybackRequest(
    val itemType: String, // CHANNEL, MOVIE, SERIES
    val itemId: String,
    val title: String,
    val subtitle: String = "",
    val imageUrl: String = "",
    val cmd: String = "",
    val isLive: Boolean = true,
    val initialPositionMs: Long = 0L,
    val expectedDurationMs: Long = 0L,
    val episodeNumber: Int = 0,
    val seasonId: String = "0",
    val episodeId: String = "0",
    val episodeTitle: String = ""
) {
    val sessionKey: String
        get() = "$itemType:$itemId:$seasonId:$episodeId"
}

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    playbackState: PlaybackState,
    httpClient: OkHttpClient,
    streamHeadersProvider: () -> Map<String, String>,
    isPinned: Boolean,
    pinnedChannels: List<PinnedItemEntity>,
    handoffPlayer: ExoPlayer? = null,
    handoffStreamUrl: String? = null,
    onRetryFreshLink: (nextAttempt: Int, resumePositionMs: Long?) -> Unit,
    onReportError: (message: String) -> Unit,
    onTogglePin: () -> Unit,
    onSwitchPinnedChannel: (PinnedItemEntity) -> Unit,
    onZapChannel: (delta: Int) -> Unit,
    onSaveProgress: (request: PlaybackRequest, positionMs: Long, durationMs: Long) -> Unit,
    onRegisterBackInterceptor: ((() -> Boolean)?) -> Unit,
    onClose: () -> Unit
) {
    val request = playbackState.activeRequest ?: return
    val streamUrl = playbackState.activeStreamUrl
    val isResolving = playbackState is PlaybackState.Resolving
    val isDemo = playbackState is PlaybackState.Demo
    val errorText = (playbackState as? PlaybackState.Error)?.message

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val playerScope = rememberCoroutineScope()
    var delayedRetryJob by remember { mutableStateOf<Job?>(null) }

    val latestRequest by rememberUpdatedState(request)
    val latestPlaybackState by rememberUpdatedState(playbackState)
    val latestAttempt by rememberUpdatedState(playbackState.activeAttempt)
    val latestOnRetryFreshLink by rememberUpdatedState(onRetryFreshLink)
    val latestOnReportError by rememberUpdatedState(onReportError)
    val latestOnSaveProgress by rememberUpdatedState(onSaveProgress)
    val latestOnClose by rememberUpdatedState(onClose)

    var uiMode by remember { mutableStateOf<PlayerUiMode>(PlayerUiMode.TopOsd) }
    var osdButtonsHaveFocus by remember { mutableStateOf(false) }
    val rootFocusRequester = remember { FocusRequester() }
    val osdPrimaryFocusRequester = remember { FocusRequester() }
    val errorRetryFocusRequester = remember { FocusRequester() }
    val pinnedDrawerFirstRequester = remember { FocusRequester() }
    val audioSyncEarlierRequester = remember { FocusRequester() }
    var pendingFocusOsdButtons by remember { mutableStateOf(false) }

    val audioSyncStore = remember(context) { AudioSyncStore(context) }
    var audioSyncOffsetMs by remember { mutableIntStateOf(audioSyncStore.getOffsetMs()) }

    val latestUiMode by rememberUpdatedState(uiMode)

    // Register Back interceptor so Activity-level Back closes PinnedDrawer/AudioSync before exiting player
    DisposableEffect(Unit) {
        onRegisterBackInterceptor {
            if (latestUiMode is PlayerUiMode.PinnedDrawer || latestUiMode is PlayerUiMode.AudioSync) {
                uiMode = PlayerUiMode.TopOsd
                true
            } else {
                false
            }
        }
        onDispose { onRegisterBackInterceptor(null) }
    }

    BackHandler(enabled = true) {
        if (uiMode is PlayerUiMode.PinnedDrawer || uiMode is PlayerUiMode.AudioSync) {
            uiMode = PlayerUiMode.TopOsd
        } else {
            latestOnClose()
        }
    }

    // Automatically surface / clear ErrorDialog based on explicit PlaybackState
    LaunchedEffect(playbackState is PlaybackState.Error) {
        if (playbackState is PlaybackState.Error) {
            uiMode = PlayerUiMode.ErrorDialog
            delay(40L)
            runCatching { errorRetryFocusRequester.requestFocus() }
        } else if (uiMode is PlayerUiMode.ErrorDialog) {
            uiMode = PlayerUiMode.TopOsd
            delay(30L)
            runCatching { rootFocusRequester.requestFocus() }
        }
    }

    // Never leave PinnedDrawer stuck active if the last channel is unpinned; focus AudioSync controls on open
    LaunchedEffect(uiMode, pinnedChannels.size) {
        if (uiMode is PlayerUiMode.PinnedDrawer && pinnedChannels.isEmpty()) {
            uiMode = PlayerUiMode.TopOsd
        } else if (uiMode is PlayerUiMode.PinnedDrawer && pinnedChannels.isNotEmpty()) {
            delay(40L)
            runCatching { pinnedDrawerFirstRequester.requestFocus() }
        } else if (uiMode is PlayerUiMode.AudioSync) {
            delay(40L)
            runCatching { audioSyncEarlierRequester.requestFocus() }
        }
    }

    var resizeModeIndex by remember { mutableIntStateOf(0) }
    var positionMs by remember { mutableLongStateOf(request.initialPositionMs) }
    var durationMs by remember { mutableLongStateOf(request.expectedDurationMs.coerceAtLeast(0L)) }
    var isSeekable by remember { mutableStateOf(!request.isLive) }
    var isCurrentStreamDynamic by remember { mutableStateOf(request.isLive) }
    var isBuffering by remember { mutableStateOf(playbackState is PlaybackState.Resolving || playbackState is PlaybackState.Ready) }
    var isPaused by remember { mutableStateOf(false) }
    var hasStartedPlayback by remember { mutableStateOf(false) }

    // Debounced accelerating scrub state (unkeyed so Player.Listener & poll loop never hold stale MutableState)
    var pendingSeekTargetMs by remember { mutableStateOf<Long?>(null) }
    var scrubDeltaAccumMs by remember { mutableLongStateOf(0L) }
    var scrubState by remember { mutableStateOf(ScrubState()) }
    var scrubNoticeText by remember { mutableStateOf<String?>(null) }
    var liveWindowRecoveryCount by remember { mutableIntStateOf(0) }

    // Explicit player state & stall telemetry (unkeyed so listeners/poll loop never hold stale refs)
    var playerStateInt by remember { mutableIntStateOf(Player.STATE_IDLE) }
    var bufferingStartedWallMs by remember { mutableLongStateOf(0L) }
    var bufferingStalledMs by remember { mutableLongStateOf(0L) }
    var isRecoveringStream by remember { mutableStateOf(false) }
    var softRecoveryCount by remember { mutableIntStateOf(0) }
    var liveEndRecoveryCount by remember { mutableIntStateOf(0) }
    var midStreamLinkRecoveryCount by remember { mutableIntStateOf(0) }
    var totalRebufferCount by remember { mutableIntStateOf(0) }
    var totalRebufferMs by remember { mutableLongStateOf(0L) }
    var healthyPlaybackSinceWallMs by remember { mutableLongStateOf(0L) }
    var lastBitrateEstimateBps by remember { mutableLongStateOf(0L) }
    var totalBytesLoadedSinceStart by remember { mutableLongStateOf(0L) }
    var continuousBufferingSinceWallMs by remember { mutableLongStateOf(0L) }
    var continuousBufferingMs by remember { mutableLongStateOf(0L) }
    var bufferedAheadDisplayMs by remember { mutableLongStateOf(0L) }
    val useMinimalHeadersRef = remember { AtomicBoolean(false) }
    var lastFailedLoadUri by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(request.sessionKey) {
        delayedRetryJob?.cancel()
        delayedRetryJob = null
        useMinimalHeadersRef.set(false)
        lastFailedLoadUri = null
        positionMs = request.initialPositionMs
        durationMs = request.expectedDurationMs.coerceAtLeast(0L)
        isSeekable = !request.isLive
        isCurrentStreamDynamic = request.isLive
        hasStartedPlayback = false
        liveWindowRecoveryCount = 0
        playerStateInt = Player.STATE_IDLE
        bufferingStartedWallMs = 0L
        bufferingStalledMs = 0L
        isRecoveringStream = false
        softRecoveryCount = 0
        liveEndRecoveryCount = 0
        midStreamLinkRecoveryCount = 0
        totalRebufferCount = 0
        totalRebufferMs = 0L
        healthyPlaybackSinceWallMs = 0L
        lastBitrateEstimateBps = 0L
        totalBytesLoadedSinceStart = 0L
        continuousBufferingSinceWallMs = 0L
        continuousBufferingMs = 0L
        bufferedAheadDisplayMs = 0L
        pendingSeekTargetMs = null
        scrubDeltaAccumMs = 0L
        scrubState = ScrubState()
    }

    val isFiniteRecorded = !request.isLive || (!isCurrentStreamDynamic && durationMs > 5_000L)
    val latestHasStarted by rememberUpdatedState(hasStartedPlayback)

    val resizeModes = listOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit",
        AspectRatioFrameLayout.RESIZE_MODE_FILL to "Fill",
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Zoom"
    )

    var consumedHandoffUrl by remember { mutableStateOf<String?>(null) }
    var readyStartedWallMs by remember { mutableLongStateOf(0L) }
    var prepareStartedWallMs by remember { mutableLongStateOf(0L) }

    val exoPlayer = remember {
        if (handoffPlayer != null) {
            handoffPlayer.apply {
                volume = 1f
                playWhenReady = true
            }
        } else {
            PlayerFactory.create(
                context = context,
                httpClient = httpClient,
                streamHeadersProvider = {
                    val full = streamHeadersProvider()
                    if (useMinimalHeadersRef.get()) PlayerFactory.minimalStreamHeaders(full) else full
                },
                useVodDiskCache = !request.isLive,
                isLive = request.isLive,
                audioSyncOffsetMsProvider = { AudioSyncStore.currentLiveOffsetMs() }
            ).apply {
                playWhenReady = true
                ActivePlayerRegistry.registerFullscreen(this)
            }
        }
    }

    fun persistProgressIfStarted() {
        val req = latestRequest
        if (!req.isLive && latestHasStarted) {
            val pos = runCatching { exoPlayer.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
            val dur = runCatching { exoPlayer.duration.coerceAtLeast(0L) }.getOrDefault(0L)
            if (pos > 0L) {
                latestOnSaveProgress(req, pos, dur)
            }
        }
    }

    // Ensure no lingering preview audio overlaps fullscreen playback
    LaunchedEffect(Unit) {
        ActivePlayerRegistry.releaseAllPreviews()
        delay(30L)
        if (uiMode !is PlayerUiMode.ErrorDialog) {
            runCatching { rootFocusRequester.requestFocus() }
        }
    }

    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                persistProgressIfStarted()
                exoPlayer.playWhenReady = false
                runCatching { exoPlayer.pause() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Prevent Google TV / Fire TV Ambient Mode & screensaver from interrupting active playback.
    // Releases FLAG_KEEP_SCREEN_ON automatically when paused, on error, or when exiting the player.
    val keepScreenAwake = !isDemo && !isPaused && errorText == null
    DisposableEffect(context, keepScreenAwake) {
        val window = context.findActivity()?.window
        if (keepScreenAwake) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Use SeekParameters.DEFAULT (EXACT) so resumed HLS MPEG-TS streams align audio & video
    // PTS cleanly instead of snapping video to a non-aligned keyframe.
    LaunchedEffect(exoPlayer) {
        exoPlayer.setSeekParameters(SeekParameters.DEFAULT)
    }

    LaunchedEffect(scrubNoticeText) {
        if (scrubNoticeText != null) {
            delay(2_000L)
            scrubNoticeText = null
        }
    }

    fun commitPendingSeekNow() {
        val target = pendingSeekTargetMs ?: return
        val req = latestRequest
        PlaybackDiagnostics.log("TvAppPlayer", "ScrubCommit type=${req.itemType} id=${req.itemId} targetMs=$target fromMs=${exoPlayer.currentPosition}")
        exoPlayer.seekTo(target)
        positionMs = target
        pendingSeekTargetMs = null
        scrubDeltaAccumMs = 0L
        scrubState = scrubState.copy(lastStepMs = 10_000L)
    }

    fun queueScrub(direction: Int, repeatCount: Int = 0) {
        val liveDur = exoPlayer.duration.takeIf { it > 0L } ?: 0L
        val currentPos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val finiteNow = !latestRequest.isLive || (!exoPlayer.isCurrentMediaItemDynamic && (liveDur > 5_000L || durationMs > 5_000L))
        val canSeekStream = finiteNow || (exoPlayer.isCurrentMediaItemSeekable && liveDur > 5_000L)
        if (!canSeekStream) {
            scrubNoticeText = if (direction > 0) {
                "Live broadcast — cannot fast-forward"
            } else {
                "Live broadcast — rewind not supported on this stream"
            }
            if (uiMode is PlayerUiMode.Hidden) uiMode = PlayerUiMode.TopOsd
            return
        }
        if (!finiteNow && direction > 0 && pendingSeekTargetMs == null && liveDur > 0L && currentPos >= liveDur - 2_000L) {
            scrubNoticeText = "At live edge"
            if (uiMode is PlayerUiMode.Hidden) uiMode = PlayerUiMode.TopOsd
            return
        }

        val knownDurationMs = if (!finiteNow) {
            liveDur
        } else {
            exoPlayer.duration.takeIf { it > 0L } ?: durationMs.takeIf { it > 0L } ?: 0L
        }
        val nowWall = System.currentTimeMillis()
        val prevPending = pendingSeekTargetMs
        val stepResult = ScrubAccelerator.onScrubInput(
            current = scrubState,
            direction = direction,
            repeatCount = repeatCount,
            nowWallMs = nowWall,
            durationMs = knownDurationMs
        )
        if (!stepResult.applied) return
        scrubState = stepResult.nextState

        val basePos = prevPending ?: currentPos
        if (prevPending == null) {
            scrubDeltaAccumMs = 0L
        }
        val maxPos = if (knownDurationMs > 0L) knownDurationMs else Long.MAX_VALUE
        val target = (basePos + direction * stepResult.stepMs).coerceIn(0L, maxPos)
        scrubNoticeText = null
        pendingSeekTargetMs = target
        scrubDeltaAccumMs += (target - basePos)
        if (uiMode is PlayerUiMode.Hidden) uiMode = PlayerUiMode.TopOsd
    }

    // Commit debounced scrub as ONE single seekTo
    LaunchedEffect(pendingSeekTargetMs) {
        if (pendingSeekTargetMs == null) return@LaunchedEffect
        delay(ScrubAccelerator.COMMIT_DEBOUNCE_MS)
        commitPendingSeekNow()
    }

    LaunchedEffect(uiMode) {
        if (uiMode is PlayerUiMode.Hidden) {
            delay(30L)
            runCatching { rootFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(playbackState) {
        when (playbackState) {
            is PlaybackState.Ready -> {
                val url = playbackState.streamUrl
                if (handoffPlayer != null &&
                    exoPlayer === handoffPlayer &&
                    handoffStreamUrl == url &&
                    consumedHandoffUrl != url
                ) {
                    consumedHandoffUrl = url
                    exoPlayer.volume = 1f
                    exoPlayer.playWhenReady = true
                    val st = exoPlayer.playbackState
                    val alreadyPlaying = st == Player.STATE_READY || exoPlayer.isPlaying
                    playerStateInt = st
                    hasStartedPlayback = alreadyPlaying
                    isBuffering = !alreadyPlaying || st == Player.STATE_BUFFERING
                    isRecoveringStream = false
                    if (!alreadyPlaying) {
                        val now = System.currentTimeMillis()
                        readyStartedWallMs = now
                        bufferingStartedWallMs = now
                        bufferingStalledMs = 0L
                    }
                    durationMs = exoPlayer.duration.takeIf { it > 0L } ?: playbackState.request.expectedDurationMs.coerceAtLeast(0L)
                    isCurrentStreamDynamic = exoPlayer.isCurrentMediaItemDynamic
                    isSeekable = exoPlayer.isCurrentMediaItemSeekable || (!playbackState.request.isLive && durationMs > 0L)
                    PlaybackDiagnostics.log(
                        "TvAppPlayer",
                        "Promoted live preview seamlessly type=${playbackState.request.itemType} id=${playbackState.request.itemId} state=${PlaybackDiagnostics.playerStateName(st)} alreadyPlaying=$alreadyPlaying"
                    )
                } else {
                    val now = System.currentTimeMillis()
                    readyStartedWallMs = now
                    prepareStartedWallMs = now
                    bufferingStartedWallMs = now
                    bufferingStalledMs = 0L
                    hasStartedPlayback = false
                    softRecoveryCount = 0
                    isBuffering = true
                    isRecoveringStream = false
                    PlaybackDiagnostics.log(
                        "TvAppPlayer",
                        "Prepare type=${playbackState.request.itemType} id=${playbackState.request.itemId} attempt=${playbackState.attempt} initPosMs=${playbackState.request.initialPositionMs} url=${PlaybackDiagnostics.redactStreamUrl(url)}"
                    )
                    exoPlayer.setMediaItem(
                        PlayerFactory.buildMediaItem(url, isLive = playbackState.request.isLive)
                    )
                    if (playbackState.request.initialPositionMs > 0L && !playbackState.request.isLive) {
                        exoPlayer.seekTo(playbackState.request.initialPositionMs)
                    }
                    exoPlayer.prepare()
                    exoPlayer.playWhenReady = true
                }
            }
            is PlaybackState.Resolving -> {
                readyStartedWallMs = 0L
                bufferingStartedWallMs = 0L
                bufferingStalledMs = 0L
                isRecoveringStream = false
                exoPlayer.playWhenReady = false
                runCatching { exoPlayer.stop() }
                runCatching { exoPlayer.clearMediaItems() }
                isBuffering = true
            }
            is PlaybackState.Error, is PlaybackState.Demo -> {
                readyStartedWallMs = 0L
                bufferingStartedWallMs = 0L
                bufferingStalledMs = 0L
                isRecoveringStream = false
                exoPlayer.playWhenReady = false
                runCatching { exoPlayer.stop() }
                runCatching { exoPlayer.clearMediaItems() }
                isBuffering = false
            }
            PlaybackState.Idle -> {
                readyStartedWallMs = 0L
                bufferingStartedWallMs = 0L
                bufferingStalledMs = 0L
                isRecoveringStream = false
                isBuffering = false
            }
        }
    }

    DisposableEffect(exoPlayer) {
        fun bufAheadMs(): Long = (exoPlayer.bufferedPosition - exoPlayer.currentPosition).coerceAtLeast(0L)

        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(stateInt: Int) {
                val req = latestRequest
                val prevState = playerStateInt
                playerStateInt = stateInt
                val now = System.currentTimeMillis()
                var rebufDur = 0L
                if (stateInt == Player.STATE_BUFFERING) {
                    isBuffering = true
                    if (bufferingStartedWallMs == 0L) bufferingStartedWallMs = now
                    if (hasStartedPlayback && prevState != Player.STATE_BUFFERING) {
                        totalRebufferCount++
                    }
                } else {
                    if (bufferingStartedWallMs > 0L) {
                        rebufDur = (now - bufferingStartedWallMs).coerceAtLeast(0L)
                        if (hasStartedPlayback && prevState == Player.STATE_BUFFERING) {
                            totalRebufferMs += rebufDur
                        }
                        bufferingStartedWallMs = 0L
                        bufferingStalledMs = 0L
                    }
                    if (stateInt == Player.STATE_READY) {
                        hasStartedPlayback = true
                        isBuffering = false
                        isRecoveringStream = false
                    } else if (stateInt == Player.STATE_ENDED) {
                        isBuffering = false
                    }
                }
                durationMs = exoPlayer.duration.takeIf { it > 0L } ?: req.expectedDurationMs.coerceAtLeast(0L)
                isCurrentStreamDynamic = exoPlayer.isCurrentMediaItemDynamic
                isSeekable = exoPlayer.isCurrentMediaItemSeekable || (!req.isLive && durationMs > 0L)
                PlaybackDiagnostics.log(
                    "TvAppPlayer",
                    "State=${PlaybackDiagnostics.playerStateName(stateInt)} prev=${PlaybackDiagnostics.playerStateName(prevState)} type=${req.itemType} id=${req.itemId} posMs=${exoPlayer.currentPosition} bufAheadMs=${bufAheadMs()} durMs=${exoPlayer.duration} playWhenReady=${exoPlayer.playWhenReady} loading=${exoPlayer.isLoading} dynamic=$isCurrentStreamDynamic seekable=$isSeekable${if (rebufDur > 0L) " rebufMs=$rebufDur" else ""}"
                )
                if (stateInt == Player.STATE_ENDED && req.isLive && exoPlayer.isCurrentMediaItemDynamic && hasStartedPlayback) {
                    if (liveEndRecoveryCount < 2) {
                        liveEndRecoveryCount++
                        isRecoveringStream = true
                        isBuffering = true
                        PlaybackDiagnostics.log(
                            "TvAppPlayer",
                            "Live stream ended unexpectedly — reconnecting type=${req.itemType} id=${req.itemId} recovery=$liveEndRecoveryCount"
                        )
                        latestOnRetryFreshLink(0, null)
                    } else {
                        isRecoveringStream = false
                        latestOnReportError("Live stream disconnected. Press Retry or try another channel.")
                    }
                }
            }

            override fun onRenderedFirstFrame() {
                hasStartedPlayback = true
                isBuffering = false
                isRecoveringStream = false
                bufferingStartedWallMs = 0L
                bufferingStalledMs = 0L
                liveWindowRecoveryCount = 0
                val startMs = readyStartedWallMs
                val req = latestRequest
                val fmt = exoPlayer.videoFormat?.let { "${it.width}x${it.height}@${it.frameRate}" } ?: "unknown"
                val audioFmt = exoPlayer.audioFormat?.let {
                    "${it.sampleMimeType ?: "?"}@${it.sampleRate}Hz/${it.channelCount}ch"
                } ?: "none"
                if (startMs > 0L) {
                    PlaybackDiagnostics.log(
                        "TvAppPlayer",
                        "FirstFrame type=${req.itemType} id=${req.itemId} ttffMs=${System.currentTimeMillis() - startMs} fmt=$fmt audio=$audioFmt"
                    )
                    readyStartedWallMs = 0L
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                val now = System.currentTimeMillis()
                val req = latestRequest
                if (isPlaying) {
                    hasStartedPlayback = true
                    isBuffering = false
                    isRecoveringStream = false
                    bufferingStartedWallMs = 0L
                    bufferingStalledMs = 0L
                    if (healthyPlaybackSinceWallMs == 0L) healthyPlaybackSinceWallMs = now
                } else {
                    healthyPlaybackSinceWallMs = 0L
                    if (hasStartedPlayback && !isPaused && playerStateInt != Player.STATE_READY) {
                        PlaybackDiagnostics.log(
                            "TvAppPlayer",
                            "IsPlaying=false type=${req.itemType} id=${req.itemId} state=${PlaybackDiagnostics.playerStateName(playerStateInt)} posMs=${exoPlayer.currentPosition} bufAheadMs=${bufAheadMs()} loading=${exoPlayer.isLoading}"
                        )
                    }
                }
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                val req = latestRequest
                durationMs = exoPlayer.duration.takeIf { it > 0L } ?: req.expectedDurationMs.coerceAtLeast(0L)
                isCurrentStreamDynamic = exoPlayer.isCurrentMediaItemDynamic
                isSeekable = exoPlayer.isCurrentMediaItemSeekable || (!req.isLive && durationMs > 0L)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                isPaused = !playWhenReady
                if (isPaused) {
                    isBuffering = false
                    bufferingStartedWallMs = 0L
                    bufferingStalledMs = 0L
                    healthyPlaybackSinceWallMs = 0L
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val req = latestRequest
                val attempt = latestAttempt
                val httpStatus = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                val curPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && liveWindowRecoveryCount < 3) {
                    liveWindowRecoveryCount++
                    isRecoveringStream = true
                    isBuffering = true
                    bufferingStartedWallMs = System.currentTimeMillis()
                    PlaybackDiagnostics.log(
                        "TvAppPlayer",
                        "Behind live window — resyncing to live edge type=${req.itemType} id=${req.itemId} recovery=$liveWindowRecoveryCount"
                    )
                    exoPlayer.seekToDefaultPosition()
                    exoPlayer.prepare()
                    exoPlayer.playWhenReady = true
                    return
                }
                PlaybackDiagnostics.log(
                    "TvAppPlayer",
                    "PlayerError type=${req.itemType} id=${req.itemId} attempt=$attempt hasStarted=$hasStartedPlayback minimalHdr=${useMinimalHeadersRef.get()} code=${error.errorCodeName} http=$httpStatus posMs=$curPosMs bufAheadMs=${bufAheadMs()} cause=${error.cause?.javaClass?.simpleName}:${error.cause?.message} msg=${error.message}"
                )
                // Evict potentially corrupted/truncated VOD chunk from SimpleCache before retrying
                if (!req.isLive && MediaStreamCache.shouldEvictOnPlaybackError(error.errorCode, error.cause)) {
                    lastFailedLoadUri?.let { MediaStreamCache.evictUri(it) }
                    latestPlaybackState.activeStreamUrl?.let { MediaStreamCache.evictUri(it) }
                }
                val resumePos = if (!req.isLive && hasStartedPlayback) curPosMs.takeIf { it > 0L } else null
                val canMidStreamRetry = hasStartedPlayback &&
                    midStreamLinkRecoveryCount < PlaybackDiagnostics.MAX_MIDSTREAM_LINK_RECOVERIES
                // Stubborn 400/403 after a fresh link with full Stalker headers -> try 1 final pass with User-Agent only
                val canCleanHeaderFallback = !useMinimalHeadersRef.get() &&
                    !hasStartedPlayback &&
                    (httpStatus == 403 || httpStatus == 400) &&
                    !PlaybackState.shouldAutoRetry(attempt)
                if (PlaybackState.shouldAutoRetry(attempt) || canMidStreamRetry || canCleanHeaderFallback) {
                    val retryIdx = if (hasStartedPlayback) midStreamLinkRecoveryCount else attempt
                    if (hasStartedPlayback) midStreamLinkRecoveryCount++
                    if (canCleanHeaderFallback) {
                        useMinimalHeadersRef.set(true)
                        PlaybackDiagnostics.log(
                            "TvAppPlayer",
                            "Fallback to minimal User-Agent-only headers after HTTP $httpStatus type=${req.itemType} id=${req.itemId}"
                        )
                    }
                    isRecoveringStream = true
                    isBuffering = true
                    val nextAttempt = if (hasStartedPlayback) 0 else attempt + 1
                    val backoffMs = PlaybackDiagnostics.retryBackoffMs(
                        isLive = req.isLive,
                        httpStatus = httpStatus,
                        causeName = error.cause?.javaClass?.simpleName,
                        retryIndex = retryIdx
                    )
                    delayedRetryJob?.cancel()
                    if (backoffMs > 0L) {
                        val expectedSession = req.sessionKey
                        PlaybackDiagnostics.log(
                            "TvAppPlayer",
                            "Retry backoff=${backoffMs}ms before fresh link type=${req.itemType} id=${req.itemId} http=$httpStatus nextAttempt=$nextAttempt midLinkRec=$midStreamLinkRecoveryCount"
                        )
                        delayedRetryJob = playerScope.launch {
                            delay(backoffMs)
                            if (latestRequest.sessionKey == expectedSession) {
                                latestOnRetryFreshLink(nextAttempt, resumePos)
                            }
                        }
                    } else {
                        latestOnRetryFreshLink(nextAttempt, resumePos)
                    }
                } else {
                    isBuffering = false
                    isRecoveringStream = false
                    bufferingStartedWallMs = 0L
                    val friendlyMsg = when {
                        error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ->
                            "Video decoder error — try Retry or another stream (${error.errorCodeName})"
                        httpStatus != null ->
                            "Stream server returned HTTP $httpStatus (${error.errorCodeName})"
                        else ->
                            error.localizedMessage ?: "Playback failed (${error.errorCodeName})"
                    }
                    latestOnReportError(friendlyMsg)
                }
            }
        }

        val analyticsListener = object : AnalyticsListener {
            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData,
                error: IOException,
                wasCanceled: Boolean
            ) {
                val httpEx = generateSequence<Throwable>(error) { it.cause }
                    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                    .firstOrNull()
                if (wasCanceled && httpEx == null) return
                val req = latestRequest
                val xVodErr = httpEx?.headerFields?.entries
                    ?.firstOrNull { it.key.equals("X-Vod-Error", ignoreCase = true) }
                    ?.value?.firstOrNull()
                val httpDetail = if (httpEx != null) {
                    " http=${httpEx.responseCode}${if (!xVodErr.isNullOrBlank()) " xVodErr=$xVodErr" else ""}"
                } else ""
                val uriRaw = loadEventInfo.uri.toString()
                lastFailedLoadUri = uriRaw
                if (!req.isLive && (error is EOFException ||
                        httpEx?.responseCode in setOf(403, 404, 410, 416) ||
                        error.javaClass.simpleName.contains("Cache", ignoreCase = true))
                ) {
                    MediaStreamCache.evictUri(uriRaw)
                }
                val uriStr = PlaybackDiagnostics.redactStreamUrl(uriRaw)
                PlaybackDiagnostics.log(
                    "TvAppPlayer",
                    "LoadError type=${req.itemType} id=${req.itemId} dataType=${mediaLoadData.dataType} canceled=$wasCanceled$httpDetail posMs=${exoPlayer.currentPosition} bufAheadMs=${bufAheadMs()} uri=$uriStr err=${error.javaClass.simpleName}:${error.message}"
                )
            }

            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long
            ) {
                if (droppedFrames >= 15) {
                    val req = latestRequest
                    PlaybackDiagnostics.log(
                        "TvAppPlayer",
                        "DroppedFrames type=${req.itemType} id=${req.itemId} count=$droppedFrames in ${elapsedMs}ms"
                    )
                }
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                val req = latestRequest
                val sincePrep = if (prepareStartedWallMs > 0L) System.currentTimeMillis() - prepareStartedWallMs else -1L
                PlaybackDiagnostics.log(
                    "TvAppPlayer",
                    "AudioDecoderInit type=${req.itemType} id=${req.itemId} sincePrepMs=$sincePrep initDurMs=$initializationDurationMs decoder=$decoderName"
                )
            }

            override fun onAudioTrackInitialized(
                eventTime: AnalyticsListener.EventTime,
                audioTrackConfig: AudioSink.AudioTrackConfig
            ) {
                val req = latestRequest
                val sincePrep = if (prepareStartedWallMs > 0L) System.currentTimeMillis() - prepareStartedWallMs else -1L
                PlaybackDiagnostics.log(
                    "TvAppPlayer",
                    "AudioTrackInit type=${req.itemType} id=${req.itemId} sincePrepMs=$sincePrep enc=${audioTrackConfig.encoding} sr=${audioTrackConfig.sampleRate} chCfg=${audioTrackConfig.channelConfig} offload=${audioTrackConfig.offload} tunnel=${audioTrackConfig.tunneling} bufBytes=${audioTrackConfig.bufferSize}"
                )
            }

            override fun onAudioUnderrun(
                eventTime: AnalyticsListener.EventTime,
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long
            ) {
                val req = latestRequest
                PlaybackDiagnostics.log(
                    "TvAppPlayer",
                    "AudioUnderrun type=${req.itemType} id=${req.itemId} bufMs=$bufferSizeMs gapMs=$elapsedSinceLastFeedMs"
                )
            }

            override fun onBandwidthEstimate(
                eventTime: AnalyticsListener.EventTime,
                totalLoadTimeMs: Int,
                totalBytesLoaded: Long,
                bitrateEstimate: Long
            ) {
                lastBitrateEstimateBps = bitrateEstimate
                if (totalBytesLoaded > 0L) {
                    totalBytesLoadedSinceStart += totalBytesLoaded
                }
            }
        }

        exoPlayer.addListener(listener)
        exoPlayer.addAnalyticsListener(analyticsListener)
        onDispose {
            delayedRetryJob?.cancel()
            delayedRetryJob = null
            val req = latestRequest
            PlaybackDiagnostics.log(
                "TvAppPlayer",
                "SessionClose type=${req.itemType} id=${req.itemId} rebuffers=$totalRebufferCount rebufTotalMs=$totalRebufferMs softRec=$softRecoveryCount midLinkRec=$midStreamLinkRecoveryCount liveEndRec=$liveEndRecoveryCount"
            )
            persistProgressIfStarted()
            exoPlayer.removeAnalyticsListener(analyticsListener)
            exoPlayer.removeListener(listener)
            ActivePlayerRegistry.stopAndRelease(exoPlayer)
        }
    }

    // Track position, reconcile buffering state & run unified stall recovery every 1s
    LaunchedEffect(exoPlayer) {
        var lastSaveWallMs = System.currentTimeMillis()
        var lastSessionKey = latestRequest.sessionKey
        var progressWatermarkBufAheadMs = -1L
        var lastProgressBytesLoaded = 0L
        var lastDataArrivalWallMs = 0L
        while (true) {
            delay(1_000L)
            val req = latestRequest
            val now = System.currentTimeMillis()
            if (req.sessionKey != lastSessionKey) {
                lastSessionKey = req.sessionKey
                lastSaveWallMs = now
                progressWatermarkBufAheadMs = -1L
                lastProgressBytesLoaded = totalBytesLoadedSinceStart
                lastDataArrivalWallMs = 0L
            }
            if (pendingSeekTargetMs == null) {
                positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            }
            durationMs = exoPlayer.duration.takeIf { it > 0L } ?: req.expectedDurationMs.coerceAtLeast(0L)
            isCurrentStreamDynamic = exoPlayer.isCurrentMediaItemDynamic
            isSeekable = exoPlayer.isCurrentMediaItemSeekable || (!req.isLive && durationMs > 0L)
            if (latestPlaybackState is PlaybackState.Ready) {
                val st = exoPlayer.playbackState
                playerStateInt = st
                val bufAhead = (exoPlayer.bufferedPosition - exoPlayer.currentPosition).coerceAtLeast(0L)
                bufferedAheadDisplayMs = bufAhead
                if (exoPlayer.isPlaying) {
                    isBuffering = false
                    isRecoveringStream = false
                    bufferingStartedWallMs = 0L
                    bufferingStalledMs = 0L
                    continuousBufferingSinceWallMs = 0L
                    continuousBufferingMs = 0L
                    progressWatermarkBufAheadMs = -1L
                    lastProgressBytesLoaded = totalBytesLoadedSinceStart
                    lastDataArrivalWallMs = 0L
                    if (healthyPlaybackSinceWallMs == 0L) healthyPlaybackSinceWallMs = now
                    if (now - healthyPlaybackSinceWallMs >= PlaybackDiagnostics.HEALTHY_RESET_MS) {
                        softRecoveryCount = 0
                        liveWindowRecoveryCount = 0
                        liveEndRecoveryCount = 0
                        midStreamLinkRecoveryCount = 0
                    }
                } else if (!isPaused && pendingSeekTargetMs == null && (st == Player.STATE_BUFFERING || (!hasStartedPlayback && st == Player.STATE_IDLE))) {
                    isBuffering = true
                    healthyPlaybackSinceWallMs = 0L
                    if (bufferingStartedWallMs == 0L) {
                        bufferingStartedWallMs = now
                        progressWatermarkBufAheadMs = bufAhead
                        lastProgressBytesLoaded = totalBytesLoadedSinceStart
                    }
                    if (continuousBufferingSinceWallMs == 0L) continuousBufferingSinceWallMs = now
                    continuousBufferingMs = (now - continuousBufferingSinceWallMs).coerceAtLeast(0L)

                    // Detect cumulative buffer growth OR completed network chunks so slow-but-active
                    // VOD segment downloads are never aborted and restarted from byte 0.
                    val bytesNow = totalBytesLoadedSinceStart
                    val bufGrew = progressWatermarkBufAheadMs >= 0L && bufAhead >= progressWatermarkBufAheadMs + 50L
                    val bytesGrew = bytesNow > lastProgressBytesLoaded
                    if (bufGrew || bytesGrew) {
                        bufferingStartedWallMs = now
                        if (bufAhead > progressWatermarkBufAheadMs) progressWatermarkBufAheadMs = bufAhead
                        lastProgressBytesLoaded = bytesNow
                        lastDataArrivalWallMs = now
                    }
                    val isReceivingData = lastDataArrivalWallMs > 0L && (now - lastDataArrivalWallMs) < 12_000L
                    val stalledMs = (now - bufferingStartedWallMs).coerceAtLeast(0L)
                    bufferingStalledMs = stalledMs
                    if (continuousBufferingMs >= 4_000L && (continuousBufferingMs / 1_000L) % 4L == 0L) {
                        PlaybackDiagnostics.log(
                            "TvAppPlayer",
                            "BufferingHeartbeat type=${req.itemType} id=${req.itemId} stalledMs=$stalledMs contBufMs=$continuousBufferingMs recv=$isReceivingData state=${PlaybackDiagnostics.playerStateName(st)} posMs=${exoPlayer.currentPosition} bufAheadMs=$bufAhead loading=${exoPlayer.isLoading} playWhenReady=${exoPlayer.playWhenReady} kbps=${lastBitrateEstimateBps / 1000L}"
                        )
                    }
                    when (
                        PlaybackDiagnostics.decideStallAction(
                            isLive = req.isLive,
                            isDynamic = isCurrentStreamDynamic,
                            hasStarted = hasStartedPlayback,
                            stalledMs = stalledMs,
                            softRecoveryCount = softRecoveryCount,
                            attempt = latestAttempt,
                            maxAutoRetries = PlaybackState.MAX_AUTO_RETRIES,
                            midStreamLinkRecoveries = midStreamLinkRecoveryCount,
                            isReceivingData = isReceivingData
                        )
                    ) {
                        StallRecoveryAction.NONE -> Unit
                        StallRecoveryAction.SOFT_RESYNC -> {
                            softRecoveryCount++
                            isRecoveringStream = true
                            bufferingStartedWallMs = now
                            PlaybackDiagnostics.log(
                                "TvAppPlayer",
                                "StallRecovery=SOFT_RESYNC type=${req.itemType} id=${req.itemId} softRec=$softRecoveryCount posMs=${exoPlayer.currentPosition} bufAheadMs=$bufAhead dynamic=$isCurrentStreamDynamic"
                            )
                            if (req.isLive && isCurrentStreamDynamic) {
                                exoPlayer.seekToDefaultPosition()
                            } else {
                                exoPlayer.seekTo(exoPlayer.currentPosition.coerceAtLeast(0L))
                            }
                            exoPlayer.prepare()
                            exoPlayer.playWhenReady = true
                        }
                        StallRecoveryAction.RETRY_FRESH_LINK -> {
                            isRecoveringStream = true
                            bufferingStartedWallMs = 0L
                            val resumePos = if (!req.isLive && hasStartedPlayback) {
                                exoPlayer.currentPosition.takeIf { it > 0L }
                            } else null
                            if (hasStartedPlayback) midStreamLinkRecoveryCount++
                            val nextAttempt = if (hasStartedPlayback) 0 else latestAttempt + 1
                            PlaybackDiagnostics.log(
                                "TvAppPlayer",
                                "StallRecovery=RETRY_FRESH_LINK type=${req.itemType} id=${req.itemId} stalledMs=$stalledMs hasStarted=$hasStartedPlayback nextAttempt=$nextAttempt midLinkRec=$midStreamLinkRecoveryCount resumePosMs=$resumePos"
                            )
                            latestOnRetryFreshLink(nextAttempt, resumePos)
                        }
                        StallRecoveryAction.REPORT_ERROR -> {
                            isBuffering = false
                            isRecoveringStream = false
                            bufferingStartedWallMs = 0L
                            PlaybackDiagnostics.log(
                                "TvAppPlayer",
                                "StallRecovery=REPORT_ERROR type=${req.itemType} id=${req.itemId} stalledMs=$stalledMs softRec=$softRecoveryCount midLinkRec=$midStreamLinkRecoveryCount"
                            )
                            latestOnReportError(
                                if (req.isLive) {
                                    "Channel stream stalled and could not recover. Press Retry or try another channel."
                                } else {
                                    "Video stream stalled while buffering. Press Retry."
                                }
                            )
                        }
                    }
                } else {
                    isBuffering = false
                    bufferingStartedWallMs = 0L
                    bufferingStalledMs = 0L
                    continuousBufferingSinceWallMs = 0L
                    continuousBufferingMs = 0L
                    progressWatermarkBufAheadMs = -1L
                    lastProgressBytesLoaded = totalBytesLoadedSinceStart
                    lastDataArrivalWallMs = 0L
                    healthyPlaybackSinceWallMs = 0L
                }
            }
            if (!req.isLive && latestHasStarted && !isPaused && positionMs > 0L && now - lastSaveWallMs >= 10_000L) {
                latestOnSaveProgress(req, positionMs, durationMs)
                lastSaveWallMs = now
            }
        }
    }

    // Auto-hide OSD only when in TopOsd mode, playing, not scrubbing, and not navigating OSD buttons
    LaunchedEffect(uiMode, isPaused, pendingSeekTargetMs, scrubNoticeText, osdButtonsHaveFocus) {
        if (uiMode is PlayerUiMode.TopOsd && !isPaused && pendingSeekTargetMs == null && scrubNoticeText == null && !osdButtonsHaveFocus) {
            delay(5_000L)
            if (uiMode is PlayerUiMode.TopOsd && !osdButtonsHaveFocus) {
                uiMode = PlayerUiMode.Hidden
            }
        }
    }

    val showOsd = uiMode !is PlayerUiMode.Hidden && uiMode !is PlayerUiMode.ErrorDialog

    LaunchedEffect(pendingFocusOsdButtons, showOsd) {
        if (pendingFocusOsdButtons && showOsd) {
            delay(40L)
            runCatching { osdPrimaryFocusRequester.requestFocus() }
            pendingFocusOsdButtons = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocusRequester)
            .focusable()
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                val code = keyEvent.nativeKeyEvent.keyCode

                // Global Back/Escape/B inside player
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE || code == KeyEvent.KEYCODE_BUTTON_B) {
                    if (keyEvent.nativeKeyEvent.repeatCount == 0) {
                        if (uiMode is PlayerUiMode.PinnedDrawer || uiMode is PlayerUiMode.AudioSync) {
                            uiMode = PlayerUiMode.TopOsd
                        } else {
                            latestOnClose()
                        }
                    }
                    return@onPreviewKeyEvent true
                }

                // Error dialog, Pinned drawer & Audio Sync bar: let D-pad navigate buttons/cards freely!
                if (uiMode is PlayerUiMode.ErrorDialog || uiMode is PlayerUiMode.PinnedDrawer || uiMode is PlayerUiMode.AudioSync) {
                    return@onPreviewKeyEvent false
                }

                when (code) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        exoPlayer.playWhenReady = !exoPlayer.playWhenReady
                        uiMode = PlayerUiMode.TopOsd
                        true
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY -> {
                        exoPlayer.playWhenReady = true
                        uiMode = PlayerUiMode.TopOsd
                        true
                    }
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        exoPlayer.playWhenReady = false
                        uiMode = PlayerUiMode.TopOsd
                        true
                    }
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        queueScrub(+1, keyEvent.nativeKeyEvent.repeatCount)
                        true
                    }
                    KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        queueScrub(-1, keyEvent.nativeKeyEvent.repeatCount)
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (uiMode is PlayerUiMode.Hidden || !osdButtonsHaveFocus) {
                            queueScrub(-1, keyEvent.nativeKeyEvent.repeatCount)
                            true
                        } else false
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (uiMode is PlayerUiMode.Hidden || !osdButtonsHaveFocus) {
                            queueScrub(+1, keyEvent.nativeKeyEvent.repeatCount)
                            true
                        } else false
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        when {
                            pendingSeekTargetMs != null -> {
                                commitPendingSeekNow()
                                true
                            }
                            uiMode is PlayerUiMode.Hidden -> {
                                uiMode = PlayerUiMode.TopOsd
                                true
                            }
                            uiMode is PlayerUiMode.TopOsd && !osdButtonsHaveFocus && isFiniteRecorded -> {
                                exoPlayer.playWhenReady = !exoPlayer.playWhenReady
                                true
                            }
                            uiMode is PlayerUiMode.TopOsd && !osdButtonsHaveFocus && !isFiniteRecorded -> {
                                pendingFocusOsdButtons = true
                                true
                            }
                            else -> false
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (request.isLive && !osdButtonsHaveFocus) {
                            onZapChannel(-1)
                            uiMode = PlayerUiMode.TopOsd
                            true
                        } else if (!request.isLive && !osdButtonsHaveFocus) {
                            uiMode = PlayerUiMode.TopOsd
                            pendingFocusOsdButtons = true
                            true
                        } else false
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        when {
                            osdButtonsHaveFocus -> {
                                runCatching { rootFocusRequester.requestFocus() }
                                true
                            }
                            request.isLive -> {
                                onZapChannel(+1)
                                uiMode = PlayerUiMode.TopOsd
                                true
                            }
                            else -> false
                        }
                    }
                    else -> false
                }
            }
    ) {
        if (!isDemo) {
            // Keep PlayerView mounted across channel zaps & retries to prevent SurfaceView flicker
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        isFocusable = false
                        isFocusableInTouchMode = false
                        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        keepScreenOn = keepScreenAwake
                        player = exoPlayer
                        resizeMode = resizeModes[resizeModeIndex].first
                    }
                },
                update = { view ->
                    view.keepScreenOn = keepScreenAwake
                    view.resizeMode = resizeModes[resizeModeIndex].first
                },
                onRelease = { view ->
                    view.keepScreenOn = false
                    view.player = null
                },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(listOf(Color(0xFF162744), Color(0xFF070A10)))
                    ),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Demo Player • ${request.title}",
                        color = TvColors.TextPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Connect your StbEmu credentials in Settings for live playback.",
                        color = TvColors.TextSecondary,
                        fontSize = 13.sp
                    )
                }
            }
        }

        val showSpinner = isResolving ||
            (!isDemo && errorText == null && !isPaused && (
                (isBuffering && !hasStartedPlayback) ||
                    playerStateInt == Player.STATE_BUFFERING ||
                    isRecoveringStream
                ))
        if (showSpinner) {
            val bitrateKbps = (lastBitrateEstimateBps / 1000L).coerceAtLeast(0L)
            val effectiveWaitMs = maxOf(bufferingStalledMs, continuousBufferingMs)
            val statusLabel = PlaybackDiagnostics.bufferingStatusLabel(
                isResolving = isResolving,
                attempt = playbackState.activeAttempt,
                hasStarted = hasStartedPlayback,
                stalledMs = effectiveWaitMs,
                isRecovering = isRecoveringStream,
                bitrateKbps = bitrateKbps
            )
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(
                    color = TvColors.Accent,
                    modifier = Modifier.size(40.dp)
                )
                Text(
                    text = statusLabel,
                    color = TvColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                if (hasStartedPlayback && !isResolving && effectiveWaitMs >= 5_000L) {
                    val speedText = PlaybackDiagnostics.formatBandwidth(bitrateKbps)
                    val bufSec = String.format(java.util.Locale.US, "%.1fs", bufferedAheadDisplayMs / 1000.0)
                    val detail = if (speedText.isNotEmpty()) {
                        "Speed: $speedText  •  Buffered: $bufSec"
                    } else {
                        "Buffered: $bufSec"
                    }
                    Text(
                        text = detail,
                        color = TvColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
            }
        } else if (errorText != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(14.dp))
                    .background(TvColors.Surface.copy(alpha = 0.94f))
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Unable to Play", color = TvColors.TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(errorText, color = TvColors.LiveRed, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvPrimaryButton(
                        text = "Retry",
                        modifier = Modifier.focusRequester(errorRetryFocusRequester),
                        onClick = {
                            useMinimalHeadersRef.set(false)
                            isBuffering = true
                            latestOnRetryFreshLink(0, null)
                        }
                    )
                    TvSecondaryButton(text = "Back", onClick = latestOnClose)
                }
            }
        }

        AnimatedVisibility(
            visible = showOsd,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.78f),
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.88f)
                            )
                        )
                    )
                    .padding(horizontal = 32.dp, vertical = 24.dp)
            ) {
                // Top OSD: Title + Controls
                Row(
                    modifier = Modifier.fillMaxWidth().align(Alignment.TopStart),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (request.isLive && !isFiniteRecorded) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(TvColors.LiveRed)
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Box(Modifier.size(6.dp).clip(CircleShape).background(Color.White))
                                    Text("LIVE", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            } else if (request.isLive && isFiniteRecorded) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(TvColors.Accent)
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text("REPLAY", color = TvColors.Background, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            Text(request.title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        }
                        if (request.subtitle.isNotBlank()) {
                            Text(request.subtitle, color = TvColors.TextSecondary, fontSize = 14.sp)
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.onFocusChanged { osdButtonsHaveFocus = it.hasFocus }
                    ) {
                        if (isFiniteRecorded) {
                            TvPrimaryButton(
                                text = if (isPaused) "Play" else "Pause",
                                icon = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                modifier = Modifier.focusRequester(osdPrimaryFocusRequester),
                                onClick = { exoPlayer.playWhenReady = isPaused }
                            )
                        }
                        TvSecondaryButton(
                            text = if (isPinned) "Pinned" else "Pin",
                            icon = Icons.Rounded.PushPin,
                            iconTint = if (isPinned) TvColors.PinGold else null,
                            modifier = if (!isFiniteRecorded) Modifier.focusRequester(osdPrimaryFocusRequester) else Modifier,
                            onClick = onTogglePin
                        )
                        TvSecondaryButton(
                            text = "Sync: ${AudioSyncOffset.formatShort(audioSyncOffsetMs)}",
                            onClick = {
                                uiMode = if (uiMode is PlayerUiMode.AudioSync) {
                                    PlayerUiMode.TopOsd
                                } else {
                                    PlayerUiMode.AudioSync
                                }
                            }
                        )
                        TvSecondaryButton(
                            text = "Aspect: ${resizeModes[resizeModeIndex].second}",
                            onClick = { resizeModeIndex = (resizeModeIndex + 1) % resizeModes.size }
                        )
                        if (request.isLive && pinnedChannels.isNotEmpty()) {
                            TvSecondaryButton(
                                text = "Pinned Drawer",
                                onClick = {
                                    uiMode = if (uiMode is PlayerUiMode.PinnedDrawer) {
                                        PlayerUiMode.TopOsd
                                    } else {
                                        PlayerUiMode.PinnedDrawer
                                    }
                                }
                            )
                        }
                        TvSecondaryButton(text = "Exit", onClick = latestOnClose)
                    }
                }

                // Bottom OSD: Scrub preview pill + Progress + Quick Pinned Channels Drawer
                Column(
                    modifier = Modifier.fillMaxWidth().align(Alignment.BottomStart),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (uiMode is PlayerUiMode.AudioSync) {
                        Column(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .clip(RoundedCornerShape(12.dp))
                                .background(TvColors.Surface.copy(alpha = 0.94f))
                                .padding(horizontal = 18.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Audio Sync: ${AudioSyncOffset.formatDescription(audioSyncOffsetMs)}",
                                color = TvColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "If lips move before sound, tap Earlier (-50ms). Saved automatically for this TV.",
                                color = TvColors.TextSecondary,
                                fontSize = 11.5.sp
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TvPrimaryButton(
                                    text = "Earlier (-50ms)",
                                    modifier = Modifier.focusRequester(audioSyncEarlierRequester),
                                    onClick = {
                                        audioSyncOffsetMs = audioSyncStore.setOffsetMs(audioSyncOffsetMs - AudioSyncOffset.STEP_MS)
                                        PlaybackDiagnostics.log("TvAppPlayer", "AudioSync updated offsetMs=$audioSyncOffsetMs")
                                    }
                                )
                                TvSecondaryButton(
                                    text = "Reset (0ms)",
                                    onClick = {
                                        audioSyncOffsetMs = audioSyncStore.setOffsetMs(0)
                                        PlaybackDiagnostics.log("TvAppPlayer", "AudioSync updated offsetMs=$audioSyncOffsetMs")
                                    }
                                )
                                TvSecondaryButton(
                                    text = "Later (+50ms)",
                                    onClick = {
                                        audioSyncOffsetMs = audioSyncStore.setOffsetMs(audioSyncOffsetMs + AudioSyncOffset.STEP_MS)
                                        PlaybackDiagnostics.log("TvAppPlayer", "AudioSync updated offsetMs=$audioSyncOffsetMs")
                                    }
                                )
                                TvSecondaryButton(
                                    text = "Done",
                                    onClick = { uiMode = PlayerUiMode.TopOsd }
                                )
                            }
                        }
                    }

                    if (uiMode is PlayerUiMode.PinnedDrawer && pinnedChannels.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "Quick Switch — Pinned Channels",
                                color = TvColors.PinGold,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(pinnedChannels, key = { it.entityId }) { pin ->
                                    val isFirst = pin === pinnedChannels.firstOrNull()
                                    Surface(
                                        onClick = {
                                            uiMode = PlayerUiMode.TopOsd
                                            onSwitchPinnedChannel(pin)
                                        },
                                        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
                                        colors = ClickableSurfaceDefaults.colors(
                                            containerColor = TvColors.Surface.copy(alpha = 0.92f),
                                            focusedContainerColor = Color.White,
                                            focusedContentColor = TvColors.Background
                                        ),
                                        border = ClickableSurfaceDefaults.border(
                                            border = Border(BorderStroke(1.dp, TvColors.Border)),
                                            focusedBorder = Border(BorderStroke(2.5.dp, TvColors.Accent))
                                        ),
                                        modifier = if (isFirst) Modifier.focusRequester(pinnedDrawerFirstRequester) else Modifier
                                    ) {
                                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                                            Text(pin.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                            Text(pin.subtitle.ifBlank { "Live" }, fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val displayPosMs = pendingSeekTargetMs ?: positionMs
                    val pillText = when {
                        pendingSeekTargetMs != null && scrubDeltaAccumMs != 0L -> {
                            val sign = if (scrubDeltaAccumMs > 0) "⏩ +" else "⏪ -"
                            val stepBadge = ScrubAccelerator.formatStepBadge(scrubState.lastStepMs)
                            val suffix = if (stepBadge != null) "  •  $stepBadge" else ""
                            "$sign${formatTime(abs(scrubDeltaAccumMs))}  →  ${formatTime(displayPosMs)}$suffix"
                        }
                        scrubNoticeText != null -> scrubNoticeText
                        else -> null
                    }
                    if (pillText != null) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White)
                                .padding(horizontal = 14.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = pillText,
                                color = TvColors.Background,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    if (isFiniteRecorded || (isSeekable && durationMs > 5_000L)) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val progressFraction = if (durationMs > 0L) {
                                (displayPosMs.toFloat() / durationMs).coerceIn(0f, 1f)
                            } else 0f
                            LinearProgressIndicator(
                                progress = { progressFraction },
                                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                                color = if (pendingSeekTargetMs != null) Color.White else TvColors.Accent,
                                trackColor = TvColors.Border
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(formatTime(displayPosMs), color = TvColors.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    if (request.isLive && !isFiniteRecorded) {
                                        "LEFT/RIGHT: Rewind/FF  •  UP/DOWN: Zap  •  BACK: Exit"
                                    } else {
                                        "LEFT/RIGHT: Scrub  •  UP: Controls  •  OK: Play/Pause  •  BACK: Exit"
                                    },
                                    color = TvColors.TextMuted,
                                    fontSize = 11.sp
                                )
                                Text(
                                    if (durationMs > 0L) formatTime(durationMs) else "--:--",
                                    color = TvColors.TextSecondary,
                                    fontSize = 12.5.sp
                                )
                            }
                        }
                    } else {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "UP/DOWN: Zap channel   •   OK: Controls   •   BACK: Exit",
                            color = TvColors.TextMuted,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }
    }
}

private fun formatTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
