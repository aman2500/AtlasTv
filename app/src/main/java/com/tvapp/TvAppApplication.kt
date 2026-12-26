package com.tvapp

import android.app.Application
import android.util.Log
import coil.Coil
import coil.EventListener
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.annotation.ExperimentalCoilApi
import coil.disk.DiskCache
import coil.request.ErrorResult
import coil.request.ImageRequest
import com.tvapp.di.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI

class TvAppApplication : Application(), ImageLoaderFactory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun newImageLoader(): ImageLoader {
        val imageHttpClient = container.httpClient.newBuilder()
            .addInterceptor { chain ->
                val original = chain.request()
                val req = if (original.header("User-Agent") == null) {
                    original.newBuilder()
                        .header(
                            "User-Agent",
                            "Mozilla/5.0 (Linux; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
                        )
                        .build()
                } else original
                chain.proceed(req)
            }
            .build()

        return ImageLoader.Builder(this)
            .okHttpClient(imageHttpClient)
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve(COIL_CACHE_DIR))
                    .maxSizeBytes(MAX_DISK_CACHE_BYTES)
                    .build()
            }
            .eventListener(object : EventListener {
                override fun onError(request: ImageRequest, result: ErrorResult) {
                    val dataStr = request.data.toString()
                    val safeUrl = runCatching {
                        val u = URI(dataStr)
                        "${u.scheme}://${u.host}${u.path}"
                    }.getOrDefault(dataStr.take(120))
                    val err = result.throwable
                    Log.w("TvAppImage", "Failed to load $safeUrl: ${err::class.simpleName}: ${err.message}")
                }
            })
            .crossfade(true)
            .respectCacheHeaders(false)
            .build()
    }

    @OptIn(ExperimentalCoilApi::class)
    suspend fun clearImageCache(): Long = withContext(Dispatchers.IO) {
        val loader = Coil.imageLoader(this@TvAppApplication)
        val beforeBytes = loader.diskCache?.size ?: 0L
        runCatching { loader.memoryCache?.clear() }
        runCatching { loader.diskCache?.clear() }
        beforeBytes
    }

    companion object {
        private const val COIL_CACHE_DIR = "coil_image_cache"
        const val MAX_DISK_CACHE_BYTES = 50L * 1024L * 1024L // 50 MB LRU cap
    }
}
