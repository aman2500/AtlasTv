package com.tvapp.data.stalker

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URI

val StalkerJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    encodeDefaults = true
}

enum class SeriesMode {
    AUTO,
    TYPE_SERIES,
    VOD_IS_SERIES
}

@Serializable
data class StalkerProfileConfig(
    val id: Long = 0L,
    val name: String = "My IPTV",
    val portalUrl: String,
    val resolvedEndpoint: String = "",
    val macAddress: String,
    val stbModel: String = "MAG254",
    val serialNumber: String = "",
    val deviceId: String = "",
    val deviceId2: String = "",
    val signature: String = "",
    val timezone: String = "America/Chicago",
    val seriesMode: SeriesMode = SeriesMode.AUTO,
    val isActive: Boolean = true,
    val isDemo: Boolean = false
)

@Serializable
data class StalkerGenre(
    val id: String,
    val title: String,
    val alias: String = "",
    val number: Int = 0
)

@Serializable
data class StalkerChannel(
    val id: String,
    val name: String,
    val number: Int = 0,
    val cmd: String = "",
    val genreId: String = "",
    val logoUrl: String = "",
    val hasArchive: Boolean = false
)

@Serializable
data class StalkerEpgItem(
    val id: String = "",
    val channelId: String = "",
    val title: String = "",
    val description: String = "",
    val startEpoch: Long = 0L,
    val endEpoch: Long = 0L
)

@Serializable
data class StalkerVodItem(
    val id: String,
    val name: String,
    val originalName: String = "",
    val description: String = "",
    val categoryId: String = "",
    val year: String = "",
    val rating: String = "",
    val durationMinutes: Int = 0,
    val posterUrl: String = "",
    val cmd: String = "",
    val isSeries: Boolean = false,
    val seriesNumbers: List<Int> = emptyList(),
    val directors: String = "",
    val actors: String = "",
    val genresStr: String = "",
    val country: String = ""
)

@Serializable
data class StalkerVodPage(
    val items: List<StalkerVodItem>,
    val totalItems: Int,
    val maxPageItems: Int,
    val currentPage: Int
)

@Serializable
data class StalkerSeason(
    val id: String,
    val seriesId: String,
    val seasonNumber: Int,
    val title: String,
    val cmd: String = "",
    val episodeNumbers: List<Int> = emptyList()
)

@Serializable
data class StalkerEpisode(
    val id: String,
    val seriesId: String,
    val seasonId: String,
    val episodeNumber: Int,
    val title: String,
    val description: String = "",
    val cmd: String = "",
    val durationMinutes: Int = 0
)

data class StalkerProfileInfo(
    val status: Int,
    val fullName: String,
    val expireDate: String,
    val timezone: String,
    val rawMessage: String = ""
)

data class DiagnosticStepResult(
    val step: String,
    val success: Boolean,
    val detail: String,
    val durationMs: Long = 0L
)

/**
 * Handles Stalker returning strings, ints, booleans, or null for the same field.
 */
object FlexibleStringSerializer : KSerializer<String> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("FlexibleString", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): String {
        return if (decoder is JsonDecoder) {
            when (val el = decoder.decodeJsonElement()) {
                is JsonNull -> ""
                is JsonPrimitive -> el.content
                else -> el.toString()
            }
        } else {
            decoder.decodeString()
        }
    }

    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)
}

object FlexibleIntSerializer : KSerializer<Int> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("FlexibleInt", PrimitiveKind.INT)

    override fun deserialize(decoder: Decoder): Int {
        return if (decoder is JsonDecoder) {
            when (val el = decoder.decodeJsonElement()) {
                is JsonNull -> 0
                is JsonPrimitive -> el.intOrNull ?: el.content.trim().toIntOrNull() ?: 0
                else -> 0
            }
        } else {
            decoder.decodeInt()
        }
    }

    override fun serialize(encoder: Encoder, value: Int) = encoder.encodeInt(value)
}

/**
 * Safe helper extensions for navigating Stalker's notorious inconsistent JSON responses
 * (e.g., {"js": false}, {"js": []}, numeric IDs as strings, empty objects instead of arrays).
 */
