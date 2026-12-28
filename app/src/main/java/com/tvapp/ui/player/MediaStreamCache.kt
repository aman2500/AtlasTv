package com.tvapp.ui.player

import android.content.Context
import android.net.Uri
import android.os.StatFs
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.EOFException
import java.io.File
import java.util.Locale

data class DiskCacheStats(
    val usedBytes: Long,
    val maxBytes: Long,
    val availableDiskBytes: Long
)

/**
 * Process-wide Media3 SimpleCache (up to 400 MB LRU) for VOD Movies & Series streams.
 *
 * - Dynamically respects device free space (always leaves at least 500 MB free on disk;
 *   if a low-storage Fire TV Stick has < 600 MB free, safely disables disk caching).
 * - Strips ephemeral Stalker/CDN query tokens from cache keys so fresh-link retries still
 *   hit already-downloaded HLS segments / MP4 chunks on disk.
 * - Intentionally bypassed for infinite Live TV streams to avoid unnecessary TV flash wear.
 */
@OptIn(UnstableApi::class)
object MediaStreamCache {
    const val TARGET_MAX_CACHE_BYTES = 400L * 1024L * 1024L // 400 MB
    const val MIN_DISK_RESERVE_BYTES = 500L * 1024L * 1024L // Always keep >= 500 MB free on TV
    const val MIN_USEFUL_CACHE_BYTES = 64L * 1024L * 1024L  // Below 64 MB, stay RAM-only
    private const val CACHE_FRAGMENT_BYTES = 2L * 1024L * 1024L // 2 MB fragments for fast VOD seeking
    private const val CACHE_DIR_NAME = "media_stream_cache"

    private val lock = Any()
    @Volatile
    private var cache: SimpleCache? = null
    @Volatile
    private var configuredMaxBytes: Long = 0L

    /**
     * Pure helper: computes a safe LRU cache cap given current free space on `cacheDir`.
     */
    fun computeDiskCacheBytes(availableBytes: Long): Long {
        if (availableBytes <= MIN_DISK_RESERVE_BYTES) return 0L
        val safeBudget = (availableBytes - MIN_DISK_RESERVE_BYTES).coerceAtMost(TARGET_MAX_CACHE_BYTES)
        return if (safeBudget >= MIN_USEFUL_CACHE_BYTES) safeBudget else 0L
    }

