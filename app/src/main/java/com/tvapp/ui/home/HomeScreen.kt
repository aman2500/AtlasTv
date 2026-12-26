package com.tvapp.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tvapp.ui.components.TvPrimaryButton
import com.tvapp.ui.components.TvSecondaryButton
import com.tvapp.data.local.CategoryType
import com.tvapp.data.local.PinCollectionEntity
import com.tvapp.data.local.PinEntityType
import com.tvapp.data.local.PinnedItemEntity
import com.tvapp.data.local.ProfileEntity
import com.tvapp.data.local.WatchProgressEntity
import com.tvapp.data.update.PendingUpdateState
import com.tvapp.ui.components.CategoryPinCard
import com.tvapp.ui.components.ChannelTileCard
import com.tvapp.ui.components.MediaPosterCard
import com.tvapp.ui.components.PinTarget
import com.tvapp.ui.components.SectionHeader
import com.tvapp.ui.theme.TvColors
import kotlinx.coroutines.delay

data class CustomShelfUi(
    val collection: PinCollectionEntity,
    val items: List<PinnedItemEntity>
)

data class HomeUiState(
    val profile: ProfileEntity? = null,
    val pinnedChannels: List<PinnedItemEntity> = emptyList(),
    val pinnedCategories: List<PinnedItemEntity> = emptyList(),
    val pinnedWatchlist: List<PinnedItemEntity> = emptyList(),
    val pinnedSearches: List<PinnedItemEntity> = emptyList(),
    val customShelves: List<CustomShelfUi> = emptyList(),
    val continueWatching: List<WatchProgressEntity> = emptyList(),
    val recentChannels: List<WatchProgressEntity> = emptyList(),
    val liveEpgByChannelId: Map<String, String> = emptyMap(),
    val isSyncing: Boolean = false
)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    restoreFocusTick: Int = 0,
    contentFocusRequester: FocusRequester = remember { FocusRequester() },
    sidebarSelectedFocusRequester: FocusRequester = remember { FocusRequester() },
    onPlayChannel: (channelId: String, title: String, cmd: String) -> Unit,
    onOpenCategory: (type: String, categoryId: String) -> Unit,
    onOpenMedia: (isSeries: Boolean, itemId: String, title: String, cmd: String) -> Unit,
    onResumeContinueWatching: (WatchProgressEntity) -> Unit = { wp ->
        onOpenMedia(wp.itemType == "SERIES", wp.itemId, wp.title, wp.cmd)
    },
    onRunSavedSearch: (query: String) -> Unit,
    onOpenSetup: () -> Unit,
    onOpenSearch: () -> Unit,
    onRequestPinMenu: (PinTarget) -> Unit,
    pendingUpdate: PendingUpdateState = PendingUpdateState.None,
    onTriggerPendingUpdate: () -> Unit = {},
    onDismissPendingUpdate: () -> Unit = {}
) {
    val firstContentRequester = remember { FocusRequester() }
    LaunchedEffect(restoreFocusTick) {
        if (restoreFocusTick > 0) {
            delay(40L)
            runCatching { firstContentRequester.requestFocus() }
                .onFailure { runCatching { contentFocusRequester.requestFocus() } }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background)
            .focusRequester(firstContentRequester)
            .focusGroup(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Compact Header / Demo notice
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = if (state.profile?.isDemo == true) "AtlasTV • Demo Mode" else state.profile?.name ?: "AtlasTV",
                        color = TvColors.TextPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Long-press OK to pin anything here",
                        color = TvColors.TextMuted,
                        fontSize = 11.5.sp
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvSecondaryButton(
                        text = "Search",
                        onClick = onOpenSearch,
                        modifier = Modifier.focusProperties { left = sidebarSelectedFocusRequester }
                    )
                    if (state.profile?.isDemo == true || state.profile == null) {
                        TvPrimaryButton(text = "Connect StbEmu", onClick = onOpenSetup)
                    }
                }
            }
        }

        // Non-intrusive Update Ready / GitHub Release banner
        when (pendingUpdate) {
            PendingUpdateState.None -> Unit
            is PendingUpdateState.AvailableOnGitHub -> {
                item(key = "update_banner_gh") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(TvColors.Surface)
                            .border(1.5.dp, TvColors.Accent.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Update Available: ${pendingUpdate.release.tagName}",
                                color = TvColors.Accent,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = pendingUpdate.release.notes.lineSequence().firstOrNull()?.take(110)
                                    ?.ifBlank { "New AtlasTV release ready to download from GitHub." }
                                    ?: "New AtlasTV release ready to download from GitHub.",
                                color = TvColors.TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TvPrimaryButton(
                                text = "Download & Install",
                                onClick = onTriggerPendingUpdate
                            )
                            TvSecondaryButton(
                                text = "Later",
                                onClick = onDismissPendingUpdate
                            )
                        }
                    }
                }
            }
            is PendingUpdateState.Downloading -> {
                item(key = "update_banner_dl") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(TvColors.Surface)
                            .border(1.5.dp, TvColors.Accent.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Downloading ${pendingUpdate.versionLabel}… ${pendingUpdate.progressPercent}%",
                            color = TvColors.Accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        LinearProgressIndicator(
                            progress = { (pendingUpdate.progressPercent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                            color = TvColors.Accent,
                            trackColor = TvColors.SurfaceElevated
                        )
                    }
                }
            }
            is PendingUpdateState.ReadyToInstall -> {
                item(key = "update_banner_ready") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(TvColors.Surface)
                            .border(1.5.dp, TvColors.Success.copy(alpha = 0.8f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Update Ready (${pendingUpdate.versionLabel} • ${pendingUpdate.sourceLabel})",
                                color = TvColors.Success,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Press Install Now when you're ready — your pins, profile, and TMDB key are preserved.",
                                color = TvColors.TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TvPrimaryButton(
                                text = "Install Now",
                                onClick = onTriggerPendingUpdate
                            )
                            TvSecondaryButton(
                                text = "Later",
                                onClick = onDismissPendingUpdate
                            )
                        }
                    }
                }
            }
        }

        // Slimmer banner if on Demo Mode
        if (state.profile?.isDemo == true) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(TvColors.Surface)
                        .border(1.dp, TvColors.Accent.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Demo Mode — scan QR in Search or Settings to type from your phone & connect your StbEmu Portal URL + MAC.",
                        color = TvColors.TextSecondary,
                        fontSize = 11.5.sp
                    )
                    Spacer(modifier = Modifier.height(1.dp))
                }
            }
        }

        // 1. Pinned Live Channels
        if (state.pinnedChannels.isNotEmpty()) {
            item {
                Column {
                    SectionHeader("Pinned Live TV", "${state.pinnedChannels.size} channels")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(state.pinnedChannels.size, key = { idx -> "${state.pinnedChannels[idx].collectionId}_${state.pinnedChannels[idx].entityId}" }) { idx ->
                            val pin = state.pinnedChannels[idx]
                            val nowShow = state.liveEpgByChannelId[pin.entityId].orEmpty().ifBlank { pin.subtitle }
                            ChannelTileCard(
                                title = pin.title,
                                channelNumber = pin.entityId.toIntOrNull() ?: 0,
                                nowPlaying = nowShow,
                                logoUrl = pin.imageUrl,
                                isPinned = true,
                                modifier = if (idx == 0) Modifier.focusProperties { left = sidebarSelectedFocusRequester } else Modifier,
                                onClick = { onPlayChannel(pin.entityId, pin.title, pin.cmd) },
                                onLongClick = {
                                    onRequestPinMenu(
                                        PinTarget(
                                            entityType = pin.entityType,
                                            entityId = pin.entityId,
                                            title = pin.title,
                                            subtitle = nowShow,
                                            imageUrl = pin.imageUrl,
                                            cmd = pin.cmd,
                                            isCurrentlyPinned = true,
                                            collectionId = pin.collectionId
                                        )
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }

        // 2. Continue Watching
        if (state.continueWatching.isNotEmpty()) {
            item {
                Column {
                    SectionHeader("Continue Watching")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(state.continueWatching.size, key = { idx -> "${state.continueWatching[idx].itemType}_${state.continueWatching[idx].itemId}" }) { idx ->
                            val wp = state.continueWatching[idx]
                            val pct = if (wp.durationMs > 0L) wp.positionMs.toFloat() / wp.durationMs else 0.35f
                            MediaPosterCard(
                                title = wp.title,
                                subtitle = wp.subtitle,
                                posterUrl = wp.imageUrl,
                                isSeries = wp.itemType == "SERIES",
                                progress = pct,
                                modifier = if (idx == 0) Modifier.focusProperties { left = sidebarSelectedFocusRequester } else Modifier,
                                onClick = { onResumeContinueWatching(wp) },
                                onLongClick = {
                                    onRequestPinMenu(
                                        PinTarget(
                                            entityType = if (wp.itemType == "SERIES") PinEntityType.SERIES else PinEntityType.MOVIE,
                                            entityId = wp.itemId,
                                            title = wp.title,
                                            subtitle = wp.subtitle,
                                            imageUrl = wp.imageUrl,
                                            cmd = wp.cmd
                                        )
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }

        // 3. Pinned Categories & Saved Searches
        if (state.pinnedCategories.isNotEmpty() || state.pinnedSearches.isNotEmpty()) {
            item {
                Column {
                    SectionHeader("Pinned Groups & Saved Searches")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(state.pinnedCategories.size, key = { idx -> "cat_${state.pinnedCategories[idx].entityId}" }) { idx ->
                            val pin = state.pinnedCategories[idx]
                            CategoryPinCard(
                                title = pin.title,
                                subtitle = pin.subtitle.ifBlank { "Category" },
                                isPinned = true,
                                modifier = if (idx == 0) Modifier.focusProperties { left = sidebarSelectedFocusRequester } else Modifier,
                                onClick = {
                                    onOpenCategory(
                                        pin.extraCategoryType.ifBlank { CategoryType.LIVE },
                                        pin.entityId
                                    )
                                },
                                onLongClick = {
                                    onRequestPinMenu(
                                        PinTarget(
                                            entityType = PinEntityType.CATEGORY,
                                            entityId = pin.entityId,
                                            title = pin.title,
                                            subtitle = pin.subtitle,
                                            extraCategoryType = pin.extraCategoryType.ifBlank { CategoryType.LIVE },
                                            isCurrentlyPinned = true,
                                            collectionId = pin.collectionId
                                        )
                                    )
                                }
                            )
                        }
                        items(state.pinnedSearches.size, key = { idx -> "srch_${state.pinnedSearches[idx].entityId}" }) { idx ->
                            val pin = state.pinnedSearches[idx]
                            CategoryPinCard(
                                title = "\"${pin.title}\"",
                                subtitle = "Saved Search",
                                isPinned = true,
                                isSavedSearch = true,
                                modifier = if (state.pinnedCategories.isEmpty() && idx == 0) Modifier.focusProperties { left = sidebarSelectedFocusRequester } else Modifier,
                                onClick = { onRunSavedSearch(pin.title) },
                                onLongClick = {
                                    onRequestPinMenu(
                                        PinTarget(
                                            entityType = PinEntityType.SAVED_SEARCH,
                                            entityId = pin.entityId,
                                            title = pin.title,
                                            subtitle = "Saved Search",
                                            isCurrentlyPinned = true,
                                            collectionId = pin.collectionId
                                        )
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }

        // 4. Pinned Watchlist (Movies & Series)
        if (state.pinnedWatchlist.isNotEmpty()) {
            item {
                Column {
                    SectionHeader("Pinned Watchlist", "${state.pinnedWatchlist.size} saved")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(state.pinnedWatchlist.size, key = { idx -> "wl_${state.pinnedWatchlist[idx].entityType}_${state.pinnedWatchlist[idx].entityId}" }) { idx ->
                            val pin = state.pinnedWatchlist[idx]
                            val isSeries = pin.entityType == PinEntityType.SERIES
                            MediaPosterCard(
                                title = pin.title,
                                subtitle = pin.subtitle,
                                posterUrl = pin.imageUrl,
                                isSeries = isSeries,
                                isPinned = true,
                                modifier = if (idx == 0) Modifier.focusProperties { left = sidebarSelectedFocusRequester } else Modifier,
                                onClick = { onOpenMedia(isSeries, pin.entityId, pin.title, pin.cmd) },
                                onLongClick = {
                                    onRequestPinMenu(
                                        PinTarget(
                                            entityType = pin.entityType,
                                            entityId = pin.entityId,
                                            title = pin.title,
                                            subtitle = pin.subtitle,
                                            imageUrl = pin.imageUrl,
                                            cmd = pin.cmd,
                                            isCurrentlyPinned = true,
                                            collectionId = pin.collectionId
                                        )
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }

        // 5. Custom User Shelves
        items(state.customShelves, key = { it.collection.id }) { shelf ->
            Column {
                SectionHeader(shelf.collection.name, "Custom Shelf")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(shelf.items.size, key = { idx -> "${shelf.collection.id}_${shelf.items[idx].entityType}_${shelf.items[idx].entityId}" }) { idx ->
                        val pin = shelf.items[idx]
                        val edgeMod = if (idx == 0) Modifier.focusProperties { left = sidebarSelectedFocusRequester } else Modifier
                        when (pin.entityType) {
                            PinEntityType.CHANNEL -> ChannelTileCard(
                                title = pin.title,
                                channelNumber = pin.entityId.toIntOrNull() ?: 0,
                                nowPlaying = state.liveEpgByChannelId[pin.entityId].orEmpty().ifBlank { pin.subtitle },
                                logoUrl = pin.imageUrl,
                                isPinned = true,
                                modifier = edgeMod,
                                onClick = { onPlayChannel(pin.entityId, pin.title, pin.cmd) },
                                onLongClick = {
                                    onRequestPinMenu(
                                        PinTarget(
                                            entityType = pin.entityType,
                                            entityId = pin.entityId,
                                            title = pin.title,
                                            subtitle = pin.subtitle,
                                            isCurrentlyPinned = true,
                                            collectionId = shelf.collection.id
                                        )
                                    )
                                }
                            )
                            PinEntityType.MOVIE, PinEntityType.SERIES -> MediaPosterCard(
                                title = pin.title,
                                subtitle = pin.subtitle,
                                posterUrl = pin.imageUrl,
                                isSeries = pin.entityType == PinEntityType.SERIES,
                                isPinned = true,
                                modifier = edgeMod,
                                onClick = {
                                    onOpenMedia(
                                        pin.entityType == PinEntityType.SERIES,
                                        pin.entityId,
                                        pin.title,
                                        pin.cmd
                                    )
                                },
                                onLongClick = {
                                    onRequestPinMenu(
                                        PinTarget(
                                            entityType = pin.entityType,
                                            entityId = pin.entityId,
                                            title = pin.title,
                                            subtitle = pin.subtitle,
                                            isCurrentlyPinned = true,
                                            collectionId = shelf.collection.id
                                        )
                                    )
                                }
                            )
                            else -> CategoryPinCard(
                                title = pin.title,
                                subtitle = pin.subtitle,
                                isPinned = true,
                                isSavedSearch = pin.entityType == PinEntityType.SAVED_SEARCH,
                                modifier = edgeMod,
                                onClick = {
                                    if (pin.entityType == PinEntityType.SAVED_SEARCH) {
                                        onRunSavedSearch(pin.title)
                                    } else {
                                        onOpenCategory(pin.extraCategoryType.ifBlank { CategoryType.LIVE }, pin.entityId)
                                    }
                                },
                                onLongClick = {
                                    onRequestPinMenu(
                                        PinTarget(
                                            entityType = pin.entityType,
                                            entityId = pin.entityId,
                                            title = pin.title,
                                            subtitle = pin.subtitle,
                                            isCurrentlyPinned = true,
                                            collectionId = shelf.collection.id
                                        )
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }

        // 6. Recently Watched Channels
        if (state.recentChannels.isNotEmpty()) {
            item {
                Column {
                    SectionHeader("Recently Watched Channels")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(state.recentChannels.size, key = { idx -> "rec_${state.recentChannels[idx].itemId}" }) { idx ->
                            val wp = state.recentChannels[idx]
                            ChannelTileCard(
                                title = wp.title,
                                channelNumber = wp.itemId.toIntOrNull() ?: 0,
                                nowPlaying = state.liveEpgByChannelId[wp.itemId].orEmpty().ifBlank { wp.subtitle },
                                logoUrl = wp.imageUrl,
                                modifier = if (idx == 0) Modifier.focusProperties { left = sidebarSelectedFocusRequester } else Modifier,
                                onClick = { onPlayChannel(wp.itemId, wp.title, wp.cmd) },
                                onLongClick = {
                                    onRequestPinMenu(
                                        PinTarget(
                                            entityType = PinEntityType.CHANNEL,
                                            entityId = wp.itemId,
                                            title = wp.title,
                                            subtitle = wp.subtitle,
                                            cmd = wp.cmd
                                        )
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
