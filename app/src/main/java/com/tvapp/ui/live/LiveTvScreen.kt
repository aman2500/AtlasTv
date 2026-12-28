package com.tvapp.ui.live

import android.util.Log
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import com.tvapp.ui.components.SectionQuickSearchControls
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.LocalContentColor as TvLocalContentColor
import androidx.tv.material3.Surface
import coil.compose.AsyncImage
import com.tvapp.ui.components.TvPrimaryButton
import com.tvapp.ui.components.TvSecondaryButton
import com.tvapp.data.local.CategoryEntity
import com.tvapp.data.local.CategoryType
import com.tvapp.data.local.ChannelEntity
import com.tvapp.data.local.EpgProgramEntity
import com.tvapp.data.local.PinEntityType
import com.tvapp.domain.ChannelSortMode
import com.tvapp.domain.RecencySorter
import com.tvapp.ui.components.PinTarget
import com.tvapp.ui.player.ActivePlayerRegistry
import com.tvapp.ui.player.PlaybackDiagnostics
import com.tvapp.ui.player.PlayerFactory
import com.tvapp.ui.player.SafeRenderersFactory
import com.tvapp.ui.theme.TvColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Modernized 3-column Live TV screen inspired by the user's preferred dense row layout:
 * - Left: Compact Groups list (pinned + recent at top)
 * - Center: Ultra-dense 12–14-row channel list, automatically sorted by Most Recently Watched
 * - Right: Live Channel Preview Window + EPG Schedule (gracefully handles missing EPG)
 */
