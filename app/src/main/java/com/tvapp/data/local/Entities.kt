package com.tvapp.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

object CategoryType {
    const val LIVE = "LIVE"
    const val VOD = "VOD"
    const val SERIES = "SERIES"
}

object PinEntityType {
    const val CHANNEL = "CHANNEL"
    const val CATEGORY = "CATEGORY"
    const val MOVIE = "MOVIE"
    const val SERIES = "SERIES"
    const val SAVED_SEARCH = "SAVED_SEARCH"
}

@Entity(tableName = "profiles")
data class ProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val portalUrl: String,
    val resolvedEndpoint: String = "",
    val macAddress: String,
    val stbModel: String = "MAG254",
    val serialNumber: String = "",
    val deviceId: String = "",
    val deviceId2: String = "",
    val signature: String = "",
    val timezone: String = "America/Chicago",
    val seriesMode: String = "AUTO",
    val isActive: Boolean = true,
    val isDemo: Boolean = false,
    val lastSyncEpoch: Long = 0L
)

@Entity(
    tableName = "categories",
    primaryKeys = ["profileId", "type", "id"],
    indices = [Index("profileId", "type", "isHidden")]
)
data class CategoryEntity(
    val profileId: Long,
    val type: String, // LIVE, VOD, SERIES
    val id: String,
    val title: String,
    val cleanTitle: String,
    val sortOrder: Int = 0,
    val isHidden: Boolean = false
)

@Entity(
    tableName = "channels",
    indices = [Index("profileId", "id", unique = true), Index("profileId", "genreId")]
)
data class ChannelEntity(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0L,
    val profileId: Long,
    val id: String,
    val name: String,
    val cleanName: String,
    val number: Int,
    val cmd: String,
    val genreId: String,
    val logoUrl: String,
    val hasArchive: Boolean
)

@Fts4(contentEntity = ChannelEntity::class)
@Entity(tableName = "channels_fts")
data class ChannelFtsEntity(
    val name: String,
    val cleanName: String
)

@Entity(
    tableName = "media_items",
    indices = [Index("profileId", "type", "id", unique = true), Index("profileId", "type", "categoryId")]
)
data class MediaItemEntity(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0L,
    val profileId: Long,
    val type: String, // VOD or SERIES
    val id: String,
    val categoryId: String,
    val name: String,
    val cleanName: String,
    val description: String,
    val year: String,
    val rating: String,
    val durationMinutes: Int,
    val posterUrl: String,
    val cmd: String,
    val isSeries: Boolean,
    val genresStr: String,
    val cachedAtEpoch: Long = 0L,
    val director: String = "",
    val actors: String = "",
    val country: String = "",
    val originalName: String = "",
    val portalIndex: Int = Int.MAX_VALUE
)

@Fts4(contentEntity = MediaItemEntity::class)
@Entity(tableName = "media_items_fts")
data class MediaItemFtsEntity(
    val name: String,
    val cleanName: String,
    val genresStr: String
)

@Entity(
    tableName = "epg_programs",
    primaryKeys = ["profileId", "channelId", "startEpoch"],
    indices = [Index("profileId", "endEpoch")]
)
data class EpgProgramEntity(
    val profileId: Long,
    val channelId: String,
    val title: String,
    val description: String,
    val startEpoch: Long,
    val endEpoch: Long
)

@Entity(
    tableName = "pin_collections",
    primaryKeys = ["profileId", "id"]
)
data class PinCollectionEntity(
    val profileId: Long,
    val id: String,
    val name: String,
    val sortOrder: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "pinned_items",
    primaryKeys = ["profileId", "entityType", "entityId", "collectionId"],
    indices = [Index("profileId", "collectionId", "sortOrder")]
)
data class PinnedItemEntity(
    val profileId: Long,
    val entityType: String, // CHANNEL, CATEGORY, MOVIE, SERIES, SAVED_SEARCH
    val entityId: String,
    val collectionId: String = DEFAULT_COLLECTION_HOME,
    val title: String,
    val subtitle: String = "",
    val imageUrl: String = "",
    val extraCategoryType: String = "",
    val cmd: String = "",
    val sortOrder: Int = 0,
    val pinnedAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val DEFAULT_COLLECTION_HOME = "HOME"
    }
}

@Entity(
    tableName = "watch_progress",
    primaryKeys = ["profileId", "itemType", "itemId"],
    indices = [Index("profileId", "lastPlayedAt")]
)
data class WatchProgressEntity(
    val profileId: Long,
    val itemType: String, // CHANNEL, MOVIE, SERIES
    val itemId: String,
    val title: String,
    val subtitle: String = "",
    val imageUrl: String = "",
    val cmd: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val seasonId: String = "",
    val seasonNumber: Int = 0,
    val episodeId: String = "",
    val episodeNumber: Int = 0,
    val episodeTitle: String = "",
    val lastPlayedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "recent_searches",
    primaryKeys = ["profileId", "query"]
)
data class RecentSearchEntity(
    val profileId: Long,
    val query: String,
    val searchedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "media_enrichment",
    indices = [Index("primaryPlatform"), Index("updatedAtEpoch")]
)
data class MediaEnrichmentEntity(
    @PrimaryKey val cacheKey: String, // "$type:$normalizedTitle:$year"
    val tmdbId: Int, // -1 for 30-day negative cache
    val mediaType: String, // "movie" or "tv"
    val primaryPlatform: String = "",
    val allPlatformsCsv: String = "",
    val originalNetwork: String = "",
    val tmdbRating: String = "",
    val overview: String = "",
    val posterPath: String = "",
    val updatedAtEpoch: Long = 0L,
    val genresCsv: String = "",
    val keywordsCsv: String = ""
)

// Helper projection for FTS match checks
data class EpgSearchRow(
    @ColumnInfo(name = "channelId") val channelId: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "startEpoch") val startEpoch: Long,
    @ColumnInfo(name = "endEpoch") val endEpoch: Long
)
