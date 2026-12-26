package com.tvapp.domain

import androidx.room.withTransaction
import com.tvapp.data.local.PinCollectionEntity
import com.tvapp.data.local.PinEntityType
import com.tvapp.data.local.PinnedItemEntity
import com.tvapp.data.local.TvAppDatabase
import com.tvapp.data.local.WatchProgressEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

class PinRepository(
    private val db: TvAppDatabase
) {
    fun observeAllPins(profileId: Long): Flow<List<PinnedItemEntity>> =
        db.pinDao().observeAll(profileId)

    fun observeCollections(profileId: Long): Flow<List<PinCollectionEntity>> =
        db.pinDao().observeCollections(profileId)

    fun observeHiddenCategories(profileId: Long) =
        db.categoryDao().observeHidden(profileId)

    suspend fun togglePinHome(
        profileId: Long,
        entityType: String,
        entityId: String,
        title: String,
        subtitle: String = "",
        imageUrl: String = "",
        extraCategoryType: String = "",
        cmd: String = ""
    ): Boolean = db.withTransaction {
        val dao = db.pinDao()
        val homeId = PinnedItemEntity.DEFAULT_COLLECTION_HOME
        val alreadyPinned = dao.isPinnedInCollection(profileId, homeId, entityType, entityId)
        if (alreadyPinned) {
            dao.deleteFromCollection(profileId, homeId, entityType, entityId)
            return@withTransaction false
        }
        val order = dao.nextSortOrder(profileId, homeId)
        dao.upsert(
            PinnedItemEntity(
                profileId = profileId,
                entityType = entityType,
                entityId = entityId,
                collectionId = homeId,
                title = title,
                subtitle = subtitle,
                imageUrl = imageUrl,
                extraCategoryType = extraCategoryType,
                cmd = cmd,
                sortOrder = order
            )
        )
        true
    }

    suspend fun pinToCollection(
        profileId: Long,
        collectionId: String,
        entityType: String,
        entityId: String,
        title: String,
        subtitle: String = "",
        imageUrl: String = "",
        extraCategoryType: String = "",
        cmd: String = ""
    ) {
        val dao = db.pinDao()
        val order = dao.nextSortOrder(profileId, collectionId)
        dao.upsert(
            PinnedItemEntity(
                profileId = profileId,
                entityType = entityType,
                entityId = entityId,
                collectionId = collectionId,
                title = title,
                subtitle = subtitle,
                imageUrl = imageUrl,
                extraCategoryType = extraCategoryType,
                cmd = cmd,
                sortOrder = order
            )
        )
    }

    suspend fun unpinFromCollection(
        profileId: Long,
        collectionId: String,
        entityType: String,
        entityId: String
    ) {
        db.pinDao().delete(profileId, entityType, entityId, collectionId)
    }

    suspend fun movePin(
        profileId: Long,
        collectionId: String,
        entityType: String,
        entityId: String,
        delta: Int
    ) = db.withTransaction {
        val items = db.pinDao().getByCollection(profileId, collectionId).toMutableList()
        val idx = items.indexOfFirst { it.entityType == entityType && it.entityId == entityId }
        if (idx < 0) return@withTransaction
        val newIdx = (idx + delta).coerceIn(0, items.lastIndex)
        if (newIdx == idx) return@withTransaction
        val moved = items.removeAt(idx)
        items.add(newIdx, moved)
        db.pinDao().updateAll(items.mapIndexed { i, p -> p.copy(sortOrder = i) })
    }

    suspend fun createCollection(profileId: Long, name: String): PinCollectionEntity {
        val id = "col_" + UUID.randomUUID().toString().take(8)
        val col = PinCollectionEntity(
            profileId = profileId,
            id = id,
            name = name.trim(),
            sortOrder = (System.currentTimeMillis() / 1000L).toInt()
        )
        db.pinDao().upsertCollection(col)
        return col
    }

    suspend fun deleteCollection(profileId: Long, collectionId: String) = db.withTransaction {
        db.pinDao().deleteItemsInCollection(profileId, collectionId)
        db.pinDao().deleteCollection(profileId, collectionId)
    }

    suspend fun pinSavedSearch(profileId: Long, query: String): Boolean {
        val clean = query.trim()
        if (clean.isEmpty()) return false
        return togglePinHome(
            profileId = profileId,
            entityType = PinEntityType.SAVED_SEARCH,
            entityId = clean.lowercase(),
            title = clean,
            subtitle = "Saved Search"
        )
    }

    suspend fun setCategoryHidden(profileId: Long, type: String, categoryId: String, hidden: Boolean) {
        db.categoryDao().setHidden(profileId, type, categoryId, hidden)
    }

    suspend fun saveWatchProgress(progress: WatchProgressEntity) {
        db.watchProgressDao().upsert(progress)
    }

    companion object {
        /**
         * Pure helper for deterministic reorder logic tested on JVM without Android Room.
         */
        fun <T> reorderList(list: List<T>, fromIndex: Int, delta: Int): List<T> {
            if (list.isEmpty() || fromIndex !in list.indices) return list
            val target = (fromIndex + delta).coerceIn(0, list.lastIndex)
            if (target == fromIndex) return list
            val mutable = list.toMutableList()
            val item = mutable.removeAt(fromIndex)
            mutable.add(target, item)
            return mutable
        }
    }
}