@OptIn(UnstableApi::class, ExperimentalComposeUiApi::class)
@Composable
fun LiveTvScreen(
    categories: List<CategoryEntity>,
    selectedCategoryId: String?,
    channels: List<ChannelEntity>,
    channelsByGenre: Map<String, List<ChannelEntity>>,
    epgByChannel: Map<String, List<EpgProgramEntity>>,
    recentChannelTimestamps: Map<String, Long>,
    recentCategoryTimestamps: Map<String, Long> = emptyMap(),
    pinnedKeys: Set<String>,
    httpClient: OkHttpClient,
    streamHeadersProvider: () -> Map<String, String>,
    isPreviewEnabled: Boolean,
    isDemoMode: Boolean,
    quickSearchQuery: String,
    onQuickSearchQueryChange: (String) -> Unit,
    onOpenQuickSearch: () -> Unit,
    restoreFocusTick: Int,
    contentFocusRequester: FocusRequester,
    sidebarSelectedFocusRequester: FocusRequester = remember { FocusRequester() },
    onFocusChannel: (ChannelEntity) -> Unit,
    onResolvePreviewUrl: suspend (ChannelEntity) -> String?,
    onSelectCategory: (String?) -> Unit,
    onPlayChannel: (ChannelEntity) -> Unit,
    onRequestPinMenu: (PinTarget) -> Unit
) {
    var sortMode by remember { mutableStateOf(ChannelSortMode.RECENT) }
    var showGuideGrid by remember { mutableStateOf(false) }
    var lastPinOrigin by remember { mutableStateOf("ROW") }
    val focusedRowRequester = remember { FocusRequester() }
    val previewPinRequester = remember { FocusRequester() }
    val previewPlayRequester = remember { FocusRequester() }
    val selectedGroupRequester = remember { FocusRequester() }
    var focusedRowMounted by remember { mutableStateOf(false) }
    var selectedGroupMounted by remember { mutableStateOf(false) }

    BackHandler(enabled = showGuideGrid) { showGuideGrid = false }

    val pinnedChannelIds = remember(pinnedKeys) {
        pinnedKeys.filter { it.startsWith("${PinEntityType.CHANNEL}:") }.map { it.substringAfter(':') }.toSet()
    }
    val pinnedCategoryIds = remember(pinnedKeys) {
        pinnedKeys.filter { it.startsWith("${PinEntityType.CATEGORY}:") }.map { it.substringAfter(':') }.toSet()
    }
    val categoryTitleById = remember(categories) {
        categories.associate { it.id to it.cleanTitle }
    }

    val sortedCategories = remember(categories, recentCategoryTimestamps, pinnedCategoryIds) {
        RecencySorter.sortCategories(categories, recentCategoryTimestamps, pinnedCategoryIds)
    }

    val filteredChannels by produceState(
        initialValue = if (selectedCategoryId == null || quickSearchQuery.isNotBlank()) emptyList() else channelsByGenre[selectedCategoryId].orEmpty(),
        channels,
        channelsByGenre,
        selectedCategoryId,
        quickSearchQuery,
        sortMode,
        recentChannelTimestamps,
        pinnedChannelIds
    ) {
        value = withContext(Dispatchers.Default) {
            val trimmed = quickSearchQuery.trim()
            val base = if (trimmed.isNotBlank()) {
                channels.filter {
                    it.cleanName.contains(trimmed, ignoreCase = true) ||
                        it.name.contains(trimmed, ignoreCase = true) ||
                        it.number.toString().contains(trimmed)
                }
            } else if (selectedCategoryId == null) {
                channels
            } else {
                channelsByGenre[selectedCategoryId].orEmpty()
            }
            RecencySorter.sortChannels(base, recentChannelTimestamps, pinnedChannelIds, sortMode)
        }
    }

    var focusedChannelId by remember(selectedCategoryId, quickSearchQuery) { mutableStateOf<String?>(null) }
    var previewingChannelId by remember(selectedCategoryId, quickSearchQuery) { mutableStateOf<String?>(null) }
    val previewChannel = filteredChannels.firstOrNull { it.id == focusedChannelId } ?: filteredChannels.firstOrNull()
    val nowSec = System.currentTimeMillis() / 1000L

    LaunchedEffect(isPreviewEnabled) {
        if (!isPreviewEnabled) previewingChannelId = null
    }

    LaunchedEffect(restoreFocusTick) {
        if (restoreFocusTick > 0) {
            delay(40L)
            val target = if (lastPinOrigin == "PREVIEW") previewPinRequester else focusedRowRequester
            runCatching { target.requestFocus() }
                .onFailure { runCatching { contentFocusRequester.requestFocus() } }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Unified Top Bar: Left = Title + Count + Quick Search | Right = Sort + Guide toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Live TV", color = TvColors.TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text("${filteredChannels.size} ch", color = TvColors.TextMuted, fontSize = 11.sp)
                SectionQuickSearchControls(
                    sectionName = "Live TV",
                    activeQuery = quickSearchQuery,
                    onOpenSearch = onOpenQuickSearch,
                    onVoiceQuery = onQuickSearchQueryChange,
                    onClearQuery = { onQuickSearchQueryChange("") },
                    leftFocusRequester = sidebarSelectedFocusRequester
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                ChannelSortMode.entries.forEach { mode ->
                    val selected = sortMode == mode
                    Surface(
                        onClick = { sortMode = mode },
                        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
                        colors = ClickableSurfaceDefaults.colors(
                            containerColor = if (selected) TvColors.Accent else TvColors.Surface,
                            contentColor = if (selected) TvColors.Background else TvColors.TextPrimary,
                            focusedContainerColor = Color.White,
                            focusedContentColor = TvColors.Background
                        ),
                        border = ClickableSurfaceDefaults.border(
                            border = Border(BorderStroke(1.dp, if (selected) TvColors.Accent else TvColors.Border)),
                            focusedBorder = Border(BorderStroke(2.dp, TvColors.Accent))
                        )
                    ) {
                        Text(
                            text = mode.label,
                            color = TvLocalContentColor.current,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                }
                TvSecondaryButton(
                    text = if (showGuideGrid) "Rows" else "Guide",
                    onClick = { showGuideGrid = !showGuideGrid }
                )
            }
        }

        // 3-Column Master-Detail: Groups | Channel List | Right Preview (or Guide Grid)
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Column 1: Compact Groups list
            Column(
                modifier = Modifier
                    .width(168.dp)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "Groups",
                    color = TvColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    item {
                        val isAllSel = selectedCategoryId == null
                        if (isAllSel) {
                            DisposableEffect(Unit) {
                                selectedGroupMounted = true
                                onDispose { selectedGroupMounted = false }
                            }
                        }
                        CategoryRowItem(
                            label = "All (${channels.size})",
                            isSelected = isAllSel,
                            isPinned = false,
                            leftFocusRequester = sidebarSelectedFocusRequester,
                            rightFocusRequester = if (!showGuideGrid && focusedRowMounted) focusedRowRequester else null,
                            modifier = if (isAllSel) Modifier.focusRequester(selectedGroupRequester) else Modifier,
                            onClick = { onSelectCategory(null) },
                            onLongClick = {}
                        )
                    }
                    items(sortedCategories, key = { it.id }) { cat ->
                        val pinned = cat.id in pinnedCategoryIds
                        val isSel = selectedCategoryId == cat.id
                        if (isSel) {
                            DisposableEffect(cat.id) {
                                selectedGroupMounted = true
                                onDispose { selectedGroupMounted = false }
                            }
                        }
                        CategoryRowItem(
                            label = cat.cleanTitle,
                            isSelected = isSel,
                            isPinned = pinned,
                            leftFocusRequester = sidebarSelectedFocusRequester,
                            rightFocusRequester = if (!showGuideGrid && focusedRowMounted) focusedRowRequester else null,
                            modifier = if (isSel) Modifier.focusRequester(selectedGroupRequester) else Modifier,
                            onClick = { onSelectCategory(cat.id) },
                            onLongClick = {
                                onRequestPinMenu(
                                    PinTarget(
                                        entityType = PinEntityType.CATEGORY,
                                        entityId = cat.id,
                                        title = cat.cleanTitle,
                                        subtitle = "Live TV Group",
                                        extraCategoryType = CategoryType.LIVE,
                                        isCurrentlyPinned = pinned
                                    )
                                )
                            }
                        )
                    }
                }
            }

            // Column 2 & 3: Dense list + Right preview OR EPG Guide grid
            if (!showGuideGrid) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Dense 12–14-row channel list
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        contentPadding = PaddingValues(bottom = 16.dp),
                        modifier = Modifier
                            .weight(0.54f)
                            .fillMaxHeight()
                    ) {
                        items(filteredChannels, key = { it.id }) { ch ->
                            val pinned = ch.id in pinnedChannelIds
                            val isRecent = (recentChannelTimestamps[ch.id] ?: 0L) > 0L
                            val isFocused = ch.id == previewChannel?.id
                            val isPreviewing = previewingChannelId == ch.id
                            var rowHasFocus by remember { mutableStateOf(false) }
                            if (isFocused) {
                                DisposableEffect(ch.id) {
                                    focusedRowMounted = true
                                    onDispose { focusedRowMounted = false }
                                }
                            }
                            Surface(
                                onClick = {
                                    if (!isDemoMode && isPreviewEnabled && previewingChannelId != ch.id) {
                                        focusedChannelId = ch.id
                                        previewingChannelId = ch.id
                                    } else {
                                        onPlayChannel(ch)
                                    }
                                },
                                onLongClick = {
                                    lastPinOrigin = "ROW"
                                    onRequestPinMenu(
                                        PinTarget(
                                            entityType = PinEntityType.CHANNEL,
                                            entityId = ch.id,
                                            title = ch.cleanName,
                                            subtitle = epgByChannel[ch.id]?.firstOrNull()?.title.orEmpty(),
                                            imageUrl = ch.logoUrl,
                                            cmd = ch.cmd,
                                            isCurrentlyPinned = pinned
                                        )
                                    )
                                },
                                shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(6.dp)),
                                colors = ClickableSurfaceDefaults.colors(
                                    containerColor = if (isFocused) TvColors.SurfaceElevated else TvColors.Surface,
                                    contentColor = TvColors.TextPrimary,
                                    focusedContainerColor = Color.White,
                                    focusedContentColor = TvColors.Background
                                ),
                                border = ClickableSurfaceDefaults.border(
                                    border = Border(BorderStroke(1.dp, if (isFocused) TvColors.Accent.copy(alpha = 0.6f) else TvColors.Border.copy(alpha = 0.5f))),
                                    focusedBorder = Border(BorderStroke(2.5.dp, TvColors.Accent))
                                ),
                                scale = ClickableSurfaceDefaults.scale(focusedScale = 1.015f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(36.dp)
                                    .then(if (isFocused) Modifier.focusRequester(focusedRowRequester) else Modifier)
                                    .focusProperties {
                                        left = if (selectedGroupMounted) selectedGroupRequester else FocusRequester.Default
                                        right = if (previewChannel != null) previewPlayRequester else FocusRequester.Default
                                    }
                                    .onFocusChanged {
                                        rowHasFocus = it.isFocused || it.hasFocus
                                        if (rowHasFocus) {
                                            if (focusedChannelId != ch.id) {
                                                focusedChannelId = ch.id
                                                if (previewingChannelId != ch.id) {
                                                    previewingChannelId = null
                                                }
                                            }
                                        }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = ch.number.toString(),
                                        color = if (rowHasFocus) Color(0xFF334155) else TvColors.TextMuted,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.width(34.dp)
                                    )
                                    Box(Modifier.size(5.dp).clip(CircleShape).background(if (rowHasFocus) TvColors.LiveBadge else TvColors.LiveRed))
                                    Text(
                                        text = ch.cleanName,
                                        color = if (rowHasFocus) TvColors.Background else TvColors.TextPrimary,
                                        fontSize = 13.5.sp,
                                        fontWeight = if (rowHasFocus || isFocused) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (isPreviewing) {
                                        Text("Preview", color = if (rowHasFocus) Color(0xFF0369A1) else TvColors.Accent, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                                    } else if (isRecent) {
                                        Text("Recent", color = if (rowHasFocus) Color(0xFF0369A1) else TvColors.Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                    if (pinned) {
                                        Icon(Icons.Rounded.PushPin, contentDescription = null, tint = if (rowHasFocus) TvColors.Background else TvColors.PinGold, modifier = Modifier.size(11.dp))
                                    }
                                }
                            }
                        }
                    }

                    // Right-side Live Channel Preview & EPG Schedule Inspector
                    ChannelPreviewInspector(
                        channel = previewChannel,
                        groupTitle = previewChannel?.let { categoryTitleById[it.genreId].orEmpty() }.orEmpty(),
                        programs = previewChannel?.let { epgByChannel[it.id].orEmpty() }.orEmpty(),
                        nowSec = nowSec,
                        isPinned = previewChannel != null && previewChannel.id in pinnedChannelIds,
                        httpClient = httpClient,
                        streamHeadersProvider = streamHeadersProvider,
                        isPreviewEnabled = isPreviewEnabled,
                        shouldPlayPreview = previewChannel != null && previewingChannelId == previewChannel.id,
                        isDemoMode = isDemoMode,
                        onFocusChannel = onFocusChannel,
                        onResolvePreviewUrl = onResolvePreviewUrl,
                        onPlay = { previewChannel?.let(onPlayChannel) },
                        playButtonFocusRequester = previewPlayRequester,
                        pinButtonFocusRequester = previewPinRequester,
                        leftFocusRequester = if (focusedRowMounted) focusedRowRequester else null,
                        onPin = {
                            previewChannel?.let { ch ->
                                lastPinOrigin = "PREVIEW"
                                onRequestPinMenu(
                                    PinTarget(
                                        entityType = PinEntityType.CHANNEL,
                                        entityId = ch.id,
                                        title = ch.cleanName,
                                        subtitle = epgByChannel[ch.id]?.firstOrNull()?.title.orEmpty(),
                                        imageUrl = ch.logoUrl,
                                        cmd = ch.cmd,
                                        isCurrentlyPinned = ch.id in pinnedChannelIds
                                    )
                                )
                            }
                        },
                        modifier = Modifier
                            .weight(0.46f)
                            .fillMaxHeight()
                    )
                }
            } else {
                // EPG Timeline Grid view
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    items(filteredChannels, key = { "grid_${it.id}" }) { ch ->
                        val programs = epgByChannel[ch.id].orEmpty()
                        val nowProg = programs.firstOrNull { it.startEpoch <= nowSec && it.endEpoch >= nowSec } ?: programs.firstOrNull()
                        val nextProg = programs.drop(1).firstOrNull()
                        Surface(
                            onClick = { onPlayChannel(ch) },
                            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
                            colors = ClickableSurfaceDefaults.colors(containerColor = TvColors.Surface, focusedContainerColor = TvColors.SurfaceFocused),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusProperties {
                                    left = if (selectedGroupMounted) selectedGroupRequester else FocusRequester.Default
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("${ch.number}  ${ch.cleanName}", color = TvColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.width(175.dp))
                                EpgSlotChip(nowProg?.title ?: "Live stream", "NOW", true, Modifier.weight(1.2f))
                                EpgSlotChip(nextProg?.title ?: "No EPG details", "NEXT", false, Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class, ExperimentalComposeUiApi::class)
@Composable
fun ChannelPreviewInspector(
    channel: ChannelEntity?,
    groupTitle: String = "",
    programs: List<EpgProgramEntity>,
    nowSec: Long,
    isPinned: Boolean,
    httpClient: OkHttpClient,
    streamHeadersProvider: () -> Map<String, String>,
    isPreviewEnabled: Boolean,
    shouldPlayPreview: Boolean = false,
    isDemoMode: Boolean,
    onFocusChannel: (ChannelEntity) -> Unit,
    onResolvePreviewUrl: suspend (ChannelEntity) -> String?,
    onPlay: () -> Unit,
    onPin: () -> Unit,
    playButtonFocusRequester: FocusRequester = remember { FocusRequester() },
    pinButtonFocusRequester: FocusRequester = remember { FocusRequester() },
    leftFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var isMuted by remember { mutableStateOf(false) }
    var isVideoReady by remember { mutableStateOf(false) }
    var isLoadingPreview by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf(false) }
    val timeFormatter = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    var exoPlayer by remember { mutableStateOf<ExoPlayer?>(null) }
    var activePreviewUrl by remember { mutableStateOf<String?>(null) }
    var activePreviewChannelId by remember { mutableStateOf<String?>(null) }
    var previewStartWallMs by remember { mutableLongStateOf(0L) }
    val latestCanRunPreview by rememberUpdatedState(isPreviewEnabled && shouldPlayPreview)
    var isLifecycleResumed by remember { mutableStateOf(true) }
    var isDisposed by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current

    val playerListener = remember {
        object : Player.Listener {
            override fun onRenderedFirstFrame() {
                isVideoReady = true
                isLoadingPreview = false
                previewError = false
                val p = exoPlayer
                val chId = activePreviewChannelId
                val url = activePreviewUrl
                val elapsed = if (previewStartWallMs > 0L) System.currentTimeMillis() - previewStartWallMs else -1L
                previewStartWallMs = 0L
                PlaybackDiagnostics.log("TvAppPreview", "FirstFrame chId=$chId ttffMs=$elapsed")
                if (p != null && chId != null && url != null && ActivePlayerRegistry.isPreview(p)) {
                    ActivePlayerRegistry.updatePreviewMeta(p, chId, url, isReady = true)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val chId = activePreviewChannelId
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        if (!isVideoReady) isLoadingPreview = true
                        PlaybackDiagnostics.log("TvAppPreview", "State=BUFFERING chId=$chId ready=$isVideoReady")
                    }
                    Player.STATE_READY -> {
                        isLoadingPreview = false
                        val p = exoPlayer
                        val url = activePreviewUrl
                        if (isVideoReady && p != null && chId != null && url != null && ActivePlayerRegistry.isPreview(p)) {
                            ActivePlayerRegistry.updatePreviewMeta(p, chId, url, isReady = true)
                        }
                    }
                    Player.STATE_ENDED -> {
                        PlaybackDiagnostics.log("TvAppPreview", "State=ENDED chId=$chId — stopping preview")
                        isLoadingPreview = false
                        isVideoReady = false
                        previewError = true
                        exoPlayer?.let { ActivePlayerRegistry.clearPreviewMeta(it) }
                    }
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val chId = activePreviewChannelId
                val httpStatus = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                Log.w(
                    "TvAppPreview",
                    "PlayerError chId=$chId code=${error.errorCodeName} http=$httpStatus cause=${error.cause?.javaClass?.simpleName}:${error.cause?.message}"
                )
                isLoadingPreview = false
                isVideoReady = false
                previewError = true
                previewStartWallMs = 0L
                exoPlayer?.let { ActivePlayerRegistry.clearPreviewMeta(it) }
            }
        }
    }

    fun releasePreviewPlayer() {
        val p = exoPlayer
        exoPlayer = null
        activePreviewUrl = null
        activePreviewChannelId = null
        if (p != null) {
            runCatching { p.removeListener(playerListener) }
            if (ActivePlayerRegistry.isPreview(p)) {
                ActivePlayerRegistry.stopAndRelease(p)
            }
        }
        isVideoReady = false
        isLoadingPreview = false
    }

    DisposableEffect(Unit) {
        onDispose {
            isDisposed = true
            releasePreviewPlayer()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isLifecycleResumed = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    isLifecycleResumed = false
                    releasePreviewPlayer()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(isMuted, exoPlayer) {
        val p = exoPlayer
        if (p != null && ActivePlayerRegistry.isPreview(p)) {
            runCatching { p.volume = if (isMuted) 0f else 1f }
        }
    }

    LaunchedEffect(channel?.id) {
        if (channel != null) {
            onFocusChannel(channel)
        }
    }

    // 10s preview startup watchdog so a hung preview never spins forever
    LaunchedEffect(activePreviewChannelId, isVideoReady, isLoadingPreview) {
        val chId = activePreviewChannelId
        if (chId != null && isLoadingPreview && !isVideoReady) {
            delay(10_000L)
            if (activePreviewChannelId == chId && !isVideoReady && isLoadingPreview) {
                PlaybackDiagnostics.log("TvAppPreview", "Preview timed out after 10s chId=$chId")
                releasePreviewPlayer()
                previewError = true
            }
        }
    }

    LaunchedEffect(channel?.id, isPreviewEnabled, shouldPlayPreview, isDemoMode, isLifecycleResumed) {
        val existing = exoPlayer
        if (existing != null) {
            if (ActivePlayerRegistry.isPreview(existing)) {
                ActivePlayerRegistry.clearPreviewMeta(existing)
                activePreviewUrl = null
                activePreviewChannelId = null
                runCatching {
                    existing.playWhenReady = false
                    existing.stop()
                    existing.clearMediaItems()
                }
            } else {
                // Player was promoted to fullscreen — detach listener without stopping it
                runCatching { existing.removeListener(playerListener) }
                exoPlayer = null
                activePreviewUrl = null
                activePreviewChannelId = null
            }
        }
        isVideoReady = false
        previewError = false
        if (channel == null || !isPreviewEnabled || !shouldPlayPreview || !isLifecycleResumed || isDemoMode || channel.cmd.isBlank() || channel.cmd.startsWith("demo://")) {
            isLoadingPreview = false
            if (!isPreviewEnabled || !shouldPlayPreview || !isLifecycleResumed) {
                releasePreviewPlayer()
            }
            return@LaunchedEffect
        }
        isLoadingPreview = true
        val url = try {
            onResolvePreviewUrl(channel)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
        // Never create or start an orphaned ExoPlayer if navigation/fullscreen/dispose happened while resolving
        if (!isActive || isDisposed || !latestCanRunPreview || !isLifecycleResumed) {
            releasePreviewPlayer()
            return@LaunchedEffect
        }
        if (!url.isNullOrBlank() && !url.startsWith("demo://")) {
            val activePlayer = exoPlayer?.takeIf { ActivePlayerRegistry.isPreview(it) } ?: run {
                PlayerFactory.create(
                    context = context,
                    httpClient = httpClient,
                    streamHeadersProvider = streamHeadersProvider,
                    useVodDiskCache = false,
                    isLive = true,
                    handleAudioFocus = false,
                    audioSyncOffsetMsProvider = { com.tvapp.ui.player.AudioSyncStore.currentLiveOffsetMs() }
                ).apply {
                    volume = if (isMuted) 0f else 1f
                    addListener(playerListener)
                    ActivePlayerRegistry.registerPreview(this)
                }.also { exoPlayer = it }
            }
            activePreviewChannelId = channel.id
            activePreviewUrl = url
            previewStartWallMs = System.currentTimeMillis()
            PlaybackDiagnostics.log("TvAppPreview", "StartPreview chId=${channel.id} url=${PlaybackDiagnostics.redactStreamUrl(url)}")
            ActivePlayerRegistry.updatePreviewMeta(activePlayer, channel.id, url, isReady = false)
            activePlayer.setMediaItem(PlayerFactory.buildMediaItem(url, isLive = true))
            activePlayer.prepare()
            activePlayer.playWhenReady = true
        } else {
            isLoadingPreview = false
            previewError = true
        }
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(TvColors.Surface)
            .border(1.dp, TvColors.Border, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (channel == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Select a channel to preview", color = TvColors.TextMuted, fontSize = 12.sp)
            }
            return@Column
        }

        val nowProg = programs.firstOrNull { it.startEpoch <= nowSec && it.endEpoch >= nowSec } ?: programs.firstOrNull()
        val progress = if (nowProg != null && nowProg.endEpoch > nowProg.startEpoch) {
            ((nowSec - nowProg.startEpoch).toFloat() / (nowProg.endEpoch - nowProg.startEpoch)).coerceIn(0f, 1f)
        } else 0f

        // 16:9 Live Video Preview Window
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(176.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Brush.radialGradient(listOf(Color(0xFF1A3152), Color(0xFF070A10))))
                .border(1.dp, TvColors.Border, RoundedCornerShape(10.dp))
        ) {
            val activePreviewPlayer = exoPlayer
            if (isPreviewEnabled && shouldPlayPreview && !isDemoMode && !previewError && activePreviewPlayer != null) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = activePreviewPlayer
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                            isFocusable = false
                            isFocusableInTouchMode = false
                            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                            keepScreenOn = true
                            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                        }
                    },
                    update = { view ->
                        view.keepScreenOn = true
                        if (view.player !== activePreviewPlayer) view.player = activePreviewPlayer
                    },
                    onRelease = { view ->
                        view.keepScreenOn = false
                        view.player = null
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (!isVideoReady) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Brush.radialGradient(listOf(Color(0xFF1A3152), Color(0xFF070A10))))
                        .padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier.size(56.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.LiveTv, contentDescription = null, tint = TvColors.Accent.copy(alpha = 0.7f), modifier = Modifier.size(34.dp))
                        if (channel.logoUrl.isNotBlank()) {
                            AsyncImage(
                                model = channel.logoUrl,
                                contentDescription = channel.cleanName,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(channel.cleanName, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (isLoadingPreview) {
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp, color = TvColors.Accent)
                            Text("Starting live preview…", color = TvColors.TextSecondary, fontSize = 11.sp)
                        }
                    } else {
                        Text(
                            text = when {
                                previewError -> "Preview unavailable — press OK to play fullscreen"
                                isDemoMode -> nowProg?.title ?: "Demo preview ready"
                                !shouldPlayPreview -> "Press OK to preview"
                                else -> nowProg?.title ?: "Live broadcast ready"
                            },
                            color = TvColors.TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Top overlay badges
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopStart)
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent)))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(TvColors.LiveRed))
                    Text(
                        text = buildString {
                            append("LIVE • CH ${channel.number}")
                            if (groupTitle.isNotBlank()) append(" • $groupTitle")
                        },
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (shouldPlayPreview && isVideoReady) {
                    Text(
                        text = "OK again: Fullscreen",
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .padding(end = if (isPinned) 6.dp else 0.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.Black.copy(alpha = 0.5f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                if (isPinned) {
                    Icon(
                        Icons.Rounded.PushPin,
                        contentDescription = null,
                        tint = TvColors.PinGold,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }

            if (progress > 0f) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .align(Alignment.BottomCenter),
                    color = TvColors.Accent,
                    trackColor = Color.Black.copy(alpha = 0.4f)
                )
            }
        }

        // Actions
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TvPrimaryButton(
                text = "Watch Fullscreen",
                onClick = onPlay,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(playButtonFocusRequester)
                    .focusProperties {
                        if (leftFocusRequester != null) left = leftFocusRequester
                    }
            )
            TvSecondaryButton(
                text = if (isMuted) "Unmute" else "Mute",
                icon = if (isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                onClick = { isMuted = !isMuted }
            )
            TvSecondaryButton(
                text = if (isPinned) "Pinned" else "Pin",
                onClick = onPin,
                modifier = Modifier.focusRequester(pinButtonFocusRequester)
            )
        }

        // Now playing title + description
        if (nowProg != null) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = nowProg.title,
                    color = TvColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (nowProg.description.isNotBlank()) {
                    Text(
                        text = nowProg.description,
                        color = TvColors.TextSecondary,
                        fontSize = 11.5.sp,
                        lineHeight = 15.5.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Upcoming EPG schedule
        Text("Schedule", color = TvColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        if (programs.isEmpty()) {
            val metaNote = buildString {
                append("Live stream ready — no program guide from portal.")
                if (channel.hasArchive) append(" Catch-up archive supported.")
            }
            Text(
                text = metaNote,
                color = TvColors.TextMuted,
                fontSize = 11.5.sp
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                programs.take(5).forEachIndexed { idx, p ->
                    val timeLabel = if (p.startEpoch > 0L) {
                        timeFormatter.format(Date(p.startEpoch * 1000L))
                    } else if (idx == 0) "NOW" else "NEXT"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (idx == 0) TvColors.SurfaceElevated else TvColors.Background)
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (idx == 0) "NOW" else timeLabel,
                            color = if (idx == 0) TvColors.Accent else TvColors.TextMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(38.dp)
                        )
                        Text(
                            text = p.title,
                            color = TvColors.TextPrimary,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun CategoryRowItem(
    label: String,
    isSelected: Boolean,
    isPinned: Boolean,
    leftFocusRequester: FocusRequester? = null,
    rightFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    var rowHasFocus by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(7.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (isSelected) TvColors.SurfaceElevated else TvColors.Surface,
            contentColor = if (isSelected) TvColors.Accent else TvColors.TextPrimary,
            focusedContainerColor = Color.White,
            focusedContentColor = TvColors.Background
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, if (isSelected) TvColors.Accent else TvColors.Border)),
            focusedBorder = Border(BorderStroke(2.dp, TvColors.Accent))
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
        modifier = modifier
            .fillMaxWidth()
            .focusProperties {
                if (leftFocusRequester != null) left = leftFocusRequester
                if (rightFocusRequester != null) right = rightFocusRequester
            }
            .onFocusChanged { rowHasFocus = it.isFocused || it.hasFocus }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                color = when {
                    rowHasFocus -> TvColors.Background
                    isSelected -> TvColors.Accent
                    else -> TvColors.TextPrimary
                },
                fontSize = 12.sp,
                fontWeight = if (rowHasFocus || isSelected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (isPinned) {
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Rounded.PushPin, contentDescription = null, tint = if (rowHasFocus) TvColors.Background else TvColors.PinGold, modifier = Modifier.size(11.dp))
            }
        }
    }
}

@Composable
private fun EpgSlotChip(label: String, tag: String, active: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) TvColors.SurfaceElevated else TvColors.Background)
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        Text(tag, color = if (active) TvColors.Accent else TvColors.TextMuted, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
        Text(label, color = TvColors.TextPrimary, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
