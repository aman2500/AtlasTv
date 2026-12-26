package com.tvapp.data.companion

import android.content.Context
import android.net.ConnectivityManager
import com.tvapp.ui.player.PlaybackDiagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore

@Serializable
data class SubmittedProfilePayload(
    val name: String = "My IPTV",
    val portalUrl: String = "",
    val macAddress: String = "",
    val stbModel: String = "MAG424",
    val serialNumber: String = "",
    val deviceId: String = "",
    val deviceId2: String = "",
    val signature: String = "",
    val timezone: String = "America/Chicago",
    val autoConnect: Boolean = true
)

@Serializable
data class CompanionSearchItem(
    val itemType: String, // CHANNEL, MOVIE, SERIES, CATEGORY
    val itemId: String,
    val title: String,
    val subtitle: String = "",
    val cmd: String = "",
    val isLive: Boolean = false,
    val isPinned: Boolean = false
)

@Serializable
data class RemotePlayCommand(
    val itemType: String,
    val itemId: String,
    val title: String,
    val subtitle: String = "",
    val cmd: String = "",
    val isLive: Boolean = true
)

@Serializable
data class RemotePinCommand(
    val entityType: String,
    val entityId: String,
    val title: String,
    val subtitle: String = "",
    val cmd: String = ""
)

@Serializable
data class CompanionDiagnosticStep(
    val step: String,
    val success: Boolean,
    val detail: String,
    val durationMs: Long
)

@Serializable
data class CompanionHiddenCategory(
    val id: String,
    val type: String,
    val title: String
)

@Serializable
data class CompanionProfileDto(
    val id: Long,
    val name: String,
    val portalUrl: String,
    val macAddress: String,
    val stbModel: String,
    val serialNumber: String = "",
    val deviceId: String = "",
    val deviceId2: String = "",
    val signature: String = "",
    val timezone: String = "America/Chicago",
    val isDemo: Boolean = false,
    val lastSyncEpoch: Long = 0L,
    val resolvedEndpoint: String = ""
)

@Serializable
data class CompanionNowPlayingDto(
    val itemType: String,
    val itemId: String,
    val title: String,
    val subtitle: String = "",
    val isLive: Boolean = true
)

@Serializable
data class CompanionStatusResponse(
    val ok: Boolean = true,
    val tvUrl: String = "",
    val destination: String = "HOME",
    val profile: CompanionProfileDto? = null,
    val nowPlaying: CompanionNowPlayingDto? = null,
    val channelsCount: Int = 0,
    val liveCategoriesCount: Int = 0,
    val vodCategoriesCount: Int = 0,
    val moviesCount: Int = 0,
    val seriesCount: Int = 0,
    val pinsCount: Int = 0,
    val isSyncing: Boolean = false,
    val syncStatusMessage: String = "",
    val isRunningDiagnostics: Boolean = false,
    val diagnostics: List<CompanionDiagnosticStep> = emptyList(),
    val hiddenCategories: List<CompanionHiddenCategory> = emptyList(),
    val tmdbConfigured: Boolean = false,
    val tmdbUsingCustom: Boolean = false,
    val tmdbTokenHint: String = "Not configured"
)

@Serializable
data class RemoteTmdbTokenCommand(
    val token: String = ""
)

@Serializable
data class RemoteNavCommand(
    val action: String
)

@Serializable
data class RemoteUnhideCategoryCommand(
    val type: String,
    val categoryId: String
)

private data class ParsedHttpHeaders(
    val method: String,
    val path: String,
    val queryString: String,
    val contentType: String,
    val contentLength: Long,
    val expectContinue: Boolean
)

/**
 * Zero-install LAN Phone Companion PWA server (port 8765):
 * - Phone Search: type with your phone keyboard (or phone mic!) and mirror results live on TV.
 * - Phone Pinned: quick access to pinned channels, movies, and series.
 * - Phone Remote: jump directly to TV sections and stop playback.
 * - Phone Settings: loads current TV profile, edits StbEmu credentials, saves & connects immediately,
 *   runs portal diagnostics, refreshes catalog, manages hidden categories, or switches to Demo Mode.
 */
