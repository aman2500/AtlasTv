package com.tvapp.di

import android.content.Context
import com.tvapp.data.companion.LocalSetupServer
import com.tvapp.data.local.TvAppDatabase
import com.tvapp.data.stalker.StalkerApiClient
import com.tvapp.data.stalker.StalkerEndpointResolver
import com.tvapp.data.stalker.StalkerProfileConfig
import com.tvapp.data.stalker.StalkerSessionManager
import com.tvapp.data.tmdb.TmdbClient
import com.tvapp.data.tmdb.TmdbTokenStore
import com.tvapp.data.update.GitHubReleaseUpdater
import com.tvapp.domain.CatalogSyncRepository
import com.tvapp.domain.PinRepository
import com.tvapp.domain.PlatformEnrichmentRepository
import com.tvapp.domain.SearchEngine
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class AppContainer(context: Context) {
    val db: TvAppDatabase = TvAppDatabase.getInstance(context)

    // Bulk streaming client sized for 12 MB+ get_all_channels catalog syncs
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    // Fast interactive RPC client for create_link, get_short_epg, get_ordered_list (shares pool & dispatcher)
    val apiHttpClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    // Dedicated streaming media client with its own ConnectionPool & Dispatcher so background
    // catalog/TMDB calls never contend with HLS/MP4 segment fetches and CDN sockets stay warm.
    val mediaHttpClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 6
        })
        .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val endpointResolver = StalkerEndpointResolver(apiHttpClient)

    val sessionManager = StalkerSessionManager(
        httpClient = apiHttpClient,
        endpointResolver = endpointResolver,
        initialProfile = StalkerProfileConfig(
            portalUrl = "http://demo.local/c/",
            macAddress = "00:1A:79:00:00:00",
            isDemo = true
        ),
        bulkHttpClient = httpClient
    )

    val apiClient = StalkerApiClient(sessionManager)
    val tmdbTokenStore = TmdbTokenStore(context)
    val audioSyncStore = com.tvapp.ui.player.AudioSyncStore(context)
    val tmdbClient = TmdbClient(
        httpClient = apiHttpClient,
        tokenProvider = { tmdbTokenStore.getEffectiveToken() }
    )
    val enrichmentRepository = PlatformEnrichmentRepository(db, tmdbClient, tmdbTokenStore)
    val searchEngine = SearchEngine(db, apiClient, tmdbClient)
    val pinRepository = PinRepository(db)
    val syncRepository = CatalogSyncRepository(db, apiClient)
    val setupServer = LocalSetupServer(context = context.applicationContext, port = 8765)
    val releaseUpdater = GitHubReleaseUpdater(apiHttpClient = apiHttpClient, downloadHttpClient = httpClient)
}
