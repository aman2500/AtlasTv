package com.tvapp.data.companion

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class LocalSetupServerTest {

    private lateinit var scope: CoroutineScope
    private lateinit var server: LocalSetupServer
    private lateinit var tempUpdateDir: File
    private var port: Int = 0

    @Before
    fun setUp() {
        port = ServerSocket(0).use { it.localPort }
        tempUpdateDir = Files.createTempDirectory("tvapp_update_test").toFile()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        server = LocalSetupServer(context = null, port = port, updateDirOverride = tempUpdateDir)
        server.start(scope)
        runBlocking {
            // Wait until the accept socket is bound
            var attempts = 0
            while (attempts < 40) {
                val ok = runCatching {
                    val conn = URL("http://127.0.0.1:$port/api/info").openConnection() as HttpURLConnection
                    conn.connectTimeout = 200
                    conn.readTimeout = 200
                    conn.responseCode == 200
                }.getOrDefault(false)
                if (ok) break
                delay(50L)
                attempts++
            }
        }
    }

    @After
    fun tearDown() {
        server.stop()
        scope.cancel()
        tempUpdateDir.deleteRecursively()
    }

    private fun request(
        method: String,
        path: String,
        body: String? = null,
        contentType: String = "application/json; charset=utf-8"
    ): Triple<Int, String, String?> {
        val conn = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 3000
        conn.readTimeout = 3000
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", contentType)
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
        }
        val code = conn.responseCode
        val stream = if (code >= 400) conn.errorStream else conn.inputStream
        val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        val cacheControl = conn.getHeaderField("Cache-Control")
        conn.disconnect()
        return Triple(code, text, cacheControl)
    }

    @Test
    fun rootAndSetupHtmlRoutesReturnExpectedInitialTabAndSafeEscaping() {
        val (rootCode, rootHtml, _) = request("GET", "/")
        assertEquals(200, rootCode)
        assertTrue(rootHtml.contains("const INITIAL_TAB = 'search';"))
        assertTrue(rootHtml.contains("const SEARCH_DEBOUNCE_MS = 550;"))
        assertTrue(rootHtml.contains("AbortController"))
        assertTrue(rootHtml.contains("searchSeq"))
        assertTrue(rootHtml.contains("function escHtml("))
        assertFalse(rootHtml.contains("onclick='pinItem("))
        assertFalse(rootHtml.contains("JSON.stringify(it)"))

        val (setupCode, setupHtml, setupCache) = request("GET", "/setup")
        assertEquals(200, setupCode)
        assertTrue(setupHtml.contains("const INITIAL_TAB = 'setup';"))
        assertTrue(setupHtml.contains("Save &amp; Connect on TV"))
        assertTrue(setupHtml.contains("loadedProfileSig"))
        assertTrue(setupHtml.contains("statusSeq"))
        assertTrue(setupHtml.contains("Update App"))
        assertTrue(setupHtml.contains("/api/update-apk"))
        assertTrue(setupCache?.contains("no-store") == true)
    }

    @Test
    fun updateApkEndpointStreamsBinaryZipAndRejectsInvalidPayloads() = runBlocking {
        // 1. Valid ZIP/APK bytes starting with PK\x03\x04 (plus arbitrary binary bytes > 0x7F)
        val payload = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0xFF.toByte(), 0x80.toByte(), 0xFE.toByte(), 0x12, 0x34)
        val emitted = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(2000L) { server.apkUpdateRequests.first() }
        }
        val conn = URL("http://127.0.0.1:$port/api/update-apk").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/vnd.android.package-archive")
        conn.setFixedLengthStreamingMode(payload.size)
        conn.outputStream.use { it.write(payload) }
        val okCode = conn.responseCode
        val okBody = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        conn.disconnect()
        assertEquals(200, okCode)
        assertTrue(okBody.contains("\"ok\":true"))
        val saved = emitted.await()
        assertTrue(saved.exists())
        assertTrue(saved.readBytes().contentEquals(payload))

        // 2. Non-ZIP/PK payload -> 400
        val (badMagicCode, badMagicBody, _) = request(
            method = "POST",
            path = "/api/update-apk",
            body = "not-an-apk-file",
            contentType = "application/vnd.android.package-archive"
        )
        assertEquals(400, badMagicCode)
        assertTrue(badMagicBody.contains("\"ok\":false"))

        // 3. Empty body -> 400
        val (emptyCode, emptyBody, _) = request(
            method = "POST",
            path = "/api/update-apk",
            body = null
        )
        assertEquals(400, emptyCode)
        assertTrue(emptyBody.contains("\"ok\":false"))
    }

    @Test
    fun statusEndpointReturnsProfileDiagnosticsAndNoStoreHeader() {
        server.onGetStatus = {
            CompanionStatusResponse(
                ok = true,
                tvUrl = "http://10.0.0.161:8765/",
                destination = "SETTINGS",
                profile = CompanionProfileDto(
                    id = 2L,
                    name = "MyIPTV",
                    portalUrl = "https://portal.example.com",
                    macAddress = "00:1A:79:AA:BB:CC",
                    stbModel = "MAG424",
                    serialNumber = "000000N000001",
                    deviceId = "DEV1",
                    deviceId2 = "DEV2",
                    signature = "SIG",
                    timezone = "America/Chicago",
                    isDemo = false,
                    lastSyncEpoch = 1700000000L,
                    resolvedEndpoint = "https://portal.example.com/stalker_portal/server/load.php"
                ),
                channelsCount = 10903,
                liveCategoriesCount = 120,
                vodCategoriesCount = 85,
                pinsCount = 7,
                isSyncing = false,
                syncStatusMessage = "Synced",
                diagnostics = listOf(
                    CompanionDiagnosticStep("Handshake", true, "OK", 142L)
                ),
                hiddenCategories = listOf(
                    CompanionHiddenCategory("99", "LIVE", "Adult")
                )
            )
        }

        val (code, body, cacheControl) = request("GET", "/api/status")
        assertEquals(200, code)
        assertTrue(cacheControl?.contains("no-store") == true)
        assertTrue(body.contains("\"portalUrl\":\"https://portal.example.com\""))
        assertTrue(body.contains("\"macAddress\":\"00:1A:79:AA:BB:CC\""))
        assertTrue(body.contains("\"channelsCount\":10903"))
        assertTrue(body.contains("\"step\":\"Handshake\""))
        assertTrue(body.contains("\"title\":\"Adult\""))
    }

    @Test
    fun profileSubmissionNormalizesMacAndUrlAndHandlesUtf8AndDefaultsAutoConnect() = runBlocking {
        // 1. JSON with multi-byte UTF-8 name, bare hostname, unformatted MAC, omitted autoConnect (should default true)
        val emittedJson = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(2000L) { server.submittedProfiles.first() } }
        val (code1, body1, _) = request(
            method = "POST",
            path = "/profile",
            body = """{"name":"Living Room 📺","portalUrl":"portal.example.com","macAddress":"001a79aabbcc","stbModel":"MAG424"}"""
        )
        assertEquals(200, code1)
        assertTrue(body1.contains("\"ok\":true"))
        assertTrue(body1.contains("\"autoConnect\":true"))
        val p1 = emittedJson.await()
        assertEquals("Living Room 📺", p1.name)
        assertEquals("http://portal.example.com", p1.portalUrl)
        assertEquals("00:1A:79:AA:BB:CC", p1.macAddress)
        assertTrue(p1.autoConnect)

        // 2. Form-urlencoded with autoConnect=false
        val emittedForm = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(2000L) { server.submittedProfiles.first() } }
        val (code2, body2, _) = request(
            method = "POST",
            path = "/profile",
            body = "name=Backup&portalUrl=https%3A%2F%2Fportal.example.com&macAddress=00-1a-79-aa-bb-cd&autoConnect=false",
            contentType = "application/x-www-form-urlencoded"
        )
        assertEquals(200, code2)
        assertTrue(body2.contains("\"autoConnect\":false"))
        val p2 = emittedForm.await()
        assertEquals("Backup", p2.name)
        assertEquals("https://portal.example.com", p2.portalUrl)
        assertEquals("00:1A:79:AA:BB:CD", p2.macAddress)
        assertFalse(p2.autoConnect)

        // 3. Invalid MAC and blank URL -> 400
        val (codeBadMac, badMacBody, _) = request(
            "POST",
            "/profile",
            """{"portalUrl":"https://portal.example.com","macAddress":"bad-mac"}"""
        )
        assertEquals(400, codeBadMac)
        assertTrue(badMacBody.contains("\"ok\":false"))

        val (codeBlankUrl, blankUrlBody, _) = request(
            "POST",
            "/profile",
            """{"portalUrl":"  ","macAddress":"00:1A:79:AA:BB:CC"}"""
        )
        assertEquals(400, codeBlankUrl)
        assertTrue(blankUrlBody.contains("\"ok\":false"))
    }

    @Test
    fun pinSyncDiagnosticsNavAndSearchEndpointsWork() {
        var capturedQuery: String? = null
        var capturedType: String? = null
        var syncTriggered = false
        var diagTriggered = false
        var demoTriggered = false
        var navAction: String? = null
        var unhidden: Pair<String, String>? = null

        server.onSearchQuery = { q, type ->
            capturedQuery = q
            capturedType = type
            listOf(
                CompanionSearchItem(
                    itemType = "MOVIE",
                    itemId = "m1",
                    title = "The Matrix (Bob's Cut)",
                    subtitle = "1999",
                    cmd = "/media/1.mpg",
                    isLive = false,
                    isPinned = false
                )
            )
        }
        server.onTogglePin = { cmd -> cmd.entityId == "m1" }
        server.onTriggerSync = { syncTriggered = true }
        server.onTriggerDiagnostics = { diagTriggered = true }
        server.onSwitchToDemo = { demoTriggered = true }
        server.onRemoteNav = { navAction = it }
        server.onUnhideCategory = { type, id -> unhidden = type to id }

        val (searchCode, searchBody, _) = request("GET", "/api/search?q=matrix&type=MOVIE&mirror=0")
        assertEquals(200, searchCode)
        assertEquals("matrix", capturedQuery)
        assertEquals("MOVIE", capturedType)
        assertTrue(searchBody.contains("The Matrix (Bob's Cut)"))

        // Malformed percent encoding must not crash or drop TCP connection
        val (badPctCode, _, _) = request("GET", "/api/search?q=100%&type=ALL&mirror=0")
        assertEquals(200, badPctCode)
        assertEquals("100%", capturedQuery)

        val (pinCode, pinBody, _) = request(
            "POST",
            "/api/pin",
            """{"entityType":"MOVIE","entityId":"m1","title":"The Matrix"}"""
        )
        assertEquals(200, pinCode)
        assertTrue(pinBody.contains("\"isPinned\":true"))

        val (syncCode, _, _) = request("POST", "/api/sync")
        assertEquals(200, syncCode)
        assertTrue(syncTriggered)

        val (diagCode, _, _) = request("POST", "/api/diagnostics")
        assertEquals(200, diagCode)
        assertTrue(diagTriggered)

        val (demoCode, _, _) = request("POST", "/api/demo")
        assertEquals(200, demoCode)
        assertTrue(demoTriggered)

        val (navCode, _, _) = request("POST", "/api/nav", """{"action":"sports"}""")
        assertEquals(200, navCode)
        assertEquals("SPORTS", navAction)

        val (unhideCode, _, _) = request("POST", "/api/unhide", """{"type":"LIVE","categoryId":"99"}""")
        assertEquals(200, unhideCode)
        assertEquals("LIVE" to "99", unhidden)

        // Verify normalization helpers directly
        assertEquals("00:1A:79:AA:BB:CC", LocalSetupServer.normalizeMacAddress("00-1a-79-aa-bb-cc"))
        assertEquals("http://portal.example.com", LocalSetupServer.normalizePortalUrl("portal.example.com"))
        assertTrue(LocalSetupServer.isValidMacAddress("001a79aabbcc"))
        assertFalse(LocalSetupServer.isValidMacAddress("00:1A:79:ZZ:00:01"))
        assertNotNull(unhidden)
    }
}
