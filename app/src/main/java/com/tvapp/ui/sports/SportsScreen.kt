package com.tvapp.ui.sports

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.LocalContentColor as TvLocalContentColor
import androidx.tv.material3.Surface
import com.tvapp.data.local.CategoryEntity
import com.tvapp.data.local.ChannelEntity
import com.tvapp.data.local.EpgProgramEntity
import com.tvapp.data.local.PinEntityType
import com.tvapp.domain.ChannelSortMode
import com.tvapp.domain.RecencySorter
import com.tvapp.domain.SportLeague
import com.tvapp.domain.SportsMatcher
import com.tvapp.ui.components.PinTarget
import com.tvapp.ui.components.SectionQuickSearchControls
import com.tvapp.ui.live.ChannelPreviewInspector
import com.tvapp.ui.theme.TvColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

private data class SportsEntry(
    val channel: ChannelEntity,
    val league: SportLeague
)

/**
 * Dense Sports Hub with automatic "Most Recently Watched" sorting,
 * league filter chips (including Cricket, Soccer, NFL, NBA, UFC, F1),
 * and a right-side live channel preview & EPG inspector.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SportsScreen(
    categories: List<CategoryEntity>,
    precomputedSports: List<Pair<ChannelEntity, SportLeague>>,
    epgByChannel: Map<String, List<EpgProgramEntity>>,
    recentChannelTimestamps: Map<String, Long>,
    recentLeagueTimestamps: Map<SportLeague, Long> = emptyMap(),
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
    onSelectLeague: (SportLeague) -> Unit = {},
    onPlayChannel: (ChannelEntity, String) -> Unit,
    onRequestPinMenu: (PinTarget) -> Unit
) {
    var selectedLeague by remember { mutableStateOf(SportLeague.ALL) }
    var sortMode by remember { mutableStateOf(ChannelSortMode.RECENT) }
    var lastPinOrigin by remember { mutableStateOf("ROW") }
    val focusedRowRequester = remember { FocusRequester() }
    val previewPinRequester = remember { FocusRequester() }
    val previewPlayRequester = remember { FocusRequester() }
    var focusedRowMounted by remember { mutableStateOf(false) }

    val pinnedIds = remember(pinnedKeys) {
        pinnedKeys.filter { it.startsWith("${PinEntityType.CHANNEL}:") }.map { it.substringAfter(':') }.toSet()
    }
    val categoryTitleById = remember(categories) { categories.associate { it.id to it.cleanTitle } }
    val nowSec = System.currentTimeMillis() / 1000L

    val leagueCounts = remember(precomputedSports) {
        buildMap {
            put(SportLeague.ALL, precomputedSports.size)
            SportLeague.entries.filter { it != SportLeague.ALL }.forEach { lg ->
                put(lg, precomputedSports.count { it.second == lg })
            }
        }
    }

    val epgLookupKey = if (quickSearchQuery.trim().isNotEmpty()) epgByChannel else emptyMap()
    val filtered by produceState(
        initialValue = emptyList<SportsEntry>(),
        precomputedSports,
        selectedLeague,
        quickSearchQuery,
        sortMode,
        recentChannelTimestamps,
        pinnedIds,
        epgLookupKey
    ) {
        value = withContext(Dispatchers.Default) {
            val trimmed = quickSearchQuery.trim()
            val byLeague = precomputedSports
                .filter { selectedLeague == SportLeague.ALL || it.second == selectedLeague }
                .map { (ch, lg) -> SportsEntry(ch, lg) }
                .filter { entry ->
                    if (trimmed.isBlank()) return@filter true
                    if (entry.channel.cleanName.contains(trimmed, ignoreCase = true) ||
                        entry.channel.name.contains(trimmed, ignoreCase = true) ||
                        entry.league.label.contains(trimmed, ignoreCase = true)
                    ) {
                        return@filter true
                    }
                    val progs = epgLookupKey[entry.channel.id].orEmpty()
                    val nowTitle = (progs.firstOrNull { it.startEpoch <= nowSec && it.endEpoch >= nowSec } ?: progs.firstOrNull())?.title.orEmpty()
                    nowTitle.contains(trimmed, ignoreCase = true)
                }
            val sortedChannels = RecencySorter.sortChannels(byLeague.map { it.channel }, recentChannelTimestamps, pinnedIds, sortMode)
            val entryById = byLeague.associateBy { it.channel.id }
            sortedChannels.mapNotNull { entryById[it.id] }
        }
    }

    fun currentEpgTitle(channelId: String): String {
        val progs = epgByChannel[channelId].orEmpty()
        return (progs.firstOrNull { it.startEpoch <= nowSec && it.endEpoch >= nowSec } ?: progs.firstOrNull())?.title.orEmpty()
    }

    var focusedChannelId by remember(selectedLeague, quickSearchQuery) { mutableStateOf<String?>(null) }
    var previewingChannelId by remember(selectedLeague, quickSearchQuery) { mutableStateOf<String?>(null) }
    val previewEntry = filtered.firstOrNull { it.channel.id == focusedChannelId } ?: filtered.firstOrNull()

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
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Unified Top Bar: Left = Title + Count + Quick Search | Right = Sort pills
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Sports Hub", color = TvColors.TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(TvColors.SurfaceElevated)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text("${precomputedSports.size} channels", color = TvColors.Accent, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                }
                SectionQuickSearchControls(
                    sectionName = "Sports",
                    activeQuery = quickSearchQuery,
                    onOpenSearch = onOpenQuickSearch,
                    onVoiceQuery = onQuickSearchQueryChange,
                    onClearQuery = { onQuickSearchQueryChange("") },
                    leftFocusRequester = sidebarSelectedFocusRequester
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                ChannelSortMode.entries.forEach { mode ->
                    val sel = sortMode == mode
                    Surface(
                        onClick = { sortMode = mode },
                        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
                        colors = ClickableSurfaceDefaults.colors(
                            containerColor = if (sel) TvColors.Accent else TvColors.Surface,
                            contentColor = if (sel) TvColors.Background else TvColors.TextPrimary,
                            focusedContainerColor = Color.White,
                            focusedContentColor = TvColors.Background
                        ),
                        border = ClickableSurfaceDefaults.border(
                            border = Border(BorderStroke(1.dp, if (sel) TvColors.Accent else TvColors.Border)),
                            focusedBorder = Border(BorderStroke(2.dp, TvColors.Accent))
                        )
                    ) {
                        Text(
                            mode.label,
                            color = TvLocalContentColor.current,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }

    val sortedLeagues = remember(leagueCounts, recentLeagueTimestamps) {
        RecencySorter.sortSportLeagues(
            leagues = SportLeague.entries.filter { it == SportLeague.ALL || (leagueCounts[it] ?: 0) > 0 },
            recentLeagueTimestamps = recentLeagueTimestamps,
            leagueCounts = leagueCounts
        )
    }

    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(sortedLeagues, key = { it.name }) { lg ->
                val sel = lg == selectedLeague
                Surface(
                    onClick = {
                        selectedLeague = lg
                        onSelectLeague(lg)
                    },
                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
                    colors = ClickableSurfaceDefaults.colors(
                        containerColor = if (sel) TvColors.Accent else TvColors.Surface,
                        contentColor = if (sel) TvColors.Background else TvColors.TextPrimary,
                        focusedContainerColor = Color.White,
                        focusedContentColor = TvColors.Background
                    ),
                    border = ClickableSurfaceDefaults.border(
                        border = Border(BorderStroke(1.dp, if (sel) TvColors.Accent else TvColors.Border)),
                        focusedBorder = Border(BorderStroke(2.dp, TvColors.Accent))
                    ),
                    modifier = if (lg == SportLeague.ALL) Modifier.focusProperties { left = sidebarSelectedFocusRequester } else Modifier
                ) {
                    Text(
                        "${lg.label} (${leagueCounts[lg] ?: 0})",
                        color = TvLocalContentColor.current,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
        }

        // Dense rows on left + Live Preview Inspector on right
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(3.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
                modifier = Modifier
                    .weight(0.56f)
                    .fillMaxHeight()
            ) {
                items(filtered, key = { it.channel.id }) { entry ->
                    val ch = entry.channel
                    val pinned = ch.id in pinnedIds
                    val isRecent = (recentChannelTimestamps[ch.id] ?: 0L) > 0L
                    val isFocused = ch.id == previewEntry?.channel?.id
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
                                onPlayChannel(ch, currentEpgTitle(ch.id))
                            }
                        },
                        onLongClick = {
                            lastPinOrigin = "ROW"
                            onRequestPinMenu(
                                PinTarget(
                                    entityType = PinEntityType.CHANNEL,
                                    entityId = ch.id,
                                    title = ch.cleanName,
                                    subtitle = currentEpgTitle(ch.id),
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
                            .height(38.dp)
                            .then(if (isFocused) Modifier.focusRequester(focusedRowRequester) else Modifier)
                            .focusProperties {
                                left = sidebarSelectedFocusRequester
                                right = if (previewEntry != null) previewPlayRequester else FocusRequester.Default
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
                            Text(ch.number.toString(), color = if (rowHasFocus) Color(0xFF334155) else TvColors.TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(34.dp))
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
                            Text(entry.league.label, color = if (rowHasFocus) Color(0xFF92400E) else TvColors.PinGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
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

            ChannelPreviewInspector(
                channel = previewEntry?.channel,
                groupTitle = previewEntry?.channel?.let { categoryTitleById[it.genreId].orEmpty() }.orEmpty(),
                programs = previewEntry?.channel?.let { epgByChannel[it.id].orEmpty() }.orEmpty(),
                nowSec = nowSec,
                isPinned = previewEntry != null && previewEntry.channel.id in pinnedIds,
                httpClient = httpClient,
                streamHeadersProvider = streamHeadersProvider,
                isPreviewEnabled = isPreviewEnabled,
                shouldPlayPreview = previewEntry != null && previewingChannelId == previewEntry.channel.id,
                isDemoMode = isDemoMode,
                onFocusChannel = onFocusChannel,
                onResolvePreviewUrl = onResolvePreviewUrl,
                onPlay = { previewEntry?.let { onPlayChannel(it.channel, currentEpgTitle(it.channel.id)) } },
                playButtonFocusRequester = previewPlayRequester,
                pinButtonFocusRequester = previewPinRequester,
                leftFocusRequester = if (focusedRowMounted) focusedRowRequester else null,
                onPin = {
                    previewEntry?.let { entry ->
                        lastPinOrigin = "PREVIEW"
                        onRequestPinMenu(
                            PinTarget(
                                entityType = PinEntityType.CHANNEL,
                                entityId = entry.channel.id,
                                title = entry.channel.cleanName,
                                subtitle = currentEpgTitle(entry.channel.id),
                                imageUrl = entry.channel.logoUrl,
                                cmd = entry.channel.cmd,
                                isCurrentlyPinned = entry.channel.id in pinnedIds
                            )
                        )
                    }
                },
                modifier = Modifier
                    .weight(0.44f)
                    .fillMaxHeight()
            )
        }
    }
}
