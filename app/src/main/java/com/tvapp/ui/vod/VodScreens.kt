package com.tvapp.ui.vod

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.LocalContentColor as TvLocalContentColor
import androidx.tv.material3.Surface
import com.tvapp.ui.components.TvPrimaryButton
import com.tvapp.ui.components.TvSecondaryButton
import coil.compose.AsyncImage
import com.tvapp.data.local.CategoryEntity
import com.tvapp.data.local.MediaEnrichmentEntity
import com.tvapp.data.local.MediaItemEntity
import com.tvapp.data.local.PinEntityType
import com.tvapp.data.local.WatchProgressEntity
import com.tvapp.data.stalker.StalkerEpisode
import com.tvapp.data.stalker.StalkerSeason
import com.tvapp.data.tmdb.StreamingPlatform
import com.tvapp.data.tmdb.TmdbPlatformNormalizer
import com.tvapp.domain.GroupedMediaSearchHit
import com.tvapp.domain.MediaSortMode
import com.tvapp.domain.NameNormalizer
import com.tvapp.domain.RecencySorter
import com.tvapp.domain.SearchVariantGrouper
import com.tvapp.ui.components.MediaPosterCard
import com.tvapp.ui.components.MediaVariantPickerDialog
import com.tvapp.ui.components.PinTarget
import com.tvapp.ui.components.SectionHeader
import com.tvapp.ui.components.SectionQuickSearchControls
import com.tvapp.ui.theme.TvColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Dense Master-Detail VOD & Series browser:
 * - Default sort: Most Recently Watched first (1-click pills: Recent, Added, Rating, A–Z).
 * - Default view: Ultra-dense 12–14-row list on the left + live thumbnail & metadata preview on the right.
 * - Optional 1-click toggle to Poster Grid.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun VodBrowseScreen(
    title: String,
    isSeries: Boolean,
    categories: List<CategoryEntity>,
    selectedCategoryId: String?,
    items: List<MediaItemEntity>,
    watchProgressById: Map<String, WatchProgressEntity>,
    recentCategoryTimestamps: Map<String, Long> = emptyMap(),
    enrichmentsByKey: Map<String, MediaEnrichmentEntity> = emptyMap(),
    selectedPlatform: StreamingPlatform = StreamingPlatform.ALL,
    onSelectPlatform: (StreamingPlatform) -> Unit = {},
    onFocusItem: (MediaItemEntity) -> Unit = {},
    isDiscoveringPlatform: Boolean = false,
    discoverStatusMessage: String = "",
    hasMoreDiscoverPages: Boolean = true,
    onDiscoverOnPortal: (() -> Unit)? = null,
    pinnedKeys: Set<String>,
    quickSearchQuery: String,
    isSearchingSection: Boolean,
    searchResultItems: List<MediaItemEntity>,
    onQuickSearchQueryChange: (String) -> Unit,
    onOpenQuickSearch: () -> Unit,
    restoreFocusTick: Int,
    contentFocusRequester: FocusRequester,
    sidebarSelectedFocusRequester: FocusRequester = remember { FocusRequester() },
    isLoadingMore: Boolean = false,
    totalPortalItems: Int? = null,
    hasMorePages: Boolean = true,
    loadMoreError: String? = null,
    onLoadMore: (() -> Unit)? = null,
    onSelectCategory: (String?) -> Unit,
    onOpenItem: (MediaItemEntity) -> Unit,
    onRequestPinMenu: (PinTarget) -> Unit
) {
    var sortMode by remember { mutableStateOf(MediaSortMode.RECENT) }
    var useRowView by remember { mutableStateOf(true) }
    var lastPinOrigin by remember { mutableStateOf("ROW") }
    val focusedRowRequester = remember { FocusRequester() }
    val previewPinRequester = remember { FocusRequester() }
    val previewPlayRequester = remember { FocusRequester() }
    var focusedRowMounted by remember { mutableStateOf(false) }

    val entityType = if (isSeries) PinEntityType.SERIES else PinEntityType.MOVIE
    val pinnedIds = remember(pinnedKeys, entityType) {
        pinnedKeys.filter { it.startsWith("$entityType:") }.map { it.substringAfter(':') }.toSet()
    }
    val pinnedCategoryIds = remember(pinnedKeys) {
        pinnedKeys.filter { it.startsWith("${PinEntityType.CATEGORY}:") }.map { it.substringAfter(':') }.toSet()
    }
    val sortedCategories = remember(categories, recentCategoryTimestamps, pinnedCategoryIds) {
        RecencySorter.sortCategories(categories, recentCategoryTimestamps, pinnedCategoryIds)
    }
    val categoryTitleById = remember(categories) {
        categories.associate { it.id to it.cleanTitle }
    }
    val recentTimestamps = remember(watchProgressById) {
        watchProgressById.mapValues { it.value.lastPlayedAt }
    }

    fun enrichmentFor(item: MediaItemEntity): MediaEnrichmentEntity? {
        val key = NameNormalizer.tmdbCacheKey(
            type = if (item.isSeries || isSeries) "tv" else "movie",
            name = item.name,
            originalName = item.originalName,
            year = item.year
        )
        return enrichmentsByKey[key]
    }

    val groupedState by produceState(
        initialValue = emptyList<GroupedMediaSearchHit>() to 0,
        items,
        searchResultItems,
        quickSearchQuery,
        selectedCategoryId,
        selectedPlatform,
        enrichmentsByKey,
        categoryTitleById,
        sortMode,
        recentTimestamps,
        pinnedIds
    ) {
        value = withContext(Dispatchers.Default) {
            val trimmed = quickSearchQuery.trim()
            val base = if (trimmed.isNotBlank()) {
                val merged = LinkedHashMap<String, MediaItemEntity>()
                searchResultItems.forEach { merged[it.id] = it }
                items.filter {
                    it.name.contains(trimmed, ignoreCase = true) ||
                        it.cleanName.contains(trimmed, ignoreCase = true) ||
                        it.genresStr.contains(trimmed, ignoreCase = true)
                }.forEach { merged.putIfAbsent(it.id, it) }
                merged.values.toList()
            } else {
                items.filter { selectedCategoryId == null || it.categoryId == selectedCategoryId }
            }
            val platformFiltered = if (selectedPlatform == StreamingPlatform.ALL) {
                base
            } else {
                base.filter { item ->
                    val key = NameNormalizer.tmdbCacheKey(
                        type = if (item.isSeries || isSeries) "tv" else "movie",
                        name = item.name,
                        originalName = item.originalName,
                        year = item.year
                    )
                    TmdbPlatformNormalizer.matchesFilter(selectedPlatform, enrichmentsByKey[key])
                }
            }
            val sorted = RecencySorter.sortMedia(platformFiltered, recentTimestamps, pinnedIds, sortMode)
            SearchVariantGrouper.groupMediaItems(sorted, categoryTitleById) to sorted.size
        }
    }
    val groupedItems = groupedState.first
    val rawItemCount = groupedState.second

    var focusedItemId by remember(selectedCategoryId, selectedPlatform, quickSearchQuery) { mutableStateOf<String?>(null) }
    var activeVariantPicker by remember(selectedCategoryId, selectedPlatform, quickSearchQuery) { mutableStateOf<GroupedMediaSearchHit?>(null) }
    var lastAutoDiscoverCount by remember(selectedPlatform, selectedCategoryId) { mutableIntStateOf(-1) }
    val previewGroup = groupedItems.firstOrNull { g -> g.variants.any { it.item.id == focusedItemId } } ?: groupedItems.firstOrNull()
    val previewItem = previewGroup?.primary
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val focusedIndex = remember(groupedItems, previewGroup) {
        if (previewGroup == null) -1 else groupedItems.indexOfFirst { it.primary.id == previewGroup.primary.id }
    }
    val lastVisibleIndex by remember(useRowView) {
        derivedStateOf {
            if (useRowView) {
                listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            } else {
                gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            }
        }
    }

    LaunchedEffect(previewItem?.id) {
        if (previewItem != null) {
            onFocusItem(previewItem)
        }
    }

    // Automatic infinite scroll when user focuses or scrolls within ~5 rows/items of the bottom
    LaunchedEffect(
        focusedIndex,
        lastVisibleIndex,
        groupedItems.size,
        isLoadingMore,
        hasMorePages,
        loadMoreError,
        isDiscoveringPlatform,
        hasMoreDiscoverPages,
        quickSearchQuery,
        selectedPlatform
    ) {
        if (quickSearchQuery.isBlank() && groupedItems.isNotEmpty()) {
            val threshold = (groupedItems.size - 5).coerceAtLeast(0)
            if (selectedPlatform == StreamingPlatform.ALL) {
                if (!isLoadingMore &&
                    hasMorePages &&
                    loadMoreError == null &&
                    onLoadMore != null &&
                    (focusedIndex >= threshold || lastVisibleIndex >= threshold)
                ) {
                    onLoadMore()
                }
            } else {
                if (!isDiscoveringPlatform &&
                    hasMoreDiscoverPages &&
                    onDiscoverOnPortal != null &&
                    groupedItems.size != lastAutoDiscoverCount &&
                    ((focusedIndex >= threshold && focusedIndex > 0) ||
                        (lastVisibleIndex >= threshold && groupedItems.size >= 6))
                ) {
                    lastAutoDiscoverCount = groupedItems.size
                    onDiscoverOnPortal()
                }
            }
        }
    }

    LaunchedEffect(restoreFocusTick) {
        if (restoreFocusTick > 0) {
            delay(40L)
            val target = if (lastPinOrigin == "PREVIEW") previewPinRequester else focusedRowRequester
            runCatching { target.requestFocus() }
                .onFailure { runCatching { contentFocusRequester.requestFocus() } }
        }
    }

    fun formatRating(raw: String): String? {
        val t = raw.trim()
        return if (t.isBlank() || t == "0" || t == "0.0" || t == "0.00" || t.equals("n/a", true) || t.equals("null", true)) null else t
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(TvColors.Background)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
        // Unified Top Bar: Left = Title + Count + Quick Search | Right = Sort + Grid/Rows toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(title, color = TvColors.TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                val countLabel = if (quickSearchQuery.isBlank() &&
                    selectedPlatform == StreamingPlatform.ALL &&
                    totalPortalItems != null &&
                    totalPortalItems > rawItemCount
                ) {
                    "${"%,d".format(groupedItems.size)} titles (${"%,d".format(rawItemCount)} of ${"%,d".format(totalPortalItems)})"
                } else {
                    "${"%,d".format(groupedItems.size)} titles"
                }
                Text(countLabel, color = TvColors.TextMuted, fontSize = 11.sp)
                if (isLoadingMore || isDiscoveringPlatform) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(TvColors.Accent.copy(alpha = 0.16f))
                            .border(1.dp, TvColors.Accent.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        CircularProgressIndicator(
                            color = TvColors.Accent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = if (isDiscoveringPlatform && selectedPlatform != StreamingPlatform.ALL) {
                                "Loading ${selectedPlatform.label}…"
                            } else {
                                "Loading more…"
                            },
                            color = TvColors.Accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                SectionQuickSearchControls(
                    sectionName = if (isSeries) "Series" else "Movies",
                    activeQuery = quickSearchQuery,
                    onOpenSearch = onOpenQuickSearch,
                    onVoiceQuery = onQuickSearchQueryChange,
                    onClearQuery = { onQuickSearchQueryChange("") },
                    leftFocusRequester = sidebarSelectedFocusRequester
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                MediaSortMode.entries.forEach { mode ->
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
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
                Surface(
                    onClick = { useRowView = !useRowView },
                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
                    colors = ClickableSurfaceDefaults.colors(
                        containerColor = TvColors.SurfaceElevated,
                        contentColor = TvColors.Accent,
                        focusedContainerColor = Color.White,
                        focusedContentColor = TvColors.Background
                    ),
                    border = ClickableSurfaceDefaults.border(
                        border = Border(BorderStroke(1.dp, TvColors.Border)),
                        focusedBorder = Border(BorderStroke(2.dp, TvColors.Accent))
                    )
                ) {
                    Text(
                        text = if (useRowView) "Grid" else "Rows",
                        color = TvLocalContentColor.current,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // Compact category pills
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                CategoryPill(
                    label = "All",
                    selected = selectedCategoryId == null,
                    onClick = { onSelectCategory(null) },
                    modifier = Modifier.focusProperties { left = sidebarSelectedFocusRequester }
                )
            }
            items(sortedCategories, key = { it.id }) { cat ->
                CategoryPill(
                    label = cat.cleanTitle,
                    selected = selectedCategoryId == cat.id,
                    onClick = { onSelectCategory(cat.id) }
                )
            }
        }

        // Streaming Platform Filter chip row (TMDB enriched + Discover on Portal)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(StreamingPlatform.entries, key = { it.name }) { platform ->
                    PlatformFilterChip(
                        label = platform.label,
                        selected = selectedPlatform == platform,
                        onClick = { onSelectPlatform(platform) },
                        modifier = if (platform == StreamingPlatform.ALL) {
                            Modifier.focusProperties { left = sidebarSelectedFocusRequester }
                        } else Modifier
                    )
                }
            }
            if (selectedPlatform != StreamingPlatform.ALL && onDiscoverOnPortal != null) {
                TvSecondaryButton(
                    text = if (isDiscoveringPlatform) "Discovering…" else "Discover on Portal",
                    enabled = !isDiscoveringPlatform,
                    onClick = onDiscoverOnPortal
                )
            }
        }

        if (discoverStatusMessage.isNotBlank() && selectedPlatform != StreamingPlatform.ALL) {
            Text(
                text = discoverStatusMessage,
                color = TvColors.Accent,
                fontSize = 11.5.sp
            )
        }

        if (isSearchingSection || isLoadingMore || isDiscoveringPlatform) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = TvColors.Accent,
                trackColor = TvColors.SurfaceElevated
            )
        }

        if (groupedItems.isEmpty() && selectedPlatform != StreamingPlatform.ALL) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = if (isDiscoveringPlatform) {
                            "Searching TMDB & portal for ${selectedPlatform.label} titles…"
                        } else {
                            "No cached titles matched ${selectedPlatform.label} yet."
                        },
                        color = TvColors.TextSecondary,
                        fontSize = 14.sp
                    )
                    if (isDiscoveringPlatform) {
                        CircularProgressIndicator(color = TvColors.Accent, strokeWidth = 3.dp, modifier = Modifier.size(28.dp))
                    } else if (onDiscoverOnPortal != null) {
                        TvPrimaryButton(
                            text = "Discover ${selectedPlatform.label} on Portal",
                            onClick = onDiscoverOnPortal
                        )
                    }
                }
            }
        } else if (groupedItems.isEmpty() && (isLoadingMore || isSearchingSection)) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(color = TvColors.Accent, strokeWidth = 3.dp, modifier = Modifier.size(32.dp))
                    Text(
                        text = if (isSearchingSection) "Searching portal for \"$quickSearchQuery\"…" else "Loading titles from portal…",
                        color = TvColors.TextSecondary,
                        fontSize = 14.sp
                    )
                }
            }
        } else if (groupedItems.isEmpty() && quickSearchQuery.isNotBlank()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No matches for \"$quickSearchQuery\"", color = TvColors.TextSecondary, fontSize = 14.sp)
            }
        } else if (useRowView) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // LEFT: Dense 12–14-row list
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    contentPadding = PaddingValues(bottom = 18.dp),
                    modifier = Modifier
                        .weight(0.58f)
                        .fillMaxHeight()
                ) {
                    items(groupedItems, key = { it.primary.id }) { group ->
                        val item = group.primary
                        val displayName = if (group.variants.size > 1) group.primaryInfo.displayTitle else item.name
                        val variantBadge = SearchVariantGrouper.compactBadge(group.variants)
                        val pinned = group.variants.any { it.item.id in pinnedIds }
                        val wp = group.variants.mapNotNull { watchProgressById[it.item.id] }.maxByOrNull { it.lastPlayedAt }
                        val isFocused = previewGroup?.primary?.id == item.id
                        val is4k = group.variants.any {
                            it.item.name.contains("4K", ignoreCase = true) || it.item.name.contains("UHD", ignoreCase = true)
                        }
                        var rowHasFocus by remember { mutableStateOf(false) }
                        if (isFocused) {
                            DisposableEffect(item.id) {
                                focusedRowMounted = true
                                onDispose { focusedRowMounted = false }
                            }
                        }

                        Surface(
                            onClick = {
                                if (group.variants.size > 1) {
                                    activeVariantPicker = group
                                } else {
                                    onOpenItem(item)
                                }
                            },
                            onLongClick = {
                                lastPinOrigin = "ROW"
                                onRequestPinMenu(
                                    PinTarget(
                                        entityType = entityType,
                                        entityId = item.id,
                                        title = item.name,
                                        subtitle = listOfNotNull(item.year.takeIf { it.isNotBlank() }, formatRating(item.rating)?.let { "★ $it" }).joinToString(" • "),
                                        imageUrl = item.posterUrl,
                                        cmd = item.cmd,
                                        isCurrentlyPinned = pinned
                                    )
                                )
                            },
                            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(7.dp)),
                            colors = ClickableSurfaceDefaults.colors(
                                containerColor = if (isFocused) TvColors.SurfaceElevated else TvColors.Surface,
                                contentColor = TvColors.TextPrimary,
                                focusedContainerColor = Color.White,
                                focusedContentColor = TvColors.Background
                            ),
                            border = ClickableSurfaceDefaults.border(
                                border = Border(BorderStroke(1.dp, if (isFocused) TvColors.Accent.copy(alpha = 0.55f) else TvColors.Border.copy(alpha = 0.5f))),
                                focusedBorder = Border(BorderStroke(2.5.dp, TvColors.Accent))
                            ),
                            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.015f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(38.dp)
                                .then(if (isFocused) Modifier.focusRequester(focusedRowRequester) else Modifier)
                                .focusProperties {
                                    left = sidebarSelectedFocusRequester
                                    right = if (previewItem != null) previewPlayRequester else FocusRequester.Default
                                }
                                .onFocusChanged {
                                    rowHasFocus = it.isFocused || it.hasFocus
                                    if (rowHasFocus) focusedItemId = item.id
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(
                                            when {
                                                rowHasFocus -> TvColors.Background.copy(alpha = 0.14f)
                                                is4k -> TvColors.PinGold.copy(alpha = 0.18f)
                                                else -> TvColors.SurfaceElevated
                                            }
                                        )
                                        .padding(horizontal = 5.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = if (is4k) "4K" else "HD",
                                        color = when {
                                            rowHasFocus -> TvColors.Background
                                            is4k -> TvColors.PinGold
                                            else -> TvColors.Accent
                                        },
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(
                                    text = displayName,
                                    color = if (rowHasFocus) TvColors.Background else TvColors.TextPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (rowHasFocus || isFocused) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (variantBadge.isNotBlank()) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(if (rowHasFocus) TvColors.Background.copy(alpha = 0.14f) else TvColors.Accent.copy(alpha = 0.14f))
                                            .border(1.dp, if (rowHasFocus) TvColors.Background.copy(alpha = 0.4f) else TvColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(4.dp))
                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                    ) {
                                        Text(
                                            text = variantBadge,
                                            color = if (rowHasFocus) TvColors.Background else TvColors.Accent,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1
                                        )
                                    }
                                }
                                if (wp != null) {
                                    Text(
                                        text = "Recent",
                                        color = if (rowHasFocus) Color(0xFF0369A1) else TvColors.Accent,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                val rowEnrich = enrichmentFor(item)
                                val rowPlatform = TmdbPlatformNormalizer.formatRowBadge(rowEnrich, selectedPlatform)
                                if (rowPlatform.isNotBlank()) {
                                    Text(
                                        text = rowPlatform,
                                        color = if (rowHasFocus) Color(0xFF0F172A) else TvColors.Accent,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }
                                val rowRating = formatRating(item.rating) ?: formatRating(rowEnrich?.tmdbRating.orEmpty())
                                rowRating?.let { validRating ->
                                    Text(
                                        text = "★ $validRating",
                                        color = if (rowHasFocus) Color(0xFF92400E) else TvColors.PinGold,
                                        fontSize = 10.5.sp
                                    )
                                }
                                if (item.year.isNotBlank()) {
                                    Text(
                                        text = item.year,
                                        color = if (rowHasFocus) Color(0xFF334155) else TvColors.TextMuted,
                                        fontSize = 10.5.sp
                                    )
                                }
                                if (pinned) {
                                    Icon(
                                        Icons.Rounded.PushPin,
                                        contentDescription = null,
                                        tint = if (rowHasFocus) TvColors.Background else TvColors.PinGold,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                        }
                    }
                    if (quickSearchQuery.isBlank() && groupedItems.isNotEmpty()) {
                        item(key = "pagination_footer") {
                            Spacer(Modifier.height(6.dp))
                            VodPaginationFooter(
                                selectedPlatform = selectedPlatform,
                                isLoadingMore = isLoadingMore,
                                hasMorePages = hasMorePages,
                                loadMoreError = loadMoreError,
                                onLoadMore = onLoadMore,
                                isDiscoveringPlatform = isDiscoveringPlatform,
                                hasMoreDiscoverPages = hasMoreDiscoverPages,
                                onDiscoverOnPortal = onDiscoverOnPortal,
                                loadedCount = groupedItems.size
                            )
                        }
                    }
                }

                // RIGHT: Live Thumbnail & Metadata Preview Pane
                Box(
                    modifier = Modifier
                        .weight(0.42f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(12.dp))
                        .background(TvColors.Surface)
                        .border(1.dp, TvColors.Border, RoundedCornerShape(12.dp))
                        .padding(14.dp)
                ) {
                    if (previewItem != null) {
                        val wp = watchProgressById[previewItem.id]
                        val pinned = previewItem.id in pinnedIds
                        val pct = if (wp != null && wp.durationMs > 0L) (wp.positionMs.toFloat() / wp.durationMs).coerceIn(0f, 1f) else 0f
                        val previewEnrich = enrichmentFor(previewItem)
                        val platformBadge = TmdbPlatformNormalizer.formatBadge(previewEnrich)
                        val effectivePoster = previewItem.posterUrl.ifBlank { previewEnrich?.posterPath.orEmpty() }
                        val effectiveRating = formatRating(previewItem.rating) ?: formatRating(previewEnrich?.tmdbRating.orEmpty())
                        val effectiveOverview = previewItem.description.ifBlank { previewEnrich?.overview.orEmpty() }

                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            // Thumbnail + key meta row
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(136.dp)
                                        .height(198.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(
                                                    if (isSeries) Color(0xFF1E3A5F) else Color(0xFF2B234A),
                                                    TvColors.Background
                                                )
                                            )
                                        )
                                        .border(1.dp, TvColors.Border.copy(alpha = 0.6f), RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    // Always render fallback behind image so slow/failed posters never leave a blank hole
                                    Icon(
                                        imageVector = if (isSeries) Icons.Rounded.Tv else Icons.Rounded.Movie,
                                        contentDescription = null,
                                        tint = TvColors.Accent.copy(alpha = 0.55f),
                                        modifier = Modifier.size(44.dp)
                                    )
                                    if (effectivePoster.isNotBlank()) {
                                        AsyncImage(
                                            model = effectivePoster,
                                            contentDescription = previewItem.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = if (previewGroup.variants.size > 1) previewGroup.primaryInfo.displayTitle else previewItem.name,
                                        color = TvColors.TextPrimary,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (previewGroup.variants.size > 1) {
                                        val versionsText = previewGroup.variants
                                            .map { SearchVariantGrouper.optionLabel(it) }
                                            .distinct()
                                            .take(6)
                                            .joinToString(" • ")
                                        Text(
                                            text = "Versions: $versionsText",
                                            color = TvColors.Accent,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (platformBadge.isNotBlank()) {
                                        PlatformBadgePill(label = platformBadge)
                                    }
                                    val metaLine = listOfNotNull(
                                        previewItem.year.takeIf { it.isNotBlank() },
                                        previewItem.durationMinutes.takeIf { it > 0 }?.let { "${it} min" },
                                        effectiveRating?.let { "★ $it" }
                                    ).joinToString(" • ")
                                    if (metaLine.isNotBlank()) {
                                        Text(metaLine, color = TvColors.PinGold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                    if (previewItem.genresStr.isNotBlank()) {
                                        Text(
                                            text = previewItem.genresStr,
                                            color = TvColors.Accent,
                                            fontSize = 11.5.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (previewItem.country.isNotBlank()) {
                                        Text(
                                            text = "Country: ${previewItem.country}",
                                            color = TvColors.TextSecondary,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (previewItem.director.isNotBlank()) {
                                        Text(
                                            text = "Director: ${previewItem.director}",
                                            color = TvColors.TextSecondary,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (wp != null) {
                                        Text(
                                            text = if (wp.subtitle.isNotBlank()) "Last watched: ${wp.subtitle}" else "Recently watched",
                                            color = TvColors.TextSecondary,
                                            fontSize = 11.sp
                                        )
                                        if (pct > 0f) {
                                            LinearProgressIndicator(
                                                progress = { pct },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(4.dp)
                                                    .clip(RoundedCornerShape(2.dp)),
                                                color = TvColors.PinGold,
                                                trackColor = TvColors.Border
                                            )
                                        }
                                    }
                                }
                            }

                            if (previewItem.actors.isNotBlank()) {
                                Text(
                                    text = "Cast: ${previewItem.actors}",
                                    color = TvColors.TextMuted,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Text(
                                text = effectiveOverview.ifBlank { "No description provided by portal." },
                                color = if (effectiveOverview.isNotBlank()) TvColors.TextPrimary.copy(alpha = 0.9f) else TvColors.TextMuted,
                                fontSize = 12.5.sp,
                                lineHeight = 17.sp,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis
                            )

                            Spacer(Modifier.weight(1f))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TvPrimaryButton(
                                    text = if (wp != null && pct > 0.05f) "Resume" else if (isSeries) "Episodes" else "Play",
                                    onClick = {
                                        if (previewGroup.variants.size > 1) {
                                            activeVariantPicker = previewGroup
                                        } else {
                                            onOpenItem(previewItem)
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .focusRequester(previewPlayRequester)
                                        .focusProperties {
                                            if (focusedRowMounted) left = focusedRowRequester
                                        }
                                )
                                TvSecondaryButton(
                                    text = if (pinned) "Pinned" else "Pin",
                                    icon = Icons.Rounded.PushPin,
                                    iconTint = if (pinned) TvColors.PinGold else null,
                                    modifier = Modifier.focusRequester(previewPinRequester),
                                    onClick = {
                                        lastPinOrigin = "PREVIEW"
                                        onRequestPinMenu(
                                            PinTarget(
                                                entityType = entityType,
                                                entityId = previewItem.id,
                                                title = previewItem.name,
                                                subtitle = previewItem.year,
                                                imageUrl = previewItem.posterUrl,
                                                cmd = previewItem.cmd,
                                                isCurrentlyPinned = pinned
                                            )
                                        )
                                    }
                                )
                            }
                            Text(
                                "Long-press OK on any row to add to a custom shelf.",
                                color = TvColors.TextMuted,
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(minSize = 128.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(groupedItems, key = { it.primary.id }) { group ->
                    val item = group.primary
                    val displayName = if (group.variants.size > 1) group.primaryInfo.displayTitle else item.name
                    val variantBadge = SearchVariantGrouper.compactBadge(group.variants)
                    val pinned = group.variants.any { it.item.id in pinnedIds }
                    val itemEnrich = enrichmentFor(item)
                    val meta = listOfNotNull(
                        item.year.takeIf { it.isNotBlank() },
                        (formatRating(item.rating) ?: formatRating(itemEnrich?.tmdbRating.orEmpty()))?.let { "★ $it" },
                        variantBadge.takeIf { it.isNotBlank() },
                        TmdbPlatformNormalizer.formatRowBadge(itemEnrich, selectedPlatform).takeIf { it.isNotBlank() }
                    ).joinToString(" • ")

                    MediaPosterCard(
                        title = displayName,
                        subtitle = meta,
                        posterUrl = item.posterUrl.ifBlank { itemEnrich?.posterPath.orEmpty() },
                        isSeries = isSeries,
                        isPinned = pinned,
                        onClick = {
                            if (group.variants.size > 1) {
                                activeVariantPicker = group
                            } else {
                                onOpenItem(item)
                            }
                        },
                        onLongClick = {
                            onRequestPinMenu(
                                PinTarget(
                                    entityType = entityType,
                                    entityId = item.id,
                                    title = displayName,
                                    subtitle = meta,
                                    imageUrl = item.posterUrl,
                                    cmd = item.cmd,
                                    isCurrentlyPinned = pinned
                                )
                            )
                        }
                    )
                }
                if (quickSearchQuery.isBlank() && groupedItems.isNotEmpty()) {
                    item(key = "grid_pagination_footer", span = { GridItemSpan(maxLineSpan) }) {
                        Spacer(Modifier.height(8.dp))
                        VodPaginationFooter(
                            selectedPlatform = selectedPlatform,
                            isLoadingMore = isLoadingMore,
                            hasMorePages = hasMorePages,
                            loadMoreError = loadMoreError,
                            onLoadMore = onLoadMore,
                            isDiscoveringPlatform = isDiscoveringPlatform,
                            hasMoreDiscoverPages = hasMoreDiscoverPages,
                            onDiscoverOnPortal = onDiscoverOnPortal,
                            loadedCount = groupedItems.size
                        )
                    }
                }
            }
        }
        }

        activeVariantPicker?.let { group ->
            MediaVariantPickerDialog(
                group = group,
                onSelect = { variant ->
                    activeVariantPicker = null
                    onOpenItem(variant.item)
                },
                onDismiss = { activeVariantPicker = null }
            )
        }
    }
}

@Composable
private fun VodPaginationFooter(
    selectedPlatform: StreamingPlatform,
    isLoadingMore: Boolean,
    hasMorePages: Boolean,
    loadMoreError: String?,
    onLoadMore: (() -> Unit)?,
    isDiscoveringPlatform: Boolean,
    hasMoreDiscoverPages: Boolean,
    onDiscoverOnPortal: (() -> Unit)?,
    loadedCount: Int
) {
    if (selectedPlatform == StreamingPlatform.ALL) {
        when {
            isLoadingMore -> {
                VodLoadingBanner(text = "Loading next pages from portal…")
            }
            loadMoreError != null && onLoadMore != null -> {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = loadMoreError,
                        color = TvColors.LiveRed,
                        fontSize = 11.5.sp
                    )
                    TvSecondaryButton(
                        text = "Retry Loading More",
                        onClick = onLoadMore,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            hasMorePages && onLoadMore != null -> {
                TvSecondaryButton(
                    text = "Load More from Portal",
                    onClick = onLoadMore,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            !hasMorePages && loadedCount > 0 -> {
                Text(
                    text = "All ${"%,d".format(loadedCount)} items loaded",
                    color = TvColors.TextMuted,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
            }
        }
    } else if (loadedCount > 0) {
        when {
            isDiscoveringPlatform -> {
                VodLoadingBanner(text = "Loading more ${selectedPlatform.label} from portal…")
            }
            hasMoreDiscoverPages && onDiscoverOnPortal != null -> {
                TvSecondaryButton(
                    text = "Load More ${selectedPlatform.label} from Portal",
                    onClick = onDiscoverOnPortal,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            !hasMoreDiscoverPages -> {
                Text(
                    text = "All ${selectedPlatform.label} TMDB pages checked (${"%,d".format(loadedCount)} matches)",
                    color = TvColors.TextMuted,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun VodLoadingBanner(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(TvColors.SurfaceElevated)
            .border(1.5.dp, TvColors.Accent, RoundedCornerShape(8.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularProgressIndicator(
            color = TvColors.Accent,
            strokeWidth = 2.5.dp,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            color = TvColors.TextPrimary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun PlatformBadgePill(
    label: String,
    modifier: Modifier = Modifier
) {
    if (label.isBlank()) return
    val l = label.lowercase()
    val tint = when {
        "netflix" in l -> Color(0xFFE50914)
        "hbo" in l || Regex("\\bmax\\b").containsMatchIn(l) -> Color(0xFF9333EA)
        "hulu" in l -> Color(0xFF1CE783)
        "prime" in l -> Color(0xFF00A8E1)
        "disney" in l || "hotstar" in l || "starplus" in l -> Color(0xFF38BDF8)
        "apple" in l -> Color(0xFFE2E8F0)
        "peacock" in l || "paramount" in l -> Color(0xFF60A5FA)
        "sony" in l || "zee" in l || "colors" in l -> Color(0xFFFBBF24)
        else -> TvColors.Accent
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(tint.copy(alpha = 0.16f))
            .border(1.dp, tint.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 2.5.dp)
    ) {
        Text(
            text = label,
            color = tint,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PlatformFilterChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) TvColors.Accent else TvColors.Surface,
            contentColor = if (selected) TvColors.Background else TvColors.TextSecondary,
            focusedContainerColor = Color.White,
            focusedContentColor = TvColors.Background
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, if (selected) TvColors.Accent else TvColors.Border)),
            focusedBorder = Border(BorderStroke(2.dp, TvColors.Accent))
        ),
        modifier = modifier
    ) {
        Text(
            text = label,
            color = TvLocalContentColor.current,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun CategoryPill(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(16.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) TvColors.SurfaceElevated else TvColors.Surface,
            contentColor = if (selected) TvColors.Accent else TvColors.TextPrimary,
            focusedContainerColor = Color.White,
            focusedContentColor = TvColors.Background
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, if (selected) TvColors.Accent else TvColors.Border)),
            focusedBorder = Border(BorderStroke(2.dp, TvColors.Accent))
        ),
        modifier = modifier
    ) {
        Text(
            text = label,
            color = TvLocalContentColor.current,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
        )
    }
}

@Composable
fun SeriesDetailScreen(
    title: String,
    description: String,
    meta: String,
    platformBadge: String = "",
    isPinned: Boolean,
    seasons: List<StalkerSeason>,
    selectedSeasonIndex: Int,
    episodes: List<StalkerEpisode>,
    watchedEpisodeIds: Set<String>,
    resumeEpisodeId: String = "",
    isLoadingSeasons: Boolean = false,
    isLoadingEpisodes: Boolean = false,
    isTopOverlay: Boolean = true,
    restoreFocusTick: Int = 0,
    onSelectSeason: (Int) -> Unit,
    onPlayEpisode: (StalkerSeason, StalkerEpisode) -> Unit,
    onTogglePin: () -> Unit,
    onBack: () -> Unit
) {
    val playFocusRequester = remember { FocusRequester() }
    BackHandler(enabled = isTopOverlay) { onBack() }
    LaunchedEffect(Unit) {
        delay(40L)
        runCatching { playFocusRequester.requestFocus() }
    }
    LaunchedEffect(restoreFocusTick, isTopOverlay) {
        if (restoreFocusTick > 0 && isTopOverlay) {
            delay(40L)
            runCatching { playFocusRequester.requestFocus() }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = title, color = TvColors.TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                if (platformBadge.isNotBlank()) {
                    PlatformBadgePill(label = platformBadge)
                }
                if (meta.isNotBlank()) {
                    Text(text = meta, color = TvColors.Accent, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
                if (description.isNotBlank()) {
                    Text(
                        text = description,
                        color = TvColors.TextSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.fillMaxWidth(0.75f)
                    )
                }
                val resumeEpisode = remember(episodes, resumeEpisodeId) {
                    if (resumeEpisodeId.isNotBlank()) episodes.firstOrNull { it.id == resumeEpisodeId } else null
                }
                val primaryEpisode = resumeEpisode ?: episodes.firstOrNull()
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvPrimaryButton(
                        text = when {
                            isLoadingSeasons || isLoadingEpisodes -> "Loading…"
                            resumeEpisode != null -> "Resume E${resumeEpisode.episodeNumber.toString().padStart(2, '0')}"
                            primaryEpisode != null -> "Play Episode ${primaryEpisode.episodeNumber}"
                            else -> "Play Episode 1"
                        },
                        modifier = Modifier.focusRequester(playFocusRequester),
                        onClick = {
                            if (isLoadingSeasons || isLoadingEpisodes) return@TvPrimaryButton
                            val s = seasons.getOrNull(selectedSeasonIndex)
                            val ep = primaryEpisode
                            if (s != null && ep != null) onPlayEpisode(s, ep)
                        }
                    )
                    TvSecondaryButton(
                        text = if (isPinned) "Pinned to Watchlist" else "+ Pin to Watchlist",
                        onClick = onTogglePin
                    )
                    TvSecondaryButton(text = "Back", onClick = onBack)
                }
            }
        }

        if (isLoadingSeasons) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(vertical = 12.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = TvColors.Accent)
                    Text("Loading seasons…", color = TvColors.TextSecondary, fontSize = 13.sp)
                }
            }
        } else if (seasons.isNotEmpty()) {
            item {
                Column {
                    SectionHeader("Seasons")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(seasons.size) { idx ->
                            CategoryPill(
                                label = seasons[idx].title,
                                selected = idx == selectedSeasonIndex,
                                onClick = { onSelectSeason(idx) }
                            )
                        }
                    }
                }
            }
        }

        if (isLoadingEpisodes) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(vertical = 10.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = TvColors.Accent)
                    Text("Loading episodes…", color = TvColors.TextSecondary, fontSize = 13.sp)
                }
            }
        } else if (episodes.isNotEmpty()) {
            item { SectionHeader("Episodes", "${episodes.size}") }
            items(episodes, key = { it.id }) { ep ->
                val watched = ep.id in watchedEpisodeIds
                var epHasFocus by remember { mutableStateOf(false) }
                Surface(
                    onClick = {
                        seasons.getOrNull(selectedSeasonIndex)?.let { onPlayEpisode(it, ep) }
                    },
                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
                    colors = ClickableSurfaceDefaults.colors(
                        containerColor = TvColors.Surface,
                        contentColor = TvColors.TextPrimary,
                        focusedContainerColor = Color.White,
                        focusedContentColor = TvColors.Background
                    ),
                    border = ClickableSurfaceDefaults.border(
                        border = Border(BorderStroke(1.dp, TvColors.Border)),
                        focusedBorder = Border(BorderStroke(2.5.dp, TvColors.Accent))
                    ),
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1.015f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { epHasFocus = it.isFocused || it.hasFocus }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "E${ep.episodeNumber.toString().padStart(2, '0')}",
                                color = if (epHasFocus) Color(0xFF0369A1) else TvColors.Accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.width(40.dp)
                            )
                            Column {
                                Text(
                                    text = ep.title,
                                    color = if (epHasFocus) TvColors.Background else TvColors.TextPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (epHasFocus) FontWeight.Bold else FontWeight.Medium
                                )
                                if (ep.description.isNotBlank()) {
                                    Text(
                                        text = ep.description,
                                        color = if (epHasFocus) Color(0xFF334155) else TvColors.TextSecondary,
                                        fontSize = 11.sp,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                        if (watched) {
                            Text("WATCHED", color = if (epHasFocus) Color(0xFF15803D) else TvColors.Success, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