fun JsonObject.str(key: String, default: String = ""): String {
    val el = this[key] ?: return default
    return when (el) {
        is JsonNull -> default
        is JsonPrimitive -> if (el.content.equals("null", ignoreCase = true)) default else el.content
        else -> default
    }
}

fun JsonObject.int(key: String, default: Int = 0): Int {
    val el = this[key] ?: return default
    return (el as? JsonPrimitive)?.let {
        it.intOrNull ?: it.content.trim().toIntOrNull()
    } ?: default
}

fun JsonObject.long(key: String, default: Long = 0L): Long {
    val el = this[key] ?: return default
    return (el as? JsonPrimitive)?.let {
        it.longOrNull ?: it.content.trim().toLongOrNull()
    } ?: default
}

fun JsonObject.bool(key: String, default: Boolean = false): Boolean {
    val el = this[key] ?: return default
    val p = el as? JsonPrimitive ?: return default
    p.booleanOrNull?.let { return it }
    val c = p.content.trim().lowercase()
    return when (c) {
        "1", "true", "yes" -> true
        "0", "false", "no", "" -> false
        else -> default
    }
}

fun JsonObject.intList(key: String): List<Int> {
    val el = this[key] ?: return emptyList()
    return when (el) {
        is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.let { p -> p.intOrNull ?: p.content.toIntOrNull() } }
        is JsonObject -> el.values.mapNotNull { (it as? JsonPrimitive)?.let { p -> p.intOrNull ?: p.content.toIntOrNull() } }
        else -> emptyList()
    }
}

fun extractJsElement(rawBody: String): JsonElement? {
    val trimmed = rawBody.trim()
    if (trimmed.isEmpty()) return null
    val root = runCatching { StalkerJson.parseToJsonElement(trimmed) }.getOrNull() ?: return null
    if (root !is JsonObject) return null
    val js = root["js"] ?: return root
    return when (js) {
        is JsonNull -> null
        is JsonPrimitive -> if (js.booleanOrNull == false) null else js
        else -> js
    }
}

object StreamUrlCleaner {
    private val prefixRegex = Regex("^(?:ffrt\\d*|ffmpeg|auto|solution)\\s+", RegexOption.IGNORE_CASE)

    fun clean(rawCmd: String, portalOrigin: String = ""): String {
        var cleaned = rawCmd.trim()
        if (cleaned.isEmpty()) return ""
        // Strip Stalker player prefixes (some portals double-prefix like "ffmpeg http://...")
        repeat(2) {
            cleaned = prefixRegex.replace(cleaned, "").trim()
        }
        // If command contains multiple space-separated tokens where the last is an http URL, pick it
        if (!cleaned.startsWith("http://", ignoreCase = true) &&
            !cleaned.startsWith("https://", ignoreCase = true) &&
            cleaned.contains(" http", ignoreCase = true)
        ) {
            val idx = cleaned.indexOf(" http", ignoreCase = true)
            if (idx >= 0) cleaned = cleaned.substring(idx + 1).trim()
        }
        if (cleaned.startsWith("/") && portalOrigin.isNotBlank()) {
            return portalOrigin.trimEnd('/') + cleaned
        }
        return cleaned
    }

    fun resolvePosterUrl(rawUrl: String, portalOrigin: String): String {
        val t = rawUrl.trim()
        if (t.isEmpty() || t.equals("null", ignoreCase = true)) return ""
        if (t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true)) return t
        if (portalOrigin.isBlank()) return t
        return portalOrigin.trimEnd('/') + "/" + t.trimStart('/')
    }

    fun extractOrigin(url: String): String {
        return runCatching {
            val uri = URI(url)
            val scheme = uri.scheme ?: "http"
            val host = uri.host ?: return ""
            val portPart = if (uri.port != -1) ":${uri.port}" else ""
            "$scheme://$host$portPart"
        }.getOrDefault("")
    }
}

class StalkerAuthException(message: String) : Exception(message)
class StalkerApiException(message: String, cause: Throwable? = null) : Exception(message, cause)

@Serializable
data class HandshakePayload(
    @SerialName("token") @Serializable(with = FlexibleStringSerializer::class) val token: String = "",
    @SerialName("random") @Serializable(with = FlexibleStringSerializer::class) val random: String = ""
)
