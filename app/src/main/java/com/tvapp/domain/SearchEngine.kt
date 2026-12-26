package com.tvapp.domain

import com.tvapp.data.local.CategoryEntity
import com.tvapp.data.local.CategoryType
import com.tvapp.data.local.ChannelEntity
import com.tvapp.data.local.MediaEnrichmentEntity
import com.tvapp.data.local.MediaItemEntity
import com.tvapp.data.local.TvAppDatabase
import com.tvapp.data.stalker.StalkerApiClient
import com.tvapp.data.stalker.StalkerVodItem
import com.tvapp.data.tmdb.TmdbClient
import com.tvapp.data.tmdb.TmdbDiscoverItem
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

enum class SearchFilter(val label: String) {
    ALL("All"),
    LIVE("Live TV"),
    MOVIES("Movies"),
    SERIES("Series"),
    CATEGORIES("Categories")
}

data class ChannelSearchHit(
    val channel: ChannelEntity,
    val nowPlaying: String = "",
    val score: Int = 0
)

data class MediaSearchHit(
    val item: MediaItemEntity,
    val score: Int = 0
)

data class MediaVariantItem(
    val item: MediaItemEntity,
    val info: NameNormalizer.MediaVariantInfo,
    val score: Int
)

data class GroupedMediaSearchHit(
    val primary: MediaItemEntity,
    val primaryInfo: NameNormalizer.MediaVariantInfo,
    val variants: List<MediaVariantItem>,
    val score: Int
)

object SearchVariantGrouper {
    fun group(
        hits: List<MediaSearchHit>,
        categoryTitleById: Map<String, String> = emptyMap()
    ): List<GroupedMediaSearchHit> =
        groupInternal(hits, categoryTitleById, preserveInputOrder = false)

    fun groupMediaItems(
        items: List<MediaItemEntity>,
        categoryTitleById: Map<String, String> = emptyMap()
    ): List<GroupedMediaSearchHit> =
        groupInternal(items.map { MediaSearchHit(it, 0) }, categoryTitleById, preserveInputOrder = true)

    private fun groupInternal(
        hits: List<MediaSearchHit>,
        categoryTitleById: Map<String, String>,
        preserveInputOrder: Boolean
    ): List<GroupedMediaSearchHit> {
        if (hits.isEmpty()) return emptyList()
        val buckets = LinkedHashMap<String, MutableList<MediaVariantItem>>()

        for (hit in hits) {
            val catTitle = categoryTitleById[hit.item.categoryId].orEmpty()
            val info = NameNormalizer.extractMediaVariant(
                name = hit.item.name,
                originalName = hit.item.originalName,
                year = hit.item.year,
                categoryTitle = catTitle
            )
            val entry = MediaVariantItem(hit.item, info, hit.score)
            val compactBase = info.baseKey.replace(" ", "")

            // Match an existing bucket with the same compactBase (ignoring hyphen/space differences
            // like "Spider-Man" vs "Spiderman") unless years clearly indicate a remake (> 1 yr apart).
            val hitYearInt = info.year.toIntOrNull()
            val targetKey = buckets.keys.firstOrNull { key ->
                if (!key.startsWith("$compactBase|")) return@firstOrNull false
                val existing = buckets[key].orEmpty()
                val existingYears = existing.mapNotNull { it.info.year.toIntOrNull() }
                if (hitYearInt == null || existingYears.isEmpty()) {
                    true
                } else {
                    existingYears.all { kotlin.math.abs(it - hitYearInt) <= 1 }
                }
            } ?: "$compactBase|${info.year.ifBlank { "any" }}"

            buckets.getOrPut(targetKey) { mutableListOf() }.add(entry)
        }

        val grouped = buckets.values.map { rawList ->
            val sorted = rawList.sortedWith(
                compareBy<MediaVariantItem> { it.info.sortRank }
                    .thenByDescending { it.score }
                    .thenBy { it.item.name.lowercase() }
            )
            val best = sorted.first()
            val maxScore = sorted.maxOf { it.score }
            GroupedMediaSearchHit(
                primary = best.item,
                primaryInfo = best.info,
                variants = sorted,
                score = maxScore
            )
        }
        return if (preserveInputOrder) grouped else grouped.sortedByDescending { it.score }
    }

    fun compactBadge(variants: List<MediaVariantItem>): String {
        if (variants.size <= 1) return ""
        val langCodes = variants.map { it.info.languageCode }.distinct()
        if (langCodes.size > 1) {
            val shown = langCodes.take(2).joinToString(" · ")
            val overflow = variants.size - langCodes.take(2).size
            return if (overflow > 0) "$shown · +$overflow" else shown
        }
        val tags = variants.map {
            if (it.info.quality.isNotBlank()) "${it.info.languageCode} ${it.info.quality}" else it.info.languageCode
        }.distinct()
        val shown = tags.take(2).joinToString(" · ")
        val overflow = variants.size - tags.take(2).size
        return if (overflow > 0) "$shown · +$overflow" else shown
    }

