package com.tvapp.domain

import com.tvapp.data.local.CategoryEntity
import com.tvapp.data.local.ChannelEntity
import com.tvapp.data.local.MediaItemEntity

enum class ChannelSortMode(val label: String) {
    RECENT("Recent"),
    PINNED("Pinned"),
    NUMBER("Number"),
    NAME("A–Z")
}

enum class MediaSortMode(val label: String) {
    RECENT("Recent"),
    ADDED("Added"),
    RATING("Rating"),
    NAME("A–Z")
}

/**
 * Deterministic sorting helpers that default every view to "Most Recently Watched"
 * so your go-to channels, cricket feeds, movies, and series always bubble to the top.
 */
object RecencySorter {

    fun sortChannels(
        channels: List<ChannelEntity>,
        recentPlayTimestamps: Map<String, Long>,
        pinnedIds: Set<String>,
        mode: ChannelSortMode = ChannelSortMode.RECENT
    ): List<ChannelEntity> = when (mode) {
        ChannelSortMode.RECENT -> channels.sortedWith(
            compareByDescending<ChannelEntity> { recentPlayTimestamps[it.id] ?: 0L }
                .thenByDescending { it.id in pinnedIds }
                .thenBy { it.number }
                .thenBy { it.cleanName.lowercase() }
        )
        ChannelSortMode.PINNED -> channels.sortedWith(
            compareByDescending<ChannelEntity> { it.id in pinnedIds }
                .thenByDescending { recentPlayTimestamps[it.id] ?: 0L }
                .thenBy { it.number }
                .thenBy { it.cleanName.lowercase() }
        )
        ChannelSortMode.NUMBER -> channels.sortedWith(
            compareBy<ChannelEntity> { it.number }.thenBy { it.cleanName.lowercase() }
        )
        ChannelSortMode.NAME -> channels.sortedBy { it.cleanName.lowercase() }
    }

    fun sortMedia(
        items: List<MediaItemEntity>,
        recentPlayTimestamps: Map<String, Long>,
        pinnedIds: Set<String>,
        mode: MediaSortMode = MediaSortMode.RECENT
    ): List<MediaItemEntity> = when (mode) {
        MediaSortMode.RECENT -> items.sortedWith(
            compareByDescending<MediaItemEntity> { recentPlayTimestamps[it.id] ?: 0L }
                .thenByDescending { it.id in pinnedIds }
                .thenBy { it.portalIndex }
                .thenByDescending { it.cachedAtEpoch }
        )
        MediaSortMode.ADDED -> items.sortedWith(
            compareBy<MediaItemEntity> { it.portalIndex }
                .thenByDescending { it.cachedAtEpoch }
        )
        MediaSortMode.RATING -> items.sortedByDescending { it.rating.toDoubleOrNull() ?: 0.0 }
        MediaSortMode.NAME -> items.sortedBy { it.cleanName.lowercase() }
    }

    fun sortCategories(
        categories: List<CategoryEntity>,
        recentCategoryTimestamps: Map<String, Long>,
        pinnedCategoryIds: Set<String>
    ): List<CategoryEntity> = categories.sortedWith(
        compareByDescending<CategoryEntity> { recentCategoryTimestamps[it.id] ?: 0L }
            .thenByDescending { it.id in pinnedCategoryIds }
            .thenBy { it.sortOrder }
            .thenBy { it.cleanTitle.lowercase() }
    )

    fun sortSportLeagues(
        leagues: List<SportLeague>,
        recentLeagueTimestamps: Map<SportLeague, Long>,
        leagueCounts: Map<SportLeague, Int> = emptyMap()
    ): List<SportLeague> = leagues.sortedWith(
        compareByDescending<SportLeague> { it == SportLeague.ALL }
            .thenByDescending { recentLeagueTimestamps[it] ?: 0L }
            .thenByDescending { leagueCounts[it] ?: 0 }
            .thenBy { it.ordinal }
    )
}
