package com.tvapp.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ProfileDao {
    @Query("SELECT * FROM profiles ORDER BY isActive DESC, id ASC")
    fun observeAll(): Flow<List<ProfileEntity>>

    @Query("SELECT * FROM profiles WHERE isActive = 1 LIMIT 1")
    fun observeActive(): Flow<ProfileEntity?>

    @Query("SELECT * FROM profiles WHERE isActive = 1 LIMIT 1")
    suspend fun getActive(): ProfileEntity?

    @Query("SELECT * FROM profiles WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ProfileEntity?

    @Query("SELECT * FROM profiles WHERE isDemo = 1 LIMIT 1")
    suspend fun getDemoProfile(): ProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: ProfileEntity): Long

    @Query("UPDATE profiles SET isActive = 0")
    suspend fun deactivateAll()

    @Query("UPDATE profiles SET isActive = 1 WHERE id = :id")
    suspend fun setActive(id: Long)

    @Transaction
    suspend fun activateProfile(profile: ProfileEntity): Long {
        deactivateAll()
        return upsert(profile.copy(isActive = true))
    }

    @Transaction
    suspend fun switchToExisting(id: Long) {
        deactivateAll()
        setActive(id)
    }

    @Query("DELETE FROM profiles WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("UPDATE profiles SET lastSyncEpoch = :epoch, seriesMode = :seriesMode, resolvedEndpoint = :endpoint WHERE id = :id")
    suspend fun updateSyncMetadata(id: Long, epoch: Long, seriesMode: String, endpoint: String)
}

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories WHERE profileId = :profileId AND type = :type AND isHidden = 0 ORDER BY sortOrder ASC, title ASC")
    fun observeVisible(profileId: Long, type: String): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories WHERE profileId = :profileId AND type = :type ORDER BY sortOrder ASC, title ASC")
    fun observeAllByType(profileId: Long, type: String): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories WHERE profileId = :profileId AND isHidden = 1 ORDER BY type ASC, title ASC")
    fun observeHidden(profileId: Long): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories WHERE profileId = :profileId AND isHidden = 0 ORDER BY type ASC, title ASC")
    suspend fun getAllVisible(profileId: Long): List<CategoryEntity>

    @Query("SELECT id FROM categories WHERE profileId = :profileId AND type = :type AND isHidden = 1")
    suspend fun getHiddenIds(profileId: Long, type: String): List<String>

    @Query("DELETE FROM categories WHERE profileId = :profileId")
    suspend fun deleteAllForProfile(profileId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(categories: List<CategoryEntity>)

    @Query("UPDATE categories SET isHidden = :hidden WHERE profileId = :profileId AND type = :type AND id = :id")
    suspend fun setHidden(profileId: Long, type: String, id: String, hidden: Boolean)

    @Query("DELETE FROM categories WHERE profileId = :profileId AND type = :type")
    suspend fun deleteByType(profileId: Long, type: String)
}

@Dao
interface ChannelDao {
    @Query("SELECT * FROM channels WHERE profileId = :profileId ORDER BY number ASC, name ASC")
    fun observeAll(profileId: Long): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels WHERE profileId = :profileId AND genreId = :genreId ORDER BY number ASC, name ASC")
    fun observeByGenre(profileId: Long, genreId: String): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels WHERE profileId = :profileId ORDER BY number ASC, name ASC")
    suspend fun getAll(profileId: Long): List<ChannelEntity>

    @Query("SELECT * FROM channels WHERE profileId = :profileId AND id = :id LIMIT 1")
    suspend fun getById(profileId: Long, id: String): ChannelEntity?

    @Query("SELECT * FROM channels WHERE profileId = :profileId AND id IN (:ids)")
    suspend fun getByIds(profileId: Long, ids: List<String>): List<ChannelEntity>

    @Query("SELECT * FROM channels WHERE profileId = :profileId AND genreId IN (:genreIds) ORDER BY number ASC, name ASC LIMIT :limit")
    suspend fun getByGenreIds(profileId: Long, genreIds: List<String>, limit: Int = 60): List<ChannelEntity>

    @Query(
        """
        SELECT c.* FROM channels c
        JOIN channels_fts f ON c.rowId = f.docid
        WHERE c.profileId = :profileId AND channels_fts MATCH :ftsQuery
        LIMIT :limit
        """
    )
    suspend fun searchFts(profileId: Long, ftsQuery: String, limit: Int = 80): List<ChannelEntity>

    @Query(
        """
        SELECT * FROM channels
        WHERE profileId = :profileId AND (cleanName LIKE :pattern OR name LIKE :pattern)
        LIMIT :limit
        """
    )
    suspend fun searchLike(profileId: Long, pattern: String, limit: Int = 80): List<ChannelEntity>

    @Query("SELECT * FROM channels WHERE profileId = :profileId ORDER BY number ASC, name ASC LIMIT :limit")
    suspend fun getTop(profileId: Long, limit: Int = 300): List<ChannelEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(channels: List<ChannelEntity>)

    @Query("DELETE FROM channels WHERE profileId = :profileId")
    suspend fun deleteAllForProfile(profileId: Long)

    @Query("SELECT COUNT(*) FROM channels WHERE profileId = :profileId")
    suspend fun countForProfile(profileId: Long): Int

    @Transaction
    suspend fun replaceForProfile(profileId: Long, channels: List<ChannelEntity>) {
        deleteAllForProfile(profileId)
        channels.chunked(500).forEach { chunk ->
            insertAll(chunk)
        }
    }
}

@Dao
interface MediaItemDao {
    @Query("SELECT * FROM media_items WHERE profileId = :profileId AND type = :type ORDER BY cachedAtEpoch DESC")
    suspend fun getByType(profileId: Long, type: String): List<MediaItemEntity>

    @Query("SELECT * FROM media_items WHERE profileId = :profileId AND type = :type AND categoryId = :categoryId ORDER BY cachedAtEpoch DESC")
    suspend fun getByCategory(profileId: Long, type: String, categoryId: String): List<MediaItemEntity>

    @Query("SELECT * FROM media_items WHERE profileId = :profileId AND type = :type AND id = :id LIMIT 1")
    suspend fun getById(profileId: Long, type: String, id: String): MediaItemEntity?

    @Query("SELECT * FROM media_items WHERE profileId = :profileId")
    suspend fun getAll(profileId: Long): List<MediaItemEntity>

    @Query(
        """
        SELECT m.* FROM media_items m
        JOIN media_items_fts f ON m.rowId = f.docid
        WHERE m.profileId = :profileId AND media_items_fts MATCH :ftsQuery
        LIMIT :limit
        """
    )
    suspend fun searchFts(profileId: Long, ftsQuery: String, limit: Int = 80): List<MediaItemEntity>

    @Query(
        """
        SELECT * FROM media_items
        WHERE profileId = :profileId AND (
            cleanName LIKE :pattern
            OR name LIKE :pattern
            OR genresStr LIKE :pattern
            OR description LIKE :pattern
            OR actors LIKE :pattern
            OR director LIKE :pattern
        )
        LIMIT :limit
        """
    )
    suspend fun searchLike(profileId: Long, pattern: String, limit: Int = 80): List<MediaItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<MediaItemEntity>)

    @Query("DELETE FROM media_items WHERE profileId = :profileId")
    suspend fun deleteAllForProfile(profileId: Long)

    @Query("SELECT COUNT(*) FROM media_items WHERE profileId = :profileId")
    suspend fun countForProfile(profileId: Long): Int
}

