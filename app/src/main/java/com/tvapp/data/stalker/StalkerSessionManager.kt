package com.tvapp.data.stalker

import com.tvapp.domain.awaitResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Immutable snapshot of the active Stalker session so requests never read torn fields
 * across concurrent profile updates or token refreshes.
 */
data class StalkerSessionState(
    val generation: Long,
    val profile: StalkerProfileConfig,
    val resolvedEndpoint: String = profile.resolvedEndpoint,
    val token: String = "",
    val random: String = "",
    val lastProfileInfo: StalkerProfileInfo? = null
)

/**
 * Thread-safe Stalker/Ministra session manager.
 * - Injects MAG headers matching StbEmu.
 * - Uses an immutable [StalkerSessionState] with monotonic [generation] to prevent torn reads
 *   and cross-profile token contamination.
 * - Prevents 401 handshake thundering herds by comparing against the failing token.
 * - Uses cancellation-aware OkHttp calls ([awaitResponse]).
 */
class StalkerSessionManager(
    private val httpClient: OkHttpClient,
    private val endpointResolver: StalkerEndpointResolver,
    initialProfile: StalkerProfileConfig,
    private val bulkHttpClient: OkHttpClient = httpClient
) {
    private val authMutex = Mutex()
    private val stateLock = Any()

    @Volatile
    private var _state: StalkerSessionState = StalkerSessionState(
        generation = 1L,
        profile = initialProfile
    )

    val state: StalkerSessionState
        get() = _state

    val profile: StalkerProfileConfig
        get() = _state.profile

    val token: String
        get() = _state.token

    val random: String
        get() = _state.random

    val resolvedEndpoint: String
        get() = _state.resolvedEndpoint

    val lastProfileInfo: StalkerProfileInfo?
        get() = _state.lastProfileInfo

    fun currentGeneration(): Long = _state.generation

    fun updateProfile(newProfile: StalkerProfileConfig) {
        synchronized(stateLock) {
            _state = StalkerSessionState(
                generation = _state.generation + 1L,
                profile = newProfile,
                resolvedEndpoint = newProfile.resolvedEndpoint
            )
        }
    }

    suspend fun getEndpoint(): String {
        val snap = _state
        if (snap.resolvedEndpoint.isNotBlank()) return snap.resolvedEndpoint
        return authMutex.withLock {
            val current = _state
            if (current.resolvedEndpoint.isNotBlank()) return@withLock current.resolvedEndpoint
            val resolved = endpointResolver.resolve(current.profile)
            synchronized(stateLock) {
                if (_state.generation == current.generation) {
                    _state = _state.copy(resolvedEndpoint = resolved)
                }
            }
            resolved
        }
    }

    suspend fun ensureAuthenticated(forceRefresh: Boolean = false): String =
        ensureAuthenticatedState(forceRefresh = forceRefresh, failedToken = null).token

    suspend fun ensureAuthenticatedState(
        forceRefresh: Boolean = false,
        failedToken: String? = null
    ): StalkerSessionState {
        val quickSnap = _state
        if (!forceRefresh && quickSnap.token.isNotBlank()) return quickSnap

        return authMutex.withLock {
            val current = _state
            if (!forceRefresh && current.token.isNotBlank()) return@withLock current
            // Avoid 401 thundering herd: another coroutine already refreshed past failedToken
            if (forceRefresh && !failedToken.isNullOrBlank() &&
                current.token.isNotBlank() && current.token != failedToken
            ) {
                return@withLock current
            }

            val endpoint = if (current.resolvedEndpoint.isBlank()) {
                endpointResolver.resolve(current.profile)
            } else {
                current.resolvedEndpoint
            }
            val (newToken, newRandom) = performHandshake(endpoint, current.profile)
            val info = try {
                performGetProfile(endpoint, newToken, newRandom, current.profile)
            } catch (ce: CancellationException) {
                throw ce
            } catch (authEx: StalkerAuthException) {
                throw authEx
            } catch (_: Exception) {
                null
            }

            synchronized(stateLock) {
                if (_state.generation != current.generation) {
                    throw CancellationException("Profile changed during Stalker handshake.")
                }
                val updated = _state.copy(
                    resolvedEndpoint = endpoint,
                    token = newToken,
                    random = newRandom,
                    lastProfileInfo = info
                )
                _state = updated
                updated
            }
        }
    }

    suspend fun fetchProfileInfo(forceReauth: Boolean = false): StalkerProfileInfo {
        val snap = ensureAuthenticatedState(forceRefresh = forceReauth)
        val info = performGetProfile(snap.resolvedEndpoint, snap.token, snap.random, snap.profile)
        synchronized(stateLock) {
            if (_state.generation == snap.generation) {
                _state = _state.copy(lastProfileInfo = info)
            }
        }
        return info
    }

    suspend fun executeAuthenticated(
        params: Map<String, String>,
        retryOnEmpty: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        val firstSnap = ensureAuthenticatedState(forceRefresh = false)
        val firstAttempt = executeRaw(firstSnap, params)
        if (!needsReauth(firstAttempt.code, firstAttempt.body, retryOnEmpty = retryOnEmpty)) {
            return@withContext firstAttempt.body
        }

        // Single retry with refreshed token & freshly snapshotted endpoint
        val retrySnap = ensureAuthenticatedState(forceRefresh = true, failedToken = firstSnap.token)
        val retryAttempt = executeRaw(retrySnap, params)
        if (needsReauth(retryAttempt.code, retryAttempt.body, retryOnEmpty = retryOnEmpty)) {
            throw StalkerAuthException(
                "Authorization failed after token refresh (HTTP ${retryAttempt.code}). Check MAC address & portal URL."
            )
        }
        retryAttempt.body
    }

    /**
     * Streams large Stalker responses (e.g. 11.8 MB / 10,900+ channels on GloTV) directly
     * from OkHttp's charStream() without allocating an entire String + JsonElement DOM tree.
     */
    suspend fun <T> executeAuthenticatedStream(
        params: Map<String, String>,
        readerBlock: (java.io.Reader) -> T
    ): T = withContext(Dispatchers.IO) {
        val merged = LinkedHashMap<String, String>(params)
        merged.putIfAbsent("JsHttpRequest", "1-xml")

        var snap = ensureAuthenticatedState(forceRefresh = false)
        for (attempt in 0..1) {
            val url = buildUrl(snap.resolvedEndpoint, merged)
            val req = buildRequest(url, snap.profile, snap.token)
            var shouldRetry = false
            bulkHttpClient.newCall(req).awaitResponse().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    if (attempt == 0) {
                        shouldRetry = true
                    } else {
                        throw StalkerAuthException("Authorization failed (HTTP ${resp.code})")
                    }
                } else if (!resp.isSuccessful) {
                    throw StalkerApiException("HTTP ${resp.code} while streaming Stalker response.")
                } else {
                    val body = resp.body ?: throw StalkerApiException("Empty response body")
                    val br = java.io.BufferedReader(body.charStream(), 16 * 1024)
                    br.mark(256)
                    val prefixBuf = CharArray(64)
                    var readTotal = 0
                    while (readTotal < prefixBuf.size) {
                        val n = br.read(prefixBuf, readTotal, prefixBuf.size - readTotal)
                        if (n <= 0) break
                        readTotal += n
                    }
                    val prefix = if (readTotal > 0) String(prefixBuf, 0, readTotal) else ""
                    if (needsReauth(resp.code, prefix)) {
                        if (attempt == 0) {
                            shouldRetry = true
                        } else {
                            throw StalkerAuthException("Authorization failed after token refresh.")
                        }
                    } else {
                        br.reset()
                        return@withContext br.use(readerBlock)
                    }
                }
            }
            if (shouldRetry) {
                snap = ensureAuthenticatedState(forceRefresh = true, failedToken = snap.token)
            }
        }
        throw StalkerAuthException("Authorization failed after token refresh.")
    }

    fun streamHeaders(): Map<String, String> {
        val snap = _state
        return mapOf(
            "User-Agent" to MAG_USER_AGENT,
            "X-User-Agent" to "Model: ${snap.profile.stbModel}; Link: WiFi",
            "Cookie" to buildCookieHeader(snap.profile.macAddress, snap.profile.timezone) +
                if (snap.token.isNotBlank()) "; token=${snap.token}" else "",
            "Referer" to endpointResolver.normalizePortalUrl(snap.profile.portalUrl) + "/"
        )
    }

    private suspend fun performHandshake(
        endpoint: String,
        cfg: StalkerProfileConfig
    ): Pair<String, String> = withContext(Dispatchers.IO) {
        val url = buildUrl(
            endpoint,
            mapOf(
                "type" to "stb",
                "action" to "handshake",
                "token" to "",
                "prehash" to "0",
                "JsHttpRequest" to "1-xml"
            )
        )
        val req = buildRequest(url, cfg, bearerToken = null)
        var lastError: StalkerAuthException? = null
        for (attempt in 0..1) {
            val result = httpClient.newCall(req).awaitResponse().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw StalkerAuthException("Handshake failed with HTTP ${resp.code}")
                }
                val js = extractJsElement(body) as? JsonObject
                val tok = js?.str("token").orEmpty()
                if (js != null && tok.isNotBlank()) {
                    tok to js.str("random")
                } else {
                    lastError = if (js == null) {
                        StalkerAuthException("Handshake returned unexpected response: ${body.take(180)}")
                    } else {
                        StalkerAuthException("Handshake succeeded but did not return a token.")
                    }
                    null
                }
            }
            if (result != null) return@withContext result
            if (attempt == 0) delay(250L)
        }
        throw lastError ?: StalkerAuthException("Handshake failed.")
    }

    private suspend fun performGetProfile(
        endpoint: String,
        bearerToken: String,
        randomValue: String,
        cfg: StalkerProfileConfig
    ): StalkerProfileInfo = withContext(Dispatchers.IO) {
        val metrics = buildJsonObject {
            put("mac", cfg.macAddress)
            put("sn", cfg.serialNumber)
            put("model", cfg.stbModel)
            put("type", "STB")
            put("uid", cfg.deviceId)
            put("random", randomValue)
        }.toString()

        val params = linkedMapOf(
            "type" to "stb",
            "action" to "get_profile",
            "hd" to "1",
            "ver" to "ImageDescription: 0.2.18-r14-pub-250; ImageDate: Fri Jan 15 15:20:44 EET 2016; PORTAL version: 5.3.0; API Version: JS API version: 328; STB API version: 134; Player Engine version: 0x566",
            "num_banks" to "2",
            "stb_type" to cfg.stbModel,
            "image_version" to "218",
            "video_out" to "hdmi",
            "auth_second_step" to "0",
            "hw_version" to "1.7-BD-00",
            "not_valid_token" to "0",
            "client_type" to "STB",
            "metrics" to metrics,
            "timestamp" to (System.currentTimeMillis() / 1000L).toString(),
            "prehash" to "0",
            "JsHttpRequest" to "1-xml"
        )
        if (cfg.serialNumber.isNotBlank()) params["sn"] = cfg.serialNumber
        if (cfg.deviceId.isNotBlank()) params["device_id"] = cfg.deviceId
        if (cfg.deviceId2.isNotBlank()) params["device_id2"] = cfg.deviceId2
        if (cfg.signature.isNotBlank()) params["signature"] = cfg.signature

        val url = buildUrl(endpoint, params)
        val req = buildRequest(url, cfg, bearerToken)
        httpClient.newCall(req).awaitResponse().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                throw StalkerAuthException("Profile rejected (HTTP ${resp.code}). Verify MAC address is registered with provider.")
            }
            val js = extractJsElement(body) as? JsonObject
                ?: throw StalkerAuthException("get_profile returned invalid JSON: ${body.take(180)}")
            val status = js.int("status", 0)
            val msg = js.str("msg")
            val info = StalkerProfileInfo(
                status = status,
                fullName = js.str("fname").ifBlank { js.str("login") },
                expireDate = js.str("expire_billing_date").ifBlank { js.str("end_date") },
                timezone = js.str("default_timezone").ifBlank { cfg.timezone },
                rawMessage = msg
            )
            if (status != 0 && msg.isNotBlank()) {
                throw StalkerAuthException("Account status $status: $msg")
            }
            info
        }
    }

    private suspend fun executeRaw(
        snap: StalkerSessionState,
        params: Map<String, String>
    ): RawHttpResult {
        val merged = LinkedHashMap<String, String>(params)
        merged.putIfAbsent("JsHttpRequest", "1-xml")
        val url = buildUrl(snap.resolvedEndpoint, merged)
        val req = buildRequest(url, snap.profile, snap.token)
        httpClient.newCall(req).awaitResponse().use { resp ->
            return RawHttpResult(resp.code, resp.body?.string().orEmpty())
        }
    }

    private fun buildUrl(endpoint: String, params: Map<String, String>): HttpUrl {
        val base = endpoint.toHttpUrlOrNull()
            ?: throw StalkerApiException("Invalid Stalker endpoint: $endpoint")
        val builder = base.newBuilder()
        for ((k, v) in params) {
            builder.addQueryParameter(k, v)
        }
        return builder.build()
    }

    private fun buildRequest(
        url: HttpUrl,
        cfg: StalkerProfileConfig,
        bearerToken: String?
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", MAG_USER_AGENT)
            .header("X-User-Agent", "Model: ${cfg.stbModel}; Link: WiFi")
            .header("Cookie", buildCookieHeader(cfg.macAddress, cfg.timezone))
            .header("Referer", endpointResolver.normalizePortalUrl(cfg.portalUrl) + "/")
            .header("Accept", "*/*")
        if (!bearerToken.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $bearerToken")
        }
        return builder.build()
    }

    private fun needsReauth(code: Int, body: String, retryOnEmpty: Boolean = false): Boolean {
        if (code == 401 || code == 403) return true
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return retryOnEmpty
        return trimmed.contains("Authorization failed", ignoreCase = true) ||
            trimmed.contains("Unauthorized request", ignoreCase = true) ||
            trimmed.contains("not_valid_token", ignoreCase = true)
    }

    private data class RawHttpResult(val code: Int, val body: String)

    companion object {
        const val MAG_USER_AGENT =
            "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"

        fun buildCookieHeader(mac: String, timezone: String): String {
            // Send raw unencoded colons/slashes matching MAG WebView & StbEmu (Stalker 5.x rejects %3A)
            val cleanMac = mac.trim().uppercase()
            val cleanTz = timezone.trim().ifBlank { "America/Chicago" }
            return "mac=$cleanMac; stb_lang=en; timezone=$cleanTz"
        }
    }
}
