package com.tvapp.domain

import com.tvapp.data.local.CategoryType
import com.tvapp.data.local.MediaEnrichmentEntity
import com.tvapp.data.local.MediaItemEntity
import com.tvapp.data.local.TvAppDatabase
import com.tvapp.data.stalker.StalkerApiClient
import com.tvapp.data.tmdb.StreamingPlatform
import com.tvapp.data.tmdb.TmdbClient
import com.tvapp.data.tmdb.TmdbTokenStore
import com.tvapp.domain.SearchEngine.Companion.toEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

data class DiscoverPlatformResult(
    val matchedCount: Int,
    val checkedTitles: Int,
    val message: String,
    val page: Int = 1,
    val hasMorePages: Boolean = false
)

class PlatformEnrichmentRepository(
    private val db: TvAppDatabase,
    private val tmdbClient: TmdbClient,
    private val tokenStore: TmdbTokenStore? = null
) {
    private val semaphore = Semaphore(3)
    private val cacheVersionMutex = Mutex()
    @Volatile
    private var cacheVersionChecked = false
    private val inFlight = ConcurrentHashMap<String, Deferred<MediaEnrichmentEntity?>>()
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun ensureCacheVersion() {
        val store = tokenStore ?: return
        if (cacheVersionChecked) return
        cacheVersionMutex.withLock {
            if (cacheVersionChecked) return
            if (store.getEnrichmentCacheVersion() < ENRICHMENT_CACHE_VERSION) {
                withContext(Dispatchers.IO) {
                    db.mediaEnrichmentDao().deleteAll()
                }
                store.setEnrichmentCacheVersion(ENRICHMENT_CACHE_VERSION)
            }
            cacheVersionChecked = true
        }
    }

    fun observeAllByKey(): Flow<Map<String, MediaEnrichmentEntity>> =
        db.mediaEnrichmentDao().observeAll().map { rows ->
            rows.associateBy { it.cacheKey }
        }

    fun cacheKeyFor(item: MediaItemEntity): String =
        NameNormalizer.tmdbCacheKey(
            type = if (item.isSeries || item.type == CategoryType.SERIES) "tv" else "movie",
            name = item.name,
            originalName = item.originalName,
            year = item.year
        )

    suspend fun enrichItem(item: MediaItemEntity, forceRefresh: Boolean = false): MediaEnrichmentEntity? {
        if (!tmdbClient.isConfigured) return null
        ensureCacheVersion()
        val mediaType = if (item.isSeries || item.type == CategoryType.SERIES) "tv" else "movie"
        val key = NameNormalizer.tmdbCacheKey(mediaType, item.name, item.originalName, item.year)
        val now = System.currentTimeMillis()

        if (!forceRefresh) {
            val cached = withContext(Dispatchers.IO) { db.mediaEnrichmentDao().getByKey(key) }
            val needsKeywordBackfill = cached != null && cached.tmdbId > 0 &&
                cached.genresCsv.isBlank() && cached.keywordsCsv.isBlank()
            if (cached != null && !needsKeywordBackfill && (now - cached.updatedAtEpoch) < CACHE_TTL_MS) {
                return cached
            }
        }

        val deferred = inFlight.computeIfAbsent(key) {
            repoScope.async {
                try {
                    semaphore.withPermit {
                        fetchAndCache(key, mediaType, item)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    null
                } finally {
                    inFlight.remove(key)
                }
            }
        }
        return deferred.await()
    }

    suspend fun enrichBatchThrottled(items: List<MediaItemEntity>, maxToFetch: Int = 18) {
        if (!tmdbClient.isConfigured || items.isEmpty()) return
        ensureCacheVersion()
        val now = System.currentTimeMillis()
        val keyed = items.take(80).map { it to cacheKeyFor(it) }
        val existingMap = withContext(Dispatchers.IO) {
            val keys = keyed.map { it.second }.distinct()
            if (keys.isEmpty()) emptyMap()
            else db.mediaEnrichmentDao().getByKeys(keys).associateBy { it.cacheKey }
        }
        val toFetch = keyed
            .filter { (_, k) ->
                val c = existingMap[k]
                c == null || (now - c.updatedAtEpoch) >= CACHE_TTL_MS
            }
            .distinctBy { it.second }
            .take(maxToFetch)

        if (toFetch.isEmpty()) return
        coroutineScope {
            toFetch.map { (item, _) ->
                async { runSuspendCatching { enrichItem(item) } }
            }.awaitAll()
        }
    }

    suspend fun discoverOnPortal(
        profileId: Long,
        isSeries: Boolean,
        platform: StreamingPlatform,
        apiClient: StalkerApiClient,
        existingItems: List<MediaItemEntity>,
        page: Int = 1
    ): DiscoverPlatformResult {
        val safePage = page.coerceAtLeast(1)
        if (!tmdbClient.isConfigured || platform == StreamingPlatform.ALL || profileId <= 0L) {
            return DiscoverPlatformResult(0, 0, "Select a streaming platform first.", page = safePage, hasMorePages = false)
        }
        ensureCacheVersion()
        val mediaType = if (isSeries) "tv" else "movie"
        val dbType = if (isSeries) CategoryType.SERIES else CategoryType.VOD
        val discoveredPage = runSuspendCatching {
            tmdbClient.discoverByPlatformPage(mediaType, platform, page = safePage)
        }.getOrNull()
        if (discoveredPage == null || discoveredPage.items.isEmpty()) {
            return DiscoverPlatformResult(
                matchedCount = 0,
                checkedTitles = 0,
                message = if (safePage <= 1) {
                    "No ${platform.label} titles returned by TMDB."
                } else {
                    "No more ${platform.label} titles on TMDB."
                },
                page = safePage,
                hasMorePages = false
            )
        }

        val now = System.currentTimeMillis()
        val existingByNorm = existingItems.groupBy {
            NameNormalizer.cleanForTmdb(it.name, it.originalName, it.year).title.lowercase()
        }
        val discoverSemaphore = Semaphore(4)

        val perItemResults = coroutineScope {
            discoveredPage.items.mapIndexed { idx, item ->
                async {
                    discoverSemaphore.withPermit {
                        val normDisc = NameNormalizer.cleanForTmdb(item.title, "", item.year).title.lowercase()
                        val localMatch = existingByNorm[normDisc]?.firstOrNull()
                        val portalMatches = if (localMatch != null) {
                            listOf(localMatch)
                        } else {
                            val remote = runSuspendCatching {
                                if (isSeries) {
                                    apiClient.getSeriesList(categoryId = "*", page = 1, searchQuery = item.title).items
                                } else {
                                    apiClient.getVodList(categoryId = "*", page = 1, searchQuery = item.title).items
                                }
                            }.getOrDefault(emptyList())
                            val mapped = remote.map {
                                it.toEntity(
                                    profileId = profileId,
                                    type = dbType,
                                    cachedAt = now,
                                    portalIndex = 100_000 + safePage * 100 + idx
                                )
                            }
                            mapped.filter {
                                val normLocal = NameNormalizer.cleanForTmdb(it.name, it.originalName, it.year).title.lowercase()
                                normLocal == normDisc || normLocal.startsWith(normDisc) || normDisc.startsWith(normLocal)
                            }
                        }

                        if (portalMatches.isEmpty()) {
                            return@withPermit Pair(emptyList<MediaItemEntity>(), emptyList<MediaEnrichmentEntity>())
                        }

                        val details = runSuspendCatching { tmdbClient.getDetailsWithProviders(mediaType, item.id) }.getOrNull()
                        val platformsCsv = details?.platforms?.allPlatforms
                            ?.takeIf { it.isNotEmpty() }
                            ?.joinToString(",")
                            ?: platform.label
                        val primaryPlatform = details?.platforms?.primaryPlatform?.ifBlank { platform.label } ?: platform.label
                        val originalNetwork = details?.platforms?.originalNetwork.orEmpty()
                        val overview = details?.overview?.ifBlank { item.overview } ?: item.overview
                        val poster = details?.posterPath?.ifBlank { item.posterPath } ?: item.posterPath
                        val rating = details?.rating?.ifBlank { item.rating } ?: item.rating

                        val itemsToInsert = if (localMatch == null) portalMatches else emptyList()
                        val enrichmentRows = portalMatches.map { pm ->
                            val cacheKey = NameNormalizer.tmdbCacheKey(mediaType, pm.name, pm.originalName, pm.year)
                            MediaEnrichmentEntity(
                                cacheKey = cacheKey,
                                tmdbId = item.id,
                                mediaType = mediaType,
                                primaryPlatform = primaryPlatform,
                                allPlatformsCsv = platformsCsv,
                                originalNetwork = originalNetwork,
                                tmdbRating = rating,
                                overview = overview,
                                posterPath = poster,
                                updatedAtEpoch = now,
                                genresCsv = details?.genres?.joinToString(",").orEmpty(),
                                keywordsCsv = details?.keywords?.joinToString(",").orEmpty()
                            )
                        }
                        Pair(itemsToInsert, enrichmentRows)
                    }
                }
            }.awaitAll()
        }

        val newEntities = perItemResults.flatMap { it.first }.distinctBy { it.id }
        val enrichments = perItemResults.flatMap { it.second }.distinctBy { it.cacheKey }

        withContext(Dispatchers.IO) {
            if (newEntities.isNotEmpty()) {
                db.mediaItemDao().upsertAll(newEntities)
            }
            if (enrichments.isNotEmpty()) {
                db.mediaEnrichmentDao().upsertAll(enrichments)
            }
        }
        val checked = discoveredPage.items.size
        val matched = enrichments.size
        val msg = if (matched > 0) {
            "Page ${discoveredPage.page}: matched $matched ${platform.label} title(s) on portal."
        } else {
            "Page ${discoveredPage.page}: checked $checked ${platform.label} titles — none matched on portal."
        }
        return DiscoverPlatformResult(
            matchedCount = matched,
            checkedTitles = checked,
            message = msg,
            page = discoveredPage.page,
            hasMorePages = discoveredPage.hasMore
        )
    }

    private suspend fun fetchAndCache(
        cacheKey: String,
        mediaType: String,
        item: MediaItemEntity
    ): MediaEnrichmentEntity {
        val now = System.currentTimeMillis()
        val primaryCand = NameNormalizer.cleanForTmdb(item.name, item.originalName, item.year)
        var hit = tmdbClient.search(mediaType, primaryCand.title, primaryCand.year)
        if (hit == null) {
            val altCand = NameNormalizer.fallbackTmdbCandidate(item.name, item.originalName, item.year)
            if (altCand != null) {
                hit = tmdbClient.search(mediaType, altCand.title, altCand.year)
            }
        }

        val entity = if (hit == null) {
            MediaEnrichmentEntity(
                cacheKey = cacheKey,
                tmdbId = -1,
                mediaType = mediaType,
                updatedAtEpoch = now
            )
        } else {
            val details = tmdbClient.getDetailsWithProviders(mediaType, hit.id)
            MediaEnrichmentEntity(
                cacheKey = cacheKey,
                tmdbId = hit.id,
                mediaType = mediaType,
                primaryPlatform = details?.platforms?.primaryPlatform.orEmpty(),
                allPlatformsCsv = details?.platforms?.allPlatforms?.joinToString(",").orEmpty(),
                originalNetwork = details?.platforms?.originalNetwork.orEmpty(),
                tmdbRating = details?.rating?.ifBlank { hit.rating } ?: hit.rating,
                overview = details?.overview?.ifBlank { hit.overview } ?: hit.overview,
                posterPath = details?.posterPath?.ifBlank { hit.posterPath } ?: hit.posterPath,
                updatedAtEpoch = now,
                genresCsv = details?.genres?.joinToString(",").orEmpty(),
                keywordsCsv = details?.keywords?.joinToString(",").orEmpty()
            )
        }
        withContext(Dispatchers.IO) {
            db.mediaEnrichmentDao().upsert(entity)
        }
        return entity
    }

    companion object {
        const val CACHE_TTL_MS = 30L * 24L * 60L * 60L * 1000L // 30 days
        const val ENRICHMENT_CACHE_VERSION = 2
    }
}
