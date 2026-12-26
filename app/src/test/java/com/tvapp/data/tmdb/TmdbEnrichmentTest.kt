package com.tvapp.data.tmdb

import com.tvapp.data.local.CategoryType
import com.tvapp.data.local.MediaEnrichmentEntity
import com.tvapp.data.local.MediaItemEntity
import com.tvapp.data.stalker.StalkerVodItem
import com.tvapp.domain.MediaSearchHit
import com.tvapp.domain.MediaSortMode
import com.tvapp.domain.NameNormalizer
import com.tvapp.domain.RecencySorter
import com.tvapp.domain.SearchEngine.Companion.toEntity
import com.tvapp.domain.SearchVariantGrouper
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TmdbEnrichmentTest {
    private lateinit var server: MockWebServer
    private lateinit var httpClient: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        httpClient = OkHttpClient()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun cleanForTmdbStripsIptvPrefixesTagsAndExtractsYear() {
        val c1 = NameNormalizer.cleanForTmdb("HINDI | Terminator: Dark Fate 4K (2019)")
        assertEquals("Terminator Dark Fate", c1.title)
        assertEquals("2019", c1.year)

        val c2 = NameNormalizer.cleanForTmdb("Sony Set: Indian Idol Legends Return")
        assertEquals("Indian Idol Legends Return", c2.title)

        val c3 = NameNormalizer.cleanForTmdb("100 Days My Prince (Hindi)")
        assertEquals("100 Days My Prince", c3.title)

        val c4 = NameNormalizer.cleanForTmdb("PUNJABI | Jatt & Juliet 3 UHD [1080p]")
        assertEquals("Jatt & Juliet 3", c4.title)

        val c5 = NameNormalizer.cleanForTmdb("Breaking Bad S01 [1080p]")
        assertEquals("Breaking Bad", c5.title)

        val alt = NameNormalizer.fallbackTmdbCandidate("HINDI | Jawan 4K", "Jawan Extended", "2023")
        assertNotNull(alt)
        assertEquals("Jawan Extended", alt?.title)
        assertEquals("2023", alt?.year)

        assertEquals(
            "movie:terminator dark fate:2019",
            NameNormalizer.tmdbCacheKey("MOVIE", "HINDI | Terminator: Dark Fate 4K (2019)")
        )
        assertEquals(
            "tv:indian idol legends return:",
            NameNormalizer.tmdbCacheKey("SERIES", "Sony Set: Indian Idol Legends Return")
        )
    }

    @Test
    fun variantGrouperCombinesDuplicatesOrdersByPreferenceAndSeparatesRemakes() {
        fun item(id: String, name: String, year: String = "1999", catId: String = "1") = MediaItemEntity(
            profileId = 1L,
            type = CategoryType.VOD,
            id = id,
            categoryId = catId,
            name = name,
            cleanName = NameNormalizer.clean(name),
            description = "",
            year = year,
            rating = "",
            durationMinutes = 120,
            posterUrl = "",
            cmd = "/media/$id.mpg",
            isSeries = false,
            genresStr = "Action"
        )

        val hits = listOf(
            MediaSearchHit(item("4", "The Matrix (Hindi) HD", "1999"), 90),
            MediaSearchHit(item("3", "The Matrix 4K", "1999"), 95),
            MediaSearchHit(item("2", "The Matrix (English) HD", "1999"), 92),
            MediaSearchHit(item("1", "The Matrix (Hindi) 4K", "1999"), 93),
            MediaSearchHit(item("5", "The Matrix", "2021"), 88)
        )
        val grouped = SearchVariantGrouper.group(hits)
        assertEquals(2, grouped.size)

        val orig = grouped.first { it.primaryInfo.year == "1999" }
        assertEquals(4, orig.variants.size)
        // Expected order: English 4K -> English HD -> Hindi 4K -> Hindi HD
        assertEquals("3", orig.variants[0].item.id)
        assertEquals("2", orig.variants[1].item.id)
        assertEquals("1", orig.variants[2].item.id)
        assertEquals("4", orig.variants[3].item.id)
        assertEquals("EN · HI · +2", SearchVariantGrouper.compactBadge(orig.variants))
        assertEquals("English • 4K", SearchVariantGrouper.optionLabel(orig.variants[0]))

        val remake = grouped.first { it.primaryInfo.year == "2021" }
        assertEquals(1, remake.variants.size)
        assertEquals("", SearchVariantGrouper.compactBadge(remake.variants))

        // Category fallback detects Hindi when title itself is untagged
        val catHit = NameNormalizer.extractMediaVariant("Dune", categoryTitle = "HINDI MOVIES | 4K")
        assertEquals("HI", catHit.languageCode)
        assertEquals("4K", catHit.quality)

        // European language tags in parentheses normalize & combine properly
        val genHits = listOf(
            MediaSearchHit(item("10", "Matrix : Generation", "2023"), 95),
            MediaSearchHit(item("11", "Matrix Generation (French)", "2023"), 90)
        )
        val genGrouped = SearchVariantGrouper.group(genHits)
        assertEquals(1, genGrouped.size)
        assertEquals("EN · FR", SearchVariantGrouper.compactBadge(genGrouped[0].variants))

        // Polish, Portuguese, Spanish real GloTV variants (not mislabeled as EN)
        val barbieHits = listOf(
            MediaSearchHit(item("20", "Barbie In The Nutcracker", "2026"), 95),
            MediaSearchHit(item("21", "Barbie In The Nutcracker (Polish)", "2026"), 90),
            MediaSearchHit(item("22", "Barbie In The Nutcracker (Portuguese)", "2026"), 90),
            MediaSearchHit(item("23", "Barbie In The Nutcracker (Spanish)", "2026"), 90)
        )
        val barbieGrouped = SearchVariantGrouper.group(barbieHits)
        assertEquals(1, barbieGrouped.size)
        assertEquals(setOf("EN", "PL", "PT", "ES"), barbieGrouped[0].variants.map { it.info.languageCode }.toSet())

        // Hyphen/space/colon mismatches collapse via compactBase
        val spiderHits = listOf(
            MediaSearchHit(item("30", "Spider-man: Brand New Day (Polish)", "2026"), 90),
            MediaSearchHit(item("31", "Spider-man: Brand New Day (Spanish)", "2026"), 90),
            MediaSearchHit(item("32", "Spiderman Brand New Day (French)", "2026"), 90),
            MediaSearchHit(item("33", "Spider-man: Brand New Day (Hindi)", "2026"), 90),
            MediaSearchHit(item("34", "Spider-man: Brand New Day (Telugu)", "2026"), 90),
            MediaSearchHit(item("35", "Spider-man: Brand New Day (Tamil)", "2026"), 90)
        )
        val spiderGrouped = SearchVariantGrouper.group(spiderHits)
        assertEquals(1, spiderGrouped.size)
        assertEquals(6, spiderGrouped[0].variants.size)
        assertEquals("HI", spiderGrouped[0].variants.first().info.languageCode)

        // Trailing CAM + language tags group cleanly
        val duneHits = listOf(
            MediaSearchHit(item("40", "Dune: Part Three - CAM", "2026"), 95),
            MediaSearchHit(item("41", "Dune: Part Three - CAM (Hindi)", "2026"), 90)
        )
        val duneGrouped = SearchVariantGrouper.group(duneHits)
        assertEquals(1, duneGrouped.size)
        assertEquals("EN · HI", SearchVariantGrouper.compactBadge(duneGrouped[0].variants))

        // groupMediaItems preserves input order of first-seen groups
        val orderPreserved = SearchVariantGrouper.groupMediaItems(
            listOf(
                item("50", "Zebra (Hindi)", "2025"),
                item("51", "Alpha", "2025"),
                item("52", "Zebra", "2025")
            )
        )
        assertEquals(2, orderPreserved.size)
        assertEquals("Zebra", orderPreserved[0].primaryInfo.displayTitle)
        assertEquals("Alpha", orderPreserved[1].primaryInfo.displayTitle)

        // Guard: short words in movie titles must NOT false-match 2-letter language codes
        assertEquals("EN", NameNormalizer.extractMediaVariant("It", year = "2017").languageCode)
        assertEquals("EN", NameNormalizer.extractMediaVariant("No Country for Old Men", year = "2007").languageCode)
    }

    @Test
    fun paginationPreservesPortalOrderAndFallbackCategory() {
        val vod1 = StalkerVodItem(id = "p1_0", name = "Page 1 First", categoryId = "", year = "2025")
        val vod2 = StalkerVodItem(id = "p2_0", name = "Page 2 First", categoryId = "10", year = "2024")
        val vod3 = StalkerVodItem(id = "p3_0", name = "Page 3 First", categoryId = "", year = "2023")

        val e1 = vod1.toEntity(profileId = 1L, type = CategoryType.VOD, cachedAt = 1_000L, fallbackCategoryId = "42", portalIndex = 100)
        val e2 = vod2.toEntity(profileId = 1L, type = CategoryType.VOD, cachedAt = 2_000L, fallbackCategoryId = "42", portalIndex = 200)
        val e3 = vod3.toEntity(profileId = 1L, type = CategoryType.VOD, cachedAt = 3_000L, fallbackCategoryId = "42", portalIndex = 300)

        assertEquals("42", e1.categoryId)
        assertEquals("10", e2.categoryId)
        assertEquals("42", e3.categoryId)

        // Even though e3 has the newest cachedAtEpoch, portalIndex keeps page 1 -> 2 -> 3 order
        val orderedRecent = RecencySorter.sortMedia(listOf(e3, e1, e2), emptyMap(), emptySet(), MediaSortMode.RECENT)
        assertEquals(listOf("p1_0", "p2_0", "p3_0"), orderedRecent.map { it.id })

        val orderedAdded = RecencySorter.sortMedia(listOf(e3, e2, e1), emptyMap(), emptySet(), MediaSortMode.ADDED)
        assertEquals(listOf("p1_0", "p2_0", "p3_0"), orderedAdded.map { it.id })

        // Watched & pinned items still float to the top in RECENT mode
        val withWatched = RecencySorter.sortMedia(
            items = listOf(e3, e1, e2),
            recentPlayTimestamps = mapOf("p3_0" to 9999L),
            pinnedIds = setOf("p2_0"),
            mode = MediaSortMode.RECENT
        )
        assertEquals(listOf("p3_0", "p2_0", "p1_0"), withWatched.map { it.id })
    }

    @Test
    fun platformNormalizerDeduplicatesPrioritizesAndMatchesFilters() {
        assertEquals("", TmdbPlatformNormalizer.normalizeProviderName("Amazon Prime Video with Ads"))
        assertEquals("", TmdbPlatformNormalizer.normalizeProviderName("Apple TV Amazon Channel"))
        assertEquals("", TmdbPlatformNormalizer.normalizeProviderName("Max Amazon Channel"))
        assertEquals("", TmdbPlatformNormalizer.normalizeProviderName("Roku Premium Channel"))
        assertEquals("Apple TV", TmdbPlatformNormalizer.normalizeProviderName("Apple TV+"))
        assertEquals("Max", TmdbPlatformNormalizer.normalizeProviderName("HBO Max"))
        assertEquals("JioHotstar", TmdbPlatformNormalizer.normalizeProviderName("Disney+ Hotstar"))
        assertEquals(listOf(350), StreamingPlatform.APPLE_TV.usProviderIds)

        val hbo = TmdbPlatformNormalizer.resolvePlatforms(
            usFlatrate = listOf("Max", "Max Amazon Channel"),
            networks = listOf("HBO"),
            inFlatrate = listOf("JioCinema")
        )
        assertEquals("Max", hbo.primaryPlatform)
        assertEquals(listOf("Max"), hbo.allPlatforms)
        assertEquals("HBO", hbo.originalNetwork)
        val hboEntity = MediaEnrichmentEntity(
            cacheKey = "tv:the white lotus:2021",
            tmdbId = 111803,
            mediaType = "tv",
            primaryPlatform = hbo.primaryPlatform,
            allPlatformsCsv = hbo.allPlatforms.joinToString(","),
            originalNetwork = hbo.originalNetwork
        )
        assertEquals("HBO • Max", TmdbPlatformNormalizer.formatBadge(hboEntity))
        assertEquals("Max", TmdbPlatformNormalizer.formatRowBadge(hboEntity, StreamingPlatform.ALL))
        assertEquals("HBO / Max", TmdbPlatformNormalizer.formatRowBadge(hboEntity, StreamingPlatform.HBO_MAX))
        assertTrue(TmdbPlatformNormalizer.matchesFilter(StreamingPlatform.HBO_MAX, hboEntity))
        assertFalse(TmdbPlatformNormalizer.matchesFilter(StreamingPlatform.NETFLIX, hboEntity))

        val multiEntity = MediaEnrichmentEntity(
            cacheKey = "movie:multi:2024",
            tmdbId = 555,
            mediaType = "movie",
            primaryPlatform = "Hulu",
            allPlatformsCsv = "Hulu,Netflix"
        )
        assertEquals("Hulu", TmdbPlatformNormalizer.formatRowBadge(multiEntity, StreamingPlatform.ALL))
        assertEquals("Netflix · Hulu", TmdbPlatformNormalizer.formatRowBadge(multiEntity, StreamingPlatform.NETFLIX))

        val starPlus = TmdbPlatformNormalizer.resolvePlatforms(
            usFlatrate = listOf("Hulu"),
            networks = listOf("StarPlus"),
            inFlatrate = listOf("Disney+ Hotstar")
        )
        val starEntity = MediaEnrichmentEntity(
            cacheKey = "tv:anupamaa:2020",
            tmdbId = 105561,
            mediaType = "tv",
            primaryPlatform = starPlus.primaryPlatform,
            allPlatformsCsv = starPlus.allPlatforms.joinToString(","),
            originalNetwork = starPlus.originalNetwork
        )
        assertEquals("StarPlus • Hulu / JioHotstar", TmdbPlatformNormalizer.formatBadge(starEntity))
        assertTrue(TmdbPlatformNormalizer.matchesFilter(StreamingPlatform.HULU, starEntity))
        assertTrue(TmdbPlatformNormalizer.matchesFilter(StreamingPlatform.HOTSTAR_STARPLUS, starEntity))

        // Avoid matching "IMAX" as "Max"
        val imaxEntity = MediaEnrichmentEntity(
            cacheKey = "movie:imax space:2020",
            tmdbId = 999,
            mediaType = "movie",
            primaryPlatform = "IMAX Enhanced",
            allPlatformsCsv = "IMAX Enhanced"
        )
        assertFalse(TmdbPlatformNormalizer.matchesFilter(StreamingPlatform.HBO_MAX, imaxEntity))
    }

    @Test
    fun tmdbClientAutoDetectsBearerJwtAndV3ApiKeyAndParsesResponses() = runBlocking {
        val seenAuthHeaders = mutableListOf<String?>()
        val seenApiKeys = mutableListOf<String?>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seenAuthHeaders.add(request.getHeader("Authorization"))
                val url = request.requestUrl!!
                seenApiKeys.add(url.queryParameter("api_key"))
                return when {
                    url.encodedPath == "/3/search/tv" -> MockResponse().setBody(
                        """{"results":[{"id":111803,"name":"The White Lotus","first_air_date":"2021-07-11","vote_average":7.6,"overview":"Resort satire","poster_path":"/lotus.jpg"}]}"""
                    )
                    url.encodedPath == "/3/tv/111803" -> MockResponse().setBody(
                        """{"id":111803,"vote_average":7.64,"overview":"Resort satire","poster_path":"/lotus.jpg","networks":[{"name":"HBO"}],"watch/providers":{"results":{"US":{"flatrate":[{"provider_name":"Max"},{"provider_name":"Max Amazon Channel"}]}}}}"""
                    )
                    url.encodedPath == "/3/discover/movie" -> {
                        val page = url.queryParameter("page") ?: "1"
                        MockResponse().setBody(
                            """{"page":$page,"total_pages":3,"results":[{"id":603,"title":"The Matrix","release_date":"1999-03-30","vote_average":8.2,"overview":"Simulation","poster_path":"/matrix.jpg"}]}"""
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        // 1. Bearer JWT mode
        val jwtClient = TmdbClient(
            httpClient = httpClient,
            tokenProvider = { "eyJhbGci.payload.sig" },
            baseUrl = server.url("/").toString()
        )
        val hit = jwtClient.search("tv", "The White Lotus", "2021")
        assertNotNull(hit)
        assertEquals(111803, hit?.id)
        val details = jwtClient.getDetailsWithProviders("tv", 111803)
        assertEquals("HBO", details?.platforms?.originalNetwork)
        assertEquals("Max", details?.platforms?.primaryPlatform)
        assertEquals("7.6", details?.rating)
        assertEquals("https://image.tmdb.org/t/p/w342/lotus.jpg", details?.posterPath)
        assertEquals("Bearer eyJhbGci.payload.sig", seenAuthHeaders[0])
        assertNull(seenApiKeys[0])

        // 2. v3 ?api_key= mode
        val v3Client = TmdbClient(
            httpClient = httpClient,
            tokenProvider = { "06781e9c82d365e5f30214e1f8202985" },
            baseUrl = server.url("/").toString()
        )
        val discPage1 = v3Client.discoverByPlatformPage("movie", StreamingPlatform.NETFLIX, page = 1)
        assertEquals(1, discPage1.items.size)
        assertEquals("The Matrix", discPage1.items[0].title)
        assertEquals(1, discPage1.page)
        assertEquals(3, discPage1.totalPages)
        assertTrue(discPage1.hasMore)
        assertNull(seenAuthHeaders[2])
        assertEquals("06781e9c82d365e5f30214e1f8202985", seenApiKeys[2])

        val discPage3 = v3Client.discoverByPlatformPage("movie", StreamingPlatform.NETFLIX, page = 3)
        assertEquals(3, discPage3.page)
        assertEquals(3, discPage3.totalPages)
        assertFalse(discPage3.hasMore)
    }
}