    fun optionLabel(variant: MediaVariantItem): String {
        val lang = if (variant.info.isDubbed && !variant.info.isDualAudio) {
            "${variant.info.languageLabel} (Dubbed)"
        } else {
            variant.info.languageLabel
        }
        return if (variant.info.quality.isNotBlank()) {
            "$lang • ${variant.info.quality}"
        } else {
            lang
        }
    }
}

data class CategorySearchHit(
    val category: CategoryEntity,
    val score: Int = 0
)

data class SearchResultsState(
    val query: String = "",
    val filter: SearchFilter = SearchFilter.ALL,
    val channels: List<ChannelSearchHit> = emptyList(),
    val movies: List<MediaSearchHit> = emptyList(),
    val series: List<MediaSearchHit> = emptyList(),
    val categories: List<CategorySearchHit> = emptyList(),
    val isSearchingPortal: Boolean = false,
    val localElapsedMs: Long = 0L,
    val portalError: String? = null,
    val smartSearchNote: String = ""
) {
    val isEmpty: Boolean
        get() = channels.isEmpty() && movies.isEmpty() && series.isEmpty() && categories.isEmpty()
}

/**
 * Two-tier Hybrid + Semantic Smart Search Engine:
 * - Tier 1 (instant, <40ms): Room FTS4 + fuzzy/typo scorer + semantic taxonomy expansion across
 *   Live Channels (including category names), EPG, cached Movies/Series, descriptions, and TMDB
 *   genres/keywords/overviews in `media_enrichment`.
 * - Tier 2 (live portal + TMDB concept discovery): Parallel Stalker VOD + Series search, plus
 *   TMDB `/3/search/keyword` + `/3/discover/{movie|tv}` cross-matched live against the portal for
 *   natural-language queries like "animal documentaries" or "90s action movies".
 */
