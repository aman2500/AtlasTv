package com.tvapp.data.stalker

import com.tvapp.domain.awaitResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI

/**
 * Normalizes any portal URL copied from StbEmu (e.g. `http://host:8080/c/`,
 * `http://host/stalker_portal/c/`, bare `host:8080`) and discovers the working
 * Stalker/Ministra API gateway endpoint (`/portal.php` or `/server/load.php`).
 */
class StalkerEndpointResolver(
    private val httpClient: OkHttpClient
) {
    fun normalizePortalUrl(raw: String): String {
        var url = raw.trim()
        if (url.isEmpty()) return ""
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            url = "http://$url"
        }
        return url.trimEnd('/')
    }

    fun candidateEndpoints(rawPortalUrl: String): List<String> {
        var normalized = normalizePortalUrl(rawPortalUrl)
        if (normalized.isEmpty()) return emptyList()

        // Strip trailing HTML/entry filenames (e.g. /c/index.html) before probing API gateways
        normalized = normalized.replace(
            Regex("/index\\.(?:html?|php)$", RegexOption.IGNORE_CASE),
            ""
        ).trimEnd('/')

        // If user already entered a direct .php gateway URL (portal.php / load.php), try it first
        if (normalized.endsWith(".php", ignoreCase = true)) {
            return listOf(normalized)
        }

        val origin = StreamUrlCleaner.extractOrigin(normalized)
        val path = runCatching { URI(normalized).path ?: "" }.getOrDefault("").trimEnd('/')
        val baseWithoutC = when {
            path.endsWith("/c", ignoreCase = true) -> normalized.dropLast(2)
            else -> normalized
        }.trimEnd('/')

        val candidates = LinkedHashSet<String>()
        if (path.contains("stalker_portal", ignoreCase = true)) {
            candidates.add("$baseWithoutC/server/load.php")
            candidates.add("$baseWithoutC/portal.php")
            if (origin.isNotEmpty()) {
                candidates.add("$origin/stalker_portal/server/load.php")
                candidates.add("$origin/stalker_portal/portal.php")
            }
        } else {
            candidates.add("$baseWithoutC/portal.php")
            candidates.add("$baseWithoutC/server/load.php")
            if (origin.isNotEmpty()) {
                candidates.add("$origin/portal.php")
                candidates.add("$origin/server/load.php")
                candidates.add("$origin/stalker_portal/server/load.php")
                candidates.add("$origin/c/portal.php")
            }
        }
        return candidates.toList()
    }

    suspend fun resolve(profile: StalkerProfileConfig): String = withContext(Dispatchers.IO) {
        if (profile.resolvedEndpoint.isNotBlank()) {
            return@withContext profile.resolvedEndpoint
        }
        val candidates = candidateEndpoints(profile.portalUrl)
        if (candidates.isEmpty()) {
            throw StalkerApiException("Portal URL is empty or invalid.")
        }

        val errors = mutableListOf<String>()
        for (endpoint in candidates) {
            val probeUrl = endpoint.toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("type", "stb")
                ?.addQueryParameter("action", "handshake")
                ?.addQueryParameter("token", "")
                ?.addQueryParameter("JsHttpRequest", "1-xml")
                ?.build() ?: continue

            val req = Request.Builder()
                .url(probeUrl)
                .header("Cookie", StalkerSessionManager.buildCookieHeader(profile.macAddress, profile.timezone))
                .header("User-Agent", StalkerSessionManager.MAG_USER_AGENT)
                .header("X-User-Agent", "Model: ${profile.stbModel}; Link: WiFi")
                .header("Referer", normalizePortalUrl(profile.portalUrl) + "/")
                .build()

            try {
                httpClient.newCall(req).awaitResponse().use { resp ->
                    val body = runCatching { resp.peekBody(64 * 1024L).string() }.getOrDefault("")
                    if (resp.isSuccessful && body.contains("\"token\"", ignoreCase = true)) {
                        return@withContext endpoint
                    }
                    errors.add("$endpoint -> HTTP ${resp.code}")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                errors.add("$endpoint -> ${e.message ?: e.javaClass.simpleName}")
            }
        }

        throw StalkerApiException(
            "Could not reach a valid Stalker API gateway. Tried:\n" + errors.joinToString("\n")
        )
    }
}