class LocalSetupServer(
    private val context: Context? = null,
    private val port: Int = 8765,
    private val updateDirOverride: File? = null
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val activeClients = Collections.synchronizedSet(mutableSetOf<Socket>())
    private val clientSemaphore = Semaphore(MAX_CONCURRENT_CLIENTS)

    private val _setupUrl = MutableStateFlow<String?>(null)
    val setupUrl: StateFlow<String?> = _setupUrl.asStateFlow()

    private val _submittedProfiles = MutableSharedFlow<SubmittedProfilePayload>(extraBufferCapacity = 4)
    val submittedProfiles: SharedFlow<SubmittedProfilePayload> = _submittedProfiles.asSharedFlow()

    private val _remoteSearchQueries = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val remoteSearchQueries: SharedFlow<String> = _remoteSearchQueries.asSharedFlow()

    private val _remotePlayCommands = MutableSharedFlow<RemotePlayCommand>(extraBufferCapacity = 4)
    val remotePlayCommands: SharedFlow<RemotePlayCommand> = _remotePlayCommands.asSharedFlow()

    private val _remotePinCommands = MutableSharedFlow<RemotePinCommand>(extraBufferCapacity = 4)
    val remotePinCommands: SharedFlow<RemotePinCommand> = _remotePinCommands.asSharedFlow()

    private val _apkUpdateRequests = MutableSharedFlow<File>(extraBufferCapacity = 2)
    val apkUpdateRequests: SharedFlow<File> = _apkUpdateRequests.asSharedFlow()

    @Volatile
    var onGetStatus: (suspend () -> CompanionStatusResponse)? = null

    @Volatile
    var onSearchQuery: (suspend (query: String, typeFilter: String) -> List<CompanionSearchItem>)? = null

    @Volatile
    var onGetPins: (suspend () -> List<CompanionSearchItem>)? = null

    @Volatile
    var onTogglePin: (suspend (RemotePinCommand) -> Boolean)? = null

    @Volatile
    var onTriggerSync: (() -> Unit)? = null

    @Volatile
    var onTriggerDiagnostics: (() -> Unit)? = null

    @Volatile
    var onUpdateTmdbToken: ((String) -> Unit)? = null

    @Volatile
    var onSwitchToDemo: (() -> Unit)? = null

    @Volatile
    var onUnhideCategory: (suspend (type: String, categoryId: String) -> Unit)? = null

    @Volatile
    var onRemoteNav: ((action: String) -> Unit)? = null

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

    companion object {
        private const val MAX_HEADER_BYTES = 16_384
        private const val MAX_BODY_BYTES = 65_536
        private const val MAX_APK_BYTES = 150L * 1024L * 1024L
        private const val MAX_CONCURRENT_CLIENTS = 16
        private val HEX_12_REGEX = Regex("^[0-9A-Fa-f]{12}$")
        private val MAC_COLON_REGEX = Regex("^[0-9A-F]{2}(:[0-9A-F]{2}){5}$")

        fun normalizeMacAddress(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val stripped = trimmed.replace(":", "").replace("-", "").replace(" ", "")
            return if (HEX_12_REGEX.matches(stripped)) {
                stripped.uppercase().chunked(2).joinToString(":")
            } else {
                trimmed.uppercase()
            }
        }

        fun isValidMacAddress(mac: String): Boolean {
            return MAC_COLON_REGEX.matches(normalizeMacAddress(mac))
        }

        fun normalizePortalUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val lower = trimmed.lowercase()
            return if (lower.startsWith("http://") || lower.startsWith("https://")) {
                trimmed
            } else {
                "http://$trimmed"
            }
        }
    }

    @Synchronized
    fun start(scope: CoroutineScope) {
        if (acceptJob?.isActive == true) return
        acceptJob = scope.launch(Dispatchers.IO) {
            var localSocket: ServerSocket? = null
            try {
                val initialIp = findLocalIpv4()
                localSocket = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress("0.0.0.0", port))
                }
                serverSocket = localSocket
                _setupUrl.value = initialIp?.let { "http://$it:$port/" }

                launch(Dispatchers.IO) {
                    while (isActive && !localSocket.isClosed) {
                        val ip = findLocalIpv4()
                        if (!ip.isNullOrBlank()) {
                            val candidate = "http://$ip:$port/"
                            if (_setupUrl.value != candidate) {
                                _setupUrl.value = candidate
                            }
                        }
                        delay(if (_setupUrl.value == null) 2_000L else 15_000L)
                    }
                }

                while (isActive && !localSocket.isClosed) {
                    val client = runCatching { localSocket.accept() }.getOrNull() ?: break
                    if (!clientSemaphore.tryAcquire()) {
                        runCatching { client.close() }
                        continue
                    }
                    activeClients.add(client)
                    launch(Dispatchers.IO) {
                        try {
                            client.soTimeout = 15_000
                            client.use {
                                handleClient(it, BufferedInputStream(it.getInputStream()), it.getOutputStream())
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                        } finally {
                            activeClients.remove(client)
                            clientSemaphore.release()
                        }
                    }
                }
            } catch (_: Exception) {
                if (serverSocket === localSocket) {
                    _setupUrl.value = null
                }
            } finally {
                runCatching { localSocket?.close() }
                if (serverSocket === localSocket) {
                    serverSocket = null
                    _setupUrl.value = null
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        val clientsSnapshot = synchronized(activeClients) {
            val copy = activeClients.toList()
            activeClients.clear()
            copy
        }
        clientsSnapshot.forEach { runCatching { it.close() } }
        _setupUrl.value = null
    }

    private suspend fun handleClient(client: Socket, input: InputStream, output: OutputStream) {
        val headers = readHttpHeaders(input) ?: return
        val method = headers.method
        val path = headers.path
        val queryString = headers.queryString
        val contentType = headers.contentType

        if (method == "POST" && path == "/api/update-apk") {
            handleApkUpload(client, headers, input, output)
            return
        }

        val body = readBodyString(input, headers.contentLength)

        if (method == "OPTIONS") {
            writeResponse(output, "204 No Content", "text/plain", "", noStore = true)
            return
        }

        when {
            method == "HEAD" && (path == "/" || path == "/setup") -> {
                writeResponse(output, "200 OK", "text/html; charset=utf-8", "")
            }

            method == "GET" && path == "/favicon.ico" -> {
                writeResponse(output, "204 No Content", "image/x-icon", "")
            }

            method == "GET" && path == "/" -> {
                writeResponse(
                    output,
                    "200 OK",
                    "text/html; charset=utf-8",
                    companionPwaHtml(initialTab = "search"),
                    noStore = true
                )
            }

            method == "GET" && path == "/setup" -> {
                writeResponse(
                    output,
                    "200 OK",
                    "text/html; charset=utf-8",
                    companionPwaHtml(initialTab = "setup"),
                    noStore = true
                )
            }

            method == "GET" && path == "/manifest.json" -> {
                val manifest = """{"name":"AtlasTV Companion","short_name":"AtlasTV","start_url":"/","display":"standalone","background_color":"#0B0F17","theme_color":"#0B0F17"}"""
                writeResponse(output, "200 OK", "application/manifest+json; charset=utf-8", manifest)
            }

            method == "GET" && path == "/api/info" -> {
                val url = _setupUrl.value.orEmpty()
                val escaped = jsonEscape(url)
                writeResponse(
                    output,
                    "200 OK",
                    "application/json; charset=utf-8",
                    """{"ok":true,"url":"$escaped","port":$port}""",
                    noStore = true
                )
            }

            method == "GET" && path == "/api/status" -> {
                val status = runCatching {
                    onGetStatus?.invoke()
                }.getOrNull() ?: CompanionStatusResponse(tvUrl = _setupUrl.value.orEmpty())
                val payload = json.encodeToString(CompanionStatusResponse.serializer(), status)
                writeResponse(output, "200 OK", "application/json; charset=utf-8", payload, noStore = true)
            }

            method == "GET" && path == "/api/player-logs" -> {
                val lines = PlaybackDiagnostics.recentLogs(120).joinToString("\n")
                writeResponse(output, "200 OK", "text/plain; charset=utf-8", lines, noStore = true)
            }

            method == "GET" && path == "/api/search" -> {
                val q = parseQueryParam(queryString, "q")
                val typeFilter = parseQueryParam(queryString, "type").uppercase().ifBlank { "ALL" }
                val mirror = parseQueryParam(queryString, "mirror")
                // Run phone search FIRST so Room cache & portal dedup cache are warm before TV mirrors
                val items = try {
                    onSearchQuery?.invoke(q, typeFilter).orEmpty()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    emptyList()
                }
                if (mirror != "0") {
                    _remoteSearchQueries.tryEmit(q)
                }
                val payload = json.encodeToString(items)
                writeResponse(output, "200 OK", "application/json; charset=utf-8", payload, noStore = true)
            }

            method == "GET" && path == "/api/pins" -> {
                val items = runCatching { onGetPins?.invoke().orEmpty() }.getOrDefault(emptyList())
                val payload = json.encodeToString(items)
                writeResponse(output, "200 OK", "application/json; charset=utf-8", payload, noStore = true)
            }

            method == "POST" && path == "/api/play" -> {
                val cmd = runCatching { json.decodeFromString(RemotePlayCommand.serializer(), body) }.getOrNull()
                if (cmd == null || cmd.title.isBlank()) {
                    writeResponse(output, "400 Bad Request", "application/json; charset=utf-8", """{"ok":false,"error":"Missing title."}""", noStore = true)
                } else {
                    _remotePlayCommands.tryEmit(cmd)
                    writeResponse(output, "200 OK", "application/json; charset=utf-8", """{"ok":true}""", noStore = true)
                }
            }

            method == "POST" && path == "/api/pin" -> {
                val cmd = runCatching { json.decodeFromString(RemotePinCommand.serializer(), body) }.getOrNull()
                if (cmd == null || cmd.entityId.isBlank()) {
                    writeResponse(output, "400 Bad Request", "application/json; charset=utf-8", """{"ok":false,"error":"Missing entityId."}""", noStore = true)
                } else {
                    val toggleHandler = onTogglePin
                    if (toggleHandler != null) {
                        val result = runCatching { toggleHandler.invoke(cmd) }
                        if (result.isSuccess) {
                            val nowPinned = result.getOrDefault(false)
                            writeResponse(output, "200 OK", "application/json; charset=utf-8", """{"ok":true,"isPinned":$nowPinned}""", noStore = true)
                        } else {
                            val msg = jsonEscape(result.exceptionOrNull()?.message ?: "Failed to update pin.")
                            writeResponse(output, "500 Internal Server Error", "application/json; charset=utf-8", """{"ok":false,"error":"$msg"}""", noStore = true)
                        }
                    } else {
                        _remotePinCommands.tryEmit(cmd)
                        writeResponse(output, "200 OK", "application/json; charset=utf-8", """{"ok":true}""", noStore = true)
                    }
                }
            }

            method == "POST" && path == "/profile" -> {
                val payload = parseProfilePayload(body, contentType)
                when {
                    payload.portalUrl.isBlank() -> {
                        writeResponse(
                            output,
                            "400 Bad Request",
                            "application/json; charset=utf-8",
                            """{"ok":false,"error":"Portal URL is required."}""",
                            noStore = true
                        )
                    }
                    payload.macAddress.isBlank() || !isValidMacAddress(payload.macAddress) -> {
                        writeResponse(
                            output,
                            "400 Bad Request",
                            "application/json; charset=utf-8",
                            """{"ok":false,"error":"Enter a valid 12-hex MAC address (e.g. 00:1A:79:XX:XX:XX)."}""",
                            noStore = true
                        )
                    }
                    else -> {
                        _submittedProfiles.tryEmit(payload)
                        val msg = if (payload.autoConnect) {
                            "Saving and connecting on your TV..."
                        } else {
                            "Sent to your TV Settings screen. Review and press Save & Connect on TV."
                        }
                        writeResponse(
                            output,
                            "200 OK",
                            "application/json; charset=utf-8",
                            """{"ok":true,"autoConnect":${payload.autoConnect},"message":"$msg"}""",
                            noStore = true
                        )
                    }
                }
            }

            method == "POST" && path == "/api/sync" -> {
                onTriggerSync?.invoke()
                writeResponse(
                    output,
                    "200 OK",
                    "application/json; charset=utf-8",
                    """{"ok":true,"message":"Refreshing catalog on TV..."}""",
                    noStore = true
                )
            }

            method == "POST" && path == "/api/diagnostics" -> {
                onTriggerDiagnostics?.invoke()
                writeResponse(
                    output,
                    "200 OK",
                    "application/json; charset=utf-8",
                    """{"ok":true,"message":"Running portal diagnostics on TV..."}""",
                    noStore = true
                )
            }

            method == "POST" && path == "/api/demo" -> {
                onSwitchToDemo?.invoke()
                writeResponse(
                    output,
                    "200 OK",
                    "application/json; charset=utf-8",
                    """{"ok":true,"message":"Switched TV to Demo Mode."}""",
                    noStore = true
                )
            }

            method == "POST" && path == "/api/tmdb" -> {
                val cmd = runCatching { json.decodeFromString(RemoteTmdbTokenCommand.serializer(), body) }.getOrNull()
                if (cmd == null) {
                    writeResponse(
                        output,
                        "400 Bad Request",
                        "application/json; charset=utf-8",
                        """{"ok":false,"error":"Invalid TMDB payload."}""",
                        noStore = true
                    )
                } else {
                    onUpdateTmdbToken?.invoke(cmd.token.trim())
                    val msg = if (cmd.token.isBlank()) "Reverted to built-in TMDB token." else "Saved custom TMDB token on TV."
                    writeResponse(
                        output,
                        "200 OK",
                        "application/json; charset=utf-8",
                        """{"ok":true,"message":"$msg"}""",
                        noStore = true
                    )
                }
            }

            method == "POST" && path == "/api/nav" -> {
                val cmd = runCatching { json.decodeFromString(RemoteNavCommand.serializer(), body) }.getOrNull()
                if (cmd == null || cmd.action.isBlank()) {
                    writeResponse(
                        output,
                        "400 Bad Request",
                        "application/json; charset=utf-8",
                        """{"ok":false,"error":"Missing action."}""",
                        noStore = true
                    )
                } else {
                    onRemoteNav?.invoke(cmd.action.trim().uppercase())
                    writeResponse(
                        output,
                        "200 OK",
                        "application/json; charset=utf-8",
                        """{"ok":true}""",
                        noStore = true
                    )
                }
            }

            method == "POST" && path == "/api/unhide" -> {
                val cmd = runCatching { json.decodeFromString(RemoteUnhideCategoryCommand.serializer(), body) }.getOrNull()
                if (cmd == null || cmd.categoryId.isBlank() || cmd.type.isBlank()) {
                    writeResponse(
                        output,
                        "400 Bad Request",
                        "application/json; charset=utf-8",
                        """{"ok":false,"error":"Missing category type or id."}""",
                        noStore = true
                    )
                } else {
                    runCatching { onUnhideCategory?.invoke(cmd.type, cmd.categoryId) }
                    writeResponse(
                        output,
                        "200 OK",
                        "application/json; charset=utf-8",
                        """{"ok":true}""",
                        noStore = true
                    )
                }
            }

            else -> writeResponse(output, "404 Not Found", "text/plain; charset=utf-8", "Not Found", noStore = true)
        }
    }

    private fun handleApkUpload(
        client: Socket,
        headers: ParsedHttpHeaders,
        input: InputStream,
        output: OutputStream
    ) {
        runCatching { client.soTimeout = 120_000 }
        val contentLength = headers.contentLength
        if (contentLength <= 4L) {
            writeResponse(
                output,
                "400 Bad Request",
                "application/json; charset=utf-8",
                """{"ok":false,"error":"Missing or empty APK upload."}""",
                noStore = true
            )
            return
        }
        if (contentLength > MAX_APK_BYTES) {
            writeResponse(
                output,
                "413 Payload Too Large",
                "application/json; charset=utf-8",
                """{"ok":false,"error":"APK exceeds 150 MB limit."}""",
                noStore = true
            )
            return
        }
        if (headers.expectContinue) {
            runCatching {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                output.flush()
            }
        }
        val targetDir = context?.cacheDir ?: updateDirOverride ?: File(System.getProperty("java.io.tmpdir") ?: ".")
        if (!targetDir.exists()) targetDir.mkdirs()
        val tmpFile = File(targetDir, "pending_update.apk.tmp")
        val destFile = File(targetDir, "pending_update.apk")
        var readTotal = 0L
        val magic = ByteArray(2)
        var magicRead = 0
        try {
            FileOutputStream(tmpFile).use { fos ->
                val buf = ByteArray(32 * 1024)
                while (readTotal < contentLength) {
                    val toRead = minOf(buf.size.toLong(), contentLength - readTotal).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) break
                    if (magicRead < 2) {
                        val copyCount = minOf(2 - magicRead, n)
                        System.arraycopy(buf, 0, magic, magicRead, copyCount)
                        magicRead += copyCount
                    }
                    fos.write(buf, 0, n)
                    readTotal += n
                }
                fos.flush()
            }
        } catch (ex: Exception) {
            runCatching { tmpFile.delete() }
            writeResponse(
                output,
                "400 Bad Request",
                "application/json; charset=utf-8",
                """{"ok":false,"error":"Failed saving APK: ${jsonEscape(ex.message ?: "I/O error")}"}""",
                noStore = true
            )
            return
        }

        val isZipMagic = magicRead == 2 && magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte()
        if (readTotal != contentLength || !isZipMagic) {
            runCatching { tmpFile.delete() }
            val errMsg = if (!isZipMagic) {
                "Uploaded file is not a valid APK (missing ZIP/PK header)."
            } else {
                "Incomplete upload ($readTotal of $contentLength bytes)."
            }
            writeResponse(
                output,
                "400 Bad Request",
                "application/json; charset=utf-8",
                """{"ok":false,"error":"${jsonEscape(errMsg)}"}""",
                noStore = true
            )
            return
        }

        if (destFile.exists()) destFile.delete()
        if (!tmpFile.renameTo(destFile)) {
            tmpFile.copyTo(destFile, overwrite = true)
            tmpFile.delete()
        }
        _apkUpdateRequests.tryEmit(destFile)
        writeResponse(
            output,
            "200 OK",
            "application/json; charset=utf-8",
            """{"ok":true,"bytes":$readTotal,"message":"APK uploaded — confirm install on TV."}""",
            noStore = true
        )
    }

    private fun readHttpHeaders(input: InputStream): ParsedHttpHeaders? {
        val headerOut = ByteArrayOutputStream()
        var matchedState = 0
        while (headerOut.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) {
                if (headerOut.size() == 0) return null
                break
            }
            headerOut.write(b)
            matchedState = when {
                b == '\r'.code && matchedState == 0 -> 1
                b == '\n'.code && matchedState == 1 -> 2
                b == '\r'.code && matchedState == 2 -> 3
                b == '\n'.code && matchedState == 3 -> 4
                b == '\n'.code && matchedState == 0 -> 2
                b == '\n'.code && matchedState == 2 -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (matchedState == 4) break
        }
        val headerText = headerOut.toString(StandardCharsets.UTF_8.name())
        val lines = headerText.split(Regex("\\r?\\n"))
        val requestLine = lines.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val parts = requestLine.split(" ")
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val rawPath = parts[1]
        val path = rawPath.substringBefore('?')
        val queryString = rawPath.substringAfter('?', "")

        var contentLength = 0L
        var contentType = ""
        var expectContinue = false
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isEmpty()) break
            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = line.substringAfter(':').trim().toLongOrNull() ?: 0L
            } else if (line.startsWith("Content-Type:", ignoreCase = true)) {
                contentType = line.substringAfter(':').trim().lowercase()
            } else if (line.startsWith("Expect:", ignoreCase = true) &&
                line.substringAfter(':').trim().equals("100-continue", ignoreCase = true)
            ) {
                expectContinue = true
            }
        }

        return ParsedHttpHeaders(
            method = method,
            path = path,
            queryString = queryString,
            contentType = contentType,
            contentLength = contentLength,
            expectContinue = expectContinue
        )
    }

    private fun readBodyString(input: InputStream, contentLength: Long): String {
        if (contentLength <= 0L) return ""
        val target = contentLength.coerceAtMost(MAX_BODY_BYTES.toLong()).toInt()
        val bodyBytes = ByteArray(target)
        var readTotal = 0
        while (readTotal < target) {
            val n = input.read(bodyBytes, readTotal, target - readTotal)
            if (n <= 0) break
            readTotal += n
        }
        return String(bodyBytes, 0, readTotal, StandardCharsets.UTF_8)
    }

    private fun safeUrlDecode(raw: String): String =
        runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8.name()) }.getOrDefault(raw)

    private fun parseQueryParam(queryString: String, key: String): String {
        if (queryString.isBlank()) return ""
        return queryString.split("&").firstNotNullOfOrNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else {
                val k = safeUrlDecode(pair.substring(0, idx))
                if (k == key) safeUrlDecode(pair.substring(idx + 1)) else null
            }
        }.orEmpty()
    }

    private fun parseProfilePayload(body: String, contentType: String): SubmittedProfilePayload {
        val rawPayload = if (contentType.contains("application/json") || body.trimStart().startsWith("{")) {
            runCatching { json.decodeFromString(SubmittedProfilePayload.serializer(), body) }
                .getOrDefault(SubmittedProfilePayload())
        } else {
            val fields = body.split("&").mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) return@mapNotNull null
                val k = safeUrlDecode(pair.substring(0, idx))
                val v = safeUrlDecode(pair.substring(idx + 1))
                k to v
            }.toMap()
            val autoConnectRaw = fields["autoConnect"]?.trim()?.lowercase()
            val autoConnect = autoConnectRaw != "false" && autoConnectRaw != "0" && autoConnectRaw != "off"
            SubmittedProfilePayload(
                name = fields["name"].orEmpty(),
                portalUrl = fields["portalUrl"].orEmpty(),
                macAddress = fields["macAddress"].orEmpty(),
                stbModel = fields["stbModel"].orEmpty(),
                serialNumber = fields["serialNumber"].orEmpty(),
                deviceId = fields["deviceId"].orEmpty(),
                deviceId2 = fields["deviceId2"].orEmpty(),
                signature = fields["signature"].orEmpty(),
                timezone = fields["timezone"].orEmpty(),
                autoConnect = autoConnect
            )
        }
        return rawPayload.copy(
            name = rawPayload.name.trim().ifBlank { "My IPTV" },
            portalUrl = normalizePortalUrl(rawPayload.portalUrl),
            macAddress = normalizeMacAddress(rawPayload.macAddress),
            stbModel = rawPayload.stbModel.trim().ifBlank { "MAG424" },
            serialNumber = rawPayload.serialNumber.trim(),
            deviceId = rawPayload.deviceId.trim(),
            deviceId2 = rawPayload.deviceId2.trim(),
            signature = rawPayload.signature.trim(),
            timezone = rawPayload.timezone.trim().ifBlank { "America/Chicago" }
        )
    }

    private fun jsonEscape(value: String): String =
        value.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")

    private fun writeResponse(
        output: OutputStream,
        status: String,
        contentType: String,
        body: String,
        noStore: Boolean = false
    ) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            if (noStore) {
                append("Cache-Control: no-store, no-cache, must-revalidate\r\n")
                append("Pragma: no-cache\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Access-Control-Allow-Methods: GET, POST, OPTIONS, HEAD\r\n")
                append("Access-Control-Allow-Headers: Content-Type\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.UTF_8))
        output.write(bytes)
        output.flush()
    }

    private fun findLocalIpv4(): String? {
        // 1. Android ConnectivityManager (works reliably on Android 11+ / Google TV)
        runCatching {
            val cm = context?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val networks = buildList {
                    cm.activeNetwork?.let { add(it) }
                    @Suppress("DEPRECATION")
                    runCatching { cm.allNetworks }.getOrNull()?.forEach { net ->
                        if (net !in this) add(net)
                    }
                }
                val candidates = mutableListOf<Inet4Address>()
                for (net in networks) {
                    val props = runCatching { cm.getLinkProperties(net) }.getOrNull() ?: continue
                    for (la in props.linkAddresses) {
                        val addr = la.address
                        if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                            candidates.add(addr)
                        }
                    }
                }
                val best = candidates.firstOrNull { it.isSiteLocalAddress } ?: candidates.firstOrNull()
                if (best != null && !best.hostAddress.isNullOrBlank()) {
                    return best.hostAddress
                }
            }
        }

        // 2. UDP outbound route lookup (doesn't send packets, resolves active LAN interface IP)
        runCatching {
            DatagramSocket().use { socket ->
                socket.connect(InetAddress.getByName("8.8.8.8"), 53)
                val addr = socket.localAddress
                if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                    val host = addr.hostAddress
                    if (!host.isNullOrBlank() && host != "0.0.0.0") {
                        return host
                    }
                }
            }
        }

        // 3. NetworkInterface fallback
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .sortedByDescending { ni ->
                    val name = ni.name.lowercase()
                    when {
                        name.startsWith("wlan") || name.startsWith("eth") -> 2
                        name.startsWith("ap") || name.startsWith("en") -> 1
                        else -> 0
                    }
                }
            val found = mutableListOf<Inet4Address>()
            for (ni in interfaces) {
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        found.add(addr)
                    }
                }
            }
            (found.firstOrNull { it.isSiteLocalAddress } ?: found.firstOrNull())?.hostAddress
        }.getOrNull()
    }

    internal fun companionPwaHtml(initialTab: String = "search"): String {
        val safeTab = when (initialTab) {
            "setup", "pins", "remote", "search" -> initialTab
            else -> "search"
        }
        return """
        <!DOCTYPE html>
        <html lang="en">
        <head>
          <meta charset="utf-8"/>
          <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,viewport-fit=cover"/>
          <meta name="theme-color" content="#0B0F17"/>
          <meta name="apple-mobile-web-app-capable" content="yes"/>
          <meta name="apple-mobile-web-app-status-bar-style" content="black-translucent"/>
          <link rel="manifest" href="/manifest.json"/>
          <title>AtlasTV Companion</title>
          <style>
            :root{
              --bg:#0B0F17;--surface:#131A26;--surface2:#192232;--border:#253247;--border2:#334155;
              --text:#F8FAFC;--muted:#94A3B8;--dim:#64748B;
              --accent:#38BDF8;--accent-ink:#07131D;--green:#22C55E;--red:#EF4444;--amber:#F59E0B;
            }
            *{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
            body{margin:0;padding:12px 12px calc(76px + env(safe-area-inset-bottom));background:var(--bg);color:var(--text);font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;font-size:14px;line-height:1.4}
            .wrap{max-width:520px;margin:0 auto}
            .topbar{display:flex;justify-content:space-between;align-items:center;gap:10px;margin-bottom:10px}
            .brand{font-size:17px;font-weight:700;letter-spacing:-.2px;color:var(--text)}
            .brand span{color:var(--accent)}
            .conn{display:flex;align-items:center;gap:6px;font-size:12px;color:var(--muted)}
            .dot{width:8px;height:8px;border-radius:50%;background:var(--dim);flex-shrink:0}
            .dot.ok{background:var(--green);box-shadow:0 0 8px rgba(34,197,94,.65)}
            .dot.busy{background:var(--amber);animation:pulse 1s infinite}
            .dot.err{background:var(--red)}
            @keyframes pulse{0%,100%{opacity:1}50%{opacity:.35}}
            .badge{display:inline-flex;align-items:center;gap:4px;font-size:11px;font-weight:700;padding:3px 8px;border-radius:999px;background:var(--surface2);border:1px solid var(--border);color:var(--muted);white-space:nowrap}
            .badge.live{color:#86EFAC;border-color:#166534;background:rgba(22,101,52,.25)}
            .badge.demo{color:#FCD34D;border-color:#854D0E;background:rgba(133,77,14,.25)}
            .badge.accent{color:var(--accent);border-color:#0369A1;background:rgba(56,189,248,.12)}
            .nowplaying{display:flex;align-items:center;justify-content:space-between;gap:10px;padding:10px 12px;margin-bottom:10px;border-radius:12px;background:linear-gradient(135deg,#132238,#131A26);border:1px solid #1E3A5F}
            .np-info{min-width:0;flex:1}
            .np-title{font-weight:700;font-size:13px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
            .np-sub{font-size:11px;color:var(--muted);overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
            .tabs{display:grid;grid-template-columns:repeat(4,1fr);gap:6px;margin-bottom:12px;position:sticky;top:0;z-index:10;background:var(--bg);padding:4px 0}
            .tab{background:var(--surface);border:1px solid var(--border);color:var(--muted);padding:10px 6px;border-radius:10px;font-weight:700;font-size:13px;min-height:42px;cursor:pointer}
            .tab.active{background:var(--accent);border-color:var(--accent);color:var(--accent-ink)}
            .card{background:var(--surface);border:1px solid var(--border);border-radius:14px;padding:14px;margin-bottom:12px}
            .card-title{font-size:14px;font-weight:700;margin:0 0 8px;display:flex;align-items:center;justify-content:space-between;gap:8px}
            .row{display:flex;align-items:center;justify-content:space-between;gap:8px;padding:10px 0;border-bottom:1px solid #1E293B}
            .row:last-child{border-bottom:none}
            .item-main{min-width:0;flex:1}
            .item-title{font-weight:600;font-size:14px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
            .item-sub{font-size:12px;color:var(--muted);overflow:hidden;text-overflow:ellipsis;white-space:nowrap;margin-top:2px}
            .btn,.btn-ghost,.btn-danger{display:inline-flex;align-items:center;justify-content:center;gap:6px;border-radius:9px;padding:9px 12px;font-weight:700;font-size:12px;min-height:40px;cursor:pointer;white-space:nowrap;border:1px solid transparent}
            .btn{background:var(--accent);color:var(--accent-ink)}
            .btn:disabled,.btn-ghost:disabled,.btn-danger:disabled{opacity:.5;cursor:not-allowed}
            .btn-ghost{background:var(--surface2);color:var(--text);border-color:var(--border2)}
            .btn-ghost.pinned{background:rgba(56,189,248,.16);color:var(--accent);border-color:var(--accent)}
            .btn-danger{background:rgba(239,68,68,.16);color:#FCA5A5;border-color:rgba(239,68,68,.45)}
            .btn-block{width:100%;min-height:46px;font-size:14px}
            .btn-row{display:grid;grid-template-columns:1fr 1fr;gap:8px;margin-top:10px}
            .btn-row-3{display:grid;grid-template-columns:1fr 1fr 1fr;gap:8px;margin-top:10px}
            label{display:block;font-size:12px;font-weight:600;color:#CBD5E1;margin:10px 0 4px}
            input,select{width:100%;background:var(--bg);color:var(--text);border:1px solid var(--border2);border-radius:10px;padding:11px 12px;font-size:15px;min-height:44px}
            input:focus,select:focus{outline:none;border-color:var(--accent);box-shadow:0 0 0 2px rgba(56,189,248,.18)}
            .input-group{display:flex;gap:6px;align-items:center}
            .input-group input{flex:1}
            .grid2{display:grid;grid-template-columns:1fr 1fr;gap:10px}
            .chips{display:flex;gap:6px;flex-wrap:wrap;margin:10px 0 6px;align-items:center}
            .chip{background:var(--surface2);border:1px solid var(--border);color:var(--muted);padding:7px 12px;border-radius:999px;font-size:12px;font-weight:600;cursor:pointer;min-height:34px}
            .chip.active{background:rgba(56,189,248,.18);border-color:var(--accent);color:var(--accent)}
            .stats{display:grid;grid-template-columns:repeat(4,1fr);gap:6px;margin-top:10px}
            .stat{background:var(--bg);border:1px solid var(--border);border-radius:10px;padding:8px 6px;text-align:center}
            .stat b{display:block;font-size:15px;color:var(--text)}
            .stat span{font-size:10px;color:var(--muted);text-transform:uppercase;letter-spacing:.4px}
            .status-banner{margin-top:10px;padding:9px 11px;border-radius:10px;background:var(--bg);border:1px solid var(--border);font-size:12px;color:var(--muted);display:flex;align-items:center;gap:8px}
            .status-banner.ok{border-color:rgba(34,197,94,.45);color:#86EFAC}
            .status-banner.err{border-color:rgba(239,68,68,.5);color:#FCA5A5}
            .status-banner.busy{border-color:rgba(245,158,11,.5);color:#FCD34D}
            .checkline{display:flex;align-items:center;gap:10px;margin:12px 0 2px;font-size:13px;color:var(--text);cursor:pointer}
            .checkline input[type="checkbox"]{width:20px;height:20px;min-height:20px;margin:0;accent-color:var(--accent)}
            details{margin-top:12px;background:var(--bg);border:1px solid var(--border);border-radius:10px;padding:8px 12px}
            summary{cursor:pointer;font-size:12px;font-weight:700;color:var(--accent);padding:4px 0;list-style:none}
            summary::-webkit-details-marker{display:none}
            .diag-row{display:flex;align-items:flex-start;gap:8px;padding:8px 0;border-bottom:1px solid #1E293B;font-size:12px}
            .diag-row:last-child{border-bottom:none}
            .diag-icon{font-weight:900;flex-shrink:0;width:16px}
            .diag-icon.ok{color:var(--green)}
            .diag-icon.err{color:var(--red)}
            .remote-grid{display:grid;grid-template-columns:1fr 1fr;gap:8px}
            .remote-btn{background:var(--surface2);border:1px solid var(--border2);color:var(--text);border-radius:12px;padding:14px 10px;font-size:14px;font-weight:700;min-height:52px;cursor:pointer}
            .remote-btn.active{border-color:var(--accent);background:rgba(56,189,248,.16);color:var(--accent)}
            .spinner{width:14px;height:14px;border:2px solid rgba(255,255,255,.25);border-top-color:var(--accent);border-radius:50%;animation:spin .7s linear infinite;flex-shrink:0}
            @keyframes spin{to{transform:rotate(360deg)}}
            .muted{font-size:12px;color:var(--muted)}
            .mono{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:12px;word-break:break-all}
            .hidden{display:none!important}
            .toast{position:fixed;left:50%;bottom:calc(16px + env(safe-area-inset-bottom));transform:translateX(-50%) translateY(20px);background:#1E293B;color:var(--text);border:1px solid var(--accent);padding:10px 16px;border-radius:999px;font-size:13px;font-weight:600;box-shadow:0 8px 24px rgba(0,0,0,.5);opacity:0;pointer-events:none;transition:opacity .18s,transform .18s;max-width:calc(100vw - 24px);text-align:center;z-index:50}
            .toast.show{opacity:1;transform:translateX(-50%) translateY(0)}
            .toast.err{border-color:var(--red);background:#2B1418;color:#FCA5A5}
          </style>
        </head>
        <body>
          <div class="wrap">
            <div class="topbar">
              <div>
                <div class="brand">AtlasTV <span>Companion</span></div>
                <div class="conn"><span id="connDot" class="dot"></span><span id="connText">Connecting to TV...</span></div>
              </div>
              <span id="profilePill" class="badge">Loading...</span>
            </div>

            <div id="nowPlayingBar" class="nowplaying hidden">
              <div class="np-info">
                <div id="npBadge" class="muted" style="font-size:10px;font-weight:700;color:#86EFAC;text-transform:uppercase">Now Playing</div>
                <div id="npTitle" class="np-title"></div>
                <div id="npSub" class="np-sub"></div>
              </div>
              <button class="btn-danger" type="button" onclick="sendNav('STOP_PLAYBACK')">Stop</button>
            </div>

            <div class="tabs">
              <button id="tabbtn-search" class="tab" type="button" onclick="showTab('search')">Search</button>
              <button id="tabbtn-pins" class="tab" type="button" onclick="showTab('pins')">Pinned</button>
              <button id="tabbtn-remote" class="tab" type="button" onclick="showTab('remote')">Remote</button>
              <button id="tabbtn-setup" class="tab" type="button" onclick="showTab('setup')">Settings</button>
            </div>

            <!-- SEARCH TAB -->
            <div id="tab-search" class="card hidden">
              <div class="input-group">
                <input id="q" type="search" placeholder="Search channels, sports, movies..." autocomplete="off"/>
                <button class="btn" type="button" onclick="triggerSearchNow()">Search</button>
                <button class="btn-ghost" type="button" onclick="clearSearch()" title="Clear">Clear</button>
              </div>
              <div class="chips">
                <button class="chip active" type="button" data-type="ALL" onclick="setSearchType('ALL',this)">All</button>
                <button class="chip" type="button" data-type="CHANNEL" onclick="setSearchType('CHANNEL',this)">Live</button>
                <button class="chip" type="button" data-type="MOVIE" onclick="setSearchType('MOVIE',this)">Movies</button>
                <button class="chip" type="button" data-type="SERIES" onclick="setSearchType('SERIES',this)">Series</button>
                <button id="mirrorBtn" class="chip active" type="button" style="margin-left:auto" onclick="toggleMirror()">Mirror TV: ON</button>
              </div>
              <div id="searchStatus" class="muted" style="margin:4px 0 6px">Type on your phone keyboard or use your phone mic.</div>
              <div id="results"></div>
            </div>

            <!-- PINNED TAB -->
            <div id="tab-pins" class="card hidden">
              <div class="card-title">
                <span>Pinned Items <span id="pinsCount" class="badge">0</span></span>
                <button class="btn-ghost" type="button" onclick="loadPins()">Refresh</button>
              </div>
              <div id="pinsList"></div>
            </div>

            <!-- REMOTE TAB -->
            <div id="tab-remote" class="hidden">
              <div class="card">
                <div class="card-title">Jump to TV Section</div>
                <div class="remote-grid">
                  <button class="remote-btn" type="button" data-nav="HOME" onclick="sendNav('HOME')">Home</button>
                  <button class="remote-btn" type="button" data-nav="SEARCH" onclick="sendNav('SEARCH')">Search</button>
                  <button class="remote-btn" type="button" data-nav="SPORTS" onclick="sendNav('SPORTS')">Sports</button>
                  <button class="remote-btn" type="button" data-nav="LIVE" onclick="sendNav('LIVE')">Live TV</button>
                  <button class="remote-btn" type="button" data-nav="MOVIES" onclick="sendNav('MOVIES')">Movies</button>
                  <button class="remote-btn" type="button" data-nav="SERIES" onclick="sendNav('SERIES')">Series</button>
                  <button class="remote-btn" type="button" data-nav="SETTINGS" onclick="sendNav('SETTINGS')">Settings</button>
                  <button class="btn-danger" type="button" style="min-height:52px;font-size:14px" onclick="sendNav('STOP_PLAYBACK')">Stop Player</button>
                </div>
              </div>
              <div class="card">
                <div class="card-title">TV Catalog Overview</div>
                <div class="stats">
                  <div class="stat"><b id="rChCount">0</b><span>Channels</span></div>
                  <div class="stat"><b id="rLiveGroups">0</b><span>Live Grps</span></div>
                  <div class="stat"><b id="rVodGroups">0</b><span>VOD Grps</span></div>
                  <div class="stat"><b id="rPins">0</b><span>Pins</span></div>
                </div>
              </div>
            </div>

            <!-- SETTINGS TAB -->
            <div id="tab-setup" class="hidden">
              <div class="card">
                <div class="card-title">
                  <span>Active TV Profile</span>
                  <span id="summaryMode" class="badge">Loading...</span>
                </div>
                <div id="summaryName" style="font-size:15px;font-weight:700">--</div>
                <div id="summaryUrl" class="mono muted" style="margin-top:2px">--</div>
                <div id="summaryMac" class="mono muted">--</div>
                <div class="stats">
                  <div class="stat"><b id="sChCount">0</b><span>Channels</span></div>
                  <div class="stat"><b id="sLiveGroups">0</b><span>Live Grps</span></div>
                  <div class="stat"><b id="sVodGroups">0</b><span>VOD Grps</span></div>
                  <div class="stat"><b id="sPins">0</b><span>Pins</span></div>
                </div>
                <div id="syncBanner" class="status-banner hidden">
                  <span id="syncSpinner" class="spinner hidden"></span>
                  <span id="syncBannerText"></span>
                </div>
              </div>

              <div class="card">
                <div class="card-title">
                  <span>Portal &amp; StbEmu Settings</span>
                  <button class="btn-ghost" type="button" onclick="reloadFormFromTv()">Reload from TV</button>
                </div>
                <form id="setupForm">
                  <label for="fName">Profile Name</label>
                  <input id="fName" name="name" placeholder="My IPTV" autocomplete="off" required/>

                  <label for="fPortal">Portal URL *</label>
                  <input id="fPortal" name="portalUrl" type="url" placeholder="http://portal.example.com/c/" autocomplete="off" required/>

                  <label for="fMac">Emulated MAC Address *</label>
                  <input id="fMac" name="macAddress" placeholder="00:1A:79:XX:XX:XX" autocomplete="off" spellcheck="false" required/>

                  <div class="grid2">
                    <div>
                      <label for="fModel">STB Model</label>
                      <select id="fModel" name="stbModel">
                        <option value="MAG424">MAG424</option>
                        <option value="MAG254">MAG254</option>
                        <option value="MAG250">MAG250</option>
                        <option value="MAG256">MAG256</option>
                        <option value="MAG322">MAG322</option>
                        <option value="MAG524">MAG524</option>
                      </select>
                    </div>
                    <div>
                      <label for="fTz">Timezone</label>
                      <select id="fTz" name="timezone">
                        <option value="America/Chicago">America/Chicago</option>
                        <option value="America/New_York">America/New_York</option>
                        <option value="America/Denver">America/Denver</option>
                        <option value="America/Los_Angeles">America/Los_Angeles</option>
                        <option value="America/Toronto">America/Toronto</option>
                        <option value="Europe/London">Europe/London</option>
                        <option value="Asia/Kolkata">Asia/Kolkata</option>
                        <option value="UTC">UTC</option>
                      </select>
                    </div>
                  </div>

                  <details id="advDetails">
                    <summary>&#9656; Advanced StbEmu Fields (SN, Device IDs, Signature)</summary>
                    <label for="fSn">Serial Number (SN)</label>
                    <input id="fSn" name="serialNumber" autocomplete="off" spellcheck="false"/>
                    <label for="fDid">Device ID</label>
                    <input id="fDid" name="deviceId" autocomplete="off" spellcheck="false"/>
                    <label for="fDid2">Device ID 2</label>
                    <input id="fDid2" name="deviceId2" autocomplete="off" spellcheck="false"/>
                    <label for="fSig">Signature</label>
                    <input id="fSig" name="signature" autocomplete="off" spellcheck="false"/>
                  </details>

                  <label class="checkline">
                    <input id="fAuto" name="autoConnect" type="checkbox" checked/>
                    <span>Save &amp; Connect on TV immediately</span>
                  </label>

                  <button id="saveBtn" type="submit" class="btn btn-block" style="margin-top:12px">Save &amp; Connect on TV</button>
                  <div id="setupMsg" class="muted" style="margin-top:8px"></div>
                </form>

                <div class="btn-row-3">
                  <button id="diagBtn" class="btn-ghost" type="button" onclick="runDiagnostics()">Diagnostics</button>
                  <button id="syncBtn" class="btn-ghost" type="button" onclick="refreshCatalog()">Refresh</button>
                  <button class="btn-danger" type="button" onclick="switchDemo()">Demo Mode</button>
                </div>
              </div>

              <div id="diagCard" class="card hidden">
                <div class="card-title">
                  <span>Connection Diagnostics</span>
                  <span id="diagSpinner" class="spinner hidden"></span>
                </div>
                <div id="diagList"></div>
              </div>

              <div id="hiddenCard" class="card hidden">
                <div class="card-title">
                  <span>Hidden Categories <span id="hiddenCount" class="badge">0</span></span>
                </div>
                <div id="hiddenList"></div>
              </div>

              <div class="card">
                <div class="card-title">
                  <span>TMDB Streaming Token</span>
                  <span id="tmdbHintBadge" class="badge demo">Checking...</span>
                </div>
                <div class="muted" style="margin-bottom:8px">Paste a TMDB v4 Read Access Token (JWT) or v3 API key to override the built-in token used for Netflix, HBO/Max, Hulu, Prime, StarPlus/JioHotstar, SonyLIV, ZEE5 &amp; Colors badges.</div>
                <input id="fTmdbToken" type="text" placeholder="Leave blank to keep/reset default token" autocomplete="off" spellcheck="false"/>
                <div style="display:flex;gap:8px;margin-top:10px">
                  <button type="button" class="btn" style="flex:1" onclick="saveTmdbToken()">Save TMDB Token</button>
                  <button type="button" class="btn-ghost" onclick="resetTmdbToken()">Reset Default</button>
                </div>
                <div id="tmdbMsg" class="muted" style="margin-top:8px"></div>
              </div>

              <div class="card">
                <div class="card-title">
                  <span>Update App</span>
                  <span class="badge live">Zero-ADB</span>
                </div>
                <div class="muted" style="margin-bottom:8px">Pick a newly built <code>.apk</code> file to send straight to this TV over Wi-Fi, then confirm Install on your TV screen.</div>
                <input id="fApkFile" type="file" accept=".apk,application/vnd.android.package-archive"/>
                <div id="apkProgressWrap" class="hidden" style="margin-top:10px;background:#1e293b;border-radius:8px;overflow:hidden;height:10px;">
                  <div id="apkProgressBar" style="width:0%;height:100%;background:#38bdf8;transition:width 0.15s ease;"></div>
                </div>
                <button id="apkSendBtn" type="button" class="btn btn-block" style="margin-top:10px" onclick="uploadApkUpdate()">Send Update to TV</button>
                <div id="apkMsg" class="muted" style="margin-top:8px"></div>
              </div>
            </div>
          </div>

          <div id="toast" class="toast"></div>

          <script>
            const INITIAL_TAB = '$safeTab';
            window._searchItems = [];
            window._pinItems = [];
            let currentTab = INITIAL_TAB;
            let searchType = 'ALL';
            let mirrorTv = true;
            let formDirty = false;
            let loadedProfileSig = '';
            let pendingSubmitUntil = 0;
            let lastStatus = null;
            let pollTimer = null;
            let statusAbort = null;
            let statusSeq = 0;
            const SEARCH_DEBOUNCE_MS = 550;
            let searchTimer = null;
            let searchAbort = null;
            let searchSeq = 0;
            let toastTimer = null;

            function escHtml(s){
              return String(s == null ? '' : s)
                .replace(/&/g,'&amp;')
                .replace(/</g,'&lt;')
                .replace(/>/g,'&gt;')
                .replace(/"/g,'&quot;')
                .replace(/'/g,'&#39;');
            }

            function toast(msg, isErr){
              const el = document.getElementById('toast');
              el.textContent = msg;
              el.className = 'toast show' + (isErr ? ' err' : '');
              clearTimeout(toastTimer);
              toastTimer = setTimeout(function(){ el.className = 'toast'; }, 2800);
            }

            function showTab(name){
              currentTab = name;
              ['search','pins','remote','setup'].forEach(function(t){
                document.getElementById('tab-'+t).classList.toggle('hidden', t !== name);
                document.getElementById('tabbtn-'+t).classList.toggle('active', t === name);
              });
              try { history.replaceState(null, '', '#' + name); } catch(e){}
              if(name === 'pins') loadPins();
              if(name === 'setup' || name === 'remote') loadStatus();
            }

            function setSearchType(type, btn){
              searchType = type;
              document.querySelectorAll('#tab-search .chip[data-type]').forEach(function(c){
                c.classList.toggle('active', c === btn);
              });
              const q = document.getElementById('q').value;
              if(q.trim()) runSearch(q);
            }

            function toggleMirror(){
              mirrorTv = !mirrorTv;
              const btn = document.getElementById('mirrorBtn');
              btn.textContent = mirrorTv ? 'Mirror TV: ON' : 'Mirror TV: OFF';
              btn.classList.toggle('active', mirrorTv);
            }

            function clearSearch(){
              clearTimeout(searchTimer);
              if(searchAbort){ try { searchAbort.abort(); } catch(e){} searchAbort = null; }
              searchSeq++;
              const input = document.getElementById('q');
              input.value = '';
              window._searchItems = [];
              document.getElementById('results').innerHTML = '';
              document.getElementById('searchStatus').textContent = 'Type on your phone keyboard or use your phone mic.';
              if(mirrorTv) fetch('/api/search?q=&mirror=1').catch(function(){});
            }

            function triggerSearchNow(){
              clearTimeout(searchTimer);
              const val = document.getElementById('q').value;
              if(!val.trim()){
                clearSearch();
                return;
              }
              runSearch(val);
            }

            async function runSearch(val){
              const statusEl = document.getElementById('searchStatus');
              const trimmed = String(val || '').trim();
              if(!trimmed){
                window._searchItems = [];
                document.getElementById('results').innerHTML = '';
                statusEl.textContent = 'Type on your phone keyboard or use your phone mic.';
                return;
              }
              if(searchAbort){
                try { searchAbort.abort(); } catch(e){}
              }
              const seq = ++searchSeq;
              searchAbort = (typeof AbortController !== 'undefined') ? new AbortController() : null;
              statusEl.textContent = 'Searching "' + trimmed + '"...';
              try {
                const url = '/api/search?q=' + encodeURIComponent(trimmed) +
                  '&type=' + encodeURIComponent(searchType) +
                  '&mirror=' + (mirrorTv ? '1' : '0');
                const opts = searchAbort ? { signal: searchAbort.signal } : undefined;
                const res = await fetch(url, opts);
                if(!res.ok) throw new Error('HTTP ' + res.status);
                const items = await res.json();
                if(seq !== searchSeq) return;
                window._searchItems = items;
                renderList('results', 'search', items);
                statusEl.textContent = items.length + ' match(es)' + (mirrorTv ? ' (mirrored to TV)' : '');
              } catch(err){
                if(err && err.name === 'AbortError') return;
                if(seq !== searchSeq) return;
                statusEl.textContent = 'Search failed: ' + err.message;
              }
            }

            document.getElementById('q').addEventListener('input', function(e){
              clearTimeout(searchTimer);
              if(searchAbort){
                try { searchAbort.abort(); } catch(err){}
                searchAbort = null;
              }
              searchSeq++;
              const val = e.target.value;
              const trimmed = val.trim();
              const statusEl = document.getElementById('searchStatus');
              if(!trimmed){
                window._searchItems = [];
                document.getElementById('results').innerHTML = '';
                statusEl.textContent = 'Type on your phone keyboard or use your phone mic.';
                if(mirrorTv) fetch('/api/search?q=&mirror=1').catch(function(){});
                return;
              }
              if(trimmed.length < 2){
                statusEl.textContent = 'Type 2+ characters or tap Search...';
                return;
              }
              statusEl.textContent = 'Waiting to search "' + trimmed + '"...';
              searchTimer = setTimeout(function(){ runSearch(trimmed); }, SEARCH_DEBOUNCE_MS);
            });

            document.getElementById('q').addEventListener('keydown', function(e){
              if(e.key === 'Enter'){
                e.preventDefault();
                triggerSearchNow();
              }
            });

            async function loadPins(){
              const box = document.getElementById('pinsList');
              try {
                const res = await fetch('/api/pins');
                if(!res.ok) throw new Error('HTTP ' + res.status);
                const items = await res.json();
                window._pinItems = items;
                document.getElementById('pinsCount').textContent = String(items.length);
                renderList('pinsList', 'pin', items);
              } catch(err){
                box.innerHTML = '<div class="muted" style="padding:10px 0">Failed to load pins: ' + escHtml(err.message) + '</div>';
              }
            }

            function renderList(elId, source, items){
              const box = document.getElementById(elId);
              if(!items || !items.length){
                box.innerHTML = '<div class="muted" style="padding:10px 0">No items found.</div>';
                return;
              }
              box.innerHTML = items.map(function(it, idx){
                const pinCls = it.isPinned ? 'btn-ghost pinned' : 'btn-ghost';
                const pinLabel = it.isPinned ? 'Pinned' : 'Pin';
                const meta = escHtml(it.itemType) + (it.subtitle ? ' &bull; ' + escHtml(it.subtitle) : '');
                return '<div class="row">' +
                  '<div class="item-main">' +
                    '<div class="item-title">' + escHtml(it.title) + '</div>' +
                    '<div class="item-sub">' + meta + '</div>' +
                  '</div>' +
                  '<button type="button" class="' + pinCls + '" onclick="pinFrom(\'' + source + '\',' + idx + ')">' + pinLabel + '</button>' +
                  '<button type="button" class="btn" onclick="playFrom(\'' + source + '\',' + idx + ')">Play</button>' +
                '</div>';
              }).join('');
            }

            async function playFrom(source, idx){
              const list = source === 'pin' ? window._pinItems : window._searchItems;
              const it = list[idx];
              if(!it) return;
              try {
                const res = await fetch('/api/play', {
                  method:'POST',
                  headers:{'Content-Type':'application/json'},
                  body: JSON.stringify({
                    itemType: it.itemType,
                    itemId: it.itemId,
                    title: it.title,
                    subtitle: it.subtitle || '',
                    cmd: it.cmd || '',
                    isLive: !!it.isLive
                  })
                });
                if(!res.ok) throw new Error('HTTP ' + res.status);
                toast('Playing "' + it.title + '" on TV');
                setTimeout(loadStatus, 400);
              } catch(err){
                toast('Play failed: ' + err.message, true);
              }
            }

            async function pinFrom(source, idx){
              const list = source === 'pin' ? window._pinItems : window._searchItems;
              const it = list[idx];
              if(!it) return;
              try {
                const res = await fetch('/api/pin', {
                  method:'POST',
                  headers:{'Content-Type':'application/json'},
                  body: JSON.stringify({
                    entityType: it.itemType,
                    entityId: it.itemId,
                    title: it.title,
                    subtitle: it.subtitle || '',
                    cmd: it.cmd || ''
                  })
                });
                const j = await res.json();
                if(!res.ok || !j.ok) throw new Error(j.error || ('HTTP ' + res.status));
                const nowPinned = typeof j.isPinned === 'boolean' ? j.isPinned : !it.isPinned;
                it.isPinned = nowPinned;
                if(source === 'pin'){
                  loadPins();
                } else {
                  renderList('results', 'search', window._searchItems);
                }
                toast(nowPinned ? 'Pinned "' + it.title + '"' : 'Unpinned "' + it.title + '"');
                loadStatus();
              } catch(err){
                toast('Pin failed: ' + err.message, true);
              }
            }

            async function sendNav(action){
              try {
                const res = await fetch('/api/nav', {
                  method:'POST',
                  headers:{'Content-Type':'application/json'},
                  body: JSON.stringify({action: action})
                });
                if(!res.ok) throw new Error('HTTP ' + res.status);
                toast(action === 'STOP_PLAYBACK' ? 'Stopped playback on TV' : 'TV opened ' + action);
                setTimeout(loadStatus, 250);
              } catch(err){
                toast('Remote failed: ' + err.message, true);
              }
            }

            function ensureSelectOption(selectEl, value){
              if(!value) return;
              for(let i = 0; i < selectEl.options.length; i++){
                if(selectEl.options[i].value === value) return;
              }
              const opt = document.createElement('option');
              opt.value = value;
              opt.textContent = value;
              selectEl.appendChild(opt);
            }

            function formatMacValue(raw){
              const clean = String(raw || '').trim().replace(/[:\-\s]/g,'').toUpperCase();
              if(/^[0-9A-F]{12}${'$'}/.test(clean)){
                return clean.match(/.{1,2}/g).join(':');
              }
              return String(raw || '').trim().toUpperCase();
            }

            function profileSignature(p){
              if(!p) return '';
              return [p.id, p.name, p.portalUrl, p.macAddress, p.stbModel, p.timezone, p.serialNumber, p.deviceId, p.deviceId2, p.signature, p.isDemo].join('|');
            }

            function populateForm(p){
              if(!p) return;
              document.getElementById('fName').value = p.name || 'My IPTV';
              document.getElementById('fPortal').value = p.isDemo ? '' : (p.portalUrl || '');
              document.getElementById('fMac').value = p.isDemo ? '' : (p.macAddress || '');
              const modelSel = document.getElementById('fModel');
              ensureSelectOption(modelSel, p.stbModel || 'MAG424');
              modelSel.value = p.stbModel || 'MAG424';
              const tzSel = document.getElementById('fTz');
              ensureSelectOption(tzSel, p.timezone || 'America/Chicago');
              tzSel.value = p.timezone || 'America/Chicago';
              document.getElementById('fSn').value = p.serialNumber || '';
              document.getElementById('fDid').value = p.deviceId || '';
              document.getElementById('fDid2').value = p.deviceId2 || '';
              document.getElementById('fSig').value = p.signature || '';
              const hasAdv = !!(p.serialNumber || p.deviceId || p.deviceId2 || p.signature);
              if(hasAdv) document.getElementById('advDetails').open = true;
              formDirty = false;
              loadedProfileSig = profileSignature(p);
            }

            function reloadFormFromTv(){
              if(lastStatus && lastStatus.profile){
                pendingSubmitUntil = 0;
                populateForm(lastStatus.profile);
                toast('Loaded current TV profile');
              } else {
                loadedProfileSig = '';
                formDirty = false;
                loadStatus();
              }
            }

            function updateSaveButtonLabel(){
              const auto = document.getElementById('fAuto').checked;
              const btn = document.getElementById('saveBtn');
              btn.textContent = auto ? 'Save & Connect on TV' : 'Fill Form on TV Only';
            }

            document.getElementById('fAuto').addEventListener('change', updateSaveButtonLabel);
            document.getElementById('fMac').addEventListener('blur', function(e){
              e.target.value = formatMacValue(e.target.value);
            });
            document.getElementById('setupForm').addEventListener('input', function(){
              formDirty = true;
            });
            document.getElementById('setupForm').addEventListener('change', function(e){
              if(e.target && e.target.id !== 'fAuto') formDirty = true;
            });

            document.getElementById('setupForm').addEventListener('submit', async function(e){
              e.preventDefault();
              const saveBtn = document.getElementById('saveBtn');
              const msgEl = document.getElementById('setupMsg');
              const macInput = document.getElementById('fMac');
              macInput.value = formatMacValue(macInput.value);
              const payload = {
                name: document.getElementById('fName').value.trim() || 'My IPTV',
                portalUrl: document.getElementById('fPortal').value.trim(),
                macAddress: macInput.value.trim(),
                stbModel: document.getElementById('fModel').value,
                timezone: document.getElementById('fTz').value,
                serialNumber: document.getElementById('fSn').value.trim(),
                deviceId: document.getElementById('fDid').value.trim(),
                deviceId2: document.getElementById('fDid2').value.trim(),
                signature: document.getElementById('fSig').value.trim(),
                autoConnect: document.getElementById('fAuto').checked
              };
              saveBtn.disabled = true;
              msgEl.textContent = payload.autoConnect ? 'Saving and connecting on TV...' : 'Sending to TV...';
              try {
                const res = await fetch('/profile', {
                  method:'POST',
                  headers:{'Content-Type':'application/json'},
                  body: JSON.stringify(payload)
                });
                const j = await res.json();
                if(!res.ok || !j.ok){
                  throw new Error(j.error || ('HTTP ' + res.status));
                }
                if(payload.autoConnect){
                  formDirty = false;
                  pendingSubmitUntil = Date.now() + 3000;
                } else {
                  formDirty = true;
                }
                msgEl.textContent = j.message || 'Saved!';
                toast(j.message || 'Saved on TV');
                schedulePoll(350);
              } catch(err){
                msgEl.textContent = err.message;
                toast(err.message, true);
              } finally {
                saveBtn.disabled = false;
              }
            });

            async function runDiagnostics(){
              const btn = document.getElementById('diagBtn');
              btn.disabled = true;
              try {
                const res = await fetch('/api/diagnostics', {method:'POST'});
                const j = await res.json();
                if(!res.ok || !j.ok) throw new Error(j.error || ('HTTP ' + res.status));
                document.getElementById('diagCard').classList.remove('hidden');
                document.getElementById('diagSpinner').classList.remove('hidden');
                toast('Running diagnostics on TV...');
                schedulePoll(350);
              } catch(err){
                toast('Diagnostics failed: ' + err.message, true);
              } finally {
                btn.disabled = false;
              }
            }

            async function refreshCatalog(){
              const btn = document.getElementById('syncBtn');
              btn.disabled = true;
              try {
                const res = await fetch('/api/sync', {method:'POST'});
                const j = await res.json();
                if(!res.ok || !j.ok) throw new Error(j.error || ('HTTP ' + res.status));
                toast('Refreshing catalog on TV...');
                schedulePoll(350);
              } catch(err){
                toast('Refresh failed: ' + err.message, true);
              } finally {
                btn.disabled = false;
              }
            }

            async function switchDemo(){
              if(!confirm('Switch TV to Demo Mode?')) return;
              try {
                const res = await fetch('/api/demo', {method:'POST'});
                const j = await res.json();
                if(!res.ok || !j.ok) throw new Error(j.error || ('HTTP ' + res.status));
                formDirty = false;
                loadedProfileSig = '';
                pendingSubmitUntil = Date.now() + 1500;
                toast('Switched TV to Demo Mode');
                schedulePoll(350);
              } catch(err){
                toast('Demo switch failed: ' + err.message, true);
              }
            }

            async function unhideCategory(type, categoryId){
              try {
                const res = await fetch('/api/unhide', {
                  method:'POST',
                  headers:{'Content-Type':'application/json'},
                  body: JSON.stringify({type: type, categoryId: categoryId})
                });
                if(!res.ok) throw new Error('HTTP ' + res.status);
                toast('Category unhidden');
                loadStatus();
              } catch(err){
                toast('Unhide failed: ' + err.message, true);
              }
            }

            async function saveTmdbToken(){
              const tok = document.getElementById('fTmdbToken').value.trim();
              const msgEl = document.getElementById('tmdbMsg');
              try {
                const res = await fetch('/api/tmdb', {
                  method:'POST',
                  headers:{'Content-Type':'application/json'},
                  body: JSON.stringify({token: tok})
                });
                const j = await res.json();
                if(!res.ok || !j.ok) throw new Error(j.error || ('HTTP ' + res.status));
                msgEl.textContent = j.message || 'Saved TMDB token';
                document.getElementById('fTmdbToken').value = '';
                toast(j.message || 'TMDB token updated');
                loadStatus();
              } catch(err){
                msgEl.textContent = err.message;
                toast('TMDB save failed: ' + err.message, true);
              }
            }

            async function resetTmdbToken(){
              document.getElementById('fTmdbToken').value = '';
              await saveTmdbToken();
            }

            function uploadApkUpdate(){
              const fileInput = document.getElementById('fApkFile');
              const btn = document.getElementById('apkSendBtn');
              const msgEl = document.getElementById('apkMsg');
              const wrap = document.getElementById('apkProgressWrap');
              const bar = document.getElementById('apkProgressBar');
              const file = fileInput.files && fileInput.files[0];
              if(!file){
                msgEl.textContent = 'Select an .apk file first.';
                toast('Select an .apk file first', true);
                return;
              }
              btn.disabled = true;
              wrap.classList.remove('hidden');
              bar.style.width = '0%';
              msgEl.textContent = 'Uploading ' + file.name + ' (' + Math.round(file.size / 1048576) + ' MB)...';

              const xhr = new XMLHttpRequest();
              xhr.open('POST', '/api/update-apk', true);
              xhr.setRequestHeader('Content-Type', 'application/vnd.android.package-archive');
              xhr.upload.onprogress = function(e){
                if(e.lengthComputable){
                  const pct = Math.min(100, Math.round((e.loaded / e.total) * 100));
                  bar.style.width = pct + '%';
                  msgEl.textContent = 'Uploading... ' + pct + '%';
                }
              };
              xhr.onload = function(){
                btn.disabled = false;
                let j = {};
                try { j = JSON.parse(xhr.responseText || '{}'); } catch(_){}
                if(xhr.status >= 200 && xhr.status < 300 && j.ok){
                  bar.style.width = '100%';
                  msgEl.textContent = j.message || 'Uploaded! Confirm Install on your TV.';
                  toast('APK sent — confirm Install on TV');
                } else {
                  const err = j.error || ('HTTP ' + xhr.status);
                  msgEl.textContent = 'Upload failed: ' + err;
                  toast('Update failed: ' + err, true);
                }
              };
              xhr.onerror = function(){
                btn.disabled = false;
                msgEl.textContent = 'Upload failed — check Wi-Fi connection to TV.';
                toast('Upload failed — TV unreachable', true);
              };
              xhr.send(file);
            }

            function renderStatus(st){
              lastStatus = st;
              const connDot = document.getElementById('connDot');
              const connText = document.getElementById('connText');
              const busy = !!(st.isSyncing || st.isRunningDiagnostics);
              connDot.className = 'dot ' + (busy ? 'busy' : 'ok');
              connText.textContent = st.isSyncing ? 'Syncing catalog...' : (st.isRunningDiagnostics ? 'Running diagnostics...' : 'Connected to TV');

              const p = st.profile;
              const pill = document.getElementById('profilePill');
              const summaryMode = document.getElementById('summaryMode');
              if(p){
                if(p.isDemo){
                  pill.className = 'badge demo';
                  pill.textContent = 'Demo Mode';
                  summaryMode.className = 'badge demo';
                  summaryMode.textContent = 'Demo Mode';
                } else {
                  pill.className = 'badge live';
                  pill.textContent = p.name || 'Live IPTV';
                  summaryMode.className = 'badge live';
                  summaryMode.textContent = 'Live Portal';
                }
                document.getElementById('summaryName').textContent = (p.name || 'My IPTV') + ' (' + (p.stbModel || 'MAG424') + ')';
                document.getElementById('summaryUrl').textContent = p.resolvedEndpoint || p.portalUrl || 'Not configured';
                document.getElementById('summaryMac').textContent = p.macAddress ? ('MAC: ' + p.macAddress + ' • TZ: ' + (p.timezone || 'America/Chicago')) : 'No MAC set';
                const nextSig = profileSignature(p);
                if(!formDirty && Date.now() >= pendingSubmitUntil && nextSig !== loadedProfileSig){
                  populateForm(p);
                }
              }

              document.getElementById('sChCount').textContent = String(st.channelsCount || 0);
              document.getElementById('sLiveGroups').textContent = String(st.liveCategoriesCount || 0);
              document.getElementById('sVodGroups').textContent = String(st.vodCategoriesCount || 0);
              document.getElementById('sPins').textContent = String(st.pinsCount || 0);
              document.getElementById('rChCount').textContent = String(st.channelsCount || 0);
              document.getElementById('rLiveGroups').textContent = String(st.liveCategoriesCount || 0);
              document.getElementById('rVodGroups').textContent = String(st.vodCategoriesCount || 0);
              document.getElementById('rPins').textContent = String(st.pinsCount || 0);
              document.getElementById('pinsCount').textContent = String(st.pinsCount || 0);

              const tmdbBadge = document.getElementById('tmdbHintBadge');
              if(tmdbBadge){
                tmdbBadge.className = 'badge ' + (st.tmdbConfigured ? 'live' : 'demo');
                tmdbBadge.textContent = st.tmdbTokenHint || (st.tmdbConfigured ? 'Configured' : 'Not configured');
              }

              // Now Playing bar
              const npBar = document.getElementById('nowPlayingBar');
              if(st.nowPlaying && st.nowPlaying.title){
                npBar.classList.remove('hidden');
                document.getElementById('npBadge').textContent = st.nowPlaying.isLive ? 'LIVE ON TV' : 'NOW PLAYING';
                document.getElementById('npTitle').textContent = st.nowPlaying.title;
                document.getElementById('npSub').textContent = st.nowPlaying.subtitle || '';
              } else {
                npBar.classList.add('hidden');
              }

              // Remote highlight active screen
              document.querySelectorAll('.remote-btn[data-nav]').forEach(function(b){
                b.classList.toggle('active', b.getAttribute('data-nav') === st.destination);
              });

              // Sync status banner
              const banner = document.getElementById('syncBanner');
              const bSpinner = document.getElementById('syncSpinner');
              const bText = document.getElementById('syncBannerText');
              if(st.isSyncing || st.syncStatusMessage){
                banner.classList.remove('hidden');
                const msg = st.syncStatusMessage || 'Syncing...';
                const isErr = /error|fail/i.test(msg);
                banner.className = 'status-banner ' + (st.isSyncing ? 'busy' : (isErr ? 'err' : 'ok'));
                bSpinner.classList.toggle('hidden', !st.isSyncing);
                bText.textContent = msg;
                if(document.getElementById('setupMsg').textContent && st.isSyncing){
                  document.getElementById('setupMsg').textContent = msg;
                }
              } else {
                banner.classList.add('hidden');
              }

              // Diagnostics
              const diagCard = document.getElementById('diagCard');
              const diagList = document.getElementById('diagList');
              const diagSpin = document.getElementById('diagSpinner');
              const steps = st.diagnostics || [];
              if(st.isRunningDiagnostics || steps.length){
                diagCard.classList.remove('hidden');
                diagSpin.classList.toggle('hidden', !st.isRunningDiagnostics);
                if(!steps.length){
                  diagList.innerHTML = '<div class="muted" style="padding:6px 0">Testing endpoint, handshake, profile, live TV, and VOD...</div>';
                } else {
                  diagList.innerHTML = steps.map(function(s){
                    return '<div class="diag-row">' +
                      '<span class="diag-icon ' + (s.success ? 'ok' : 'err') + '">' + (s.success ? '&#10003;' : '&#10007;') + '</span>' +
                      '<div class="item-main">' +
                        '<div style="font-weight:700">' + escHtml(s.step) + ' <span class="muted">(' + escHtml(s.durationMs) + ' ms)</span></div>' +
                        '<div class="' + (s.success ? 'muted' : '') + '" style="' + (s.success ? '' : 'color:#FCA5A5') + '">' + escHtml(s.detail) + '</div>' +
                      '</div>' +
                    '</div>';
                  }).join('');
                }
              } else {
                diagCard.classList.add('hidden');
              }

              // Hidden categories
              const hidden = st.hiddenCategories || [];
              const hiddenCard = document.getElementById('hiddenCard');
              document.getElementById('hiddenCount').textContent = String(hidden.length);
              if(hidden.length){
                hiddenCard.classList.remove('hidden');
                window._hiddenCats = hidden;
                document.getElementById('hiddenList').innerHTML = hidden.map(function(c, i){
                  return '<div class="row">' +
                    '<div class="item-main">' +
                      '<div class="item-title">' + escHtml(c.title) + '</div>' +
                      '<div class="item-sub">' + escHtml(c.type) + '</div>' +
                    '</div>' +
                    '<button type="button" class="btn-ghost" onclick="unhideByIdx(' + i + ')">Unhide</button>' +
                  '</div>';
                }).join('');
              } else {
                hiddenCard.classList.add('hidden');
              }
            }

            function unhideByIdx(i){
              const c = (window._hiddenCats || [])[i];
              if(c) unhideCategory(c.type, c.id);
            }

            function schedulePoll(ms){
              clearTimeout(pollTimer);
              if(document.hidden) return;
              pollTimer = setTimeout(loadStatus, ms);
            }

            async function loadStatus(){
              if(statusAbort){
                try { statusAbort.abort(); } catch(e){}
              }
              const seq = ++statusSeq;
              statusAbort = (typeof AbortController !== 'undefined') ? new AbortController() : null;
              try {
                const opts = statusAbort ? { signal: statusAbort.signal } : undefined;
                const res = await fetch('/api/status', opts);
                if(!res.ok) throw new Error('HTTP ' + res.status);
                const st = await res.json();
                if(seq !== statusSeq) return;
                renderStatus(st);
                const busy = !!(st.isSyncing || st.isRunningDiagnostics);
                schedulePoll(busy ? 1200 : 5000);
              } catch(err){
                if(err && err.name === 'AbortError') return;
                if(seq !== statusSeq) return;
                document.getElementById('connDot').className = 'dot err';
                document.getElementById('connText').textContent = 'TV offline / unreachable';
                schedulePoll(5000);
              }
            }

            document.addEventListener('visibilitychange', function(){
              if(!document.hidden) loadStatus();
              else clearTimeout(pollTimer);
            });

            // Bootstrap initial tab from URL hash if valid, otherwise server-provided INITIAL_TAB
            (function(){
              const h = (window.location.hash || '').replace('#','');
              const valid = ['search','pins','remote','setup'];
              const startTab = valid.indexOf(h) >= 0 ? h : INITIAL_TAB;
              showTab(startTab);
              updateSaveButtonLabel();
              loadStatus();
            })();
          </script>
        </body>
        </html>
        """.trimIndent()
    }
}
