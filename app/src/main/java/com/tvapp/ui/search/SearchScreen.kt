package com.tvapp.ui.search

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.LocalContentColor as TvLocalContentColor
import androidx.tv.material3.Surface
import coil.compose.AsyncImage
import com.tvapp.data.companion.QrCodeGenerator
import com.tvapp.data.local.CategoryType
import com.tvapp.data.local.MediaEnrichmentEntity
import com.tvapp.data.local.MediaItemEntity
import com.tvapp.data.local.PinEntityType
import com.tvapp.data.local.WatchProgressEntity
import com.tvapp.data.tmdb.TmdbPlatformNormalizer
import com.tvapp.domain.GroupedMediaSearchHit
import com.tvapp.domain.MediaVariantItem
import com.tvapp.domain.NameNormalizer
import com.tvapp.domain.SearchFilter
import com.tvapp.domain.SearchResultsState
import com.tvapp.domain.SearchVariantGrouper
import com.tvapp.ui.components.MediaVariantPickerDialog
import com.tvapp.ui.components.PinTarget
import com.tvapp.ui.components.SectionHeader
import com.tvapp.ui.components.TvPrimaryButton
import com.tvapp.ui.components.TvSecondaryButton
import com.tvapp.ui.components.TvTextField
import com.tvapp.ui.theme.TvColors
import com.tvapp.ui.vod.PlatformBadgePill
import kotlinx.coroutines.delay

private val QUICK_DISCOVERY_PILLS = listOf("Willow", "Sony", "ESPN", "NFL", "UFC", "4K")

private data class FocusedSearchPreview(
    val key: String,
    val title: String,
    val badge: String,
    val meta: String,
    val description: String,
    val imageUrl: String,
    val isSeries: Boolean = false,
    val isLive: Boolean = false,
    val isCategory: Boolean = false,
    val mediaItem: MediaItemEntity? = null,
    val platformBadge: String = "",
    val variantBadge: String = "",
    val variants: List<MediaVariantItem> = emptyList()
)