@Dao
interface EpgDao {
    @Query("SELECT * FROM epg_programs WHERE profileId = :profileId AND endEpoch >= :nowEpoch ORDER BY channelId ASC, startEpoch ASC")
    fun observeUpcoming(profileId: Long, nowEpoch: Long): Flow<List<EpgProgramEntity>>

    @Query("SELECT * FROM epg_programs WHERE profileId = :profileId AND channelId = :channelId AND endEpoch >= :nowEpoch ORDER BY startEpoch ASC LIMIT 12")
    suspend fun getForChannel(profileId: Long, channelId: String, nowEpoch: Long): List<EpgProgramEntity>

    @Query("SELECT channelId, title, startEpoch, endEpoch FROM epg_programs WHERE profileId = :profileId AND endEpoch >= :nowEpoch AND startEpoch <= :windowEndEpoch")
    suspend fun getActivePrograms(profileId: Long, nowEpoch: Long, windowEndEpoch: Long): List<EpgSearchRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(programs: List<EpgProgramEntity>)

    @Query("DELETE FROM epg_programs WHERE profileId = :profileId AND endEpoch < :cutoffEpoch")
    suspend fun pruneExpired(profileId: Long, cutoffEpoch: Long)

    @Query("DELETE FROM epg_programs WHERE profileId = :profileId")
    suspend fun deleteAllForProfile(profileId: Long)
}

@Dao
interface PinDao {
    @Query("SELECT * FROM pinned_items WHERE profileId = :profileId ORDER BY collectionId ASC, sortOrder ASC, pinnedAt DESC")
    fun observeAll(profileId: Long): Flow<List<PinnedItemEntity>>

    @Query("SELECT * FROM pinned_items WHERE profileId = :profileId AND collectionId = :collectionId ORDER BY sortOrder ASC, pinnedAt DESC")
    fun observeByCollection(profileId: Long, collectionId: String): Flow<List<PinnedItemEntity>>

    @Query("SELECT * FROM pin_collections WHERE profileId = :profileId ORDER BY sortOrder ASC, createdAt ASC")
    fun observeCollections(profileId: Long): Flow<List<PinCollectionEntity>>

