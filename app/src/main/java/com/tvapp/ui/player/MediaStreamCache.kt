package com.tvapp.ui.player

import android.content.Context
import android.os.StatFs
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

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
                SimpleCache(dir, LeastRecentlyUsedCacheEvictor(capBytes), dbProvider).also {
                    cache = it
                    PlaybackDiagnostics.log(
                        "TvAppCache",
                        "Initialized VOD SimpleCache cap=${capBytes / (1024 * 1024)}MB free=${freeBytes / (1024 * 1024)}MB"
                    )
                }
            }.onFailure { err ->
                PlaybackDiagnostics.log("TvAppCache", "SimpleCache init failed: ${err.message}")
            }.getOrNull()
        }
    }

    fun buildVodDataSourceFactory(
        context: Context,
        upstreamFactory: DataSource.Factory
    ): DataSource.Factory {
        val simpleCache = getOrCreate(context) ?: return upstreamFactory
        val writeSink = CacheDataSink.Factory()
            .setCache(simpleCache)
            .setFragmentSize(CACHE_FRAGMENT_BYTES)
        return CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setCacheWriteDataSinkFactory(writeSink)
            .setCacheKeyFactory(tokenStrippingKeyFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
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