/**
 * Clean, Gboard-unified TV Search UX:
 * - Single top bar: wide TvTextField (opens Gboard only when OK is pressed, hides cleanly on Search/Done)
 *   + Clear + Voice + Phone (modal QR) + Pin
 * - Filter pills + inline autocomplete suggestions strip
 * - Full-width Master-Detail split when results are shown: dense rows on the left + rich preview pane on the right
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SearchScreen(
    query: String,
    filter: SearchFilter,
    results: SearchResultsState,
    enrichmentsByKey: Map<String, MediaEnrichmentEntity> = emptyMap(),
    categoryTitleById: Map<String, String> = emptyMap(),
    recentChannelTimestamps: Map<String, Long> = emptyMap(),
    movieProgressById: Map<String, WatchProgressEntity> = emptyMap(),
    seriesProgressById: Map<String, WatchProgressEntity> = emptyMap(),
    autocompleteSuggestions: List<String>,
    vocabulary: List<String>,
    recentSearches: List<String>,
    pinnedKeys: Set<String>,
    isCurrentQueryPinned: Boolean,
    phoneCompanionUrl: String?,
    restoreFocusTick: Int = 0,
    contentFocusRequester: FocusRequester = remember { FocusRequester() },
    sidebarSelectedFocusRequester: FocusRequester = remember { FocusRequester() },
    onQueryChange: (String) -> Unit,
    onFilterChange: (SearchFilter) -> Unit,
    onFocusMediaItem: (MediaItemEntity) -> Unit = {},
    onPinCurrentSearch: () -> Unit,
    onSubmitRecent: (String) -> Unit,
    onPlayChannel: (channelId: String, title: String, cmd: String) -> Unit,
    onOpenMedia: (isSeries: Boolean, id: String, title: String, cmd: String) -> Unit,
    onOpenCategory: (type: String, id: String) -> Unit,
    onOpenPhoneModal: () -> Unit = {},
    onRequestPinMenu: (PinTarget) -> Unit
) {
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var focusedPreview by remember(query, filter) { mutableStateOf<FocusedSearchPreview?>(null) }
    var activeVariantPicker by remember(query, filter) { mutableStateOf<GroupedMediaSearchHit?>(null) }
    var sortByRecent by remember { mutableStateOf(true) }
    var focusFirstResultTick by remember { mutableIntStateOf(0) }
    val focusedResultRequester = remember { FocusRequester() }
    val phoneBtnRequester = remember { FocusRequester() }

    val sortedChannels = remember(results.channels, recentChannelTimestamps, sortByRecent) {
        if (!sortByRecent) results.channels
        else results.channels.sortedWith(
            compareByDescending<com.tvapp.domain.ChannelSearchHit> { recentChannelTimestamps[it.channel.id] ?: 0L }
                .thenByDescending { it.score }
        )
    }
    val groupedMovies = remember(results.movies, categoryTitleById, movieProgressById, sortByRecent) {
        val raw = SearchVariantGrouper.group(results.movies, categoryTitleById)
        if (!sortByRecent) raw
        else raw.sortedWith(
            compareByDescending<GroupedMediaSearchHit> { g ->
                g.variants.maxOfOrNull { movieProgressById[it.item.id]?.lastPlayedAt ?: 0L } ?: 0L
            }
                .thenByDescending { g ->
                    g.primary.year.take(4).toIntOrNull()
                        ?: g.primaryInfo.year.take(4).toIntOrNull()
                        ?: 0
                }
                .thenByDescending { it.score }
        )
    }
    val groupedSeries = remember(results.series, categoryTitleById, seriesProgressById, sortByRecent) {
        val raw = SearchVariantGrouper.group(results.series, categoryTitleById)
        if (!sortByRecent) raw
        else raw.sortedWith(
            compareByDescending<GroupedMediaSearchHit> { g ->
                g.variants.maxOfOrNull { seriesProgressById[it.item.id]?.lastPlayedAt ?: 0L } ?: 0L
            }
                .thenByDescending { g ->
                    g.primary.year.take(4).toIntOrNull()
                        ?: g.primaryInfo.year.take(4).toIntOrNull()
                        ?: 0
                }
                .thenByDescending { it.score }
        )
    }
    val preferMediaBeforeLive = remember(query, results.smartSearchNote, groupedMovies.size, groupedSeries.size) {
        val qLower = query.lowercase()
        val asksForLive = qLower.contains("live") || qLower.contains("channel") || qLower.contains("sports") ||
            qLower.contains("espn") || qLower.contains("nfl") || qLower.contains("nba") || qLower.contains("cricket")
        !asksForLive && results.smartSearchNote.isNotBlank() && (groupedMovies.isNotEmpty() || groupedSeries.isNotEmpty())
    }

    fun enrichmentFor(item: MediaItemEntity): MediaEnrichmentEntity? {
        val key = NameNormalizer.tmdbCacheKey(
            type = if (item.isSeries) "tv" else "movie",
            name = item.name,
            originalName = item.originalName,
            year = item.year
        )
        return enrichmentsByKey[key]
    }

    LaunchedEffect(restoreFocusTick) {
        if (restoreFocusTick > 0) {
            delay(40L)
            runCatching { focusedResultRequester.requestFocus() }
                .onFailure { runCatching { contentFocusRequester.requestFocus() } }
        }
    }

    LaunchedEffect(focusFirstResultTick) {
        if (focusFirstResultTick > 0) {
            delay(60L)
            runCatching { focusedResultRequester.requestFocus() }
        }
    }

    val voiceAvailable = remember(context) {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).resolveActivity(context.packageManager) != null
    }
    val voiceLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) {
                keyboardController?.hide()
                onQueryChange(spoken.trim())
                onSubmitRecent(spoken.trim())
                focusFirstResultTick++
            }
        }
    }

    val defaultPreview = remember(sortedChannels, groupedMovies, groupedSeries, results.categories, preferMediaBeforeLive, enrichmentsByKey) {
        val firstChannelPreview = sortedChannels.firstOrNull()?.let { hit ->
            val ch = hit.channel
            FocusedSearchPreview(
                key = "ch_${ch.id}",
                title = ch.cleanName,
                badge = "LIVE",
                meta = "CH ${ch.number}",
                description = hit.nowPlaying.ifBlank { "Live broadcast ready to play." },
                imageUrl = ch.logoUrl,
                isLive = true
            )
        }
        val firstMoviePreview = groupedMovies.firstOrNull()?.let { g ->
            val m = g.primary
            val enr = enrichmentFor(m)
            FocusedSearchPreview(
                key = "m_${m.id}",
                title = if (g.variants.size > 1) g.primaryInfo.displayTitle else m.name,
                badge = "MOVIE",
                meta = buildMediaMeta(m.year.ifBlank { g.primaryInfo.year }, validRatingOrNull(m.rating) ?: enr?.tmdbRating.orEmpty(), m.genresStr, m.director),
                description = m.description.ifBlank { enr?.overview.orEmpty() }.ifBlank { "No description provided by portal." },
                imageUrl = m.posterUrl.ifBlank { enr?.posterPath.orEmpty() },
                mediaItem = m,
                platformBadge = TmdbPlatformNormalizer.formatBadge(enr),
                variantBadge = SearchVariantGrouper.compactBadge(g.variants),
                variants = g.variants
            )
        }
        val firstSeriesPreview = groupedSeries.firstOrNull()?.let { g ->
            val s = g.primary
            val enr = enrichmentFor(s)
            FocusedSearchPreview(
                key = "s_${s.id}",
                title = if (g.variants.size > 1) g.primaryInfo.displayTitle else s.name,
                badge = "SERIES",
                meta = buildMediaMeta(s.year.ifBlank { g.primaryInfo.year }, validRatingOrNull(s.rating) ?: enr?.tmdbRating.orEmpty(), s.genresStr, s.director),
                description = s.description.ifBlank { enr?.overview.orEmpty() }.ifBlank { "No description provided by portal." },
                imageUrl = s.posterUrl.ifBlank { enr?.posterPath.orEmpty() },
                isSeries = true,
                mediaItem = s,
                platformBadge = TmdbPlatformNormalizer.formatBadge(enr),
                variantBadge = SearchVariantGrouper.compactBadge(g.variants),
                variants = g.variants
            )
        }
        val firstCatPreview = results.categories.firstOrNull()?.let { hit ->
            val c = hit.category
            FocusedSearchPreview(
                key = "cat_${c.type}_${c.id}",
                title = c.cleanTitle,
                badge = "GROUP",
                meta = when (c.type) {
                    CategoryType.LIVE -> "Live TV Group"
                    CategoryType.VOD -> "Movie Category"
                    else -> "Series Category"
                },
                description = "Open this group to browse all titles inside.",
                imageUrl = "",
                isCategory = true
            )
        }
        if (preferMediaBeforeLive) {
            firstMoviePreview ?: firstSeriesPreview ?: firstChannelPreview ?: firstCatPreview
        } else {
            firstChannelPreview ?: firstMoviePreview ?: firstSeriesPreview ?: firstCatPreview
        }
    }
    val activePreview = focusedPreview?.let { fp ->
        val mi = fp.mediaItem
        if (mi != null) {
            val enr = enrichmentFor(mi)
            fp.copy(
                platformBadge = TmdbPlatformNormalizer.formatBadge(enr),
                imageUrl = fp.imageUrl.ifBlank { enr?.posterPath.orEmpty() },
                description = if (fp.description == "No description provided by portal." && !enr?.overview.isNullOrBlank()) {
                    enr!!.overview
                } else fp.description
            )
        } else fp
    } ?: defaultPreview

    LaunchedEffect(activePreview?.key) {
        activePreview?.mediaItem?.let(onFocusMediaItem)
    }

    val visibleFilters = remember {
        listOf(SearchFilter.ALL, SearchFilter.LIVE, SearchFilter.MOVIES, SearchFilter.SERIES)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // TOP BAR: Gboard-unified wide search box + Clear + Voice + Phone QR + Pin
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TvTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = "Search channels, sports, movies, series…",
                imeAction = ImeAction.Search,
                onSubmit = { submitted ->
                    keyboardController?.hide()
                    if (submitted.isNotBlank()) {
                        onSubmitRecent(submitted.trim())
                        focusFirstResultTick++
                    }
                },
                leadingIcon = {
                    Icon(
                        Icons.Rounded.Search,
                        contentDescription = null,
                        tint = TvColors.Accent,
                        modifier = Modifier.size(18.dp)
                    )
                },
                modifier = Modifier
                    .weight(1f)
                    .focusProperties { left = sidebarSelectedFocusRequester }
            )
            if (query.isNotBlank()) {
                TvSecondaryButton(
                    text = "Clear",
                    onClick = {
                        keyboardController?.hide()
                        onQueryChange("")
                    }
                )
            }
            if (voiceAvailable) {
                TvSecondaryButton(
                    text = "Voice",
                    icon = Icons.Rounded.Mic,
                    onClick = {
                        keyboardController?.hide()
                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            putExtra(RecognizerIntent.EXTRA_PROMPT, "Search Live TV, Sports, Movies & Series")
                        }
                        runCatching { voiceLauncher.launch(intent) }
                    }
                )
            }
            TvSecondaryButton(
                text = "Phone",
                icon = Icons.Rounded.QrCode2,
                onClick = {
                    keyboardController?.hide()
                    onOpenPhoneModal()
                },
                modifier = Modifier.focusRequester(phoneBtnRequester)
            )
            if (query.isNotBlank()) {
                TvPrimaryButton(
                    text = if (isCurrentQueryPinned) "Pinned" else "Pin",
                    icon = Icons.Rounded.PushPin,
                    containerColor = if (isCurrentQueryPinned) TvColors.PinGold else TvColors.SurfaceElevated,
                    contentColor = if (isCurrentQueryPinned) TvColors.Background else TvColors.TextPrimary,
                    onClick = onPinCurrentSearch
                )
            }
        }

        // FILTER + AUTOCOMPLETE STRIP
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                visibleFilters.forEach { f ->
                    val selected = f == filter
                    Surface(
                        onClick = { onFilterChange(f) },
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
                        ),
                        modifier = if (f == SearchFilter.ALL) Modifier.focusProperties { left = sidebarSelectedFocusRequester } else Modifier
                    ) {
                        Text(
                            text = f.label,
                            color = TvLocalContentColor.current,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                }

                Spacer(Modifier.width(4.dp))
                Surface(
                    onClick = { sortByRecent = !sortByRecent },
                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
                    colors = ClickableSurfaceDefaults.colors(
                        containerColor = if (sortByRecent) TvColors.SurfaceElevated else TvColors.Surface,
                        contentColor = if (sortByRecent) TvColors.Accent else TvColors.TextSecondary,
                        focusedContainerColor = Color.White,
                        focusedContentColor = TvColors.Background
                    ),
                    border = ClickableSurfaceDefaults.border(
                        border = Border(BorderStroke(1.dp, if (sortByRecent) TvColors.Accent.copy(alpha = 0.6f) else TvColors.Border)),
                        focusedBorder = Border(BorderStroke(2.dp, TvColors.Accent))
                    )
                ) {
                    Text(
                        text = if (sortByRecent) "Sort: Recent" else "Sort: Best Match",
                        color = TvLocalContentColor.current,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }

                if (query.isNotBlank() && autocompleteSuggestions.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(autocompleteSuggestions.take(4), key = { "ac_$it" }) { sug ->
                            Surface(
                                onClick = {
                                    keyboardController?.hide()
                                    onQueryChange(sug)
                                    onSubmitRecent(sug)
                                    focusFirstResultTick++
                                },
                                shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
                                colors = ClickableSurfaceDefaults.colors(
                                    containerColor = TvColors.SurfaceElevated,
                                    contentColor = TvColors.Accent,
                                    focusedContainerColor = Color.White,
                                    focusedContentColor = TvColors.Background
                                ),
                                border = ClickableSurfaceDefaults.border(
                                    border = Border(BorderStroke(1.dp, TvColors.Accent.copy(alpha = 0.45f))),
                                    focusedBorder = Border(BorderStroke(2.dp, TvColors.Accent))
                                )
                            ) {
                                Text(
                                    text = sug,
                                    color = TvLocalContentColor.current,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (query.isNotBlank() && results.isSearchingPortal) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp, color = TvColors.Accent)
                    Text(
                        text = if (results.smartSearchNote.isNotBlank()) "Smart discovering on portal…" else "Searching portal…",
                        color = TvColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
            } else if (query.isNotBlank() && results.smartSearchNote.isNotBlank()) {
                Text(
                    text = results.smartSearchNote,
                    color = TvColors.Accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(TvColors.Accent.copy(alpha = 0.14f))
                        .padding(horizontal = 9.dp, vertical = 3.dp)
                )
            }
        }

        if (query.isNotBlank() && results.isSearchingPortal) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = TvColors.Accent,
                trackColor = TvColors.SurfaceElevated
            )
        }

        // MAIN CONTENT (full screen width!)
        if (query.isBlank()) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (recentSearches.isNotEmpty()) {
                    Column {
                        SectionHeader("Recent Searches")
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(recentSearches.size, key = { idx -> "rec_${recentSearches[idx]}" }) { idx ->
                                val term = recentSearches[idx]
                                TvSecondaryButton(
                                    text = term,
                                    onClick = {
                                        onQueryChange(term)
                                        focusFirstResultTick++
                                    },
                                    modifier = if (idx == 0) Modifier.focusProperties { left = sidebarSelectedFocusRequester } else Modifier
                                )
                            }
                        }
                    }
                }
                Column {
                    SectionHeader("Quick Picks")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(QUICK_DISCOVERY_PILLS.size, key = { idx -> QUICK_DISCOVERY_PILLS[idx] }) { idx ->
                            val term = QUICK_DISCOVERY_PILLS[idx]
                            TvSecondaryButton(
                                text = term,
                                onClick = {
                                    onQueryChange(term)
                                    focusFirstResultTick++
                                },
                                modifier = if (idx == 0) Modifier.focusProperties { left = sidebarSelectedFocusRequester } else Modifier
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = if (!phoneCompanionUrl.isNullOrBlank()) {
                        "Phone remote: $phoneCompanionUrl  •  Select Phone above for QR"
                    } else {
                        "Select Phone above to search from your phone"
                    },
                    color = TvColors.TextMuted,
                    fontSize = 11.5.sp
                )
            }
        } else if (results.isEmpty && results.isSearchingPortal) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(TvColors.Surface)
                        .border(1.dp, TvColors.Border, RoundedCornerShape(14.dp))
                        .padding(horizontal = 32.dp, vertical = 24.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(34.dp),
                        strokeWidth = 3.dp,
                        color = TvColors.Accent
                    )
                    Text(
                        text = if (results.smartSearchNote.isNotBlank()) {
                            "Smart searching portal for \"$query\"…"
                        } else {
                            "Searching portal for \"$query\"…"
                        },
                        color = TvColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = results.smartSearchNote.ifBlank { "Checking Movies, TV Series & Live TV…" },
                        color = TvColors.TextSecondary,
                        fontSize = 12.5.sp
                    )
                }
            }
        } else if (results.isEmpty && !results.isSearchingPortal) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text("No matches for \"$query\"", color = TvColors.TextSecondary, fontSize = 15.sp)
            }
        } else {
            // Full-width Master-Detail Split: dense rows on left + rich preview inspector on right
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .weight(0.58f)
                        .fillMaxHeight()
                ) {
                    if (results.isSearchingPortal) {
                        item(key = "hdr_loading_banner") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(TvColors.Accent.copy(alpha = 0.14f))
                                    .border(1.dp, TvColors.Accent.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = TvColors.Accent
                                )
                                Text(
                                    text = if (results.smartSearchNote.isNotBlank()) {
                                        "${results.smartSearchNote} — finding more movies & series on portal…"
                                    } else {
                                        "Searching portal for more Movies & Series…"
                                    },
                                    color = TvColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                    if (!preferMediaBeforeLive && sortedChannels.isNotEmpty()) {
                        item(key = "hdr_live") {
                            SectionHeader("Live TV", "${sortedChannels.size}")
                        }
                        items(sortedChannels, key = { "ch_${it.channel.id}" }) { hit ->
                            val ch = hit.channel
                            val pinned = "${PinEntityType.CHANNEL}:${ch.id}" in pinnedKeys
                            val preview = FocusedSearchPreview(
                                key = "ch_${ch.id}",
                                title = ch.cleanName,
                                badge = "LIVE",
                                meta = "CH ${ch.number}",
                                description = hit.nowPlaying.ifBlank { "Live broadcast ready to play." },
                                imageUrl = ch.logoUrl,
                                isLive = true
                            )
                            SearchResultRow(
                                preview = preview,
                                rightMeta = hit.nowPlaying.ifBlank { "CH ${ch.number}" },
                                isPinned = pinned,
                                isSelected = activePreview?.key == preview.key,
                                focusRequester = if (activePreview?.key == preview.key) focusedResultRequester else null,
                                leftFocusRequester = sidebarSelectedFocusRequester,
                                onFocus = { focusedPreview = preview },
                                onClick = {
                                    keyboardController?.hide()
                                    onSubmitRecent(query)
                                    onPlayChannel(ch.id, ch.cleanName, ch.cmd)
                                },
                                onLongClick = {
                                    onRequestPinMenu(
                                        PinTarget(
                                            entityType = PinEntityType.CHANNEL,
                                            entityId = ch.id,
                                            title = ch.cleanName,
                                            subtitle = hit.nowPlaying,
                                            imageUrl = ch.logoUrl,
                                            cmd = ch.cmd,
                                            isCurrentlyPinned = pinned
                                        )
                                    )
                                }
                            )
                        }
                    }

                    if (groupedMovies.isNotEmpty()) {
                        item(key = "hdr_movies") {
                            Spacer(Modifier.height(6.dp))
                            SectionHeader("Movies", "${groupedMovies.size}")
                        }
                        items(groupedMovies, key = { "m_${it.primary.id}" }) { g ->
                            val m = g.primary
                            val enr = enrichmentFor(m)
                            val pinned = "${PinEntityType.MOVIE}:${m.id}" in pinnedKeys
                            val effRating = validRatingOrNull(m.rating) ?: validRatingOrNull(enr?.tmdbRating.orEmpty())
                            val meta = buildMediaMeta(m.year.ifBlank { g.primaryInfo.year }, effRating.orEmpty(), m.genresStr, m.director)
                            val variantBadge = SearchVariantGrouper.compactBadge(g.variants)
                            val preview = FocusedSearchPreview(
                                key = "m_${m.id}",
                                title = if (g.variants.size > 1) g.primaryInfo.displayTitle else m.name,
                                badge = "MOVIE",
                                meta = meta,
                                description = m.description.ifBlank { enr?.overview.orEmpty() }.ifBlank { "No description provided by portal." },
                                imageUrl = m.posterUrl.ifBlank { enr?.posterPath.orEmpty() },
                                mediaItem = m,
                                platformBadge = TmdbPlatformNormalizer.formatBadge(enr),
                                variantBadge = variantBadge,
                                variants = g.variants
                            )
                            SearchResultRow(
                                preview = preview,
                                rightMeta = listOfNotNull(
                                    m.year.ifBlank { g.primaryInfo.year }.takeIf { it.isNotBlank() },
                                    effRating?.let { "★ $it" }
                                ).joinToString(" • "),
                                isPinned = pinned,
                                isSelected = activePreview?.key == preview.key,
                                focusRequester = if (activePreview?.key == preview.key) focusedResultRequester else null,
                                leftFocusRequester = sidebarSelectedFocusRequester,
                                onFocus = { focusedPreview = preview },
                                onClick = {
                                    keyboardController?.hide()
                                    onSubmitRecent(query)
                                    if (g.variants.size > 1) {
                                        activeVariantPicker = g
                                    } else {
                                        onOpenMedia(false, m.id, m.name, m.cmd)
                                    }
                                },
                                onLongClick = {
                                    onRequestPinMenu(
                                        PinTarget(
                                            entityType = PinEntityType.MOVIE,
                                            entityId = m.id,
                                            title = m.name,
                                            subtitle = meta,
                                            imageUrl = m.posterUrl.ifBlank { enr?.posterPath.orEmpty() },
                                            cmd = m.cmd,
                                            isCurrentlyPinned = pinned
                                        )
                                    )
                                }
                            )
                        }
                    }

                    if (groupedSeries.isNotEmpty()) {
                        item(key = "hdr_series") {
                            Spacer(Modifier.height(6.dp))
                            SectionHeader("TV Series", "${groupedSeries.size}")
                        }
                        items(groupedSeries, key = { "s_${it.primary.id}" }) { g ->
                            val s = g.primary
                            val enr = enrichmentFor(s)
                            val pinned = "${PinEntityType.SERIES}:${s.id}" in pinnedKeys
                            val effRating = validRatingOrNull(s.rating) ?: validRatingOrNull(enr?.tmdbRating.orEmpty())
                            val meta = buildMediaMeta(s.year.ifBlank { g.primaryInfo.year }, effRating.orEmpty(), s.genresStr, s.director)
                            val variantBadge = SearchVariantGrouper.compactBadge(g.variants)
                            val preview = FocusedSearchPreview(
                                key = "s_${s.id}",
                                title = if (g.variants.size > 1) g.primaryInfo.displayTitle else s.name,
                                badge = "SERIES",
                                meta = meta,
                                description = s.description.ifBlank { enr?.overview.orEmpty() }.ifBlank { "No description provided by portal." },
                                imageUrl = s.posterUrl.ifBlank { enr?.posterPath.orEmpty() },
                                isSeries = true,
                                mediaItem = s,
                                platformBadge = TmdbPlatformNormalizer.formatBadge(enr),
                                variantBadge = variantBadge,
                                variants = g.variants
                            )
                            SearchResultRow(
                                preview = preview,
                                rightMeta = listOfNotNull(
                                    s.year.ifBlank { g.primaryInfo.year }.takeIf { it.isNotBlank() },
                                    effRating?.let { "★ $it" }
                                ).joinToString(" • "),
                                isPinned = pinned,
                                isSelected = activePreview?.key == preview.key,
                                focusRequester = if (activePreview?.key == preview.key) focusedResultRequester else null,
                                leftFocusRequester = sidebarSelectedFocusRequester,
                                onFocus = { focusedPreview = preview },
                                onClick = {
                                    keyboardController?.hide()
                                    onSubmitRecent(query)
                                    if (g.variants.size > 1) {
                                        activeVariantPicker = g
                                    } else {
                                        onOpenMedia(true, s.id, s.name, s.cmd)
                                    }
                                },
                                onLongClick = {
                                    onRequestPinMenu(
                                        PinTarget(
                                            entityType = PinEntityType.SERIES,
                                            entityId = s.id,
                                            title = s.name,
                                            subtitle = meta,
                                            imageUrl = s.posterUrl.ifBlank { enr?.posterPath.orEmpty() },
                                            cmd = s.cmd,
                                            isCurrentlyPinned = pinned
                                        )
                                    )
                                }
                            )
                        }
                    }

                    if (preferMediaBeforeLive && sortedChannels.isNotEmpty()) {
                        item(key = "hdr_live_after") {
                            Spacer(Modifier.height(6.dp))
                            SectionHeader("Live TV", "${sortedChannels.size}")
                        }
                        items(sortedChannels, key = { "ch_after_${it.channel.id}" }) { hit ->
                            val ch = hit.channel
                            val pinned = "${PinEntityType.CHANNEL}:${ch.id}" in pinnedKeys
                            val preview = FocusedSearchPreview(
                                key = "ch_${ch.id}",
                                title = ch.cleanName,
                                badge = "LIVE",
                                meta = "CH ${ch.number}",
                                description = hit.nowPlaying.ifBlank { "Live broadcast ready to play." },
                                imageUrl = ch.logoUrl,
                                isLive = true
                            )
                            SearchResultRow(
                                preview = preview,
                                rightMeta = hit.nowPlaying.ifBlank { "CH ${ch.number}" },
                                isPinned = pinned,
                                isSelected = activePreview?.key == preview.key,
                                focusRequester = if (activePreview?.key == preview.key) focusedResultRequester else null,
                                leftFocusRequester = sidebarSelectedFocusRequester,
                                onFocus = { focusedPreview = preview },
                                onClick = {
                                    keyboardController?.hide()
                                    onSubmitRecent(query)
                                    onPlayChannel(ch.id, ch.cleanName, ch.cmd)
                                },
                                onLongClick = {
                                    onRequestPinMenu(
                                        PinTarget(
                                            entityType = PinEntityType.CHANNEL,
                                            entityId = ch.id,
                                            title = ch.cleanName,
                                            subtitle = hit.nowPlaying,
                                            imageUrl = ch.logoUrl,
                                            cmd = ch.cmd,
                                            isCurrentlyPinned = pinned
                                        )
                                    )
                                }
                            )
                        }
                    }

                    if (results.categories.isNotEmpty()) {
                        item(key = "hdr_cats") {
                            Spacer(Modifier.height(6.dp))
                            SectionHeader("Categories", "${results.categories.size}")
                        }
                        items(results.categories, key = { "cat_${it.category.type}_${it.category.id}" }) { hit ->
                            val c = hit.category
                            val pinned = "${PinEntityType.CATEGORY}:${c.id}" in pinnedKeys
                            val subtitle = when (c.type) {
                                CategoryType.LIVE -> "Live TV Group"
                                CategoryType.VOD -> "Movie Genre"
                                else -> "Series Genre"
                            }
                            val preview = FocusedSearchPreview(
                                key = "cat_${c.type}_${c.id}",
                                title = c.cleanTitle,
                                badge = "GROUP",
                                meta = subtitle,
                                description = "Open this group to browse all titles inside.",
                                imageUrl = "",
                                isCategory = true
                            )
                            SearchResultRow(
                                preview = preview,
                                rightMeta = subtitle,
                                isPinned = pinned,
                                isSelected = activePreview?.key == preview.key,
                                focusRequester = if (activePreview?.key == preview.key) focusedResultRequester else null,
                                leftFocusRequester = sidebarSelectedFocusRequester,
                                onFocus = { focusedPreview = preview },
                                onClick = {
                                    keyboardController?.hide()
                                    onSubmitRecent(query)
                                    onOpenCategory(c.type, c.id)
                                },
                                onLongClick = {
                                    onRequestPinMenu(
                                        PinTarget(
                                            entityType = PinEntityType.CATEGORY,
                                            entityId = c.id,
                                            title = c.cleanTitle,
                                            subtitle = c.type,
                                            extraCategoryType = c.type,
                                            isCurrentlyPinned = pinned
                                        )
                                    )
                                }
                            )
                        }
                    }
                }

                // Right-side full-height Focused Result Preview Inspector
                Box(
                    modifier = Modifier
                        .weight(0.42f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(12.dp))
                        .background(TvColors.Surface)
                        .border(1.dp, TvColors.Border, RoundedCornerShape(12.dp))
                        .padding(16.dp)
                ) {
                    activePreview?.let { preview ->
                        SearchPreviewInspector(preview = preview)
                    }
                }
            }
        }

        val pickerGroup = activeVariantPicker
        if (pickerGroup != null) {
            MediaVariantPickerDialog(
                group = pickerGroup,
                onSelect = { variant ->
                    activeVariantPicker = null
                    val item = variant.item
                    onOpenMedia(item.isSeries || item.type == CategoryType.SERIES, item.id, item.name, item.cmd)
                },
                onDismiss = {
                    activeVariantPicker = null
                    focusFirstResultTick++
                }
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun SearchResultRow(
    preview: FocusedSearchPreview,
    rightMeta: String,
    isPinned: Boolean,
    isSelected: Boolean,
    focusRequester: FocusRequester? = null,
    leftFocusRequester: FocusRequester? = null,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    var rowHasFocus by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (isSelected) TvColors.SurfaceElevated else TvColors.Surface,
            contentColor = TvColors.TextPrimary,
            focusedContainerColor = Color.White,
            focusedContentColor = TvColors.Background
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, if (isSelected) TvColors.Accent.copy(alpha = 0.6f) else TvColors.Border.copy(alpha = 0.45f))),
            focusedBorder = Border(BorderStroke(2.5.dp, TvColors.Accent))
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.015f),
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .focusProperties {
                if (leftFocusRequester != null) left = leftFocusRequester
            }
            .onFocusChanged {
                rowHasFocus = it.isFocused || it.hasFocus
                if (rowHasFocus) onFocus()
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(TvColors.Background),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when {
                        preview.isLive -> Icons.Rounded.LiveTv
                        preview.isCategory -> Icons.Rounded.Folder
                        preview.isSeries -> Icons.Rounded.Tv
                        else -> Icons.Rounded.Movie
                    },
                    contentDescription = null,
                    tint = TvColors.Accent.copy(alpha = 0.7f),
                    modifier = Modifier.size(16.dp)
                )
                if (preview.imageUrl.isNotBlank()) {
                    AsyncImage(
                        model = preview.imageUrl,
                        contentDescription = preview.title,
                        contentScale = if (preview.isLive) ContentScale.Fit else ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            Text(
                text = preview.title,
                color = if (rowHasFocus) TvColors.Background else TvColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = if (rowHasFocus || isSelected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            if (preview.variantBadge.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (rowHasFocus) Color(0xFF0F172A).copy(alpha = 0.14f) else TvColors.Accent.copy(alpha = 0.18f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = preview.variantBadge,
                        color = if (rowHasFocus) Color(0xFF0F172A) else TvColors.Accent,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(
                        when {
                            rowHasFocus -> TvColors.Background.copy(alpha = 0.14f)
                            preview.badge == "LIVE" -> TvColors.LiveRed.copy(alpha = 0.18f)
                            preview.badge == "MOVIE" -> TvColors.Accent.copy(alpha = 0.16f)
                            preview.badge == "SERIES" -> TvColors.PinGold.copy(alpha = 0.18f)
                            else -> TvColors.SurfaceElevated
                        }
                    )
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = preview.badge,
                    color = when {
                        rowHasFocus -> TvColors.Background
                        preview.badge == "LIVE" -> TvColors.LiveRed
                        preview.badge == "MOVIE" -> TvColors.Accent
                        preview.badge == "SERIES" -> TvColors.PinGold
                        else -> TvColors.TextSecondary
                    },
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            if (rightMeta.isNotBlank()) {
                Text(
                    text = rightMeta,
                    color = if (rowHasFocus) Color(0xFF334155) else TvColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(110.dp)
                )
            }

            if (isPinned) {
                Icon(
                    Icons.Rounded.PushPin,
                    contentDescription = "Pinned",
                    tint = if (rowHasFocus) TvColors.Background else TvColors.PinGold,
                    modifier = Modifier.size(13.dp)
                )
            }
        }
    }
}

@Composable
private fun SearchPreviewInspector(preview: FocusedSearchPreview) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (preview.isLive || preview.isCategory) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(156.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Brush.radialGradient(listOf(Color(0xFF1A3152), Color(0xFF070A10))))
                    .border(1.dp, TvColors.Border.copy(alpha = 0.6f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (preview.isCategory) Icons.Rounded.Folder else Icons.Rounded.LiveTv,
                    contentDescription = null,
                    tint = TvColors.Accent.copy(alpha = 0.65f),
                    modifier = Modifier.size(44.dp)
                )
                if (preview.imageUrl.isNotBlank()) {
                    AsyncImage(
                        model = preview.imageUrl,
                        contentDescription = preview.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .size(92.dp)
                            .padding(8.dp)
                    )
                }
            }
            Text(
                text = preview.title,
                color = TvColors.TextPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (preview.meta.isNotBlank()) {
                Text(preview.meta, color = TvColors.Accent, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(126.dp)
                        .height(184.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Brush.verticalGradient(listOf(Color(0xFF1E3A5F), TvColors.Background)))
                        .border(1.dp, TvColors.Border.copy(alpha = 0.6f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (preview.isSeries) Icons.Rounded.Tv else Icons.Rounded.Movie,
                        contentDescription = null,
                        tint = TvColors.Accent.copy(alpha = 0.55f),
                        modifier = Modifier.size(44.dp)
                    )
                    if (preview.imageUrl.isNotBlank()) {
                        AsyncImage(
                            model = preview.imageUrl,
                            contentDescription = preview.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (preview.isSeries) TvColors.PinGold.copy(alpha = 0.18f) else TvColors.Accent.copy(alpha = 0.18f))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = preview.badge,
                            color = if (preview.isSeries) TvColors.PinGold else TvColors.Accent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = preview.title,
                        color = TvColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (preview.platformBadge.isNotBlank()) {
                        PlatformBadgePill(label = preview.platformBadge)
                    }
                    if (preview.meta.isNotBlank()) {
                        Text(
                            text = preview.meta,
                            color = TvColors.Accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Text(
            text = preview.description,
            color = TvColors.TextSecondary,
            fontSize = 12.5.sp,
            lineHeight = 17.5.sp,
            maxLines = if (preview.variants.size > 1) 4 else 6,
            overflow = TextOverflow.Ellipsis
        )

        if (preview.variants.size > 1) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = "Available versions (${preview.variants.size})",
                    color = TvColors.Accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                preview.variants.take(4).forEachIndexed { idx, v ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${if (idx == 0) "★ " else "• "}${SearchVariantGrouper.optionLabel(v)}",
                            color = if (idx == 0) TvColors.TextPrimary else TvColors.TextSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = if (idx == 0) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (idx == 0) {
                            Text("Default", color = TvColors.PinGold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (preview.variants.size > 4) {
                    Text(
                        text = "+${preview.variants.size - 4} more versions (OK to pick)",
                        color = TvColors.TextMuted,
                        fontSize = 10.5.sp
                    )
                }
            }
        }

        Spacer(Modifier.weight(1f))
        Text(
            text = if (preview.variants.size > 1) {
                "OK to choose version  •  Long-press OK to pin"
            } else {
                "OK to open  •  Long-press OK to pin"
            },
            color = TvColors.TextMuted,
            fontSize = 10.5.sp
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PhoneCompanionQrDialog(
    phoneCompanionUrl: String?,
    onDismiss: () -> Unit
) {
    val qrBitmap = remember(phoneCompanionUrl) {
        phoneCompanionUrl?.let { QrCodeGenerator.generate(it, sizePx = 320) }
    }
    val closeFocusRequester = remember { FocusRequester() }

    BackHandler(enabled = true) { onDismiss() }
    LaunchedEffect(Unit) {
        delay(30L)
        runCatching { closeFocusRequester.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.78f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .width(360.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(TvColors.Surface)
                .border(1.dp, TvColors.Border, RoundedCornerShape(16.dp))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Search from Your Phone",
                color = TvColors.TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )

            if (qrBitmap != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White)
                        .padding(10.dp)
                ) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "Phone Companion QR Code",
                        modifier = Modifier.size(210.dp)
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(210.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(TvColors.Background),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = TvColors.Accent, strokeWidth = 3.dp)
                }
            }

            Text(
                text = phoneCompanionUrl ?: "Starting LAN server…",
                color = TvColors.Accent,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )

            Text(
                text = "Type or use your phone mic — results mirror live on TV.",
                color = TvColors.TextSecondary,
                fontSize = 12.sp
            )

            Spacer(Modifier.height(2.dp))

            TvPrimaryButton(
                text = "Close",
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(closeFocusRequester)
            )
        }
    }
}

private fun validRatingOrNull(raw: String): String? {
    val t = raw.trim()
    return if (t.isBlank() || t == "0" || t == "0.0" || t == "0.00" || t.equals("n/a", true) || t.equals("null", true)) null else t
}

private fun buildMediaMeta(year: String, rating: String, genres: String, director: String): String {
    return listOfNotNull(
        year.takeIf { it.isNotBlank() },
        validRatingOrNull(rating)?.let { "★ $it" },
        genres.takeIf { it.isNotBlank() },
        director.takeIf { it.isNotBlank() }?.let { "Dir. $it" }
    ).joinToString(" • ")
}
