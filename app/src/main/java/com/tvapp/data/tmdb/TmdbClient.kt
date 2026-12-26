package com.tvapp.data.tmdb

import com.tvapp.data.stalker.StalkerJson
import com.tvapp.data.stalker.int
import com.tvapp.data.stalker.str
import com.tvapp.domain.awaitResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale

data class TmdbSearchResult(
    val id: Int,
    val title: String,
    val year: String,
    val overview: String,
    val posterPath: String,
    val rating: String
)

data class TmdbDetails(
    val id: Int,
    val mediaType: String,
    val overview: String,
    val posterPath: String,
    val rating: String,
    val platforms: ResolvedPlatforms,
    val genres: List<String> = emptyList(),
    val keywords: List<String> = emptyList()
)

data class TmdbDiscoverItem(
    val id: Int,
    val title: String,
    val year: String,
    val mediaType: String,
    val overview: String,
    val posterPath: String,
    val rating: String
)

data class TmdbDiscoverPage(
    val items: List<TmdbDiscoverItem>,
    val page: Int,
    val totalPages: Int,
    val hasMore: Boolean
)

class TmdbClient(
    private val httpClient: OkHttpClient,
    private val tokenProvider: () -> String,
    private val baseUrl: String = "https://api.themoviedb.org"
) {
    val isConfigured: Boolean
        get() = tokenProvider().isNotBlank()

    suspend fun search(
        mediaType: String, // "movie" or "tv"
        query: String,
        year: String = ""
    ): TmdbSearchResult? = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty() || tokenProvider().isBlank()) return@withContext null

        val withYear = if (year.isNotBlank()) {
            executeSearch(mediaType, cleanQuery, year)
        } else emptyList()

        val candidates = if (withYear.isNotEmpty()) withYear else executeSearch(mediaType, cleanQuery, "")
        if (candidates.isEmpty()) return@withContext null

        val normQuery = cleanQuery.lowercase().replace(Regex("[^a-z0-9]"), "")
        candidates.maxByOrNull { c ->
            val normTitle = c.title.lowercase().replace(Regex("[^a-z0-9]"), "")
            var score = 0
            when {
                normTitle == normQuery -> score += 100
                normTitle.startsWith(normQuery) || normQuery.startsWith(normTitle) -> score += 60
                normTitle.contains(normQuery) || normQuery.contains(normTitle) -> score += 35
            }
            if (year.isNotBlank() && c.year == year) score += 30
            if (c.posterPath.isNotBlank()) score += 5
            score
        }
    }

    private suspend fun executeSearch(
        mediaType: String,
        query: String,
        year: String
    ): List<TmdbSearchResult> {
        val params = linkedMapOf(
            "query" to query,
            "include_adult" to "false",
            "page" to "1"
        )
        if (year.isNotBlank()) {
            if (mediaType == "tv") params["first_air_date_year"] = year
            else params["primary_release_year"] = year
        }
        val body = getJson("/3/search/$mediaType", params) ?: return emptyList()
        val arr = body["results"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            parseSearchResult(obj, mediaType)
        }
    }

    suspend fun getDetailsWithProviders(
        mediaType: String,
        tmdbId: Int
    ): TmdbDetails? = withContext(Dispatchers.IO) {
        if (tmdbId <= 0 || tokenProvider().isBlank()) return@withContext null
        val obj = getJson(
            "/3/$mediaType/$tmdbId",
            mapOf("append_to_response" to "watch/providers,keywords")
        ) ?: return@withContext null

        val networks = (obj["networks"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.str("name")?.takeIf(String::isNotBlank) }
            .orEmpty()

        val genres = (obj["genres"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.str("name")?.takeIf(String::isNotBlank) }
            .orEmpty()

        val keywordsContainer = obj["keywords"] as? JsonObject
        val keywordsArray = (keywordsContainer?.get("keywords") as? JsonArray)
            ?: (keywordsContainer?.get("results") as? JsonArray)
        val keywords = keywordsArray
            ?.mapNotNull { (it as? JsonObject)?.str("name")?.takeIf(String::isNotBlank) }
            ?.distinct()
            ?.take(20)
            .orEmpty()

        val resultsObj = ((obj["watch/providers"] as? JsonObject)?.get("results") as? JsonObject)
        val usFlatrate = extractFlatrateNames(resultsObj?.get("US") as? JsonObject)
        val inFlatrate = extractFlatrateNames(resultsObj?.get("IN") as? JsonObject)

        val resolved = TmdbPlatformNormalizer.resolvePlatforms(
            usFlatrate = usFlatrate,
            networks = networks,
            inFlatrate = inFlatrate
        )
        TmdbDetails(
            id = tmdbId,
            mediaType = mediaType,
            overview = obj.str("overview"),
            posterPath = fullPosterUrl(obj.str("poster_path")),
            rating = formatVoteAverage(obj),
            platforms = resolved,
            genres = genres,
            keywords = keywords
        )
    }

    suspend fun discoverByPlatformPage(
        mediaType: String, // "movie" or "tv"
        platform: StreamingPlatform,
        page: Int = 1
    ): TmdbDiscoverPage = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        if (platform == StreamingPlatform.ALL || tokenProvider().isBlank()) {
            return@withContext TmdbDiscoverPage(emptyList(), safePage, 0, false)
        }
        val items = mutableListOf<TmdbDiscoverItem>()
        var totalPages = 0
        val providerIds = platform.watchProviderIds
        if (providerIds.isNotEmpty()) {
            val body = getJson(
                "/3/discover/$mediaType",
                linkedMapOf(
                    "watch_region" to platform.primaryWatchRegion,
                    "with_watch_providers" to providerIds.joinToString("|"),
                    "with_watch_monetization_types" to "flatrate",
                    "sort_by" to "popularity.desc",
                    "include_adult" to "false",
                    "page" to safePage.toString()
                )
            )
            if (body != null) {
                totalPages = maxOf(totalPages, body.int("total_pages", 0))
            }
            val arr = body?.get("results") as? JsonArray
            arr?.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                parseDiscoverItem(obj, mediaType)
            }?.let { items.addAll(it) }
        }
        if (mediaType == "tv" && items.size < 6 && platform.networkIds.isNotEmpty()) {
            val body = getJson(
                "/3/discover/tv",
                linkedMapOf(
                    "with_networks" to platform.networkIds.joinToString("|"),
                    "sort_by" to "popularity.desc",
                    "include_adult" to "false",
                    "page" to safePage.toString()
                )
            )
            if (body != null) {
                totalPages = maxOf(totalPages, body.int("total_pages", 0))
            }
            val arr = body?.get("results") as? JsonArray
            val existingIds = items.map { it.id }.toMutableSet()
            arr?.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                parseDiscoverItem(obj, "tv")
            }?.forEach { if (existingIds.add(it.id)) items.add(it) }
        }
        val hasMore = items.isNotEmpty() && safePage < 500 && (totalPages <= 0 || safePage < totalPages)
        TmdbDiscoverPage(
            items = items,
            page = safePage,
            totalPages = totalPages,
            hasMore = hasMore
        )
    }

    suspend fun discoverByPlatform(
        mediaType: String, // "movie" or "tv"
        platform: StreamingPlatform,
        page: Int = 1
    ): List<TmdbDiscoverItem> = discoverByPlatformPage(mediaType, platform, page).items

    suspend fun searchKeywordIds(
        query: String,
        maxResults: Int = 5
    ): List<Int> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty() || tokenProvider().isBlank()) return@withContext emptyList()
        val body = getJson("/3/search/keyword", mapOf("query" to clean, "page" to "1"))
            ?: return@withContext emptyList()
        val arr = body["results"] as? JsonArray ?: return@withContext emptyList()
        arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.int("id", 0)
            if (id > 0) id else null
        }.take(maxResults)
    }

    suspend fun discoverByConcept(
        mediaType: String, // "movie" or "tv"
        genreIds: List<Int> = emptyList(),
        keywordIds: List<Int> = emptyList(),
        originalLanguage: String? = null,
        yearGte: Int? = null,
        yearLte: Int? = null,
        page: Int = 1
    ): List<TmdbDiscoverItem> = withContext(Dispatchers.IO) {
        if (tokenProvider().isBlank()) return@withContext emptyList()
        if (genreIds.isEmpty() && keywordIds.isEmpty() && originalLanguage.isNullOrBlank()) {
            return@withContext emptyList()
        }
        val params = linkedMapOf(
            "sort_by" to "popularity.desc",
            "include_adult" to "false",
            "page" to page.coerceAtLeast(1).toString()
        )
        if (genreIds.isNotEmpty()) {
            params["with_genres"] = genreIds.distinct().joinToString(",")
        }
        if (keywordIds.isNotEmpty()) {
            params["with_keywords"] = keywordIds.distinct().joinToString("|")
        }
        if (!originalLanguage.isNullOrBlank()) {
            params["with_original_language"] = originalLanguage
        }
        if (yearGte != null) {
            val key = if (mediaType == "tv") "first_air_date.gte" else "primary_release_date.gte"
            params[key] = "$yearGte-01-01"
        }
        if (yearLte != null) {
            val key = if (mediaType == "tv") "first_air_date.lte" else "primary_release_date.lte"
            params[key] = "$yearLte-12-31"
        }
        val body = getJson("/3/discover/$mediaType", params) ?: return@withContext emptyList()
        val arr = body["results"] as? JsonArray ?: return@withContext emptyList()
        arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            parseDiscoverItem(obj, mediaType)
        }
    }

    private fun extractFlatrateNames(regionObj: JsonObject?): List<String> {
        val flatrate = regionObj?.get("flatrate") as? JsonArray ?: return emptyList()
        return flatrate.mapNotNull { (it as? JsonObject)?.str("provider_name")?.takeIf(String::isNotBlank) }
    }

    private fun parseSearchResult(obj: JsonObject, mediaType: String): TmdbSearchResult? {
        val id = obj.int("id", 0)
        val title = if (mediaType == "tv") {
            obj.str("name").ifBlank { obj.str("original_name") }
        } else {
            obj.str("title").ifBlank { obj.str("original_title") }
        }
        if (id <= 0 || title.isBlank()) return null
        val date = if (mediaType == "tv") obj.str("first_air_date") else obj.str("release_date")
        return TmdbSearchResult(
            id = id,
            title = title,
            year = date.take(4),
            overview = obj.str("overview"),
            posterPath = fullPosterUrl(obj.str("poster_path")),
            rating = formatVoteAverage(obj)
        )
    }

    private fun parseDiscoverItem(obj: JsonObject, mediaType: String): TmdbDiscoverItem? {
        val sr = parseSearchResult(obj, mediaType) ?: return null
        return TmdbDiscoverItem(
            id = sr.id,
            title = sr.title,
            year = sr.year,
            mediaType = mediaType,
            overview = sr.overview,
            posterPath = sr.posterPath,
            rating = sr.rating
        )
    }

    private fun formatVoteAverage(obj: JsonObject): String {
        val v = (obj["vote_average"] as? JsonPrimitive)?.doubleOrNull ?: return ""
        if (v <= 0.0) return ""
        return String.format(Locale.US, "%.1f", v)
    }

    private fun fullPosterUrl(rawPath: String): String {
        val t = rawPath.trim()
        if (t.isEmpty() || t.equals("null", ignoreCase = true)) return ""
        if (t.startsWith("http://", true) || t.startsWith("https://", true)) return t
        return "$IMAGE_BASE_URL/${t.trimStart('/')}"
    }

    private suspend fun getJson(path: String, params: Map<String, String>): JsonObject? {
        val token = tokenProvider().trim()
        if (token.isEmpty()) return null
        val isBearerJwt = token.contains('.')
        val base = (baseUrl.trimEnd('/') + path).toHttpUrlOrNull() ?: return null
        val urlBuilder: HttpUrl.Builder = base.newBuilder()
        params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
        if (!isBearerJwt) {
            urlBuilder.addQueryParameter("api_key", token)
        }
        val reqBuilder = Request.Builder()
            .url(urlBuilder.build())
            .header("Accept", "application/json")
        if (isBearerJwt) {
            reqBuilder.header("Authorization", "Bearer $token")
        }
        httpClient.newCall(reqBuilder.build()).awaitResponse().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) return null
            return runCatching { StalkerJson.parseToJsonElement(body) as? JsonObject }.getOrNull()
        }
    }

    companion object {
        const val IMAGE_BASE_URL = "https://image.tmdb.org/t/p/w342"
    }
}