    /**
     * Strips ephemeral query parameters (`?token=...&play_token=...`) from cache keys while
     * preserving host, port, and path so fresh-link retries reuse cached VOD segments.
     */
    fun stableCacheKey(rawUri: String): String {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty()) return trimmed
        val parsed = trimmed.toHttpUrlOrNull()
        if (parsed != null) {
            val portPart = if ((parsed.scheme == "http" && parsed.port == 80) ||
                (parsed.scheme == "https" && parsed.port == 443)
            ) "" else ":${parsed.port}"
            return "${parsed.scheme}://${parsed.host}$portPart${parsed.encodedPath}"
        }
        return trimmed.substringBefore('?').substringBefore('#')
    }

    /**
     * Returns true for manifests, playlists, encryption keys, and non-HTTP URIs that MUST bypass
     * the disk cache and always fetch fresh from the server.
     *
     * Caching HLS `.m3u8` / DASH `.mpd` playlists under a token-stripped key breaks token-gated
     * VOD servers (e.g. `X-Vod-Error: auth_missing_token` / HTTP 403): on resume or fresh-link
     * retry, serving the stale cached playlist skips sending the new `?token=` to the edge server
     * and replays expired segment URLs.
     */
    fun shouldBypassDiskCache(rawUri: String): Boolean {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty()) return true
        val lower = trimmed.lowercase(Locale.US)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return true

        val parsed = trimmed.toHttpUrlOrNull()
        val path = (parsed?.encodedPath ?: lower.substringBefore('?').substringBefore('#'))
            .lowercase(Locale.US)
        val query = (parsed?.encodedQuery ?: lower.substringAfter('?', "").substringBefore('#'))
            .lowercase(Locale.US)

        if (MANIFEST_EXTENSIONS.any { path.endsWith(it) } ||
            path.endsWith("/manifest") ||
            path.endsWith("/playlist") ||
            path.contains(".m3u8") ||
            path.contains(".mpd")
        ) {
            return true
        }

        // Known media segment / container extensions are always safe to cache on disk.
        if (MEDIA_SEGMENT_EXTENSIONS.any { path.endsWith(it) }) {
            return false
        }

        // Extensionless manifest endpoints (e.g. /play/123?format=m3u8 or /chunklist).
        return query.contains("m3u8") ||
            query.contains("mpd") ||
            path.contains("chunklist") ||
            path.contains("manifest") ||
            path.contains("playlist")
    }

    private val MANIFEST_EXTENSIONS = listOf(".m3u8", ".m3u", ".mpd", ".ism", ".isml", ".key")
    private val MEDIA_SEGMENT_EXTENSIONS = listOf(
        ".ts", ".m2ts", ".m4s", ".mp4", ".m4v", ".m4a", ".mkv", ".avi", ".mov",
        ".webm", ".mpg", ".mpeg", ".aac", ".mp3", ".flac", ".ogg", ".opus",
        ".fmp4", ".cmfv", ".cmfa", ".vtt", ".srt"
    )

    private val tokenStrippingKeyFactory = CacheKeyFactory { dataSpec: DataSpec ->
        dataSpec.key ?: stableCacheKey(dataSpec.uri.toString())
    }

    fun getOrCreate(context: Context): SimpleCache? {
        cache?.let { return it }
        return synchronized(lock) {
            cache?.let { return it }
            val dir = File(context.applicationContext.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }
            val freeBytes = queryAvailableBytes(dir)
            val capBytes = computeDiskCacheBytes(freeBytes)
            configuredMaxBytes = capBytes
            if (capBytes <= 0L) {
                PlaybackDiagnostics.log(
                    "TvAppCache",
                    "Disk cache disabled (low free space=${freeBytes / (1024 * 1024)}MB)"
                )
                return null
            }
            runCatching {
                val dbProvider = StandaloneDatabaseProvider(context.applicationContext)
                SimpleCache(dir, LeastRecentlyUsedCacheEvictor(capBytes), dbProvider).also { created ->
                    cache = created
                    val purged = purgeBypassedKeysLocked(created)
                    PlaybackDiagnostics.log(
                        "TvAppCache",
                        "Initialized VOD SimpleCache cap=${capBytes / (1024 * 1024)}MB free=${freeBytes / (1024 * 1024)}MB${if (purged > 0) " purgedManifests=$purged" else ""}"
                    )
                }
            }.onFailure { err ->
                PlaybackDiagnostics.log("TvAppCache", "SimpleCache init failed: ${err.message}")
            }.getOrNull()
        }
    }

    private fun purgeBypassedKeysLocked(simpleCache: SimpleCache): Int {
        var removed = 0
        for (key in simpleCache.keys.toList()) {
            if (shouldBypassDiskCache(key)) {
                runCatching {
                    simpleCache.removeResource(key)
                    removed++
                }
            }
        }
        return removed
    }

    fun buildVodDataSourceFactory(
        context: Context,
        upstreamFactory: DataSource.Factory
    ): DataSource.Factory {
        val simpleCache = getOrCreate(context) ?: return upstreamFactory
        val writeSink = CacheDataSink.Factory()
            .setCache(simpleCache)
            .setFragmentSize(CACHE_FRAGMENT_BYTES)
        val cacheFactory = CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setCacheWriteDataSinkFactory(writeSink)
            .setCacheKeyFactory(tokenStrippingKeyFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        return DataSource.Factory {
            ManifestBypassDataSource(
                cacheDataSource = cacheFactory.createDataSource(),
                directDataSource = upstreamFactory.createDataSource()
            )
        }
    }

    /**
     * Routes manifests/playlists/keys directly to upstream so fresh `?token=` auth handshakes
     * are never shadowed by stale disk cache entries, while caching actual media segments/files.
     */
    private class ManifestBypassDataSource(
        private val cacheDataSource: DataSource,
        private val directDataSource: DataSource
    ) : DataSource {
        private var activeDataSource: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            cacheDataSource.addTransferListener(transferListener)
            directDataSource.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val chosen = if (shouldBypassDiskCache(dataSpec.uri.toString())) {
                directDataSource
            } else {
                cacheDataSource
            }
            activeDataSource = chosen
            return chosen.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            return activeDataSource?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
        }

        override fun getUri(): Uri? = activeDataSource?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            activeDataSource?.responseHeaders ?: emptyMap()

        override fun close() {
            try {
                activeDataSource?.close()
            } finally {
                activeDataSource = null
            }
        }
    }

    /**
     * Evicts a single media URI's cached chunks from SimpleCache (e.g. after a corrupted/truncated
     * chunk or ParserException) without wiping the rest of the 400 MB LRU cache.
     */
    fun evictUri(rawUri: String): Boolean {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty() || shouldBypassDiskCache(trimmed)) return false
        val key = stableCacheKey(trimmed)
        if (key.isBlank()) return false
        val removed = synchronized(lock) {
            val active = cache ?: return false
            if (!active.keys.contains(key)) return false
            runCatching {
                active.removeResource(key)
                true
            }.getOrDefault(false)
        }
        if (removed) {
            PlaybackDiagnostics.log("TvAppCache", "Evicted failed VOD cache entry key=${PlaybackDiagnostics.redactStreamUrl(key)}")
        }
        return removed
    }

    /**
     * Returns true when a VOD playback error indicates a potentially corrupted, truncated, or
     * stale cached resource that should be evicted before retrying.
     */
    fun shouldEvictOnPlaybackError(errorCode: Int, cause: Throwable?): Boolean {
        if (errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
        ) {
            return true
        }
        var cur = cause
        while (cur != null) {
            if (cur is ParserException || cur is EOFException || cur is Cache.CacheException) {
                return true
            }
            if (cur is HttpDataSource.InvalidResponseCodeException &&
                cur.responseCode in setOf(403, 404, 410, 416)
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    fun stats(context: Context): DiskCacheStats {
        val dir = File(context.applicationContext.cacheDir, CACHE_DIR_NAME)
        val avail = queryAvailableBytes(if (dir.exists()) dir else context.applicationContext.cacheDir)
        val active = cache
        val used = active?.cacheSpace ?: directorySize(dir)
        val max = if (configuredMaxBytes > 0L) configuredMaxBytes else computeDiskCacheBytes(avail)
        return DiskCacheStats(usedBytes = used, maxBytes = max, availableDiskBytes = avail)
    }

    fun clearCache(context: Context): Long {
        val freed = synchronized(lock) {
            val active = cache
            if (active != null) {
                val before = active.cacheSpace
                active.keys.toList().forEach { key ->
                    runCatching { active.removeResource(key) }
                }
                (before - active.cacheSpace).coerceAtLeast(0L)
            } else {
                val dir = File(context.applicationContext.cacheDir, CACHE_DIR_NAME)
                val before = directorySize(dir)
                runCatching { dir.deleteRecursively() }
                before
            }
        }
        PlaybackDiagnostics.log("TvAppCache", "Cleared VOD disk cache freed=${freed / (1024 * 1024)}MB")
        return freed
    }

    private fun queryAvailableBytes(dir: File): Long = runCatching {
        StatFs(dir.path).availableBytes
    }.getOrDefault(0L)

    private fun directorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
