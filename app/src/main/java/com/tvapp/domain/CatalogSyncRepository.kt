package com.tvapp.domain

import com.tvapp.data.local.CategoryEntity
import com.tvapp.data.local.CategoryType
import com.tvapp.data.local.ChannelEntity
import com.tvapp.data.local.EpgProgramEntity
import com.tvapp.data.local.MediaItemEntity
import com.tvapp.data.local.PinCollectionEntity
import com.tvapp.data.local.PinEntityType
import com.tvapp.data.local.PinnedItemEntity
import com.tvapp.data.local.ProfileEntity
import com.tvapp.data.local.RecentSearchEntity
import com.tvapp.data.local.TvAppDatabase
import com.tvapp.data.local.WatchProgressEntity
import com.tvapp.data.stalker.SeriesMode
import com.tvapp.data.stalker.StalkerApiClient
import com.tvapp.data.stalker.StalkerProfileConfig
import androidx.room.withTransaction
import com.tvapp.domain.SearchEngine.Companion.toEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class SyncResult(
    val channelsCount: Int,
    val liveCategoriesCount: Int,
    val vodCategoriesCount: Int,
    val seriesMode: SeriesMode,
    val epgProgramsCount: Int
)

class CatalogSyncRepository(
    private val db: TvAppDatabase,
    private val apiClient: StalkerApiClient
) {
    private val syncMutex = Mutex()

    fun ProfileEntity.toStalkerConfig(): StalkerProfileConfig = StalkerProfileConfig(
        id = id,
        name = name,
        portalUrl = portalUrl,
        resolvedEndpoint = resolvedEndpoint,
        macAddress = macAddress,
        stbModel = stbModel,
        serialNumber = serialNumber,
        deviceId = deviceId,
        deviceId2 = deviceId2,
        signature = signature,
        timezone = timezone,
        seriesMode = runCatching { SeriesMode.valueOf(seriesMode) }.getOrDefault(SeriesMode.AUTO),
        isActive = isActive,
        isDemo = isDemo
    )

    suspend fun syncLiveCatalog(profile: ProfileEntity): SyncResult = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            if (profile.isDemo) {
                seedDemoContent(profile.id)
                return@withLock SyncResult(
                    channelsCount = db.channelDao().countForProfile(profile.id),
                    liveCategoriesCount = 6,
                    vodCategoriesCount = 4,
                    seriesMode = SeriesMode.TYPE_SERIES,
                    epgProgramsCount = 32
                )
            }

            apiClient.updateProfile(profile.toStalkerConfig())
            // Let auth/handshake errors propagate instead of silently wiping or returning 0 channels
            apiClient.sessionManager.ensureAuthenticated(forceRefresh = false)

            // Preserve user-hidden categories across syncs
            val hiddenLiveIds = db.categoryDao().getHiddenIds(profile.id, CategoryType.LIVE).toSet()
            val hiddenVodIds = db.categoryDao().getHiddenIds(profile.id, CategoryType.VOD).toSet()
            val hiddenSeriesIds = db.categoryDao().getHiddenIds(profile.id, CategoryType.SERIES).toSet()

            // 1. Live TV genres (skip wildcard "*" since UI already shows All)
            val genres = runSuspendCatching { apiClient.getGenres() }.getOrDefault(emptyList())
                .filter { it.id != "*" && !it.title.equals("All", ignoreCase = true) }
            val liveCatEntities = genres.mapIndexed { idx, g ->
                CategoryEntity(
                    profileId = profile.id,
                    type = CategoryType.LIVE,
                    id = g.id,
                    title = g.title,
                    cleanTitle = NameNormalizer.clean(g.title),
                    sortOrder = idx,
                    isHidden = g.id in hiddenLiveIds
                )
            }
            if (liveCatEntities.isNotEmpty()) {
                db.categoryDao().upsertAll(liveCatEntities)
            }

            // 2. VOD categories (skip wildcard "*")
            val vodCats = runSuspendCatching { apiClient.getVodCategories() }.getOrDefault(emptyList())
                .filter { it.id != "*" && !it.title.equals("All", ignoreCase = true) }
            if (vodCats.isNotEmpty()) {
                db.categoryDao().upsertAll(
                    vodCats.mapIndexed { idx, g ->
                        CategoryEntity(
                            profileId = profile.id,
                            type = CategoryType.VOD,
                            id = g.id,
                            title = g.title,
                            cleanTitle = NameNormalizer.clean(g.title),
                            sortOrder = idx,
                            isHidden = g.id in hiddenVodIds
                        )
                    }
                )
            }

            // 3. Series mode + categories (prioritize TV SHOWS / DRAMA / SERIES categories in VOD_IS_SERIES mode)
            val seriesMode = runSuspendCatching { apiClient.detectSeriesMode() }
                .getOrDefault(
                    runCatching { SeriesMode.valueOf(profile.seriesMode) }.getOrDefault(SeriesMode.AUTO)
                )
            val rawSeriesCats = runSuspendCatching { apiClient.getSeriesCategories() }.getOrDefault(emptyList())
                .filter { it.id != "*" && !it.title.equals("All", ignoreCase = true) }
            val seriesCats = if (seriesMode == SeriesMode.VOD_IS_SERIES) {
                rawSeriesCats.sortedByDescending { cat ->
                    val t = cat.title.uppercase()
                    t.contains("TV SHOW") || t.contains("SERIES") || t.contains("DRAMA") || t.contains("ANIME") || t.contains("SHOW")
                }
            } else rawSeriesCats
            if (seriesCats.isNotEmpty()) {
                db.categoryDao().upsertAll(
                    seriesCats.mapIndexed { idx, g ->
                        CategoryEntity(
                            profileId = profile.id,
                            type = CategoryType.SERIES,
                            id = g.id,
                            title = g.title,
                            cleanTitle = NameNormalizer.clean(g.title),
                            sortOrder = idx,
                            isHidden = g.id in hiddenSeriesIds
                        )
                    }
                )
            }

            // 4. Seed initial Movies (prefer 4K/LATEST category if present) & Series immediately
            val nowMs = System.currentTimeMillis()
            val firstMovieCat = vodCats.firstOrNull {
                val t = it.title.uppercase()
                t.contains("ENGLISH") && t.contains("4K")
            }?.id ?: vodCats.firstOrNull { it.title.uppercase().contains("LATEST") }?.id ?: "*"
            runSuspendCatching { apiClient.getVodList(categoryId = firstMovieCat, page = 1).items }.getOrDefault(emptyList())
                .mapIndexed { idx, it ->
                    it.toEntity(
                        profileId = profile.id,
                        type = CategoryType.VOD,
                        cachedAt = nowMs,
                        fallbackCategoryId = firstMovieCat,
                        portalIndex = 100 + idx
                    )
                }
                .takeIf { it.isNotEmpty() }
                ?.let { db.mediaItemDao().upsertAll(it) }

            val firstSeriesCat = seriesCats.firstOrNull {
                val t = it.title.uppercase()
                t.contains("ENGLISH") && t.contains("SHOW")
            }?.id ?: seriesCats.firstOrNull()?.id ?: "*"
            runSuspendCatching { apiClient.getSeriesList(categoryId = firstSeriesCat, page = 1).items }.getOrDefault(emptyList())
                .mapIndexed { idx, it ->
                    it.toEntity(
                        profileId = profile.id,
                        type = CategoryType.SERIES,
                        cachedAt = nowMs,
                        fallbackCategoryId = firstSeriesCat,
                        portalIndex = 100 + idx
                    )
                }
                .takeIf { it.isNotEmpty() }
                ?.let { db.mediaItemDao().upsertAll(it) }

            // 5. All Live TV channels (deduped + guarded against partial fallback wiping a valid catalog)
            val channels = runSuspendCatching { apiClient.getAllChannels() }.getOrDefault(emptyList())
            val channelEntities = channels
                .distinctBy { it.id }
                .map { ch ->
                    ChannelEntity(
                        profileId = profile.id,
                        id = ch.id,
                        name = ch.name,
                        cleanName = NameNormalizer.clean(ch.name),
                        number = ch.number,
                        cmd = ch.cmd,
                        genreId = ch.genreId,
                        logoUrl = ch.logoUrl,
                        hasArchive = ch.hasArchive
                    )
                }
            val existingChannelCount = db.channelDao().countForProfile(profile.id)
            val safeToReplace = channelEntities.isNotEmpty() &&
                (existingChannelCount == 0 || channelEntities.size >= existingChannelCount / 4)
            if (safeToReplace) {
                db.channelDao().replaceForProfile(profile.id, channelEntities)
            }

            // 6. Optional EPG window (non-fatal if portal omits or times out)
            val epgEntities = runSuspendCatching {
                apiClient.getEpgInfo(periodHours = 4).values.flatten().map { e ->
                    EpgProgramEntity(
                        profileId = profile.id,
                        channelId = e.channelId,
                        title = e.title,
                        description = e.description,
                        startEpoch = e.startEpoch,
                        endEpoch = e.endEpoch
                    )
                }
            }.getOrDefault(emptyList())
            val nowSec = System.currentTimeMillis() / 1000L
            db.epgDao().pruneExpired(profile.id, nowSec - 3600L)
            if (epgEntities.isNotEmpty()) {
                epgEntities.chunked(500).forEach { db.epgDao().upsertAll(it) }
            }

            db.profileDao().updateSyncMetadata(
                id = profile.id,
                epoch = nowMs,
                seriesMode = seriesMode.name,
                endpoint = apiClient.sessionManager.resolvedEndpoint
            )

            SyncResult(
                channelsCount = if (safeToReplace) channelEntities.size else existingChannelCount,
                liveCategoriesCount = liveCatEntities.size,
                vodCategoriesCount = vodCats.size,
                seriesMode = seriesMode,
                epgProgramsCount = epgEntities.size
            )
        }
    }

    suspend fun clearPortalCatalogData(profileId: Long) = withContext(Dispatchers.IO) {
        db.withTransaction {
            db.channelDao().deleteAllForProfile(profileId)
            db.categoryDao().deleteAllForProfile(profileId)
            db.mediaItemDao().deleteAllForProfile(profileId)
            db.epgDao().deleteAllForProfile(profileId)
        }
    }

    suspend fun switchToDemoProfile(): ProfileEntity = withContext(Dispatchers.IO) {
        val existingDemo = db.profileDao().getDemoProfile()
        if (existingDemo != null) {
            db.profileDao().switchToExisting(existingDemo.id)
            return@withContext db.profileDao().getById(existingDemo.id) ?: existingDemo.copy(isActive = true)
        }
        val demoId = db.profileDao().activateProfile(
            ProfileEntity(
                name = "Demo Preview",
                portalUrl = "http://demo.local/c/",
                macAddress = "00:1A:79:DE:M0:01",
                stbModel = "MAG254",
                isActive = true,
                isDemo = true,
                seriesMode = SeriesMode.TYPE_SERIES.name,
                lastSyncEpoch = System.currentTimeMillis()
            )
        )
        seedDemoContent(demoId)
        db.profileDao().getById(demoId)!!
    }

    /**
     * Preloads a clean, realistic Demo Mode profile so the user can explore Home, Instant Search,
     * Pinning, Custom Shelves, Live TV + EPG, Movies, and Series before entering provider creds.
     */
    suspend fun ensureDemoProfile(): ProfileEntity = withContext(Dispatchers.IO) {
        val existing = db.profileDao().getActive()
        if (existing != null) return@withContext existing
        switchToDemoProfile()
    }

    suspend fun seedDemoContent(profileId: Long) = withContext(Dispatchers.IO) {
        val nowSec = System.currentTimeMillis() / 1000L
        val nowMs = System.currentTimeMillis()

        val categories = listOf(
            CategoryEntity(profileId, CategoryType.LIVE, "sports", "US | Sports HD", "Sports", 0),
            CategoryEntity(profileId, CategoryType.LIVE, "news", "US | News 24/7", "News 24 7", 1),
            CategoryEntity(profileId, CategoryType.LIVE, "movies_live", "US | Cinema & HBO", "Cinema & HBO", 2),
            CategoryEntity(profileId, CategoryType.LIVE, "docs", "UK | Documentary", "Documentary", 3),
            CategoryEntity(profileId, CategoryType.LIVE, "kids", "Kids & Family", "Kids & Family", 4),
            CategoryEntity(profileId, CategoryType.LIVE, "cricket", "Sports | Cricket & Soccer", "Sports Cricket & Soccer", 5),
            CategoryEntity(profileId, CategoryType.VOD, "scifi", "Sci-Fi & Action", "Sci-Fi & Action", 0),
            CategoryEntity(profileId, CategoryType.VOD, "thriller", "Thriller & Drama", "Thriller & Drama", 1),
            CategoryEntity(profileId, CategoryType.VOD, "comedy", "Comedy", "Comedy", 2),
            CategoryEntity(profileId, CategoryType.SERIES, "prestige", "Prestige Drama", "Prestige Drama", 0),
            CategoryEntity(profileId, CategoryType.SERIES, "comedy_s", "Comedy Series", "Comedy Series", 1)
        )
        db.categoryDao().upsertAll(categories)

        val channels = listOf(
            ch(profileId, "101", "US| ESPN 1 FHD [60FPS]", 101, "sports"),
            ch(profileId, "102", "US| ESPN 2 HD", 102, "sports"),
            ch(profileId, "103", "US| TNT Sports 4K", 103, "sports"),
            ch(profileId, "104", "UK: Sky Sports Premier League FHD", 104, "cricket"),
            ch(profileId, "105", "INT| Willow Cricket HD", 3517, "cricket"),
            ch(profileId, "3516", "STAR 4K", 3516, "cricket"),
            ch(profileId, "3518", "WILLOW CANADA", 3518, "cricket"),
            ch(profileId, "3519", "WILLOW EXTRA", 3519, "cricket"),
            ch(profileId, "3520", "WILLOW SPORTS", 3520, "cricket"),
            ch(profileId, "3521", "SONY SIX", 3521, "cricket"),
            ch(profileId, "3522", "SONY SPORTS TEN 1", 3522, "cricket"),
            ch(profileId, "3523", "SONY SPORTS TEN 2", 3523, "cricket"),
            ch(profileId, "3524", "SONY SPORTS TEN 3", 3524, "cricket"),
            ch(profileId, "3525", "SONY SPORTS TEN 4", 3525, "cricket"),
            ch(profileId, "3527", "RUSH SPORTS CRICKET", 3527, "cricket"),
            ch(profileId, "3528", "FLOW SPORTS 4K", 3528, "cricket"),
            ch(profileId, "3529", "FOX CRICKET", 3529, "cricket"),
            ch(profileId, "3530", "ASTRO CRICKET", 3530, "cricket"),
            ch(profileId, "106", "US| NFL RedZone FHD [60FPS]", 106, "sports"),
            ch(profileId, "107", "US| NBA TV 4K", 107, "sports"),
            ch(profileId, "108", "US| UFC PPV 1 FHD [60FPS]", 108, "sports"),
            ch(profileId, "109", "UK: Sky Sports F1 4K", 109, "sports"),
            ch(profileId, "110", "INT| beIN Sports 1 HD", 110, "cricket"),
            ch(profileId, "111", "US| Fox Sports 1 FHD", 111, "sports"),
            ch(profileId, "201", "US| CNN International FHD", 201, "news"),
            ch(profileId, "202", "UK: BBC World News HD", 202, "news"),
            ch(profileId, "203", "US| Bloomberg TV 4K", 203, "news"),
            ch(profileId, "301", "US| HBO East FHD", 301, "movies_live"),
            ch(profileId, "302", "US| Showtime Showcase HD", 302, "movies_live"),
            ch(profileId, "401", "UK: Discovery Channel FHD", 401, "docs"),
            ch(profileId, "402", "US| National Geographic 4K", 402, "docs"),
            ch(profileId, "501", "US| Cartoon Network HD", 501, "kids"),
            ch(profileId, "502", "US| Disney Channel FHD", 502, "kids")
        )
        db.channelDao().replaceForProfile(profileId, channels)

        val epg = listOf(
            epg(profileId, "101", "SportsCenter Live", "Top highlights, scores and analysis", nowSec - 1800, nowSec + 1800),
            epg(profileId, "101", "NBA Countdown", "Pre-game studio coverage", nowSec + 1800, nowSec + 5400),
            epg(profileId, "102", "NFL Live", "League news and film breakdown", nowSec - 900, nowSec + 2700),
            epg(profileId, "103", "UEFA Champions League: Live", "Quarter-Final Leg 2", nowSec - 2400, nowSec + 3000),
            epg(profileId, "104", "Premier League: Arsenal vs Liverpool", "Live from Emirates Stadium", nowSec - 1200, nowSec + 4200),
            epg(profileId, "105", "Test Match Day 3: Live", "Afternoon session commentary", nowSec - 3000, nowSec + 3600),
            epg(profileId, "106", "NFL RedZone: Live Whiparound", "Every touchdown from every game", nowSec - 1500, nowSec + 5400),
            epg(profileId, "107", "NBA: Lakers vs Celtics Live", "Primetime rivalry clash", nowSec - 900, nowSec + 4500),
            epg(profileId, "108", "UFC 312 Main Card Live", "Championship PPV event", nowSec - 600, nowSec + 7200),
            epg(profileId, "109", "Monaco GP Qualifying Live", "Formula 1 live track coverage", nowSec - 1800, nowSec + 2400),
            epg(profileId, "110", "La Liga: Real Madrid vs Barcelona", "El Clasico live", nowSec - 1200, nowSec + 4200),
            epg(profileId, "111", "MLB Primetime Live", "Baseball night coverage", nowSec - 2100, nowSec + 3300),
            epg(profileId, "201", "World Report Tonight", "Global headlines and live correspondents", nowSec - 1200, nowSec + 2400),
            epg(profileId, "202", "BBC News Hour", "In-depth international reporting", nowSec - 600, nowSec + 3000),
            epg(profileId, "203", "Market Close", "Equities, tech and macro briefing", nowSec - 1500, nowSec + 2100),
            epg(profileId, "301", "Dune: Part Two", "Feature presentation", nowSec - 2000, nowSec + 6200),
            epg(profileId, "401", "Planet Earth III", "Coasts and ocean predators", nowSec - 1500, nowSec + 2100),
            epg(profileId, "402", "Cosmos: Possible Worlds", "Journey through deep space", nowSec - 900, nowSec + 2700)
        )
        db.epgDao().upsertAll(epg)

        val media = listOf(
            media(profileId, CategoryType.VOD, "m1", "scifi", "Dune: Part Two 4K", "2024", "8.5", 166, false, "Sci-Fi, Adventure", "Paul Atreides unites with Chani and the Fremen while seeking revenge against the conspirators.", nowMs, director = "Denis Villeneuve", country = "United States"),
            media(profileId, CategoryType.VOD, "m2", "thriller", "Oppenheimer 4K", "2023", "8.3", 180, false, "Biography, Drama, History", "The story of American scientist J. Robert Oppenheimer and his role in the development of the atomic bomb.", nowMs, director = "Christopher Nolan", country = "United States"),
            media(profileId, CategoryType.VOD, "m3", "scifi", "Interstellar 4K", "2014", "8.7", 169, false, "Sci-Fi, Drama", "A team of explorers travel through a wormhole in space in an attempt to ensure humanity's survival.", nowMs),
            media(profileId, CategoryType.VOD, "m4", "thriller", "The Dark Knight 4K", "2008", "9.0", 152, false, "Action, Crime, Drama", "Batman faces his greatest psychological and physical test when the Joker unleashes chaos on Gotham.", nowMs),
            media(profileId, CategoryType.VOD, "m5", "comedy", "The Grand Budapest Hotel", "2014", "8.1", 99, false, "Comedy, Adventure", "A writer encounters the owner of an aging high-class hotel who tells him of his early years serving as lobby boy.", nowMs),
            media(profileId, CategoryType.VOD, "m6", "thriller", "Ford v Ferrari 4K", "2019", "8.1", 153, false, "Drama, History, Action", "Car designer Carroll Shelby and driver Ken Miles battle corporate interference to build a revolutionary race car for Le Mans.", nowMs, director = "James Mangold", country = "United States"),
            media(profileId, CategoryType.VOD, "m7", "comedy", "Barbie 4K", "2023", "6.9", 114, false, "Comedy, Adventure", "Barbie suffers a crisis that leads her to question her world and her existence.", nowMs),
            media(profileId, CategoryType.VOD, "m8", "comedy", "Beetlejuice Beetlejuice 4K", "2024", "6.8", 105, false, "Comedy, Fantasy", "Three generations of the Deetz family return home to Winter River after an unexpected family tragedy.", nowMs),
            media(profileId, CategoryType.VOD, "m9", "scifi", "Bad Boys: Ride Or Die 4K", "2024", "6.6", 115, false, "Action, Comedy, Crime", "Miami detectives Mike Lowrey and Marcus Burnett go on the run to clear their late captain's name.", nowMs),
            media(profileId, CategoryType.VOD, "m10", "thriller", "Knives Out 4K", "2019", "7.9", 130, false, "Mystery, Comedy, Crime", "A detective investigates the death of a patriarch of an eccentric, combative family.", nowMs),
            media(profileId, CategoryType.VOD, "m11", "scifi", "Argylle 4K", "2024", "5.7", 139, false, "Action, Spy, Comedy", "An introverted spy novelist discovers her fictional espionage plots mirror real-world covert operations.", nowMs),
            media(profileId, CategoryType.SERIES, "s1", "prestige", "Severance", "2022", "8.7", 50, true, "Sci-Fi, Thriller, Mystery", "Mark leads a team of office workers whose memories have been surgically divided between work and personal lives.", nowMs),
            media(profileId, CategoryType.SERIES, "s2", "prestige", "Breaking Bad", "2008", "9.5", 47, true, "Crime, Drama, Thriller", "A chemistry teacher diagnosed with cancer turns to manufacturing methamphetamine to secure his family's future.", nowMs),
            media(profileId, CategoryType.SERIES, "s3", "prestige", "Shogun", "2024", "8.6", 60, true, "Drama, History, Adventure", "When a mysterious European ship is found marooned in a nearby fishing village, Lord Yoshii Toranaga discovers secrets.", nowMs),
            media(profileId, CategoryType.SERIES, "s4", "comedy_s", "Ted Lasso", "2020", "8.8", 35, true, "Comedy, Sports", "American college football coach Ted Lasso heads to London to manage a struggling soccer team.", nowMs)
        )
        db.mediaItemDao().upsertAll(media)

        // Seed starter pins so the Home screen showcases the Pin-First UX immediately
        val starterPins = listOf(
            PinnedItemEntity(profileId, PinEntityType.CHANNEL, "101", "HOME", "ESPN 1", "SportsCenter Live", sortOrder = 0),
            PinnedItemEntity(profileId, PinEntityType.CHANNEL, "104", "HOME", "Sky Sports Premier League", "Arsenal vs Liverpool", sortOrder = 1),
            PinnedItemEntity(profileId, PinEntityType.CHANNEL, "201", "HOME", "CNN International", "World Report Tonight", sortOrder = 2),
            PinnedItemEntity(profileId, PinEntityType.CHANNEL, "401", "HOME", "Discovery Channel", "Planet Earth III", sortOrder = 3),
            PinnedItemEntity(profileId, PinEntityType.CATEGORY, "sports", "HOME", "Sports", "Live TV Group", extraCategoryType = CategoryType.LIVE, sortOrder = 4),
            PinnedItemEntity(profileId, PinEntityType.CATEGORY, "news", "HOME", "News 24/7", "Live TV Group", extraCategoryType = CategoryType.LIVE, sortOrder = 5),
            PinnedItemEntity(profileId, PinEntityType.MOVIE, "m1", "HOME", "Dune: Part Two", "2024 • ★ 8.5", sortOrder = 6),
            PinnedItemEntity(profileId, PinEntityType.SERIES, "s1", "HOME", "Severance", "2022 • ★ 8.7", sortOrder = 7),
            PinnedItemEntity(profileId, PinEntityType.SAVED_SEARCH, "premier", "HOME", "premier", "Saved Search", sortOrder = 8)
        )
        starterPins.forEach { db.pinDao().upsert(it) }

        db.pinDao().upsertCollection(PinCollectionEntity(profileId, "col_sports", "Match Day", 0))
        db.pinDao().upsert(
            PinnedItemEntity(profileId, PinEntityType.CHANNEL, "103", "col_sports", "TNT Sports", "UEFA Champions League", sortOrder = 0)
        )
        db.pinDao().upsert(
            PinnedItemEntity(profileId, PinEntityType.CHANNEL, "105", "col_sports", "Willow Cricket", "Test Match Day 3", sortOrder = 1)
        )

        db.watchProgressDao().upsert(
            WatchProgressEntity(
                profileId = profileId,
                itemType = "CHANNEL",
                itemId = "3516",
                title = "STAR 4K",
                subtitle = "Live Cricket Broadcast",
                lastPlayedAt = nowMs - 120_000L
            )
        )
        db.watchProgressDao().upsert(
            WatchProgressEntity(
                profileId = profileId,
                itemType = "CHANNEL",
                itemId = "105",
                title = "Willow Cricket",
                subtitle = "Test Match Day 3: Live",
                lastPlayedAt = nowMs - 300_000L
            )
        )
        db.watchProgressDao().upsert(
            WatchProgressEntity(
                profileId = profileId,
                itemType = "MOVIE",
                itemId = "m6",
                title = "Ford v Ferrari 4K",
                subtitle = "2019 • 45m left",
                positionMs = 6_480_000L,
                durationMs = 9_180_000L,
                lastPlayedAt = nowMs - 900_000L
            )
        )
        db.watchProgressDao().upsert(
            WatchProgressEntity(
                profileId = profileId,
                itemType = "SERIES",
                itemId = "s1",
                title = "Severance",
                subtitle = "S02 E04 • Woe's Hollow",
                positionMs = 1_450_000L,
                durationMs = 3_000_000L,
                seasonId = "2",
                seasonNumber = 2,
                episodeId = "4",
                episodeNumber = 4,
                episodeTitle = "Woe's Hollow",
                lastPlayedAt = nowMs - 600_000L
            )
        )
        db.watchProgressDao().upsert(
            WatchProgressEntity(
                profileId = profileId,
                itemType = "MOVIE",
                itemId = "m2",
                title = "Oppenheimer",
                subtitle = "2023 • 1h 12m left",
                positionMs = 6_480_000L,
                durationMs = 10_800_000L,
                lastPlayedAt = nowMs - 3_600_000L
            )
        )
        db.recentSearchDao().upsert(RecentSearchEntity(profileId, "espn", nowMs))
        db.recentSearchDao().upsert(RecentSearchEntity(profileId, "dune", nowMs - 10_000L))
        db.recentSearchDao().upsert(RecentSearchEntity(profileId, "breaking bad", nowMs - 20_000L))
    }

    private fun ch(profileId: Long, id: String, name: String, number: Int, genreId: String) =
        ChannelEntity(
            profileId = profileId,
            id = id,
            name = name,
            cleanName = NameNormalizer.clean(name),
            number = number,
            cmd = "demo://channel/$id",
            genreId = genreId,
            logoUrl = "",
            hasArchive = true
        )

    private fun epg(profileId: Long, chId: String, title: String, desc: String, start: Long, end: Long) =
        EpgProgramEntity(profileId, chId, title, desc, start, end)

    private fun media(
        profileId: Long,
        type: String,
        id: String,
        catId: String,
        name: String,
        year: String,
        rating: String,
        duration: Int,
        isSeries: Boolean,
        genres: String,
        desc: String,
        nowMs: Long,
        director: String = "",
        actors: String = "",
        country: String = ""
    ) = MediaItemEntity(
        profileId = profileId,
        type = type,
        id = id,
        categoryId = catId,
        name = name,
        cleanName = NameNormalizer.clean(name),
        description = desc,
        year = year,
        rating = rating,
        durationMinutes = duration,
        posterUrl = "",
        cmd = "demo://media/$id",
        isSeries = isSeries,
        genresStr = genres,
        cachedAtEpoch = nowMs,
        director = director,
        actors = actors,
        country = country
    )
}
