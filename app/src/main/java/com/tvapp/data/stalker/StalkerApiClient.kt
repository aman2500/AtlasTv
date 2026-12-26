package com.tvapp.data.stalker

import com.tvapp.domain.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.concurrent.TimeUnit

class StalkerApiClient(
    val sessionManager: StalkerSessionManager
) {
    private val portalOrigin: String
        get() = StreamUrlCleaner.extractOrigin(
            sessionManager.resolvedEndpoint.ifBlank { sessionManager.profile.portalUrl }
        )

    @Volatile
    private var cachedSeriesMode: Pair<Long, SeriesMode>? =
        if (sessionManager.profile.seriesMode != SeriesMode.AUTO) {
            sessionManager.currentGeneration() to sessionManager.profile.seriesMode
        } else null

    fun updateProfile(profile: StalkerProfileConfig) {
        sessionManager.updateProfile(profile)
        val gen = sessionManager.currentGeneration()
        cachedSeriesMode = if (profile.seriesMode != SeriesMode.AUTO) {
            gen to profile.seriesMode
        } else null
    }

    // -------------------------------------------------------------------------
    // Live TV (type=itv)
    // -------------------------------------------------------------------------

    suspend fun getGenres(): List<StalkerGenre> {
        val body = sessionManager.executeAuthenticated(
            mapOf("type" to "itv", "action" to "get_genres")
        )
        val js = extractJsElement(body) as? JsonArray ?: return emptyList()
        return js.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id")
            val title = obj.str("title")
            if (id.isBlank() || title.isBlank()) return@mapNotNull null
            StalkerGenre(
                id = id,
                title = title,
                alias = obj.str("alias"),
                number = obj.int("number", 0)
            )
        }
    }

    suspend fun getAllChannels(): List<StalkerChannel> {
        val origin = portalOrigin
        val streamed = runSuspendCatching {
            sessionManager.executeAuthenticatedStream(
                mapOf("type" to "itv", "action" to "get_all_channels")
            ) { reader ->
                StalkerChannelStreamParser.parse(reader, origin)
            }
        }.getOrDefault(emptyList())
        if (streamed.isNotEmpty()) return streamed

        // Fallback: paginate through get_ordered_list for portals that disable get_all_channels
        val all = mutableListOf<StalkerChannel>()
        var page = 1
        while (page <= 50) {
            val pageBody = sessionManager.executeAuthenticated(
                mapOf(
                    "type" to "itv",
                    "action" to "get_ordered_list",
                    "genre" to "*",
                    "p" to page.toString(),
                    "sortby" to "number"
                )
            )
            val js = extractJsElement(pageBody) as? JsonObject ?: break
            val items = parseChannelList(js["data"])
            if (items.isEmpty()) break
            all.addAll(items)
            val total = js.int("total_items", 0)
            if (total > 0 && all.size >= total) break
            page++
        }
        return all
    }

    private fun parseChannelList(element: kotlinx.serialization.json.JsonElement?): List<StalkerChannel> {
        val dataArray = when (element) {
            is JsonArray -> element
            is JsonObject -> element["data"] as? JsonArray
            else -> null
        } ?: return emptyList()

        val origin = portalOrigin
        return dataArray.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id")
            val name = obj.str("name")
            if (id.isBlank() || name.isBlank()) return@mapNotNull null
            StalkerChannel(
                id = id,
                name = name,
                number = obj.int("number", 0),
                cmd = obj.str("cmd"),
                genreId = obj.str("tv_genre_id"),
                logoUrl = StreamUrlCleaner.resolvePosterUrl(obj.str("logo"), origin),
                hasArchive = obj.bool("enable_tv_archive")
            )
        }
    }

    suspend fun getShortEpg(channelId: String, size: Int = 10): List<StalkerEpgItem> {
        val body = sessionManager.executeAuthenticated(
            mapOf(
                "type" to "itv",
                "action" to "get_short_epg",
                "ch_id" to channelId,
                "size" to size.toString()
            )
        )
        val js = extractJsElement(body) as? JsonArray ?: return emptyList()
        return js.mapNotNull { parseEpgItem(it as? JsonObject ?: return@mapNotNull null, channelId) }
    }

    suspend fun getEpgInfo(periodHours: Int = 6): Map<String, List<StalkerEpgItem>> {
        val body = sessionManager.executeAuthenticated(
            mapOf(
                "type" to "itv",
                "action" to "get_epg_info",
                "period" to periodHours.toString()
            )
        )
        val js = extractJsElement(body) as? JsonObject ?: return emptyMap()
        val data = js["data"] as? JsonObject ?: js
        val result = mutableMapOf<String, List<StalkerEpgItem>>()
        for ((channelId, el) in data) {
            val arr = el as? JsonArray ?: continue
            val items = arr.mapNotNull { parseEpgItem(it as? JsonObject ?: return@mapNotNull null, channelId) }
            if (items.isNotEmpty()) result[channelId] = items
        }
        return result
    }

    private fun parseEpgItem(obj: JsonObject, fallbackChannelId: String): StalkerEpgItem? {
        val title = obj.str("name").ifBlank { obj.str("title") }
        if (title.isBlank()) return null
        val start = obj.long("start_timestamp", 0L)
        val end = obj.long("stop_timestamp", 0L).let {
            if (it > 0L) it else start + obj.long("duration", 0L)
        }
        return StalkerEpgItem(
            id = obj.str("id").ifBlank { "${fallbackChannelId}_$start" },
            channelId = obj.str("ch_id").ifBlank { fallbackChannelId },
            title = title,
            description = obj.str("descr").ifBlank { obj.str("description") },
            startEpoch = start,
            endEpoch = end
        )
    }

    suspend fun createItvLink(cmd: String): String {
        val params = mapOf(
            "type" to "itv",
            "action" to "create_link",
            "cmd" to cmd,
            "series" to "",
            "forced_storage" to "0",
            "disable_ad" to "0",
            "download" to "0"
        )
        val firstBody = sessionManager.executeAuthenticated(params, retryOnEmpty = true)
        val firstResult = runCatching {
            extractPlayableUrl(firstBody, fallbackCmd = cmd, allowFallbackToRelative = false)
        }
        if (firstResult.isSuccess) return firstResult.getOrThrow()

        val firstError = firstResult.exceptionOrNull()
        if (firstError !is StalkerApiException) {
            throw firstError ?: StalkerApiException("Portal did not return a playable stream URL.")
        }

        // Token may have silently expired (portal returning {"js":{"cmd":""}} or localhost placeholder)
        sessionManager.ensureAuthenticated(forceRefresh = true)
        val retryBody = sessionManager.executeAuthenticated(params, retryOnEmpty = true)
        return extractPlayableUrl(retryBody, fallbackCmd = cmd, allowFallbackToRelative = false)
    }

    // -------------------------------------------------------------------------
    // Movies / VOD (type=vod)
    // -------------------------------------------------------------------------

    suspend fun getVodCategories(): List<StalkerGenre> = fetchCategories("vod")

    suspend fun getVodList(
        categoryId: String = "*",
        page: Int = 1,
        sortBy: String = "added",
        searchQuery: String = ""
    ): StalkerVodPage = fetchMediaPage(
        type = "vod",
        categoryId = categoryId,
        page = page,
        sortBy = sortBy,
        searchQuery = searchQuery,
        forceSeries = false
    )

    suspend fun createVodLink(cmd: String, movieId: String = ""): String {
        val resolvedMovieId = movieId.ifBlank { extractContainerMovieId(cmd) }
        val trimmedCmd = cmd.trim()

        // Fast path for Stalker 5.6 (GloTV): container /media/<id>.mpg requires resolving /media/file_<id>.mpg first
        if ((trimmedCmd.isBlank() || isContainerMovieCmd(trimmedCmd)) && resolvedMovieId.isNotBlank()) {
            val filePair = resolveVodFileCmd("vod", resolvedMovieId)
            if (filePair != null) {
                val (fileCmd, directUrl) = filePair
                if (fileCmd.isNotBlank()) {
                    val body = executeCreateLink("vod", fileCmd, seriesParam = "")
                    val url = runCatching { extractPlayableUrl(body, fallbackCmd = directUrl, allowFallbackToRelative = false) }.getOrNull()
                    if (!url.isNullOrBlank()) return url
                }
                if (directUrl.startsWith("http://", ignoreCase = true) || directUrl.startsWith("https://", ignoreCase = true)) {
                    return StreamUrlCleaner.clean(directUrl, portalOrigin)
                }
            }
        }

        // Direct path (classic Stalker or already a /media/file_<id>.mpg or http URL)
        val body = executeCreateLink("vod", trimmedCmd, seriesParam = "")
        val directResult = runCatching { extractPlayableUrl(body, fallbackCmd = trimmedCmd, allowFallbackToRelative = false) }
        if (directResult.isSuccess) return directResult.getOrThrow()

        // Fallback: retry via 2-step file resolution if direct create_link failed (e.g. nothing_to_play)
        if (resolvedMovieId.isNotBlank()) {
            val filePair = resolveVodFileCmd("vod", resolvedMovieId)
            if (filePair != null) {
                val (fileCmd, directUrl) = filePair
                if (fileCmd.isNotBlank() && fileCmd != trimmedCmd) {
                    val retryBody = executeCreateLink("vod", fileCmd, seriesParam = "")
                    val retryUrl = runCatching { extractPlayableUrl(retryBody, fallbackCmd = directUrl, allowFallbackToRelative = false) }.getOrNull()
                    if (!retryUrl.isNullOrBlank()) return retryUrl
                }
                if (directUrl.startsWith("http://", ignoreCase = true) || directUrl.startsWith("https://", ignoreCase = true)) {
                    return StreamUrlCleaner.clean(directUrl, portalOrigin)
                }
            }
        }

        throw directResult.exceptionOrNull() ?: StalkerApiException("Portal did not return a playable movie URL.")
    }

    // -------------------------------------------------------------------------
    // TV Series (Dual-Mode Adapter: TYPE_SERIES vs classic VOD_IS_SERIES)
    // -------------------------------------------------------------------------

    suspend fun detectSeriesMode(): SeriesMode {
        val gen = sessionManager.currentGeneration()
        val cached = cachedSeriesMode
        if (cached != null && cached.first == gen && cached.second != SeriesMode.AUTO) {
            return cached.second
        }
        val configured = sessionManager.profile.seriesMode
        if (configured != SeriesMode.AUTO) {
            cachedSeriesMode = gen to configured
            return configured
        }
        // Probe dedicated type=series first — propagate network/cancellation errors so we never poison mode!
        val probe = fetchCategories("series")
        val resolved = if (probe.isNotEmpty()) {
            SeriesMode.TYPE_SERIES
        } else {
            SeriesMode.VOD_IS_SERIES
        }
        if (sessionManager.currentGeneration() == gen) {
            cachedSeriesMode = gen to resolved
        }
        return resolved
    }

    suspend fun getSeriesCategories(): List<StalkerGenre> {
        val mode = detectSeriesMode()
        return if (mode == SeriesMode.TYPE_SERIES) {
            fetchCategories("series")
        } else {
            // Classic Stalker stores series categories under VOD
            fetchCategories("vod")
        }
    }

    suspend fun getSeriesList(
        categoryId: String = "*",
        page: Int = 1,
        sortBy: String = "added",
        searchQuery: String = ""
    ): StalkerVodPage {
        val mode = detectSeriesMode()
        return if (mode == SeriesMode.TYPE_SERIES) {
            fetchMediaPage(
                type = "series",
                categoryId = categoryId,
                page = page,
                sortBy = sortBy,
                searchQuery = searchQuery,
                forceSeries = true
            )
        } else {
            val isSpecificCategory = categoryId.isNotBlank() && categoryId != "*"
            val pageResult = fetchMediaPage(
                type = "vod",
                categoryId = categoryId,
                page = page,
                sortBy = sortBy,
                searchQuery = searchQuery,
                forceSeries = isSpecificCategory
            )
            // When browsing a dedicated TV Shows category (like GloTV's cat 20), keep all items
            val filtered = if (isSpecificCategory) {
                pageResult.items
            } else {
                pageResult.items.filter { it.isSeries || it.seriesNumbers.isNotEmpty() }
            }
            pageResult.copy(items = filtered)
        }
    }

    suspend fun getSeasons(seriesId: String, fallbackCmd: String = ""): List<StalkerSeason> {
        val mode = detectSeriesMode()
        val type = if (mode == SeriesMode.TYPE_SERIES) "series" else "vod"
        val body = sessionManager.executeAuthenticated(
            mapOf(
                "type" to type,
                "action" to "get_ordered_list",
                "movie_id" to seriesId,
                "season_id" to "0",
                "episode_id" to "0",
                "p" to "1"
            )
        )
        val js = extractJsElement(body) as? JsonObject
        val arr = js?.get("data") as? JsonArray ?: return emptyList()

        val seasons = arr.mapIndexedNotNull { idx, el ->
            val obj = el as? JsonObject ?: return@mapIndexedNotNull null
            val id = obj.str("id").ifBlank { (idx + 1).toString() }
            val name = obj.str("name").ifBlank { "Season ${idx + 1}" }
            val num = obj.int("season_number", 0).takeIf { it > 0 }
                ?: Regex("\\d+").find(name)?.value?.toIntOrNull()
                ?: (idx + 1)
            val eps = obj.intList("series")
            StalkerSeason(
                id = id,
                seriesId = seriesId,
                seasonNumber = num,
                title = name,
                cmd = obj.str("cmd").ifBlank { fallbackCmd },
                episodeNumbers = eps
            )
        }
        return seasons
    }

    suspend fun getEpisodes(seriesId: String, season: StalkerSeason): List<StalkerEpisode> {
        // Classic Stalker often embeds episode numbers directly in the season row's `series` array
        val mode = detectSeriesMode()
        if (mode == SeriesMode.VOD_IS_SERIES && season.episodeNumbers.isNotEmpty()) {
            return season.episodeNumbers.sorted().map { epNum ->
                StalkerEpisode(
                    id = "${seriesId}_${season.id}_$epNum",
                    seriesId = seriesId,
                    seasonId = season.id,
                    episodeNumber = epNum,
                    title = "Episode $epNum",
                    cmd = season.cmd
                )
            }
        }

        val type = if (mode == SeriesMode.TYPE_SERIES) "series" else "vod"
        val body = sessionManager.executeAuthenticated(
            mapOf(
                "type" to type,
                "action" to "get_ordered_list",
                "movie_id" to seriesId,
                "season_id" to season.id,
                "episode_id" to "0",
                "p" to "1"
            )
        )
        val js = extractJsElement(body) as? JsonObject
        val arr = js?.get("data") as? JsonArray ?: return emptyList()
        return arr.mapIndexedNotNull { idx, el ->
            val obj = el as? JsonObject ?: return@mapIndexedNotNull null
            val epNum = obj.int("episode_number", 0).takeIf { it > 0 }
                ?: obj.int("series_number", idx + 1).takeIf { it > 0 }
                ?: (idx + 1)
            StalkerEpisode(
                id = obj.str("id").ifBlank { "${seriesId}_${season.id}_$epNum" },
                seriesId = seriesId,
                seasonId = season.id,
                episodeNumber = epNum,
                title = obj.str("name").ifBlank { "Episode $epNum" },
                description = obj.str("description"),
                cmd = obj.str("cmd"),
                durationMinutes = obj.int("time", 0)
            )
        }
    }

    suspend fun createSeriesLink(
        cmd: String,
        episodeNumber: Int,
        seriesId: String = "",
        seasonId: String = "0",
        episodeId: String = "0"
    ): String {
        val mode = detectSeriesMode()
        val type = if (mode == SeriesMode.TYPE_SERIES) "series" else "vod"
        val trimmedCmd = cmd.trim()
        val resolvedSeriesId = seriesId.ifBlank { extractContainerMovieId(trimmedCmd) }
        val seriesParam = if (episodeId != "0" && episodeId.isNotBlank()) "" else episodeNumber.toString()

        if ((trimmedCmd.isBlank() || isContainerMovieCmd(trimmedCmd)) && resolvedSeriesId.isNotBlank()) {
            val filePair = resolveVodFileCmd(type, resolvedSeriesId, seasonId, episodeId)
            if (filePair != null) {
                val (fileCmd, directUrl) = filePair
                if (fileCmd.isNotBlank()) {
                    val body = executeCreateLink(type, fileCmd, seriesParam = seriesParam)
                    val url = runCatching { extractPlayableUrl(body, fallbackCmd = directUrl, allowFallbackToRelative = false) }.getOrNull()
                    if (!url.isNullOrBlank()) return url
                }
                if (directUrl.startsWith("http://", ignoreCase = true) || directUrl.startsWith("https://", ignoreCase = true)) {
                    return StreamUrlCleaner.clean(directUrl, portalOrigin)
                }
            }
        }

        val body = executeCreateLink(type, trimmedCmd, seriesParam = episodeNumber.toString())
        val directResult = runCatching { extractPlayableUrl(body, fallbackCmd = trimmedCmd, allowFallbackToRelative = false) }
        if (directResult.isSuccess) return directResult.getOrThrow()

        if (resolvedSeriesId.isNotBlank()) {
            val filePair = resolveVodFileCmd(type, resolvedSeriesId, seasonId, episodeId)
            if (filePair != null) {
                val (fileCmd, directUrl) = filePair
                if (fileCmd.isNotBlank()) {
                    val retryBody = executeCreateLink(type, fileCmd, seriesParam = seriesParam)
                    val retryUrl = runCatching { extractPlayableUrl(retryBody, fallbackCmd = directUrl, allowFallbackToRelative = false) }.getOrNull()
                    if (!retryUrl.isNullOrBlank()) return retryUrl
                }
                if (directUrl.startsWith("http://", ignoreCase = true) || directUrl.startsWith("https://", ignoreCase = true)) {
                    return StreamUrlCleaner.clean(directUrl, portalOrigin)
                }
            }
        }

        throw directResult.exceptionOrNull() ?: StalkerApiException("Portal did not return a playable episode URL.")
    }

    private suspend fun executeCreateLink(type: String, cmd: String, seriesParam: String): String =
        sessionManager.executeAuthenticated(
            mapOf(
                "type" to type,
                "action" to "create_link",
                "cmd" to cmd,
                "series" to seriesParam,
                "forced_storage" to "0",
                "disable_ad" to "0",
                "download" to "0"
            ),
            retryOnEmpty = true
        )

    private suspend fun resolveVodFileCmd(
        type: String,
        movieId: String,
        seasonId: String = "0",
        episodeId: String = "0"
    ): Pair<String, String>? {
        val params = linkedMapOf(
            "type" to type,
            "action" to "get_ordered_list",
            "movie_id" to movieId,
            "p" to "1"
        )
        if (seasonId.isNotBlank() && seasonId != "0") params["season_id"] = seasonId
        if (episodeId.isNotBlank() && episodeId != "0") params["episode_id"] = episodeId

        val body = runSuspendCatching { sessionManager.executeAuthenticated(params) }.getOrNull() ?: return null
        val js = extractJsElement(body) as? JsonObject ?: return null
        val arr = js["data"] as? JsonArray ?: return null
        val candidates = arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val cmd = obj.str("cmd")
            val url = obj.str("url")
            val isVideoFile = obj.bool("is_file") ||
                obj.str("file_type").equals("video", ignoreCase = true) ||
                cmd.contains("file_", ignoreCase = true) ||
                url.startsWith("http", ignoreCase = true)
            if (!isVideoFile) return@mapNotNull null
            val quality = obj.int("quality", 0)
            Triple(quality, cmd, url)
        }
        val best = candidates.maxByOrNull { it.first } ?: return null
        return best.second to best.third
    }

    private fun isContainerMovieCmd(cmd: String): Boolean {
        val t = cmd.trim()
        return CONTAINER_MOVIE_CMD_REGEX.matches(t) && !t.contains("file_", ignoreCase = true)
    }

    private fun extractContainerMovieId(cmd: String): String =
        CONTAINER_MOVIE_CMD_REGEX.find(cmd.trim())?.groupValues?.getOrNull(1).orEmpty()

    companion object {
        private val CONTAINER_MOVIE_CMD_REGEX = Regex("^/media/(\\d+)\\.mpg$", RegexOption.IGNORE_CASE)
    }

    // -------------------------------------------------------------------------
    // Shared helpers & Diagnostics
    // -------------------------------------------------------------------------

    private suspend fun fetchCategories(type: String): List<StalkerGenre> {
        val body = sessionManager.executeAuthenticated(
            mapOf("type" to type, "action" to "get_categories")
        )
        val js = extractJsElement(body) as? JsonArray ?: return emptyList()
        return js.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id")
            val title = obj.str("title")
            if (id.isBlank() || title.isBlank()) return@mapNotNull null
            StalkerGenre(id = id, title = title, alias = obj.str("alias"))
        }
    }

    private suspend fun fetchMediaPage(
        type: String,
        categoryId: String,
        page: Int,
        sortBy: String,
        searchQuery: String,
        forceSeries: Boolean
    ): StalkerVodPage {
        val params = linkedMapOf(
            "type" to type,
            "action" to "get_ordered_list",
            "category" to categoryId.ifBlank { "*" },
            "sortby" to sortBy.ifBlank { "added" },
            "p" to page.coerceAtLeast(1).toString(),
            "genre" to "*",
            "fav" to "0",
            "hd" to "0",
            "not_ended" to "0"
        )
        if (searchQuery.isNotBlank()) {
            params["search"] = searchQuery.trim()
        }

        val body = sessionManager.executeAuthenticated(params)
        val js = extractJsElement(body) as? JsonObject
            ?: return StalkerVodPage(emptyList(), 0, 14, page)
        val data = js["data"] as? JsonArray ?: return StalkerVodPage(emptyList(), 0, 14, page)
        val origin = portalOrigin

        val items = data.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id")
            val name = obj.str("name")
            if (id.isBlank() || name.isBlank()) return@mapNotNull null
            val seriesNums = obj.intList("series")
            val isSeries = forceSeries || obj.bool("is_series") || seriesNums.isNotEmpty()
            val poster = obj.str("screenshot_uri")
                .ifBlank { obj.str("cover") }
                .ifBlank { obj.str("pic") }
                .ifBlank { obj.str("poster") }
                .ifBlank { obj.str("logo") }
            val rawRating = obj.str("rating_imdb").ifBlank { obj.str("rating_kinopoisk") }.trim()
            val cleanRating = rawRating.takeUnless {
                it.isEmpty() || it == "0" || it == "0.0" || it == "0.00" ||
                    it.equals("n/a", ignoreCase = true) ||
                    it.equals("none", ignoreCase = true) ||
                    it.equals("null", ignoreCase = true)
            }.orEmpty()
            StalkerVodItem(
                id = id,
                name = name,
                originalName = obj.str("o_name"),
                description = obj.str("description"),
                categoryId = obj.str("category_id"),
                year = obj.str("year"),
                rating = cleanRating,
                durationMinutes = obj.int("time", 0),
                posterUrl = StreamUrlCleaner.resolvePosterUrl(poster, origin),
                cmd = obj.str("cmd"),
                isSeries = isSeries,
                seriesNumbers = seriesNums,
                directors = obj.str("director"),
                actors = obj.str("actors"),
                genresStr = obj.str("genres_str"),
                country = obj.str("country")
            )
        }
        return StalkerVodPage(
            items = items,
            totalItems = js.int("total_items", items.size),
            maxPageItems = js.int("max_page_items", 14).coerceAtLeast(1),
            currentPage = page
        )
    }

    private fun isLocalhostPlaceholder(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.startsWith("http://localhost") ||
            lower.startsWith("https://localhost") ||
            lower.startsWith("http://127.0.0.1") ||
            lower.startsWith("https://127.0.0.1")
    }

    private fun extractPlayableUrl(
        body: String,
        fallbackCmd: String,
        allowFallbackToRelative: Boolean = true
    ): String {
        val js = extractJsElement(body) as? JsonObject
        val rawCmd = js?.str("cmd").orEmpty()
        val error = js?.str("error").orEmpty()
        if (rawCmd.isBlank() && error.isNotBlank()) {
            throw StalkerApiException("Portal error: $error")
        }
        val cleanedFallback = StreamUrlCleaner.clean(fallbackCmd, portalOrigin)
        val safeFallback = if (
            cleanedFallback.isNotBlank() &&
            !isLocalhostPlaceholder(cleanedFallback) &&
            (allowFallbackToRelative ||
                cleanedFallback.startsWith("http://", ignoreCase = true) ||
                cleanedFallback.startsWith("https://", ignoreCase = true))
        ) {
            cleanedFallback
        } else {
            ""
        }
        val candidate = rawCmd.ifBlank { safeFallback }
        val cleaned = StreamUrlCleaner.clean(candidate, portalOrigin)
        if (cleaned.isBlank() || isLocalhostPlaceholder(cleaned)) {
            throw StalkerApiException("Portal did not return a playable stream URL.")
        }
        return cleaned
    }

    suspend fun runDiagnostics(): List<DiagnosticStepResult> {
        val results = mutableListOf<DiagnosticStepResult>()

        // 1. Endpoint Discovery
        val epStart = System.nanoTime()
        try {
            val ep = sessionManager.getEndpoint()
            results.add(DiagnosticStepResult("Endpoint", true, ep, elapsedMs(epStart)))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            results.add(DiagnosticStepResult("Endpoint", false, e.message ?: "Unreachable", elapsedMs(epStart)))
            return results
        }

        // 2. Handshake
        val hsStart = System.nanoTime()
        try {
            val token = sessionManager.ensureAuthenticated(forceRefresh = true)
            results.add(
                DiagnosticStepResult(
                    "Handshake",
                    true,
                    "Token acquired (${token.take(8)}…)",
                    elapsedMs(hsStart)
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            results.add(DiagnosticStepResult("Handshake", false, e.message ?: "Failed", elapsedMs(hsStart)))
            return results
        }

        // 3. Profile
        val prStart = System.nanoTime()
        try {
            val info = sessionManager.fetchProfileInfo(forceReauth = false)
            val detail = buildString {
                if (info.fullName.isNotBlank()) append(info.fullName).append(" • ")
                append("Active")
                if (info.expireDate.isNotBlank()) append(" • Exp: ").append(info.expireDate)
            }
            results.add(DiagnosticStepResult("Profile", true, detail, elapsedMs(prStart)))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            results.add(DiagnosticStepResult("Profile", false, e.message ?: "Rejected", elapsedMs(prStart)))
        }

        // 4. Live Channels
        val chStart = System.nanoTime()
        try {
            val genres = getGenres()
            val channels = getAllChannels()
            results.add(
                DiagnosticStepResult(
                    "Live TV",
                    channels.isNotEmpty(),
                    "${genres.size} groups • ${channels.size} channels",
                    elapsedMs(chStart)
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            results.add(DiagnosticStepResult("Live TV", false, e.message ?: "Failed", elapsedMs(chStart)))
        }

        // 5. VOD Categories
        val vodStart = System.nanoTime()
        try {
            val cats = getVodCategories()
            results.add(DiagnosticStepResult("Movies (VOD)", true, "${cats.size} categories", elapsedMs(vodStart)))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            results.add(DiagnosticStepResult("Movies (VOD)", false, e.message ?: "Failed", elapsedMs(vodStart)))
        }

        // 6. Series Mode Detection
        val serStart = System.nanoTime()
        try {
            cachedSeriesMode = null
            val mode = detectSeriesMode()
            results.add(
                DiagnosticStepResult(
                    "TV Series Mode",
                    true,
                    if (mode == SeriesMode.TYPE_SERIES) "Dedicated type=series" else "Classic VOD is_series",
                    elapsedMs(serStart)
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            results.add(DiagnosticStepResult("TV Series Mode", false, e.message ?: "Failed", elapsedMs(serStart)))
        }

        return results
    }

    private fun elapsedMs(startNano: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNano)
}