class SearchEngine(
    private val db: TvAppDatabase,
    private val apiClient: StalkerApiClient,
    private val tmdbClient: TmdbClient? = null
) {
    private val recentPortalFetches = ConcurrentHashMap<String, Long>()

    fun markPortalQueryCached(profileId: Long, query: String, filter: SearchFilter = SearchFilter.ALL) {
        val trimmed = query.trim().lowercase()
        if (profileId <= 0L || trimmed.isEmpty()) return
        recordPortalCache("$profileId|${filter.name}|$trimmed", System.currentTimeMillis())
    }

    private fun recordPortalCache(key: String, nowMs: Long) {
        recentPortalFetches[key] = nowMs
        if (recentPortalFetches.size > MAX_PORTAL_CACHE_ENTRIES) {
            val expiredKeys = recentPortalFetches.entries
                .filter { (nowMs - it.value) >= PORTAL_CACHE_TTL_MS }
                .map { it.key }
            expiredKeys.forEach { recentPortalFetches.remove(it) }
            if (recentPortalFetches.size > MAX_PORTAL_CACHE_ENTRIES) {
                recentPortalFetches.entries
                    .sortedBy { it.value }
                    .take(recentPortalFetches.size - MAX_PORTAL_CACHE_ENTRIES)
                    .forEach { recentPortalFetches.remove(it.key) }
            }
        }
    }

    private fun wasPortalRecentlyFetched(profileId: Long, query: String, filter: SearchFilter): Boolean {
        val now = System.currentTimeMillis()
        val normalized = query.trim().lowercase()
        val specificTs = recentPortalFetches["$profileId|${filter.name}|$normalized"] ?: 0L
        val allTs = recentPortalFetches["$profileId|${SearchFilter.ALL.name}|$normalized"] ?: 0L
        return (now - maxOf(specificTs, allTs)) < PORTAL_CACHE_TTL_MS
    }

    fun search(
        profileId: Long,
        query: String,
        filter: SearchFilter,
        isDemoProfile: Boolean,
        portalStandoffMs: Long = 350L
    ): Flow<SearchResultsState> = flow {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            emit(SearchResultsState(query = "", filter = filter))
            return@flow
        }

        val plan = SemanticSearchPlanner.plan(trimmed)
        val t0 = System.nanoTime()
        val local = runLocalSearch(profileId, trimmed, filter, plan)
        val localMs = (System.nanoTime() - t0) / 1_000_000L

        val recentlyFetched = wasPortalRecentlyFetched(profileId, trimmed, filter)
        val shouldQueryPortal = !isDemoProfile &&
            !recentlyFetched &&
            trimmed.length >= 2 &&
            (filter == SearchFilter.ALL || filter == SearchFilter.MOVIES || filter == SearchFilter.SERIES)

        val smartNote = if (plan.isSemantic && plan.summaryLabel.isNotBlank()) {
            "Smart Match: ${plan.summaryLabel}"
        } else ""

        emit(
            local.copy(
                query = trimmed,
                filter = filter,
                isSearchingPortal = shouldQueryPortal,
                localElapsedMs = localMs,
                smartSearchNote = smartNote
            )
        )

        if (!shouldQueryPortal) return@flow

        // Give the user a standoff window before hitting the remote portal
        if (portalStandoffMs > 0L) {
            delay(portalStandoffMs)
        }

        // Tier 2: parallel live portal search + bounded TMDB semantic concept discovery (when semantic)
        var portalErr: String? = null
        val newMovies = mutableListOf<MediaItemEntity>()
        val newSeries = mutableListOf<MediaItemEntity>()
        val semanticBoostById = HashMap<String, Int>()
        val newEnrichments = mutableListOf<MediaEnrichmentEntity>()
        val runSemanticTmdb = plan.isSemantic && tmdbClient?.isConfigured == true

        // 2A: Fast literal Stalker portal search first (emits immediately if semantic TMDB is still running)
        supervisorScope {
            val movieDeferred: kotlinx.coroutines.Deferred<List<StalkerVodItem>>? =
                if (filter == SearchFilter.ALL || filter == SearchFilter.MOVIES) {
                    async {
                        runSuspendCatching { apiClient.getVodList(searchQuery = trimmed, page = 1).items }
                            .onFailure { portalErr = it.message }
                            .getOrDefault(emptyList())
                    }
                } else null

            val seriesDeferred: kotlinx.coroutines.Deferred<List<StalkerVodItem>>? =
                if (filter == SearchFilter.ALL || filter == SearchFilter.SERIES) {
                    async {
                        runSuspendCatching { apiClient.getSeriesList(searchQuery = trimmed, page = 1).items }
                            .onFailure { if (portalErr == null) portalErr = it.message }
                            .getOrDefault(emptyList())
                    }
                } else null

            val semanticDeferred = if (runSemanticTmdb) {
                async {
                    runSuspendCatching {
                        runSemanticTmdbPortalDiscovery(
                            profileId = profileId,
                            plan = plan,
                            wantMovies = filter == SearchFilter.ALL || filter == SearchFilter.MOVIES,
                            wantSeries = filter == SearchFilter.ALL || filter == SearchFilter.SERIES,
                            client = tmdbClient!!
                        )
                    }.getOrNull()
                }
            } else null

            val now = System.currentTimeMillis()
            movieDeferred?.await()?.forEach { vod ->
                newMovies.add(vod.toEntity(profileId, if (vod.isSeries) CategoryType.SERIES else CategoryType.VOD, now))
            }
            seriesDeferred?.await()?.forEach { ser ->
                newSeries.add(ser.toEntity(profileId, CategoryType.SERIES, now))
            }

            // Emit literal portal results immediately while TMDB semantic cross-matching finishes
            if (runSemanticTmdb && (newMovies.isNotEmpty() || newSeries.isNotEmpty())) {
                val interimMovies = if (filter == SearchFilter.ALL || filter == SearchFilter.MOVIES) {
                    mergeMediaHits(trimmed, local.movies.map { it.item } + newMovies.filter { !it.isSeries }, plan)
                } else emptyList()
                val interimSeries = if (filter == SearchFilter.ALL || filter == SearchFilter.SERIES) {
                    mergeMediaHits(trimmed, local.series.map { it.item } + newSeries + newMovies.filter { it.isSeries }, plan)
                } else emptyList()
                emit(
                    local.copy(
                        query = trimmed,
                        filter = filter,
                        movies = interimMovies,
                        series = interimSeries,
                        isSearchingPortal = true,
                        localElapsedMs = localMs,
                        smartSearchNote = smartNote
                    )
                )
            }

            semanticDeferred?.await()?.let { sem ->
                newMovies.addAll(sem.movies)
                newSeries.addAll(sem.series)
                semanticBoostById.putAll(sem.scoreBoostByKey)
                newEnrichments.addAll(sem.enrichments)
            }
        }

        val toCache = (newMovies + newSeries).distinctBy { "${it.type}_${it.id}" }
        if (toCache.isNotEmpty()) {
            db.mediaItemDao().upsertAll(toCache)
        }
        if (newEnrichments.isNotEmpty()) {
            val dedupEnr = newEnrichments.distinctBy { it.cacheKey }
            val existingByKey = runCatching {
                db.mediaEnrichmentDao().getByKeys(dedupEnr.map { it.cacheKey }).associateBy { it.cacheKey }
            }.getOrDefault(emptyMap())
            val mergedEnr = dedupEnr.map { fresh ->
                val prev = existingByKey[fresh.cacheKey]
                if (prev != null && prev.tmdbId > 0) {
                    prev.copy(
                        genresCsv = prev.genresCsv.ifBlank { fresh.genresCsv },
                        keywordsCsv = prev.keywordsCsv.ifBlank { fresh.keywordsCsv },
                        overview = prev.overview.ifBlank { fresh.overview },
                        posterPath = prev.posterPath.ifBlank { fresh.posterPath },
                        tmdbRating = prev.tmdbRating.ifBlank { fresh.tmdbRating }
                    )
                } else fresh
            }
            db.mediaEnrichmentDao().upsertAll(mergedEnr)
        }
        // Only cache successful portal lookups so transient failures/cancellations never poison future searches
        if (portalErr == null) {
            recordPortalCache("$profileId|${filter.name}|${trimmed.lowercase()}", System.currentTimeMillis())
        }

        val enrichByKey = if (plan.isSemantic) {
            runCatching { db.mediaEnrichmentDao().getAll().associateBy { it.cacheKey } }.getOrDefault(emptyMap())
        } else emptyMap()
        val catTitleById = if (plan.isSemantic) {
            runCatching { db.categoryDao().getAllVisible(profileId).associate { it.id to it.cleanTitle } }.getOrDefault(emptyMap())
        } else emptyMap()

        val mergedMovies = if (filter == SearchFilter.ALL || filter == SearchFilter.MOVIES) {
            mergeMediaHits(
                query = trimmed,
                items = local.movies.map { it.item } + newMovies.filter { !it.isSeries },
                plan = plan,
                enrichByKey = enrichByKey,
                catTitleById = catTitleById,
                semanticBoostByKey = semanticBoostById
            )
        } else emptyList()

        val mergedSeries = if (filter == SearchFilter.ALL || filter == SearchFilter.SERIES) {
            mergeMediaHits(
                query = trimmed,
                items = local.series.map { it.item } + newSeries + newMovies.filter { it.isSeries },
                plan = plan,
                enrichByKey = enrichByKey,
                catTitleById = catTitleById,
                semanticBoostByKey = semanticBoostById
            )
        } else emptyList()

        emit(
            local.copy(
                query = trimmed,
                filter = filter,
                movies = mergedMovies,
                series = mergedSeries,
                isSearchingPortal = false,
                localElapsedMs = localMs,
                portalError = if (mergedMovies.isEmpty() && mergedSeries.isEmpty()) portalErr else null,
                smartSearchNote = smartNote
            )
        )
    }

    private data class SemanticDiscoveryResult(
        val movies: List<MediaItemEntity>,
        val series: List<MediaItemEntity>,
        val enrichments: List<MediaEnrichmentEntity>,
        val scoreBoostByKey: Map<String, Int>
    )

    private suspend fun runSemanticTmdbPortalDiscovery(
        profileId: Long,
        plan: SemanticQueryPlan,
        wantMovies: Boolean,
        wantSeries: Boolean,
        client: TmdbClient
    ): SemanticDiscoveryResult = coroutineScope {
        val keywordIds = plan.tmdbKeywordQueries.take(2)
            .map { kw -> async { runSuspendCatching { client.searchKeywordIds(kw, maxResults = 3) }.getOrDefault(emptyList()) } }
            .awaitAll()
            .flatten()
            .distinct()
            .take(5)

        val movieDiscoverDeferred = if (wantMovies && (plan.movieGenreIds.isNotEmpty() || keywordIds.isNotEmpty() || plan.originalLanguage != null)) {
            async {
                val primary = runSuspendCatching {
                    client.discoverByConcept(
                        mediaType = "movie",
                        genreIds = plan.movieGenreIds,
                        keywordIds = keywordIds,
                        originalLanguage = plan.originalLanguage,
                        yearGte = plan.yearGte,
                        yearLte = plan.yearLte,
                        page = 1
                    )
                }.getOrDefault(emptyList())
                // If combining genre + keyword was too narrow, broaden to genre-only or keyword-only
                if (primary.size >= 4 || keywordIds.isEmpty() || plan.movieGenreIds.isEmpty()) primary
                else primary + runSuspendCatching {
                    client.discoverByConcept(
                        mediaType = "movie",
                        genreIds = emptyList(),
                        keywordIds = keywordIds,
                        originalLanguage = plan.originalLanguage,
                        yearGte = plan.yearGte,
                        yearLte = plan.yearLte,
                        page = 1
                    )
                }.getOrDefault(emptyList())
            }
        } else null

        val tvDiscoverDeferred = if (wantSeries && (plan.tvGenreIds.isNotEmpty() || keywordIds.isNotEmpty() || plan.originalLanguage != null)) {
            async {
                val primary = runSuspendCatching {
                    client.discoverByConcept(
                        mediaType = "tv",
                        genreIds = plan.tvGenreIds,
                        keywordIds = keywordIds,
                        originalLanguage = plan.originalLanguage,
                        yearGte = plan.yearGte,
                        yearLte = plan.yearLte,
                        page = 1
                    )
                }.getOrDefault(emptyList())
                if (primary.size >= 4 || keywordIds.isEmpty() || plan.tvGenreIds.isEmpty()) primary
                else primary + runSuspendCatching {
                    client.discoverByConcept(
                        mediaType = "tv",
                        genreIds = emptyList(),
                        keywordIds = keywordIds,
                        originalLanguage = plan.originalLanguage,
                        yearGte = plan.yearGte,
                        yearLte = plan.yearLte,
                        page = 1
                    )
                }.getOrDefault(emptyList())
            }
        } else null

        val discoveredMovies = movieDiscoverDeferred?.await().orEmpty().distinctBy { it.id }.take(6)
        val discoveredTv = tvDiscoverDeferred?.await().orEmpty().distinctBy { it.id }.take(6)
        val sem = Semaphore(6)
        val now = System.currentTimeMillis()
        val matchedMovies = Collections.synchronizedList(mutableListOf<MediaItemEntity>())
        val matchedSeries = Collections.synchronizedList(mutableListOf<MediaItemEntity>())
        val enrichments = Collections.synchronizedList(mutableListOf<MediaEnrichmentEntity>())
        val scoreBoost = ConcurrentHashMap<String, Int>()

        val genresCsv = plan.genreLabels.joinToString(",")
        val keywordsCsv = (plan.tmdbKeywordQueries + plan.topicTerms.take(8)).distinct().joinToString(",")

        suspend fun matchOne(item: TmdbDiscoverItem, isSeries: Boolean, rankIdx: Int) {
            sem.withPermit {
                val normDisc = NameNormalizer.cleanForTmdb(item.title, "", item.year).title.lowercase()
                if (normDisc.length < 2) return@withPermit
                val remote = runSuspendCatching {
                    if (isSeries) apiClient.getSeriesList(categoryId = "*", page = 1, searchQuery = item.title).items
                    else apiClient.getVodList(categoryId = "*", page = 1, searchQuery = item.title).items
                }.getOrDefault(emptyList())
                val dbType = if (isSeries) CategoryType.SERIES else CategoryType.VOD
                val mediaType = if (isSeries) "tv" else "movie"
                val matches = remote.map {
                    it.toEntity(profileId = profileId, type = dbType, cachedAt = now)
                }.filter {
                    val normLocal = NameNormalizer.cleanForTmdb(it.name, it.originalName, it.year).title.lowercase()
                    normLocal == normDisc || normLocal.startsWith(normDisc) || normDisc.startsWith(normLocal)
                }.take(4)

                if (matches.isEmpty()) return@withPermit
                val boost = (760 - rankIdx * 12).coerceAtLeast(580)
                val enr = matches.map { m ->
                    MediaEnrichmentEntity(
                        cacheKey = NameNormalizer.tmdbCacheKey(mediaType, m.name, m.originalName, m.year),
                        tmdbId = item.id,
                        mediaType = mediaType,
                        tmdbRating = item.rating,
                        overview = item.overview,
                        posterPath = item.posterPath,
                        updatedAtEpoch = now,
                        genresCsv = genresCsv,
                        keywordsCsv = keywordsCsv
                    )
                }
                if (isSeries) matchedSeries.addAll(matches) else matchedMovies.addAll(matches)
                matches.forEach { m ->
                    val k = "${m.type}_${m.id}"
                    scoreBoost.merge(k, boost) { a, b -> maxOf(a, b) }
                }
                enrichments.addAll(enr)
            }
        }

        // Hard 6.5s budget so semantic portal cross-matching returns briskly with whatever matched
        withTimeoutOrNull(SEMANTIC_DISCOVERY_BUDGET_MS) {
            coroutineScope {
                val movieJobs = discoveredMovies.mapIndexed { idx, item -> async { matchOne(item, false, idx) } }
                val tvJobs = discoveredTv.mapIndexed { idx, item -> async { matchOne(item, true, idx) } }
                movieJobs.awaitAll()
                tvJobs.awaitAll()
            }
        }

        SemanticDiscoveryResult(
            movies = matchedMovies.toList(),
            series = matchedSeries.toList(),
            enrichments = enrichments.toList(),
            scoreBoostByKey = scoreBoost.toMap()
        )
    }

    suspend fun runLocalSearch(
        profileId: Long,
        query: String,
        filter: SearchFilter,
        plan: SemanticQueryPlan = SemanticSearchPlanner.plan(query)
    ): SearchResultsState = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val ftsQuery = NameNormalizer.toFtsPrefixQuery(query)
        val nowSec = System.currentTimeMillis() / 1000L
        val allVisibleCategories = db.categoryDao().getAllVisible(profileId)
        val catTitleById = allVisibleCategories.associate { it.id to it.cleanTitle }

        val channels = if (filter == SearchFilter.ALL || filter == SearchFilter.LIVE) {
            val ftsHits = if (ftsQuery.isNotBlank()) {
                runCatching { db.channelDao().searchFts(profileId, ftsQuery, limit = 80) }.getOrDefault(emptyList())
            } else emptyList()

            // EPG title match so searching a live game or show surfaces the right channel
            val activeEpg = db.epgDao().getActivePrograms(profileId, nowSec, nowSec + 4 * 3600L)
            val nowByChannel = activeEpg.groupBy { it.channelId }.mapValues { (_, list) ->
                list.firstOrNull { it.startEpoch <= nowSec && it.endEpoch >= nowSec }?.title
                    ?: list.firstOrNull()?.title.orEmpty()
            }
            val epgTerms = if (plan.isSemantic) (plan.topicTerms + plan.liveChannelHints).take(12) else emptyList()
            val epgMatchedChannelIds = if (activeEpg.size <= 1500) {
                activeEpg
                    .filter { ep ->
                        ep.title.contains(query, ignoreCase = true) ||
                            FuzzyScorer.score(query, ep.title) >= 520 ||
                            (epgTerms.isNotEmpty() && epgTerms.any { t -> t.length >= 4 && ep.title.contains(t, ignoreCase = true) })
                    }
                    .map { it.channelId }
                    .toSet()
            } else {
                activeEpg.filter { ep ->
                    ep.title.contains(query, ignoreCase = true) ||
                        (epgTerms.isNotEmpty() && epgTerms.any { t -> t.length >= 4 && ep.title.contains(t, ignoreCase = true) })
                }.map { it.channelId }.toSet()
            }

            // Semantic Live TV channel + category expansion (e.g. "animal documentaries" -> Animal Planet, Nat Geo Wild, Documentary group)
            val semanticChannelCandidates = LinkedHashMap<String, ChannelEntity>()
            val semanticLiveCatIds = HashSet<String>()
            if (plan.isSemantic && plan.liveChannelHints.isNotEmpty()) {
                val liveCats = allVisibleCategories.filter { it.type == CategoryType.LIVE }
                val hintsLower = plan.liveChannelHints.map { it.lowercase() }
                liveCats.forEach { cat ->
                    val hay = "${cat.cleanTitle} ${cat.title}".lowercase()
                    if (hintsLower.any { h -> h.length >= 4 && hay.contains(h) }) {
                        semanticLiveCatIds.add(cat.id)
                    }
                }
                if (semanticLiveCatIds.isNotEmpty()) {
                    runSuspendCatching {
                        db.channelDao().getByGenreIds(profileId, semanticLiveCatIds.take(15), limit = 60)
                    }.getOrDefault(emptyList()).forEach { semanticChannelCandidates[it.id] = it }
                }
                // Direct LIKE probes for top specific channel hints (e.g. "animal planet", "nat geo", "bbc earth")
                hintsLower.filter { it.length >= 4 }.take(8).forEach { hint ->
                    runSuspendCatching {
                        db.channelDao().searchLike(profileId, "%$hint%", limit = 20)
                    }.getOrDefault(emptyList()).forEach { semanticChannelCandidates.putIfAbsent(it.id, it) }
                }
            }

            // Fast SQL LIKE fallback + bounded fuzzy fallback (avoids deserializing all 10k+ channels on FTS misses)
            val candidates = if (ftsHits.isNotEmpty()) {
                ftsHits
            } else {
                val likeHits = db.channelDao().searchLike(profileId, "%$query%", limit = 80)
                if (likeHits.isNotEmpty()) {
                    likeHits
                } else if (semanticChannelCandidates.isEmpty() && query.length >= 3) {
                    db.channelDao().getTop(profileId, limit = 300)
                } else {
                    emptyList()
                }
            }
            val epgChannels = if (epgMatchedChannelIds.isNotEmpty()) {
                runSuspendCatching {
                    db.channelDao().getByIds(profileId, epgMatchedChannelIds.take(50))
                }.getOrDefault(emptyList())
            } else emptyList()

            val merged = LinkedHashMap<String, ChannelEntity>()
            ftsHits.forEach { merged[it.id] = it }
            epgChannels.forEach { merged.putIfAbsent(it.id, it) }
            semanticChannelCandidates.values.forEach { merged.putIfAbsent(it.id, it) }
            candidates.forEach { merged.putIfAbsent(it.id, it) }

            val topicLower = plan.topicTerms.map { it.lowercase() }
            val hintsLower = plan.liveChannelHints.map { it.lowercase() }

            merged.values.mapNotNull { ch ->
                val nameScore = FuzzyScorer.score(query, ch.cleanName, ch.name)
                val nowTitle = nowByChannel[ch.id].orEmpty()
                val epgBoost = if (ch.id in epgMatchedChannelIds) 560 else 0
                val semanticScore = if (plan.isSemantic) {
                    val chHay = "${ch.cleanName} ${ch.name}".lowercase()
                    val catHay = catTitleById[ch.genreId].orEmpty().lowercase()
                    val exactHintHit = hintsLower.any { h -> h.length >= 4 && chHay.contains(h) }
                    val topicHit = topicLower.any { t -> t.length >= 4 && (chHay.contains(t) || catHay.contains(t)) }
                    val catHit = ch.genreId in semanticLiveCatIds
                    when {
                        exactHintHit && topicHit -> 680
                        exactHintHit -> 610
                        topicHit -> 540
                        catHit && topicLower.isEmpty() -> 480
                        catHit -> 420
                        else -> 0
                    }
                } else 0
                val totalScore = maxOf(nameScore, epgBoost, semanticScore)
                if (totalScore > 0) ChannelSearchHit(ch, nowTitle, totalScore) else null
            }.sortedByDescending { it.score }.take(30)
        } else emptyList()

        val categories = if (filter == SearchFilter.ALL || filter == SearchFilter.CATEGORIES) {
            val allTerms = if (plan.isSemantic) plan.allLocalTerms.filter { it.length >= 4 } else emptyList()
            allVisibleCategories.mapNotNull { cat ->
                val direct = FuzzyScorer.score(query, cat.cleanTitle, cat.title)
                val sem = if (allTerms.isNotEmpty()) {
                    val hay = "${cat.cleanTitle} ${cat.title}".lowercase()
                    val hits = allTerms.count { hay.contains(it) }
                    if (hits > 0) (440 + hits * 60).coerceAtMost(640) else 0
                } else 0
                val s = maxOf(direct, sem)
                if (s > 0) CategorySearchHit(cat, s) else null
            }.sortedByDescending { it.score }.take(20)
        } else emptyList()

        val wantMovies = filter == SearchFilter.ALL || filter == SearchFilter.MOVIES
        val wantSeries = filter == SearchFilter.ALL || filter == SearchFilter.SERIES

        val enrichByKey = if (plan.isSemantic && (wantMovies || wantSeries)) {
            runCatching { db.mediaEnrichmentDao().getAll().associateBy { it.cacheKey } }.getOrDefault(emptyMap())
        } else emptyMap()

        val mediaCandidates = if (wantMovies || wantSeries) {
            val ftsHits = if (ftsQuery.isNotBlank()) {
                runCatching { db.mediaItemDao().searchFts(profileId, ftsQuery, limit = 100) }.getOrDefault(emptyList())
            } else emptyList()
            val likeFallback = if (ftsHits.size < 12) {
                db.mediaItemDao().searchLike(profileId, "%$query%", limit = 80)
            } else emptyList()
            val map = LinkedHashMap<String, MediaItemEntity>()
            ftsHits.forEach { map["${it.type}_${it.id}"] = it }
            likeFallback.forEach { map.putIfAbsent("${it.type}_${it.id}", it) }
            if (plan.isSemantic) {
                // Local cached catalog is typically 1k–3k items; scanning descriptions + TMDB enrichment takes <15ms
                db.mediaItemDao().getAll(profileId).forEach { item ->
                    if (scoreSemanticMediaItem(item, plan, enrichByKey, catTitleById) > 0) {
                        map.putIfAbsent("${item.type}_${item.id}", item)
                    }
                }
            }
            map.values.toList()
        } else emptyList()

        val movies = if (wantMovies) {
            mergeMediaHits(query, mediaCandidates.filter { !it.isSeries && it.type == CategoryType.VOD }, plan, enrichByKey, catTitleById)
        } else emptyList()

        val series = if (wantSeries) {
            mergeMediaHits(query, mediaCandidates.filter { it.isSeries || it.type == CategoryType.SERIES }, plan, enrichByKey, catTitleById)
        } else emptyList()

        SearchResultsState(
            query = query,
            filter = filter,
            channels = channels,
            movies = movies,
            series = series,
            categories = categories,
            smartSearchNote = if (plan.isSemantic && plan.summaryLabel.isNotBlank()) "Smart Match: ${plan.summaryLabel}" else ""
        )
    }

    private fun scoreSemanticMediaItem(
        item: MediaItemEntity,
        plan: SemanticQueryPlan,
        enrichByKey: Map<String, MediaEnrichmentEntity>,
        catTitleById: Map<String, String>
    ): Int {
        if (!plan.isSemantic) return 0
        val mediaType = if (item.isSeries || item.type == CategoryType.SERIES) "tv" else "movie"
        val enr = enrichByKey[NameNormalizer.tmdbCacheKey(mediaType, item.name, item.originalName, item.year)]
        val catTitle = catTitleById[item.categoryId].orEmpty()

        // Optional era filter
        val itemYear = item.year.take(4).toIntOrNull()
        if (plan.yearGte != null && itemYear != null && itemYear < plan.yearGte) return 0
        if (plan.yearLte != null && itemYear != null && itemYear > plan.yearLte) return 0

        val genreHay = "${item.genresStr} ${enr?.genresCsv.orEmpty()} $catTitle".lowercase()
        val textHay = "${item.cleanName} ${item.name} ${item.description} ${enr?.overview.orEmpty()} ${enr?.keywordsCsv.orEmpty()} $catTitle".lowercase()

        val hasGenreIntent = plan.genreLabels.isNotEmpty()
        val hasTopicIntent = plan.topicTerms.isNotEmpty()

        val genreMatch = hasGenreIntent && plan.genreLabels.any { g ->
            val gl = g.lowercase()
            genreHay.contains(gl) || (gl == "sci-fi" && (genreHay.contains("science fiction") || genreHay.contains("scifi"))) ||
                (gl == "family & kids" && (genreHay.contains("family") || genreHay.contains("kids") || genreHay.contains("animation")))
        }
        val topicMatches = if (hasTopicIntent) {
            plan.topicTerms.count { t -> t.length >= 3 && containsWord(textHay, t) }
        } else 0

        val langMatch = plan.originalLanguage != null && when (plan.originalLanguage) {
            "hi" -> textHay.contains("hindi") || textHay.contains("bollywood") || textHay.contains("indian")
            "ko" -> textHay.contains("korean") || textHay.contains("korea")
            "ja" -> textHay.contains("japanese") || textHay.contains("anime")
            "es" -> textHay.contains("spanish")
            "fr" -> textHay.contains("french")
            else -> false
        }

        return when {
            hasGenreIntent && hasTopicIntent -> when {
                genreMatch && topicMatches >= 2 -> 740
                genreMatch && topicMatches == 1 -> 680
                topicMatches >= 2 -> 560
                topicMatches == 1 -> 440
                else -> 0
            }
            hasGenreIntent -> when {
                genreMatch && langMatch -> 680
                genreMatch -> 580
                else -> 0
            }
            hasTopicIntent -> when {
                topicMatches >= 2 -> 660
                topicMatches == 1 -> 520
                else -> 0
            }
            langMatch -> 540
            else -> 0
        }
    }

    private fun containsWord(haystack: String, needle: String): Boolean {
        val idx = haystack.indexOf(needle)
        if (idx < 0) return false
        val startOk = idx == 0 || !haystack[idx - 1].isLetterOrDigit()
        val endIdx = idx + needle.length
        val endOk = endIdx >= haystack.length || !haystack[endIdx].isLetterOrDigit()
        return startOk && endOk
    }

    private fun mergeMediaHits(
        query: String,
        items: List<MediaItemEntity>,
        plan: SemanticQueryPlan = SemanticQueryPlan(query, isSemantic = false),
        enrichByKey: Map<String, MediaEnrichmentEntity> = emptyMap(),
        catTitleById: Map<String, String> = emptyMap(),
        semanticBoostByKey: Map<String, Int> = emptyMap()
    ): List<MediaSearchHit> {
        val dedup = LinkedHashMap<String, MediaItemEntity>()
        items.forEach { dedup["${it.type}_${it.id}"] = it }
        return dedup.values.mapNotNull { item ->
            val key = "${item.type}_${item.id}"
            val titleScore = FuzzyScorer.score(query, item.cleanName, item.name)
            val genreScore = if (item.genresStr.isNotBlank()) {
                (FuzzyScorer.score(query, item.genresStr) * 0.7).toInt()
            } else 0
            val descScore = if (item.description.isNotBlank() && item.description.contains(query, ignoreCase = true)) {
                500
            } else 0
            val semanticLocalScore = if (plan.isSemantic) {
                scoreSemanticMediaItem(item, plan, enrichByKey, catTitleById)
            } else 0
            val tmdbBoost = semanticBoostByKey[key] ?: 0
            val best = maxOf(titleScore, genreScore, descScore, semanticLocalScore, tmdbBoost)
            if (best > 0) MediaSearchHit(item, best) else null
        }.sortedByDescending { it.score }.take(30)
    }

    companion object {
        private const val PORTAL_CACHE_TTL_MS = 120_000L
        private const val SEMANTIC_DISCOVERY_BUDGET_MS = 6_500L
        private const val MAX_PORTAL_CACHE_ENTRIES = 200

        fun StalkerVodItem.toEntity(
            profileId: Long,
            type: String,
            cachedAt: Long,
            fallbackCategoryId: String = "",
            portalIndex: Int = Int.MAX_VALUE
        ): MediaItemEntity =
            MediaItemEntity(
                profileId = profileId,
                type = type,
                id = id,
                categoryId = categoryId.ifBlank { fallbackCategoryId.takeIf { it.isNotBlank() && it != "*" }.orEmpty() },
                name = name,
                cleanName = NameNormalizer.clean(name),
                description = description,
                year = year,
                rating = rating,
                durationMinutes = durationMinutes,
                posterUrl = posterUrl,
                cmd = cmd,
                isSeries = isSeries || type == CategoryType.SERIES,
                genresStr = genresStr,
                cachedAtEpoch = cachedAt,
                director = directors,
                actors = actors,
                country = country,
                originalName = originalName,
                portalIndex = portalIndex
            )
    }
}