    @Query("SELECT COALESCE(MAX(sortOrder), -1) + 1 FROM pinned_items WHERE profileId = :profileId AND collectionId = :collectionId")
    suspend fun nextSortOrder(profileId: Long, collectionId: String): Int

    @Query("SELECT EXISTS(SELECT 1 FROM pinned_items WHERE profileId = :profileId AND entityType = :entityType AND entityId = :entityId)")
    suspend fun isPinned(profileId: Long, entityType: String, entityId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM pinned_items WHERE profileId = :profileId AND collectionId = :collectionId AND entityType = :entityType AND entityId = :entityId)")
    suspend fun isPinnedInCollection(profileId: Long, collectionId: String, entityType: String, entityId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: PinnedItemEntity)

    @Update
    suspend fun updateAll(items: List<PinnedItemEntity>)

    @Query("DELETE FROM pinned_items WHERE profileId = :profileId AND entityType = :entityType AND entityId = :entityId AND collectionId = :collectionId")
    suspend fun delete(profileId: Long, entityType: String, entityId: String, collectionId: String)

    @Query("DELETE FROM pinned_items WHERE profileId = :profileId AND collectionId = :collectionId AND entityType = :entityType AND entityId = :entityId")
    suspend fun deleteFromCollection(profileId: Long, collectionId: String, entityType: String, entityId: String)

    @Query("DELETE FROM pinned_items WHERE profileId = :profileId AND entityType = :entityType AND entityId = :entityId")
    suspend fun deleteAllOccurrences(profileId: Long, entityType: String, entityId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCollection(collection: PinCollectionEntity)

    @Query("DELETE FROM pin_collections WHERE profileId = :profileId AND id = :collectionId")
    suspend fun deleteCollection(profileId: Long, collectionId: String)

    @Query("DELETE FROM pinned_items WHERE profileId = :profileId AND collectionId = :collectionId")
    suspend fun deleteItemsInCollection(profileId: Long, collectionId: String)

    @Query("SELECT * FROM pinned_items WHERE profileId = :profileId AND collectionId = :collectionId ORDER BY sortOrder ASC, pinnedAt DESC")
    suspend fun getByCollection(profileId: Long, collectionId: String): List<PinnedItemEntity>
}

@Dao
interface WatchProgressDao {
    @Query("SELECT * FROM watch_progress WHERE profileId = :profileId ORDER BY lastPlayedAt DESC")
    fun observeAllForProfile(profileId: Long): Flow<List<WatchProgressEntity>>

    @Query("SELECT * FROM watch_progress WHERE profileId = :profileId AND itemType IN ('MOVIE', 'SERIES') ORDER BY lastPlayedAt DESC LIMIT 20")
    fun observeContinueWatching(profileId: Long): Flow<List<WatchProgressEntity>>

    @Query("SELECT * FROM watch_progress WHERE profileId = :profileId AND itemType = 'CHANNEL' ORDER BY lastPlayedAt DESC LIMIT 20")
    fun observeRecentChannels(profileId: Long): Flow<List<WatchProgressEntity>>

    @Query("SELECT * FROM watch_progress WHERE profileId = :profileId AND itemType = :itemType AND itemId = :itemId LIMIT 1")
    suspend fun get(profileId: Long, itemType: String, itemId: String): WatchProgressEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(progress: WatchProgressEntity)
}

@Dao
interface RecentSearchDao {
    @Query("SELECT * FROM recent_searches WHERE profileId = :profileId ORDER BY searchedAt DESC LIMIT 12")
    fun observeRecent(profileId: Long): Flow<List<RecentSearchEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: RecentSearchEntity)

    @Query("DELETE FROM recent_searches WHERE profileId = :profileId AND query = :query")
    suspend fun delete(profileId: Long, query: String)

    @Query("DELETE FROM recent_searches WHERE profileId = :profileId")
    suspend fun clearAll(profileId: Long)
}

@Dao
interface MediaEnrichmentDao {
    @Query("SELECT * FROM media_enrichment")
    fun observeAll(): Flow<List<MediaEnrichmentEntity>>

    @Query("SELECT * FROM media_enrichment")
    suspend fun getAll(): List<MediaEnrichmentEntity>

    @Query("SELECT * FROM media_enrichment WHERE cacheKey = :cacheKey LIMIT 1")
    suspend fun getByKey(cacheKey: String): MediaEnrichmentEntity?

    @Query("SELECT * FROM media_enrichment WHERE cacheKey IN (:keys)")
    suspend fun getByKeys(keys: List<String>): List<MediaEnrichmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MediaEnrichmentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<MediaEnrichmentEntity>)

    @Query("DELETE FROM media_enrichment")
    suspend fun deleteAll()
}
