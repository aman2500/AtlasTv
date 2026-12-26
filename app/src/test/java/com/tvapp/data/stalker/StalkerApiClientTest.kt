package com.tvapp.data.stalker

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class StalkerApiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var httpClient: OkHttpClient
    private lateinit var resolver: StalkerEndpointResolver

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        httpClient = OkHttpClient()
        resolver = StalkerEndpointResolver(httpClient)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun testEndpointNormalizationAndCandidates() {
        val candidates = resolver.candidateEndpoints("provider.example:8080/c/")
        assertTrue(candidates.first().endsWith("/portal.php"))
        assertTrue(candidates.any { it.contains("/server/load.php") })

        val stalkerCandidates = resolver.candidateEndpoints("http://host/stalker_portal/c/")
        assertTrue(stalkerCandidates.first().contains("/stalker_portal/server/load.php"))

        val indexHtmlCandidates = resolver.candidateEndpoints("http://stalker.stbemu.com/stalker_portal/c/index.html")
        assertEquals(
            "http://stalker.stbemu.com/stalker_portal/server/load.php",
            indexHtmlCandidates.first()
        )

        assertEquals(
            "mac=00:1A:79:AA:BB:CC; stb_lang=en; timezone=America/Chicago",
            StalkerSessionManager.buildCookieHeader("00:1A:79:AA:BB:CC", "America/Chicago")
        )
    }

    @Test
    fun testStreamUrlCleanerStripsPrefixes() {
        assertEquals(
            "http://stream.test:8080/live/123.m3u8",
            StreamUrlCleaner.clean("ffrt http://stream.test:8080/live/123.m3u8")
        )
        assertEquals(
            "http://stream.test:8080/live/456.ts",
            StreamUrlCleaner.clean("ffmpeg ffrt3 http://stream.test:8080/live/456.ts")
        )
        assertEquals(
            "http://portal.test/media/movie.mp4",
            StreamUrlCleaner.clean("/media/movie.mp4", "http://portal.test")
        )
    }

    @Test
    fun testHandshakeProfileChannelsAndAutoTokenRefresh() = runBlocking {
        val handshakeCount = AtomicInteger(0)
        val channelsAttempt = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                val type = url.queryParameter("type")
                val action = url.queryParameter("action")
                return when {
                    type == "stb" && action == "handshake" -> {
                        val n = handshakeCount.incrementAndGet()
                        MockResponse().setBody("""{"js":{"token":"tok_$n","random":"rnd_$n"}}""")
                    }
                    type == "stb" && action == "get_profile" -> {
                        MockResponse().setBody("""{"js":{"status":0,"fname":"Alex","expire_billing_date":"2027-01-01"}}""")
                    }
                    type == "itv" && action == "get_genres" -> {
                        MockResponse().setBody("""{"js":[{"id":"10","title":"Sports","number":"1"}]}""")
                    }
                    type == "itv" && action == "get_all_channels" -> {
                        val attempt = channelsAttempt.incrementAndGet()
                        if (attempt == 1) {
                            MockResponse().setResponseCode(200).setBody("Authorization failed.")
                        } else {
                            MockResponse().setBody(
                                """{"js":{"data":[{"id":"101","name":"US| ESPN 1 FHD","number":"101","cmd":"ffrt http://live/101","tv_genre_id":"10","enable_tv_archive":"1"}]}}"""
                            )
                        }
                    }
                    type == "itv" && action == "create_link" -> {
                        MockResponse().setBody("""{"js":{"cmd":"ffmpeg http://cdn.local/stream/101.m3u8"}}""")
                    }
                    else -> MockResponse().setBody("""{"js":false}""")
                }
            }
        }

        val portalBase = server.url("/c/").toString()
        val profile = StalkerProfileConfig(
            portalUrl = portalBase,
            resolvedEndpoint = server.url("/portal.php").toString(),
            macAddress = "00:1A:79:11:22:33",
            serialNumber = "SN123"
        )
        val client = StalkerApiClient(StalkerSessionManager(httpClient, resolver, profile))

        val genres = client.getGenres()
        assertEquals(1, genres.size)
        assertEquals("Sports", genres[0].title)

        // First call gets "Authorization failed.", triggers automatic re-handshake, retries cleanly
        val channels = client.getAllChannels()
        assertEquals(1, channels.size)
        assertEquals("US| ESPN 1 FHD", channels[0].name)
        assertTrue(channels[0].hasArchive)
        assertEquals(2, handshakeCount.get())

        val streamUrl = client.createItvLink("ffrt http://live/101")
        assertEquals("http://cdn.local/stream/101.m3u8", streamUrl)
    }

    @Test
    fun testDualModeSeriesFallbackToVodIsSeries() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                val type = url.queryParameter("type")
                val action = url.queryParameter("action")
                return when {
                    type == "stb" && action == "handshake" ->
                        MockResponse().setBody("""{"js":{"token":"t1"}}""")
                    type == "stb" && action == "get_profile" ->
                        MockResponse().setBody("""{"js":{"status":0}}""")
                    type == "series" && action == "get_categories" ->
                        MockResponse().setBody("""{"js":false}""") // portal doesn't support type=series
                    type == "vod" && action == "get_categories" ->
                        MockResponse().setBody("""{"js":[{"id":"5","title":"Drama Series"}]}""")
                    type == "vod" && action == "get_ordered_list" && url.queryParameter("movie_id") == null ->
                        MockResponse().setBody(
                            """{"js":{"total_items":2,"max_page_items":14,"data":[
                                {"id":"1","name":"Dune","is_series":"0","cmd":"/media/1.mp4"},
                                {"id":"2","name":"Severance","is_series":"1","series":[1,2,3],"cmd":"/media/2.mpg"}
                            ]}}"""
                        )
                    type == "vod" && action == "get_ordered_list" && url.queryParameter("movie_id") == "2" ->
                        MockResponse().setBody(
                            """{"js":{"data":[{"id":"s1","name":"Season 1","series":[1,2,3],"cmd":"/media/s1.mpg"}]}}"""
                        )
                    type == "vod" && action == "create_link" ->
                        MockResponse().setBody("""{"js":{"cmd":"http://cdn/series/2/ep2.m3u8"}}""")
                    else -> MockResponse().setBody("""{"js":false}""")
                }
            }
        }

        val profile = StalkerProfileConfig(
            portalUrl = server.url("/c/").toString(),
            resolvedEndpoint = server.url("/portal.php").toString(),
            macAddress = "00:1A:79:44:55:66"
        )
        val client = StalkerApiClient(StalkerSessionManager(httpClient, resolver, profile))

        assertEquals(SeriesMode.VOD_IS_SERIES, client.detectSeriesMode())
        val seriesPage = client.getSeriesList()
        assertEquals(1, seriesPage.items.size)
        assertEquals("Severance", seriesPage.items[0].name)

        val seasons = client.getSeasons("2")
        assertEquals(1, seasons.size)
        val episodes = client.getEpisodes("2", seasons[0])
        assertEquals(3, episodes.size)
        assertEquals("http://cdn/series/2/ep2.m3u8", client.createSeriesLink(seasons[0].cmd, 2))
    }

    @Test
    fun testStreamParserHandlesLargePortalChannelJson() {
        val sample = """{"js":{"total_items":10903,"max_page_items":14,"data":[
            {"id":"1432","name":"LOVE NATURE 4K","number":"1","cmd":"ffrt http:\/\/localhost\/ch\/1438","tv_genre_id":"1","enable_tv_archive":1,"nested":{"a":"b]c}","arr":[1,2]}},
            {"id":"3517","name":"WILLOW CRICKET USA","number":"3517","cmd":"ffrt http:\/\/localhost\/ch\/3517","tv_genre_id":"9","enable_tv_archive":"0"}
        ]}}"""
        val channels = StalkerChannelStreamParser.parse(sample.reader(), "https://portal.example.com")
        assertEquals(2, channels.size)
        assertEquals("1432", channels[0].id)
        assertEquals("LOVE NATURE 4K", channels[0].name)
        assertEquals("ffrt http://localhost/ch/1438", channels[0].cmd)
        assertTrue(channels[0].hasArchive)
        assertEquals("3517", channels[1].id)
        assertEquals("WILLOW CRICKET USA", channels[1].name)
        assertEquals("9", channels[1].genreId)
    }

    @Test
    fun testTwoStepVodFileResolutionForStalker56() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                val type = url.queryParameter("type")
                val action = url.queryParameter("action")
                return when {
                    type == "stb" && action == "handshake" ->
                        MockResponse().setBody("""{"js":{"token":"t1"}}""")
                    type == "stb" && action == "get_profile" ->
                        MockResponse().setBody("""{"js":{"status":0}}""")
                    type == "vod" && action == "get_ordered_list" && url.queryParameter("movie_id") == "1036322" ->
                        MockResponse().setBody(
                            """{"js":{"data":[
                                {"id":"8456126","video_id":"1036322","file_type":"video","quality":"7","is_file":true,"cmd":"/media/file_8456126.mpg","url":"http://cdn.test:9207/movie/index.m3u8"}
                            ]}}"""
                        )
                    type == "vod" && action == "create_link" && url.queryParameter("cmd") == "/media/1036322.mpg" ->
                        MockResponse().setBody("""{"js":{"id":0,"cmd":"","error":"nothing_to_play"}}""")
                    type == "vod" && action == "create_link" && url.queryParameter("cmd") == "/media/file_8456126.mpg" ->
                        MockResponse().setBody("""{"js":{"id":1036322,"cmd":"http://cdn.test:9207/movie/index.m3u8?token=abc123","error":""}}""")
                    else -> MockResponse().setBody("""{"js":false}""")
                }
            }
        }

        val profile = StalkerProfileConfig(
            portalUrl = server.url("/c/").toString(),
            resolvedEndpoint = server.url("/stalker_portal/server/load.php").toString(),
            macAddress = "00:1A:79:AA:BB:CC"
        )
        val client = StalkerApiClient(StalkerSessionManager(httpClient, resolver, profile))

        val playable = client.createVodLink("/media/1036322.mpg", movieId = "1036322")
        assertEquals("http://cdn.test:9207/movie/index.m3u8?token=abc123", playable)
    }

    @Test
    fun testStreamUrlCleanerHandlesHttpInsidePrefix() {
        val cleaned = StreamUrlCleaner.clean("custom_http_proxy http://cdn.test/live/101.m3u8")
        assertEquals("http://cdn.test/live/101.m3u8", cleaned)
    }

    @Test
    fun testCreateItvLinkReauthsOnEmptyBody() = runBlocking {
        val handshakeCount = AtomicInteger(0)
        val createLinkAttempt = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                val type = url.queryParameter("type")
                val action = url.queryParameter("action")
                return when {
                    type == "stb" && action == "handshake" -> {
                        val n = handshakeCount.incrementAndGet()
                        MockResponse().setBody("""{"js":{"token":"tok_$n"}}""")
                    }
                    type == "stb" && action == "get_profile" ->
                        MockResponse().setBody("""{"js":{"status":0}}""")
                    type == "itv" && action == "create_link" -> {
                        val attempt = createLinkAttempt.incrementAndGet()
                        if (attempt == 1) {
                            MockResponse().setResponseCode(200).setBody("")
                        } else {
                            MockResponse().setBody("""{"js":{"cmd":"ffmpeg http://cdn.test/live/709.ts?play_token=fresh"}}""")
                        }
                    }
                    else -> MockResponse().setBody("""{"js":false}""")
                }
            }
        }

        val profile = StalkerProfileConfig(
            portalUrl = server.url("/c/").toString(),
            resolvedEndpoint = server.url("/portal.php").toString(),
            macAddress = "00:1A:79:AA:BB:CC"
        )
        val client = StalkerApiClient(StalkerSessionManager(httpClient, resolver, profile))

        val url = client.createItvLink("ffrt http://localhost/ch/709")
        assertEquals("http://cdn.test/live/709.ts?play_token=fresh", url)
        assertEquals(2, handshakeCount.get())
        assertEquals(2, createLinkAttempt.get())
    }

    @Test
    fun testCreateItvLinkRejectsLocalhostPlaceholderAndRetriesOnce() = runBlocking {
        val handshakeCount = AtomicInteger(0)
        val createLinkAttempt = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                val type = url.queryParameter("type")
                val action = url.queryParameter("action")
                return when {
                    type == "stb" && action == "handshake" -> {
                        val n = handshakeCount.incrementAndGet()
                        MockResponse().setBody("""{"js":{"token":"tok_$n"}}""")
                    }
                    type == "stb" && action == "get_profile" ->
                        MockResponse().setBody("""{"js":{"status":0}}""")
                    type == "itv" && action == "create_link" -> {
                        createLinkAttempt.incrementAndGet()
                        MockResponse().setBody("""{"js":{"cmd":""}}""")
                    }
                    else -> MockResponse().setBody("""{"js":false}""")
                }
            }
        }

        val profile = StalkerProfileConfig(
            portalUrl = server.url("/c/").toString(),
            resolvedEndpoint = server.url("/portal.php").toString(),
            macAddress = "00:1A:79:AA:BB:CC"
        )
        val client = StalkerApiClient(StalkerSessionManager(httpClient, resolver, profile))

        var threwApiError = false
        try {
            client.createItvLink("ffrt http://localhost/ch/709")
        } catch (e: StalkerApiException) {
            threwApiError = true
            assertTrue(e.message.orEmpty().contains("playable stream URL", ignoreCase = true))
        }
        assertTrue("Expected StalkerApiException instead of localhost fallback", threwApiError)
        assertEquals(2, handshakeCount.get())
        assertEquals(2, createLinkAttempt.get())
    }

    @Test
    fun testHandshakeRetriesOnceOnEmptyJsArray() = runBlocking {
        val handshakeCount = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                val type = url.queryParameter("type")
                val action = url.queryParameter("action")
                return when {
                    type == "stb" && action == "handshake" -> {
                        val n = handshakeCount.incrementAndGet()
                        if (n == 1) {
                            MockResponse().setBody("""{"js":[],"text":"generated in: 0.012s"}""")
                        } else {
                            MockResponse().setBody("""{"js":{"token":"tok_retry","random":"rnd_2"}}""")
                        }
                    }
                    type == "stb" && action == "get_profile" ->
                        MockResponse().setBody("""{"js":{"status":0}}""")
                    type == "itv" && action == "get_genres" ->
                        MockResponse().setBody("""{"js":[{"id":"10","title":"Sports","number":"1"}]}""")
                    else -> MockResponse().setBody("""{"js":false}""")
                }
            }
        }

        val profile = StalkerProfileConfig(
            portalUrl = server.url("/c/").toString(),
            resolvedEndpoint = server.url("/portal.php").toString(),
            macAddress = "00:1A:79:AA:BB:CC"
        )
        val client = StalkerApiClient(StalkerSessionManager(httpClient, resolver, profile))

        val genres = client.getGenres()
        assertEquals(1, genres.size)
        assertEquals("Sports", genres[0].title)
        assertEquals(2, handshakeCount.get())
    }
}
