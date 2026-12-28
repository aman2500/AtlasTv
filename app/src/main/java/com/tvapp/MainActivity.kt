package com.tvapp

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.media3.exoplayer.ExoPlayer
import com.tvapp.data.companion.CompanionDiagnosticStep
import com.tvapp.data.companion.CompanionHiddenCategory
import com.tvapp.data.companion.CompanionNowPlayingDto
import com.tvapp.data.companion.CompanionProfileDto
import com.tvapp.data.companion.CompanionSearchItem
import com.tvapp.data.companion.CompanionStatusResponse
import com.tvapp.data.companion.SubmittedProfilePayload
import com.tvapp.data.local.CategoryEntity
import com.tvapp.data.local.CategoryType
import com.tvapp.data.local.ChannelEntity
import com.tvapp.data.local.EpgProgramEntity
import com.tvapp.data.local.MediaItemEntity
import com.tvapp.data.local.PinEntityType
import com.tvapp.data.local.PinnedItemEntity
import com.tvapp.data.local.ProfileEntity
import com.tvapp.data.local.RecentSearchEntity
import com.tvapp.data.local.WatchProgressEntity
import com.tvapp.data.stalker.DiagnosticStepResult
import com.tvapp.data.stalker.StalkerEpisode
import com.tvapp.data.stalker.StalkerSeason
import com.tvapp.data.tmdb.StreamingPlatform
import com.tvapp.data.tmdb.TmdbPlatformNormalizer
import com.tvapp.data.update.ApkInstallEvent
import com.tvapp.data.update.ApkSessionInstaller
import com.tvapp.data.update.PendingUpdateState
import com.tvapp.domain.MediaSearchHit
import com.tvapp.domain.NameNormalizer
import com.tvapp.domain.SearchAutocomplete
import com.tvapp.domain.SearchEngine.Companion.toEntity
import com.tvapp.domain.SearchFilter
import com.tvapp.domain.SearchResultsState
import com.tvapp.domain.SearchVariantGrouper
import com.tvapp.domain.SportLeague
import com.tvapp.domain.SportsMatcher
import com.tvapp.domain.runSuspendCatching
import com.tvapp.ui.sports.SportsScreen
import com.tvapp.ui.components.ExitConfirmDialog
import com.tvapp.ui.components.PinActionDialog
import com.tvapp.ui.components.PinTarget
import com.tvapp.ui.components.SectionQuickSearchOverlay
import com.tvapp.ui.home.CustomShelfUi
import com.tvapp.ui.home.HomeScreen
import com.tvapp.ui.home.HomeUiState
import com.tvapp.ui.live.LiveTvScreen
import com.tvapp.ui.navigation.TvAppShell
import com.tvapp.ui.navigation.TvDestination
import com.tvapp.ui.player.ActivePlayerRegistry
import com.tvapp.ui.player.MediaStreamCache
import com.tvapp.ui.player.PlaybackDiagnostics
import com.tvapp.ui.player.PlaybackRequest
import com.tvapp.ui.player.PlayerScreen
import com.tvapp.ui.player.StreamLinkPreResolver
import com.tvapp.ui.search.PhoneCompanionQrDialog
import com.tvapp.ui.search.SearchScreen
import com.tvapp.ui.settings.SettingsScreen
import com.tvapp.ui.state.ActiveModal
import com.tvapp.ui.state.PlaybackState
import com.tvapp.ui.state.SeriesDetailState
import com.tvapp.ui.theme.TvAppTheme
import com.tvapp.ui.vod.SeriesDetailScreen
import com.tvapp.ui.vod.VodBrowseScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {
    private var openSearchCallback: (() -> Unit)? = null
    private var overlayBackHandler: (() -> Boolean)? = null
    private var consumedOverlayBack: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as TvAppApplication).container

        setContent {
            TvAppTheme {
                TvAppRoot(
                    container = container,
                    registerSearchKeyHandler = { cb -> openSearchCallback = cb },
                    registerOverlayBackHandler = { cb -> overlayBackHandler = cb },
                    onExitToLauncher = {
                        ActivePlayerRegistry.releaseAll()
                        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_HOME)
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        runCatching { startActivity(homeIntent) }
                        runCatching { moveTaskToBack(true) }
                        finish()
                    }
                )
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE || code == KeyEvent.KEYCODE_BUTTON_B) {
            val handler = overlayBackHandler
            if (handler != null) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    if (handler.invoke()) {
                        consumedOverlayBack = true
                        return true
                    }
                } else if (event.action == KeyEvent.ACTION_UP && consumedOverlayBack) {
                    consumedOverlayBack = false
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            consumedOverlayBack = false
        }
    }

    override fun onStop() {
        super.onStop()
        ActivePlayerRegistry.releaseAllPreviews()
    }

    override fun onDestroy() {
        ActivePlayerRegistry.releaseAll()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_SEARCH) {
            openSearchCallback?.invoke()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}

@Composable
private fun TvAppRoot(
    container: com.tvapp.di.AppContainer,
    registerSearchKeyHandler: (() -> Unit) -> Unit,
    registerOverlayBackHandler: ((() -> Boolean)?) -> Unit,
    onExitToLauncher: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val db = container.db
    val apiClient = container.apiClient
    val pinRepo = container.pinRepository
    val syncRepo = container.syncRepository
    val searchEngine = container.searchEngine
    val setupServer = container.setupServer

    val context = LocalContext.current
    var destination by remember { mutableStateOf(TvDestination.HOME) }
    val navBackStack = remember { mutableStateListOf<TvDestination>() }
    var activeProfile by remember { mutableStateOf<ProfileEntity?>(null) }
    var activeModal by remember { mutableStateOf<ActiveModal>(ActiveModal.None) }
    var restoreFocusTick by remember { mutableIntStateOf(0) }
    var focusContentTick by remember { mutableIntStateOf(0) }
    var rootHasFocus by remember { mutableStateOf(false) }
    var resumeTick by remember { mutableIntStateOf(0) }
    val sidebarSelectedFocusRequester = remember { FocusRequester() }
    val contentFocusRequester = remember { FocusRequester() }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun navigateTo(dest: TvDestination, pushHistory: Boolean = true) {
        if (dest != TvDestination.LIVE && dest != TvDestination.SPORTS) {
            ActivePlayerRegistry.releaseAllPreviews()
        }
        if (dest != destination) {
            if (pushHistory) {
                navBackStack.remove(destination)
                navBackStack.add(destination)
                if (navBackStack.size > 10) navBackStack.removeAt(0)
            }
            destination = dest
        }
        focusContentTick++
    }

    LaunchedEffect(focusContentTick) {
        if (focusContentTick > 0) {
            delay(40L)
            runCatching { contentFocusRequester.requestFocus() }
        }
    }

    // Explicit playback state machine
    var playbackState by remember { mutableStateOf<PlaybackState>(PlaybackState.Idle) }
    var handoffPreview by remember { mutableStateOf<Pair<String, ExoPlayer>?>(null) }
    var playerBackInterceptor by remember { mutableStateOf<(() -> Boolean)?>(null) }
    val lastPreviewStream = remember { mutableStateOf<Pair<String, String>?>(null) }
    var inFlightPreviewResolve by remember { mutableStateOf<Pair<String, Deferred<String?>>?>(null) }
    val linkPreResolver = remember { StreamLinkPreResolver() }
    val shortEpgJob = remember { mutableStateOf<Job?>(null) }
    var resolveStreamJob by remember { mutableStateOf<Job?>(null) }

    fun closePlayback() {
        resolveStreamJob?.cancel()
        resolveStreamJob = null
        playerBackInterceptor = null
        val wasOpen = playbackState !is PlaybackState.Idle || handoffPreview != null
        handoffPreview = null
        playbackState = PlaybackState.Idle
        if (wasOpen) {
            ActivePlayerRegistry.releaseAll()
        }
    }

    // Search state
    var searchQuery by remember { mutableStateOf("") }
    var searchFilter by remember { mutableStateOf(SearchFilter.ALL) }
    var searchResults by remember { mutableStateOf(SearchResultsState()) }
    var searchSubmitTick by remember { mutableIntStateOf(0) }
    var lastSubmittedQuery by remember { mutableStateOf("") }
    val lastHandledSubmitTick = remember { intArrayOf(0) }

    // Live TV / VOD navigation state
    var selectedLiveCategory by remember { mutableStateOf<String?>(null) }
    var selectedVodCategory by remember { mutableStateOf<String?>(null) }
    var selectedSeriesCategory by remember { mutableStateOf<String?>(null) }
    var vodMovies by remember { mutableStateOf<List<MediaItemEntity>>(emptyList()) }
    var vodSeries by remember { mutableStateOf<List<MediaItemEntity>>(emptyList()) }
    val vodPagesByCategory = remember { mutableStateMapOf<String, Int>() }
    val seriesPagesByCategory = remember { mutableStateMapOf<String, Int>() }
    val vodTotalByCategory = remember { mutableStateMapOf<String, Int>() }
    val seriesTotalByCategory = remember { mutableStateMapOf<String, Int>() }
    val vodExhaustedCategories = remember { mutableStateMapOf<String, Boolean>() }
    val seriesExhaustedCategories = remember { mutableStateMapOf<String, Boolean>() }
    var vodLoadError by remember { mutableStateOf<String?>(null) }
    var seriesLoadError by remember { mutableStateOf<String?>(null) }
    var isLoadingMoreVod by remember { mutableStateOf(false) }
    var isLoadingMoreSeries by remember { mutableStateOf(false) }

    // Per-section quick search queries & live portal results
    var liveSearchQuery by remember { mutableStateOf("") }
    var sportsSearchQuery by remember { mutableStateOf("") }
    var moviesSearchQuery by remember { mutableStateOf("") }
    var seriesSearchQuery by remember { mutableStateOf("") }
    var moviesSectionSearchResults by remember { mutableStateOf<List<MediaItemEntity>>(emptyList()) }
    var seriesSectionSearchResults by remember { mutableStateOf<List<MediaItemEntity>>(emptyList()) }
    var isSearchingMovies by remember { mutableStateOf(false) }
    var isSearchingSeries by remember { mutableStateOf(false) }

    // Explicit series detail state machine
    var seriesDetailState by remember { mutableStateOf<SeriesDetailState>(SeriesDetailState.Closed) }
    var seriesLoadJob by remember { mutableStateOf<Job?>(null) }
    var episodesLoadJob by remember { mutableStateOf<Job?>(null) }
    var loadMoreVodJob by remember { mutableStateOf<Job?>(null) }
    var loadMoreSeriesJob by remember { mutableStateOf<Job?>(null) }

    fun closeSeriesDetail() {
        seriesLoadJob?.cancel()
        seriesLoadJob = null
        episodesLoadJob?.cancel()
        episodesLoadJob = null
        seriesDetailState = SeriesDetailState.Closed
    }

    fun dismissAllOverlays(closePlayer: Boolean = true, closeSeries: Boolean = true) {
        activeModal = ActiveModal.None
        if (closePlayer) closePlayback()
        if (closeSeries) closeSeriesDetail()
    }

    var cacheStatusMessage by remember { mutableStateOf("") }
    var tmdbStatusMessage by remember { mutableStateOf("") }
    val tmdbTokenStore = container.tmdbTokenStore
    val enrichmentRepo = container.enrichmentRepository
    var tmdbCustomToken by remember { mutableStateOf(tmdbTokenStore.getCustomOverride()) }
    var tmdbTokenHint by remember { mutableStateOf(tmdbTokenStore.maskedHint()) }
    var selectedMoviePlatform by remember { mutableStateOf(StreamingPlatform.ALL) }
    var selectedSeriesPlatform by remember { mutableStateOf(StreamingPlatform.ALL) }
    var isDiscoveringMovies by remember { mutableStateOf(false) }
    var isDiscoveringSeries by remember { mutableStateOf(false) }
    var movieDiscoverMessage by remember { mutableStateOf("") }
    var seriesDiscoverMessage by remember { mutableStateOf("") }
    val discoverPageByPlatform = remember { mutableStateMapOf<String, Int>() }
    val discoverExhaustedByPlatform = remember { mutableStateMapOf<String, Boolean>() }
    val enrichmentsByKey by remember {
        enrichmentRepo.observeAllByKey()
    }.collectAsState(initial = emptyMap())

    // Settings / Diagnostics state
    var diagnostics by remember { mutableStateOf<List<DiagnosticStepResult>>(emptyList()) }
    var isRunningDiagnostics by remember { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var syncStatusMessage by remember { mutableStateOf("") }
    var profileOpJob by remember { mutableStateOf<Job?>(null) }
    var diagnosticsJob by remember { mutableStateOf<Job?>(null) }
    var incomingSetupPayload by remember { mutableStateOf<SubmittedProfilePayload?>(null) }
    val qrSetupUrl by setupServer.setupUrl.collectAsState()
    val fetchedVodCategories = remember { mutableSetOf<String>() }
    val fetchedSeriesCategories = remember { mutableSetOf<String>() }

    fun clearMediaPaginationCaches() {
        fetchedVodCategories.clear()
        fetchedSeriesCategories.clear()
        vodPagesByCategory.clear()
        seriesPagesByCategory.clear()
        vodTotalByCategory.clear()
        seriesTotalByCategory.clear()
        vodExhaustedCategories.clear()
        seriesExhaustedCategories.clear()
        discoverPageByPlatform.clear()
        discoverExhaustedByPlatform.clear()
        vodLoadError = null
        seriesLoadError = null
    }

    suspend fun saveAndSyncProfile(
        name: String,
        portalUrl: String,
        mac: String,
        stbModel: String,
        sn: String,
        deviceId: String,
        deviceId2: String,
        sig: String,
        timezone: String = "America/Chicago"
    ) {
        profileOpJob?.cancel()
        diagnosticsJob?.cancel()
        isRunningDiagnostics = false
        isSyncing = true
        syncStatusMessage = "Connecting & syncing portal..."
        clearMediaPaginationCaches()
        val prevActive = activeProfile?.takeIf { !it.isDemo }
        val existingId = prevActive?.id ?: 0L
        val normalizedUrl = portalUrl.trim()
        val normalizedMac = mac.trim().uppercase()
        val portalChanged = prevActive != null &&
            (!prevActive.portalUrl.equals(normalizedUrl, ignoreCase = true) ||
                !prevActive.macAddress.equals(normalizedMac, ignoreCase = true))

        val newId = db.profileDao().activateProfile(
            ProfileEntity(
                id = existingId,
                name = name.ifBlank { "My IPTV" },
                portalUrl = normalizedUrl,
                macAddress = normalizedMac,
                stbModel = stbModel.ifBlank { "MAG424" },
                serialNumber = sn.trim(),
                deviceId = deviceId.trim(),
                deviceId2 = deviceId2.trim(),
                signature = sig.trim(),
                timezone = timezone.ifBlank { "America/Chicago" },
                isActive = true,
                isDemo = false
            )
        )
        if (portalChanged) {
            syncRepo.clearPortalCatalogData(newId)
            selectedLiveCategory = null
            selectedVodCategory = null
            selectedSeriesCategory = null
            lastPreviewStream.value = null
            vodMovies = emptyList()
            vodSeries = emptyList()
        }
        val saved = db.profileDao().getById(newId)!!
        activeProfile = saved
        try {
            val res = syncRepo.syncLiveCatalog(saved)
            if (activeProfile?.id == newId) {
                activeProfile = db.profileDao().getById(newId) ?: saved
                vodMovies = withContext(Dispatchers.IO) { db.mediaItemDao().getByType(newId, CategoryType.VOD) }
                vodSeries = withContext(Dispatchers.IO) { db.mediaItemDao().getByType(newId, CategoryType.SERIES) }
                syncStatusMessage = "Synced ${res.channelsCount} channels, ${res.liveCategoriesCount} live groups, ${res.vodCategoriesCount} movie groups"
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            if (activeProfile?.id == newId) {
                syncStatusMessage = "Sync error: ${err.message}"
            }
        } finally {
            if (activeProfile?.id == newId) {
                isSyncing = false
            }
        }
    }

    fun triggerCatalogSync() {
        val p = activeProfile ?: return
        profileOpJob?.cancel()
        profileOpJob = scope.launch {
            isSyncing = true
            syncStatusMessage = "Refreshing catalog..."
            fetchedVodCategories.clear()
            fetchedSeriesCategories.clear()
            try {
                val res = syncRepo.syncLiveCatalog(p)
                if (activeProfile?.id == p.id) {
                    activeProfile = db.profileDao().getById(p.id) ?: p
                    vodMovies = withContext(Dispatchers.IO) { db.mediaItemDao().getByType(p.id, CategoryType.VOD) }
                    vodSeries = withContext(Dispatchers.IO) { db.mediaItemDao().getByType(p.id, CategoryType.SERIES) }
                    syncStatusMessage = "Synced ${res.channelsCount} channels & ${res.vodCategoriesCount} movie groups"
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                if (activeProfile?.id == p.id) {
                    syncStatusMessage = "Failed: ${err.message}"
                }
            } finally {
                isSyncing = false
            }
        }
    }

    fun triggerDiagnostics() {
        val p = activeProfile ?: return
        diagnosticsJob?.cancel()
        diagnosticsJob = scope.launch {
            isRunningDiagnostics = true
            diagnostics = emptyList()
            try {
                with(syncRepo) { apiClient.updateProfile(p.toStalkerConfig()) }
                val res = if (p.isDemo) {
                    listOf(
                        DiagnosticStepResult("Demo Mode", true, "Enter your StbEmu URL & MAC above to test a live portal", 1L)
                    )
                } else {
                    apiClient.runDiagnostics()
                }
                if (activeProfile?.id == p.id) {
                    diagnostics = res
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (activeProfile?.id == p.id) {
                    diagnostics = listOf(DiagnosticStepResult("Diagnostics", false, e.message ?: "Failed", 0L))
                }
            } finally {
                isRunningDiagnostics = false
            }
        }
    }

    fun switchToDemoProfile() {
        profileOpJob?.cancel()
        diagnosticsJob?.cancel()
        isRunningDiagnostics = false
        isSyncing = false
        dismissAllOverlays()
        profileOpJob = scope.launch {
            fetchedVodCategories.clear()
            fetchedSeriesCategories.clear()
            selectedLiveCategory = null
            selectedVodCategory = null
            selectedSeriesCategory = null
            lastPreviewStream.value = null
            val demo = syncRepo.switchToDemoProfile()
            with(syncRepo) { apiClient.updateProfile(demo.toStalkerConfig()) }
            activeProfile = demo
            syncStatusMessage = "Switched to Demo Mode."
        }
    }

    var pendingApkUpdateFile by remember { mutableStateOf<java.io.File?>(null) }
    var pendingUpdate by remember { mutableStateOf<PendingUpdateState>(PendingUpdateState.None) }
    var isCheckingUpdates by remember { mutableStateOf(false) }
    var lastGitHubCheckWallMs by remember { mutableStateOf(0L) }
    var updateStatusMessage by remember { mutableStateOf("") }
    var githubRepo by remember { mutableStateOf(tmdbTokenStore.getGitHubRepo()) }

    fun launchApkInstaller(apkFile: java.io.File) {
        closePlayback()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                pendingApkUpdateFile = apkFile
                Toast.makeText(
                    context,
                    "Enable 'Install unknown apps' for AtlasTV, then press Back to install.",
                    Toast.LENGTH_LONG
                ).show()
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(settingsIntent) }
                    .onFailure {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
            } else {
                pendingApkUpdateFile = null
                updateStatusMessage = "Launching compact installer…"
                scope.launch {
                    val res = ApkSessionInstaller.install(context, apkFile)
                    if (res.isFailure) {
                        val msg = res.exceptionOrNull()?.message ?: "unknown error"
                        updateStatusMessage = "Install failed: $msg"
                        Toast.makeText(context, "Failed to launch installer: $msg", Toast.LENGTH_LONG).show()
                    }
                }
            }
        } catch (ex: Exception) {
            updateStatusMessage = "Install failed: ${ex.message ?: "unknown error"}"
            Toast.makeText(
                context,
                "Failed to launch installer: ${ex.message ?: "unknown error"}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    fun checkForGitHubUpdates(silent: Boolean) {
        if (isCheckingUpdates) return
        lastGitHubCheckWallMs = System.currentTimeMillis()
        scope.launch {
            isCheckingUpdates = true
            if (!silent) updateStatusMessage = "Checking GitHub ($githubRepo)…"
            val res = container.releaseUpdater.checkLatestRelease(
                repoSlug = githubRepo,
                currentVersionName = BuildConfig.VERSION_NAME
            )
            isCheckingUpdates = false
            res.onSuccess { rel ->
                if (rel != null) {
                    if (pendingUpdate !is PendingUpdateState.Downloading &&
                        (!silent || pendingUpdate !is PendingUpdateState.ReadyToInstall)
                    ) {
                        pendingUpdate = PendingUpdateState.AvailableOnGitHub(rel)
                    }
                    updateStatusMessage = "Update available: ${rel.tagName} (${rel.apkName})"
                } else if (!silent) {
                    updateStatusMessage = "You're up to date (v${BuildConfig.VERSION_NAME})."
                }
            }.onFailure { err ->
                if (!silent) {
                    updateStatusMessage = "Update check failed: ${err.message ?: "network error"}"
                }
            }
        }
    }

    fun triggerPendingUpdate() {
        when (val cur = pendingUpdate) {
            is PendingUpdateState.ReadyToInstall -> launchApkInstaller(cur.apkFile)
            is PendingUpdateState.AvailableOnGitHub -> {
                val rel = cur.release
                scope.launch {
                    pendingUpdate = PendingUpdateState.Downloading(rel.tagName, 0)
                    updateStatusMessage = "Downloading ${rel.tagName}…"
                    val dl = container.releaseUpdater.downloadReleaseApk(context, rel) { pct ->
                        pendingUpdate = PendingUpdateState.Downloading(rel.tagName, pct)
                    }
                    dl.onSuccess { file ->
                        pendingUpdate = PendingUpdateState.ReadyToInstall(
                            apkFile = file,
                            versionLabel = rel.tagName,
                            sourceLabel = "GitHub",
                            notes = rel.notes
                        )
                        updateStatusMessage = "Downloaded ${rel.tagName} — launching installer…"
                        launchApkInstaller(file)
                    }.onFailure { err ->
                        pendingUpdate = PendingUpdateState.AvailableOnGitHub(rel)
                        updateStatusMessage = "Download failed: ${err.message ?: "network error"}"
                        Toast.makeText(context, updateStatusMessage, Toast.LENGTH_LONG).show()
                    }
                }
            }
            else -> Unit
        }
    }

    LaunchedEffect(Unit) {
        launch {
            ApkSessionInstaller.events.collect { ev ->
                when (ev) {
                    ApkInstallEvent.Succeeded -> {
                        pendingUpdate = PendingUpdateState.None
                        updateStatusMessage = "Update installed!"
                    }
                    ApkInstallEvent.Cancelled -> {
                        updateStatusMessage = "Update cancelled — you can install anytime from Home or Settings."
                    }
                    is ApkInstallEvent.Failed -> {
                        updateStatusMessage = "Install failed: ${ev.message}"
                    }
                }
            }
        }
        // Silent background GitHub release check shortly after launch (never blocks cold start)
        delay(4_500L)
        checkForGitHubUpdates(silent = true)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val pending = pendingApkUpdateFile
                if (pending != null && pending.exists() &&
                    (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls())
                ) {
                    launchApkInstaller(pending)
                } else {
                    val elapsed = System.currentTimeMillis() - lastGitHubCheckWallMs
                    if (lastGitHubCheckWallMs > 0L && elapsed >= 15L * 60_000L && pendingUpdate is PendingUpdateState.None) {
                        checkForGitHubUpdates(silent = true)
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        registerSearchKeyHandler {
            dismissAllOverlays()
            when (destination) {
                TvDestination.LIVE, TvDestination.SPORTS, TvDestination.MOVIES, TvDestination.SERIES -> {
                    activeModal = ActiveModal.QuickSearch(destination)
                }
                else -> navigateTo(TvDestination.SEARCH)
            }
        }
        val profile = syncRepo.ensureDemoProfile()
        activeProfile = profile
        with(syncRepo) {
            apiClient.updateProfile(profile.toStalkerConfig())
        }
        // Keep LAN Phone Companion PWA available anytime for live phone search & remote control
        setupServer.start(scope)
        launch { enrichmentRepo.ensureCacheVersion() }
        launch {
            setupServer.submittedProfiles.collect { payload ->
                incomingSetupPayload = payload
                if (payload.autoConnect && payload.portalUrl.isNotBlank() && payload.macAddress.isNotBlank()) {
                    profileOpJob?.cancel()
                    profileOpJob = launch {
                        saveAndSyncProfile(
                            name = payload.name,
                            portalUrl = payload.portalUrl,
                            mac = payload.macAddress,
                            stbModel = payload.stbModel,
                            sn = payload.serialNumber,
                            deviceId = payload.deviceId,
                            deviceId2 = payload.deviceId2,
                            sig = payload.signature,
                            timezone = payload.timezone
                        )
                    }
                }
            }
        }
        launch {
            setupServer.remoteSearchQueries.collect { remoteQ ->
                val trimmed = remoteQ.trim()
                if (trimmed.isNotEmpty()) {
                    dismissAllOverlays()
                    when (destination) {
                        TvDestination.MOVIES -> moviesSearchQuery = trimmed
                        TvDestination.SERIES -> seriesSearchQuery = trimmed
                        TvDestination.LIVE -> liveSearchQuery = trimmed
                        TvDestination.SPORTS -> sportsSearchQuery = trimmed
                        else -> {
                            searchQuery = remoteQ
                            lastSubmittedQuery = trimmed
                            searchSubmitTick++
                            if (destination != TvDestination.SEARCH) {
                                navigateTo(TvDestination.SEARCH)
                            }
                        }
                    }
                } else {
                    when (destination) {
                        TvDestination.MOVIES -> moviesSearchQuery = ""
                        TvDestination.SERIES -> seriesSearchQuery = ""
                        TvDestination.LIVE -> liveSearchQuery = ""
                        TvDestination.SPORTS -> sportsSearchQuery = ""
                        else -> searchQuery = ""
                    }
                }
            }
        }
        launch {
            setupServer.apkUpdateRequests.collect { apkFile ->
                pendingUpdate = PendingUpdateState.ReadyToInstall(
                    apkFile = apkFile,
                    versionLabel = "New Build",
                    sourceLabel = "Wi-Fi Push"
                )
                updateStatusMessage = "Wi-Fi update received and ready to install."
                if (playbackState !is PlaybackState.Idle) {
                    // Never interrupt an active video — user can install cleanly from Home or Settings
                    Toast.makeText(
                        context,
                        "AtlasTV update ready — exit playback to install from Home or Settings.",
                        Toast.LENGTH_LONG
                    ).show()
                } else if (destination == TvDestination.SETTINGS) {
                    launchApkInstaller(apkFile)
                } else {
                    Toast.makeText(
                        context,
                        "AtlasTV update ready — select 'Install Now' on Home or Settings.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { setupServer.stop() }
    }

    val profileId = activeProfile?.id ?: 0L
    val allPins by remember(profileId) {
        pinRepo.observeAllPins(profileId)
    }.collectAsState(initial = emptyList())
    val collections by remember(profileId) {
        pinRepo.observeCollections(profileId)
    }.collectAsState(initial = emptyList())
    val hiddenCategories by remember(profileId) {
        pinRepo.observeHiddenCategories(profileId)
    }.collectAsState(initial = emptyList())
    val liveCategories by remember(profileId) {
        db.categoryDao().observeVisible(profileId, CategoryType.LIVE)
    }.collectAsState(initial = emptyList())
    val vodCategories by remember(profileId) {
        db.categoryDao().observeVisible(profileId, CategoryType.VOD)
    }.collectAsState(initial = emptyList())
    val seriesCategories by remember(profileId) {
        db.categoryDao().observeVisible(profileId, CategoryType.SERIES)
    }.collectAsState(initial = emptyList())
    val allChannels by remember(profileId) {
        db.channelDao().observeAll(profileId)
    }.collectAsState(initial = emptyList())
    val allWatchProgress by remember(profileId) {
        db.watchProgressDao().observeAllForProfile(profileId)
    }.collectAsState(initial = emptyList())
    val continueWatching by remember(profileId) {
        db.watchProgressDao().observeContinueWatching(profileId)
    }.collectAsState(initial = emptyList())
    val recentChannels by remember(profileId) {
        db.watchProgressDao().observeRecentChannels(profileId)
    }.collectAsState(initial = emptyList())
    val recentChannelTimestamps = remember(allWatchProgress) {
        allWatchProgress.filter { it.itemType == "CHANNEL" }.associate { it.itemId to it.lastPlayedAt }
    }
    val movieProgressById = remember(allWatchProgress) {
        allWatchProgress.filter { it.itemType == "MOVIE" }.associateBy { it.itemId }
    }
    val seriesProgressById = remember(allWatchProgress) {
        allWatchProgress.filter { it.itemType == "SERIES" }.associateBy { it.itemId }
    }
    val recentSearches by remember(profileId) {
        db.recentSearchDao().observeRecent(profileId)
    }.collectAsState(initial = emptyList())
    val upcomingEpg by remember(profileId) {
        db.epgDao().observeUpcoming(profileId, System.currentTimeMillis() / 1000L - 3600L)
    }.collectAsState(initial = emptyList())

    // Load cached VOD & Series lists once per profile (avoids redundant Room reads on tab switches)
    LaunchedEffect(profileId) {
        clearMediaPaginationCaches()
        if (profileId > 0L) {
            vodMovies = withContext(Dispatchers.IO) { db.mediaItemDao().getByType(profileId, CategoryType.VOD) }
            vodSeries = withContext(Dispatchers.IO) { db.mediaItemDao().getByType(profileId, CategoryType.SERIES) }
        }
    }

    // Pre-index Live TV channels by genre off the UI thread (O(1) group switching)
    val channelsByGenre by produceState<Map<String, List<ChannelEntity>>>(emptyMap(), allChannels) {
        value = withContext(Dispatchers.Default) {
            allChannels.groupBy { it.genreId }
        }
    }

    val channelById by produceState<Map<String, ChannelEntity>>(emptyMap(), allChannels) {
        value = withContext(Dispatchers.Default) {
            allChannels.associateBy { it.id }
        }
    }

    val mediaPosterById = remember(vodMovies, vodSeries) {
        buildMap {
            vodMovies.forEach { if (it.posterUrl.isNotBlank()) put(it.id, it.posterUrl) }
            vodSeries.forEach { if (it.posterUrl.isNotBlank()) put(it.id, it.posterUrl) }
        }
    }

    // Pre-classify Sports channels off the UI thread (decoupled from EPG updates)
    val precomputedSports by produceState<List<Pair<ChannelEntity, SportLeague>>>(
        emptyList(),
        allChannels,
        liveCategories
    ) {
        value = withContext(Dispatchers.Default) {
            val catTitles = liveCategories.associate { it.id to it.title }
            allChannels.mapNotNull { ch ->
                val catTitle = catTitles[ch.genreId].orEmpty()
                if (!SportsMatcher.isSportsChannel(ch.name, catTitle, "")) return@mapNotNull null
                ch to SportsMatcher.classifyLeague(ch.name, catTitle, "")
            }
        }
    }

    // Derive Most-Recent timestamps off the UI thread so browsing Live TV / Sports stays smooth
    val recentLiveCategoryTimestamps by produceState<Map<String, Long>>(
        emptyMap(),
        allWatchProgress,
        recentChannelTimestamps,
        channelById
    ) {
        value = withContext(Dispatchers.Default) {
            val map = mutableMapOf<String, Long>()
            allWatchProgress.filter { it.itemType == "CATEGORY_LIVE" }.forEach { wp ->
                map[wp.itemId] = maxOf(map[wp.itemId] ?: 0L, wp.lastPlayedAt)
            }
            recentChannelTimestamps.forEach { (chId, ts) ->
                val genreId = channelById[chId]?.genreId ?: return@forEach
                if (genreId.isNotBlank()) {
                    map[genreId] = maxOf(map[genreId] ?: 0L, ts)
                }
            }
            map
        }
    }

    val recentVodCategoryTimestamps = remember(allWatchProgress, movieProgressById, vodMovies) {
        val map = mutableMapOf<String, Long>()
        allWatchProgress.filter { it.itemType == "CATEGORY_VOD" }.forEach { wp ->
            map[wp.itemId] = maxOf(map[wp.itemId] ?: 0L, wp.lastPlayedAt)
        }
        val movieCatById = vodMovies.associate { it.id to it.categoryId }
        movieProgressById.forEach { (movieId, wp) ->
            val catId = movieCatById[movieId] ?: return@forEach
            if (catId.isNotBlank()) {
                map[catId] = maxOf(map[catId] ?: 0L, wp.lastPlayedAt)
            }
        }
        map
    }

    val recentSeriesCategoryTimestamps = remember(allWatchProgress, seriesProgressById, vodSeries) {
        val map = mutableMapOf<String, Long>()
        allWatchProgress.filter { it.itemType == "CATEGORY_SERIES" }.forEach { wp ->
            map[wp.itemId] = maxOf(map[wp.itemId] ?: 0L, wp.lastPlayedAt)
        }
        val seriesCatById = vodSeries.associate { it.id to it.categoryId }
        seriesProgressById.forEach { (seriesId, wp) ->
            val catId = seriesCatById[seriesId] ?: return@forEach
            if (catId.isNotBlank()) {
                map[catId] = maxOf(map[catId] ?: 0L, wp.lastPlayedAt)
            }
        }
        map
    }

    val recentSportLeagueTimestamps by produceState<Map<SportLeague, Long>>(
        emptyMap(),
        allWatchProgress,
        recentChannelTimestamps,
        precomputedSports
    ) {
        value = withContext(Dispatchers.Default) {
            val map = mutableMapOf<SportLeague, Long>()
            allWatchProgress.filter { it.itemType == "SPORT_LEAGUE" }.forEach { wp ->
                val lg = runCatching { SportLeague.valueOf(wp.itemId) }.getOrNull() ?: return@forEach
                map[lg] = maxOf(map[lg] ?: 0L, wp.lastPlayedAt)
            }
            precomputedSports.forEach { (ch, lg) ->
                val ts = recentChannelTimestamps[ch.id] ?: return@forEach
                map[lg] = maxOf(map[lg] ?: 0L, ts)
            }
            map
        }
    }

    fun touchRecentBucket(itemType: String, itemId: String, title: String) {
        if (profileId <= 0L || itemId.isBlank()) return
        scope.launch {
            pinRepo.saveWatchProgress(
                WatchProgressEntity(
                    profileId = profileId,
                    itemType = itemType,
                    itemId = itemId,
                    title = title,
                    lastPlayedAt = System.currentTimeMillis()
                )
            )
        }
    }

    val epgFetchedAt = remember(profileId) { mutableMapOf<String, Long>() }

    fun effectiveVodCategoryId(): String =
        selectedVodCategory ?: vodCategories.firstOrNull {
            val t = it.title.uppercase()
            t.contains("ENGLISH") && t.contains("4K")
        }?.id ?: vodCategories.firstOrNull {
            it.title.uppercase().contains("LATEST")
        }?.id ?: "*"

    fun effectiveSeriesCategoryId(): String =
        selectedSeriesCategory ?: seriesCategories.firstOrNull()?.id ?: "*"

    // Live on-demand portal fetch for selected Movie category (per-category pages, portal order preserved)
    LaunchedEffect(profileId, destination, selectedVodCategory, vodCategories.size, activeProfile?.isDemo) {
        if (profileId <= 0L || activeProfile?.isDemo != false || destination != TvDestination.MOVIES) return@LaunchedEffect
        val catId = effectiveVodCategoryId()
        if (catId in fetchedVodCategories) return@LaunchedEffect
        vodLoadError = null
        isLoadingMoreVod = true
        try {
            val now = System.currentTimeMillis()
            val page1Res = apiClient.getVodList(categoryId = catId, page = 1)
            if (page1Res.totalItems > 0) vodTotalByCategory[catId] = page1Res.totalItems
            val page1 = page1Res.items.mapIndexed { idx, it ->
                it.toEntity(
                    profileId = profileId,
                    type = if (it.isSeries) CategoryType.SERIES else CategoryType.VOD,
                    cachedAt = now,
                    fallbackCategoryId = catId,
                    portalIndex = 100 + idx
                )
            }
            if (page1.isNotEmpty()) {
                withContext(Dispatchers.IO) { db.mediaItemDao().upsertAll(page1) }
                vodMovies = withContext(Dispatchers.IO) { db.mediaItemDao().getByType(profileId, CategoryType.VOD) }
                fetchedVodCategories.add(catId)
                vodPagesByCategory[catId] = 1
            }
            val page1Exhausted = page1Res.items.isEmpty() ||
                (page1Res.totalItems > 0 && page1Res.items.size >= page1Res.totalItems)
            if (page1Exhausted) {
                vodExhaustedCategories[catId] = true
                isLoadingMoreVod = false
                return@LaunchedEffect
            }
            isLoadingMoreVod = false
            // Background prefetch page 2 appended directly below page 1
            val page2Res = apiClient.getVodList(categoryId = catId, page = 2)
            if (page2Res.totalItems > 0) vodTotalByCategory[catId] = page2Res.totalItems
            val page2 = page2Res.items.mapIndexed { idx, it ->
                it.toEntity(
                    profileId = profileId,
                    type = if (it.isSeries) CategoryType.SERIES else CategoryType.VOD,
                    cachedAt = now,
                    fallbackCategoryId = catId,
                    portalIndex = 200 + idx
                )
            }
            if (page2.isNotEmpty()) {
                withContext(Dispatchers.IO) { db.mediaItemDao().upsertAll(page2) }
                vodMovies = withContext(Dispatchers.IO) { db.mediaItemDao().getByType(profileId, CategoryType.VOD) }
                vodPagesByCategory[catId] = 2
                if (page2Res.totalItems > 0 && 2 * page2Res.maxPageItems >= page2Res.totalItems) {
                    vodExhaustedCategories[catId] = true
                }
            } else {
                vodExhaustedCategories[catId] = true
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Log.w("TvAppCatalog", "Failed to load Movie category=$catId: ${err.message}")
            vodLoadError = err.message ?: "Failed to load titles from portal."
            isLoadingMoreVod = false
        }
    }

    // Live on-demand portal fetch for selected Series category (per-category pages, portal order preserved)
    LaunchedEffect(profileId, destination, selectedSeriesCategory, seriesCategories.size, activeProfile?.isDemo) {
        if (profileId <= 0L || activeProfile?.isDemo != false || destination != TvDestination.SERIES) return@LaunchedEffect
        val catId = effectiveSeriesCategoryId()
        if (catId in fetchedSeriesCategories) return@LaunchedEffect
        seriesLoadError = null
        isLoadingMoreSeries = true
        try {
            val now = System.currentTimeMillis()
            val page1Res = apiClient.getSeriesList(categoryId = catId, page = 1)
            if (page1Res.totalItems > 0) seriesTotalByCategory[catId] = page1Res.totalItems
            val page1 = page1Res.items.mapIndexed { idx, it ->
                it.toEntity(
                    profileId = profileId,
                    type = CategoryType.SERIES,
                    cachedAt = now,
                    fallbackCategoryId = catId,
                    portalIndex = 100 + idx
                )
            }
            if (page1.isNotEmpty()) {
                withContext(Dispatchers.IO) { db.mediaItemDao().upsertAll(page1) }
                vodSeries = withContext(Dispatchers.IO) { db.mediaItemDao().getByType(profileId, CategoryType.SERIES) }
                fetchedSeriesCategories.add(catId)
                seriesPagesByCategory[catId] = 1
            }
            val page1Exhausted = page1Res.items.isEmpty() ||
                (page1Res.totalItems > 0 && page1Res.items.size >= page1Res.totalItems)
            if (page1Exhausted) {
                seriesExhaustedCategories[catId] = true
                isLoadingMoreSeries = false
                return@LaunchedEffect
            }
            isLoadingMoreSeries = false
            val page2Res = apiClient.getSeriesList(categoryId = catId, page = 2)
            if (page2Res.totalItems > 0) seriesTotalByCategory[catId] = page2Res.totalItems
            val page2 = page2Res.items.mapIndexed { idx, it ->
                it.toEntity(
                    profileId = profileId,
                    type = CategoryType.SERIES,
                    cachedAt = now,
                    fallbackCategoryId = catId,
                    portalIndex = 200 + idx
                )
            }
            if (page2.isNotEmpty()) {
                withContext(Dispatchers.IO) { db.mediaItemDao().upsertAll(page2) }
                vodSeries = withContext(Dispatchers.IO) { db.mediaItemDao().getByType(profileId, CategoryType.SERIES) }
                seriesPagesByCategory[catId] = 2
                if (page2Res.totalItems > 0 && 2 * page2Res.maxPageItems >= page2Res.totalItems) {
                    seriesExhaustedCategories[catId] = true
                }
            } else {
                seriesExhaustedCategories[catId] = true
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Log.w("TvAppCatalog", "Failed to load Series category=$catId: ${err.message}")
            seriesLoadError = err.message ?: "Failed to load series from portal."
            isLoadingMoreSeries = false
        }
    }

    // Scoped smart search for Movies (local FTS + semantic taxonomy + live portal + TMDB concept discovery)
    LaunchedEffect(profileId, moviesSearchQuery, activeProfile?.isDemo) {
        val q = moviesSearchQuery.trim()
        if (q.isEmpty() || profileId <= 0L) {
            moviesSectionSearchResults = emptyList()
            isSearchingMovies = false
            return@LaunchedEffect
        }
        isSearchingMovies = true
        delay(180L)
        searchEngine.search(
            profileId = profileId,
            query = q,
            filter = SearchFilter.MOVIES,
            isDemoProfile = activeProfile?.isDemo == true,
            portalStandoffMs = 150L
        ).collect { state ->
            moviesSectionSearchResults = state.movies.map { it.item }
            isSearchingMovies = state.isSearchingPortal
            if (!state.isSearchingPortal && state.movies.isNotEmpty()) {
                vodMovies = withContext(Dispatchers.IO) { db.mediaItemDao().getByType(profileId, CategoryType.VOD) }
            }
        }
        isSearchingMovies = false
    }

    // Scoped smart search for TV Series (stays on Series tab — never mixes Live TV channels)
    LaunchedEffect(profileId, seriesSearchQuery, activeProfile?.isDemo) {
        val q = seriesSearchQuery.trim()
        if (q.isEmpty() || profileId <= 0L) {
            seriesSectionSearchResults = emptyList()
            isSearchingSeries = false
            return@LaunchedEffect
        }
        isSearchingSeries = true
        delay(180L)
        searchEngine.search(
            profileId = profileId,
            query = q,
            filter = SearchFilter.SERIES,
            isDemoProfile = activeProfile?.isDemo == true,
            portalStandoffMs = 150L
        ).collect { state ->
            seriesSectionSearchResults = state.series.map { it.item }
            isSearchingSeries = state.isSearchingPortal
            if (!state.isSearchingPortal && state.series.isNotEmpty()) {
                vodSeries = withContext(Dispatchers.IO) { db.mediaItemDao().getByType(profileId, CategoryType.SERIES) }
            }
        }
        isSearchingSeries = false
    }

    // Throttled background TMDB enrichment for Movies / Series screens
    LaunchedEffect(destination, selectedVodCategory, vodMovies.size, selectedMoviePlatform, tmdbTokenHint) {
        if (destination != TvDestination.MOVIES || vodMovies.isEmpty() || !tmdbTokenStore.isConfigured()) return@LaunchedEffect
        val targetItems = if (selectedVodCategory != null) {
            vodMovies.filter { it.categoryId == selectedVodCategory }
        } else vodMovies
        enrichmentRepo.enrichBatchThrottled(targetItems, maxToFetch = 18)
    }

    LaunchedEffect(destination, selectedSeriesCategory, vodSeries.size, selectedSeriesPlatform, tmdbTokenHint) {
        if (destination != TvDestination.SERIES || vodSeries.isEmpty() || !tmdbTokenStore.isConfigured()) return@LaunchedEffect
        val targetItems = if (selectedSeriesCategory != null) {
            vodSeries.filter { it.categoryId == selectedSeriesCategory }
        } else vodSeries
        enrichmentRepo.enrichBatchThrottled(targetItems, maxToFetch = 18)
    }

    val mediaCategoryTitleById = remember(vodCategories, seriesCategories) {
        buildMap {
            vodCategories.forEach { put(it.id, it.cleanTitle) }
            seriesCategories.forEach { put(it.id, it.cleanTitle) }
        }
    }

    // Reactive debounced hybrid search (450ms typing standoff + 350ms portal standoff = 800ms; instant on submit)
    LaunchedEffect(profileId, searchQuery, searchFilter, activeProfile?.isDemo, searchSubmitTick) {
        if (profileId <= 0L) return@LaunchedEffect
        val trimmed = searchQuery.trim()
        if (trimmed.isEmpty()) {
            searchResults = SearchResultsState(filter = searchFilter)
            return@LaunchedEffect
        }
        val isExplicitSubmit = searchSubmitTick != lastHandledSubmitTick[0] &&
            trimmed.equals(lastSubmittedQuery, ignoreCase = true)
        lastHandledSubmitTick[0] = searchSubmitTick

        if (!isExplicitSubmit && trimmed.length < 2) {
            return@LaunchedEffect
        }
        if (!isExplicitSubmit) {
            delay(450L)
        }
        searchEngine.search(
            profileId = profileId,
            query = trimmed,
            filter = searchFilter,
            isDemoProfile = activeProfile?.isDemo == true,
            portalStandoffMs = if (isExplicitSubmit) 0L else 350L
        ).collect { state ->
            searchResults = state
        }
    }

    val pinnedKeys = remember(allPins) {
        allPins.map { "${it.entityType}:${it.entityId}" }.toSet()
    }
    val homePins = remember(allPins) {
        allPins.filter { it.collectionId == PinnedItemEntity.DEFAULT_COLLECTION_HOME }
    }
    val epgByChannel by produceState<Map<String, List<EpgProgramEntity>>>(emptyMap(), upcomingEpg) {
        value = withContext(Dispatchers.Default) {
            upcomingEpg.groupBy { it.channelId }
        }
    }
    val liveEpgTitles by produceState<Map<String, String>>(emptyMap(), epgByChannel) {
        value = withContext(Dispatchers.Default) {
            val nowSec = System.currentTimeMillis() / 1000L
            epgByChannel.mapValues { (_, list) ->
                list.firstOrNull { it.startEpoch <= nowSec && it.endEpoch >= nowSec }?.title
                    ?: list.firstOrNull()?.title.orEmpty()
            }
        }
    }

    // Lazy autocomplete vocabulary computed off UI thread only while Search screen is active
    val autocompleteVocabulary by produceState<List<String>>(
        emptyList(),
        destination,
        allChannels,
        vodMovies,
        vodSeries,
        liveEpgTitles
    ) {
        if (destination != TvDestination.SEARCH) return@produceState
        value = withContext(Dispatchers.Default) {
            (allChannels.take(400).map { it.cleanName } +
                vodMovies.take(200).map { it.name } +
                vodSeries.take(200).map { it.name } +
                liveEpgTitles.values.take(200)).distinct()
        }
    }
    var autocompleteSuggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(searchQuery, autocompleteVocabulary) {
        if (searchQuery.isBlank() || searchQuery.trim().length < 2) {
            autocompleteSuggestions = emptyList()
        } else {
            delay(250L)
            autocompleteSuggestions = withContext(Dispatchers.Default) {
                SearchAutocomplete.suggestCompletions(searchQuery, autocompleteVocabulary, maxSuggestions = 6)
            }
        }
    }

    // Keep latest state references for LAN Phone Companion callbacks (avoids restarting server bindings)
    val latestProfile by rememberUpdatedState(activeProfile)
    val latestProfileId by rememberUpdatedState(profileId)
    val latestDestination by rememberUpdatedState(destination)
    val latestPlaybackState by rememberUpdatedState(playbackState)
    val latestChannels by rememberUpdatedState(allChannels)
    val latestLiveCategories by rememberUpdatedState(liveCategories)
    val latestVodCategories by rememberUpdatedState(vodCategories)
    val latestVodMovies by rememberUpdatedState(vodMovies)
    val latestVodSeries by rememberUpdatedState(vodSeries)
    val latestAllPins by rememberUpdatedState(allPins)
    val latestPinnedKeys by rememberUpdatedState(pinnedKeys)
    val latestIsSyncing by rememberUpdatedState(isSyncing)
    val latestSyncStatusMessage by rememberUpdatedState(syncStatusMessage)
    val latestIsRunningDiagnostics by rememberUpdatedState(isRunningDiagnostics)
    val latestDiagnostics by rememberUpdatedState(diagnostics)
    val latestHiddenCategories by rememberUpdatedState(hiddenCategories)
    val latestSetupUrl by rememberUpdatedState(qrSetupUrl)
    val latestMovieProgress by rememberUpdatedState(movieProgressById)
    val latestChannelById by rememberUpdatedState(channelById)
    val latestMediaPosterById by rememberUpdatedState(mediaPosterById)

    // Wire Phone Companion status, live search (local + portal VOD), pins, diagnostics, sync & remote nav
    DisposableEffect(setupServer) {
        setupServer.onGetStatus = {
            val p = latestProfile
            val np = latestPlaybackState.activeRequest
            CompanionStatusResponse(
                ok = true,
                tvUrl = latestSetupUrl.orEmpty(),
                destination = latestDestination.name,
                profile = p?.let {
                    CompanionProfileDto(
                        id = it.id,
                        name = it.name,
                        portalUrl = it.portalUrl,
                        macAddress = it.macAddress,
                        stbModel = it.stbModel,
                        serialNumber = it.serialNumber,
                        deviceId = it.deviceId,
                        deviceId2 = it.deviceId2,
                        signature = it.signature,
                        timezone = it.timezone,
                        isDemo = it.isDemo,
                        lastSyncEpoch = it.lastSyncEpoch,
                        resolvedEndpoint = it.resolvedEndpoint
                    )
                },
                nowPlaying = np?.let {
                    CompanionNowPlayingDto(
                        itemType = it.itemType,
                        itemId = it.itemId,
                        title = it.title,
                        subtitle = it.subtitle,
                        isLive = it.isLive
                    )
                },
                channelsCount = latestChannels.size,
                liveCategoriesCount = latestLiveCategories.size,
                vodCategoriesCount = latestVodCategories.size,
                moviesCount = latestVodMovies.size,
                seriesCount = latestVodSeries.size,
                pinsCount = latestAllPins.size,
                isSyncing = latestIsSyncing,
                syncStatusMessage = latestSyncStatusMessage,
                isRunningDiagnostics = latestIsRunningDiagnostics,
                diagnostics = latestDiagnostics.map { d ->
                    CompanionDiagnosticStep(
                        step = d.step,
                        success = d.success,
                        detail = d.detail,
                        durationMs = d.durationMs
                    )
                },
                hiddenCategories = latestHiddenCategories.map { c ->
                    CompanionHiddenCategory(
                        id = c.id,
                        type = c.type,
                        title = c.cleanTitle
                    )
                },
                tmdbConfigured = tmdbTokenStore.isConfigured(),
                tmdbUsingCustom = tmdbTokenStore.isUsingCustom(),
                tmdbTokenHint = tmdbTokenStore.maskedHint()
            )
        }

        setupServer.onSearchQuery = { q, typeFilter ->
            val trimmed = q.trim()
            val pid = latestProfileId
            val p = latestProfile
            val currentPinned = latestPinnedKeys
            if (trimmed.isEmpty() || pid <= 0L) {
                emptyList()
            } else {
                val filter = when (typeFilter.uppercase()) {
                    "CHANNEL", "LIVE" -> SearchFilter.LIVE
                    "MOVIE", "MOVIES" -> SearchFilter.MOVIES
                    "SERIES" -> SearchFilter.SERIES
                    else -> SearchFilter.ALL
                }
                val res = searchEngine.runLocalSearch(pid, trimmed, filter)
                val merged = LinkedHashMap<String, CompanionSearchItem>()
                res.channels.take(15).forEach { hit ->
                    val item = CompanionSearchItem(
                        itemType = "CHANNEL",
                        itemId = hit.channel.id,
                        title = hit.channel.cleanName,
                        subtitle = hit.nowPlaying,
                        cmd = hit.channel.cmd,
                        isLive = true,
                        isPinned = "${PinEntityType.CHANNEL}:${hit.channel.id}" in currentPinned
                    )
                    merged["${item.itemType}:${item.itemId}"] = item
                }
                val movieHitsById = LinkedHashMap<String, MediaSearchHit>()
                val seriesHitsById = LinkedHashMap<String, MediaSearchHit>()
                res.movies.forEach { movieHitsById.putIfAbsent(it.item.id, it) }
                res.series.forEach { seriesHitsById.putIfAbsent(it.item.id, it) }

                // Live portal VOD / Series search for queries >= 2 chars when connected to a real portal
                if (p?.isDemo == false && trimmed.length >= 2 && filter in setOf(SearchFilter.ALL, SearchFilter.MOVIES, SearchFilter.SERIES)) {
                    val now = System.currentTimeMillis()
                    var vodOk = true
                    var serOk = true
                    val fetchedEntities = mutableListOf<MediaItemEntity>()
                    supervisorScope {
                        val vodDef = if (filter == SearchFilter.ALL || filter == SearchFilter.MOVIES) {
                            async {
                                withTimeoutOrNull(3_500L) {
                                    runSuspendCatching { apiClient.getVodList(categoryId = "*", page = 1, searchQuery = trimmed).items }
                                }
                            }
                        } else null
                        val serDef = if (filter == SearchFilter.ALL || filter == SearchFilter.SERIES) {
                            async {
                                withTimeoutOrNull(3_500L) {
                                    runSuspendCatching { apiClient.getSeriesList(categoryId = "*", page = 1, searchQuery = trimmed).items }
                                }
                            }
                        } else null

                        vodDef?.await().let { resVod ->
                            if (vodDef != null) {
                                if (resVod == null || resVod.isFailure) vodOk = false
                                resVod?.getOrNull().orEmpty().forEach {
                                    fetchedEntities.add(it.toEntity(pid, if (it.isSeries) CategoryType.SERIES else CategoryType.VOD, now))
                                }
                            }
                        }
                        serDef?.await().let { resSer ->
                            if (serDef != null) {
                                if (resSer == null || resSer.isFailure) serOk = false
                                resSer?.getOrNull().orEmpty().forEach {
                                    fetchedEntities.add(it.toEntity(pid, CategoryType.SERIES, now))
                                }
                            }
                        }
                    }
                    if (fetchedEntities.isNotEmpty()) {
                        withContext(Dispatchers.IO) { db.mediaItemDao().upsertAll(fetchedEntities) }
                    }
                    if (vodOk && serOk) {
                        searchEngine.markPortalQueryCached(pid, trimmed, filter)
                    }
                    fetchedEntities.forEach { e ->
                        if (e.type == CategoryType.SERIES) {
                            seriesHitsById.putIfAbsent(e.id, MediaSearchHit(e, 50))
                        } else {
                            movieHitsById.putIfAbsent(e.id, MediaSearchHit(e, 50))
                        }
                    }
                }

                val groupedMovies = SearchVariantGrouper.group(movieHitsById.values.toList(), mediaCategoryTitleById)
                groupedMovies.take(20).forEach { g ->
                    val m = g.primary
                    val badge = SearchVariantGrouper.compactBadge(g.variants)
                    val subtitle = listOfNotNull(
                        m.year.ifBlank { g.primaryInfo.year }.takeIf { it.isNotBlank() },
                        badge.takeIf { it.isNotBlank() }
                    ).joinToString(" • ")
                    val anyPinned = g.variants.any { "${PinEntityType.MOVIE}:${it.item.id}" in currentPinned }
                    val item = CompanionSearchItem(
                        itemType = "MOVIE",
                        itemId = m.id,
                        title = if (g.variants.size > 1) g.primaryInfo.displayTitle else m.name,
                        subtitle = subtitle,
                        cmd = m.cmd,
                        isLive = false,
                        isPinned = anyPinned
                    )
                    merged.putIfAbsent("${item.itemType}:${item.itemId}", item)
                }

                val groupedSeries = SearchVariantGrouper.group(seriesHitsById.values.toList(), mediaCategoryTitleById)
                groupedSeries.take(20).forEach { g ->
                    val s = g.primary
                    val badge = SearchVariantGrouper.compactBadge(g.variants)
                    val subtitle = listOfNotNull(
                        s.year.ifBlank { g.primaryInfo.year }.takeIf { it.isNotBlank() },
                        badge.takeIf { it.isNotBlank() }
                    ).joinToString(" • ")
                    val anyPinned = g.variants.any { "${PinEntityType.SERIES}:${it.item.id}" in currentPinned }
                    val item = CompanionSearchItem(
                        itemType = "SERIES",
                        itemId = s.id,
                        title = if (g.variants.size > 1) g.primaryInfo.displayTitle else s.name,
                        subtitle = subtitle,
                        cmd = s.cmd,
                        isLive = false,
                        isPinned = anyPinned
                    )
                    merged.putIfAbsent("${item.itemType}:${item.itemId}", item)
                }
                merged.values.toList()
            }
        }

        setupServer.onGetPins = {
            latestAllPins.map { p ->
                CompanionSearchItem(
                    itemType = p.entityType,
                    itemId = p.entityId,
                    title = p.title,
                    subtitle = p.subtitle,
                    cmd = p.cmd,
                    isLive = p.entityType == PinEntityType.CHANNEL,
                    isPinned = true
                )
            }
        }

        setupServer.onTogglePin = { cmd ->
            val pid = latestProfileId
            if (pid > 0L) {
                val resolvedImg = if (cmd.entityType == PinEntityType.CHANNEL) {
                    latestChannelById[cmd.entityId]?.logoUrl.orEmpty()
                } else {
                    latestMediaPosterById[cmd.entityId].orEmpty()
                }
                pinRepo.togglePinHome(
                    profileId = pid,
                    entityType = cmd.entityType,
                    entityId = cmd.entityId,
                    title = cmd.title,
                    subtitle = cmd.subtitle,
                    imageUrl = resolvedImg,
                    cmd = cmd.cmd
                )
            } else {
                false
            }
        }

        setupServer.onTriggerSync = {
            triggerCatalogSync()
        }

        setupServer.onTriggerDiagnostics = {
            triggerDiagnostics()
        }

        setupServer.onUpdateTmdbToken = { rawToken ->
            scope.launch(Dispatchers.Main) {
                tmdbTokenStore.setCustomOverride(rawToken)
                tmdbCustomToken = tmdbTokenStore.getCustomOverride()
                tmdbTokenHint = tmdbTokenStore.maskedHint()
                tmdbStatusMessage = if (rawToken.isBlank()) {
                    "Reverted to built-in TMDB token."
                } else {
                    "Saved custom TMDB token."
                }
            }
        }

        setupServer.onSwitchToDemo = {
            switchToDemoProfile()
        }

        setupServer.onUnhideCategory = { type, categoryId ->
            val pid = latestProfileId
            if (pid > 0L) {
                pinRepo.setCategoryHidden(pid, type, categoryId, false)
            }
        }

        setupServer.onRemoteNav = { action ->
            scope.launch(Dispatchers.Main) {
                when (action) {
                    "STOP_PLAYBACK" -> closePlayback()
                    "CLOSE_SERIES" -> closeSeriesDetail()
                    "HOME", "SEARCH", "SPORTS", "LIVE", "MOVIES", "SERIES", "SETTINGS" -> {
                        dismissAllOverlays()
                        val dest = runCatching { TvDestination.valueOf(action) }.getOrNull()
                        if (dest != null) navigateTo(dest)
                    }
                }
            }
        }

        onDispose {
            setupServer.onGetStatus = null
            setupServer.onSearchQuery = null
            setupServer.onGetPins = null
            setupServer.onTogglePin = null
            setupServer.onTriggerSync = null
            setupServer.onTriggerDiagnostics = null
            setupServer.onUpdateTmdbToken = null
            setupServer.onSwitchToDemo = null
            setupServer.onUnhideCategory = null
            setupServer.onRemoteNav = null
        }
    }

    fun resolveAndPlay(
        req: PlaybackRequest,
        attempt: Int = 0,
        forceFreshAuth: Boolean = false,
        resolveDelayMs: Long = 0L
    ) {
        val hadActiveLiveStream = playbackState is PlaybackState.Ready &&
            playbackState.activeRequest?.isLive == true &&
            req.isLive &&
            playbackState.activeRequest?.sessionKey != req.sessionKey
        lastPreviewStream.value = null
        handoffPreview = null
        resolveStreamJob?.cancel()
        resolveStreamJob = null

        val enrichedImageUrl = req.imageUrl
            .ifBlank {
                if (req.itemType == "CHANNEL") channelById[req.itemId]?.logoUrl.orEmpty()
                else mediaPosterById[req.itemId].orEmpty()
            }
        val effectiveReq = if (enrichedImageUrl != req.imageUrl) req.copy(imageUrl = enrichedImageUrl) else req

        // Bump Most Recently Watched immediately without wiping saved episode metadata or another episode's position
        if (profileId > 0L) {
            scope.launch {
                val existing = db.watchProgressDao().get(profileId, effectiveReq.itemType, effectiveReq.itemId)
                val isDifferentEpisode = effectiveReq.itemType == "SERIES" &&
                    existing != null &&
                    effectiveReq.episodeId != "0" &&
                    existing.episodeId.isNotBlank() &&
                    existing.episodeId != effectiveReq.episodeId
                val preservedPos = if (isDifferentEpisode) effectiveReq.initialPositionMs else (existing?.positionMs ?: effectiveReq.initialPositionMs)
                pinRepo.saveWatchProgress(
                    WatchProgressEntity(
                        profileId = profileId,
                        itemType = effectiveReq.itemType,
                        itemId = effectiveReq.itemId,
                        title = effectiveReq.title,
                        subtitle = effectiveReq.subtitle,
                        imageUrl = effectiveReq.imageUrl.ifBlank { existing?.imageUrl.orEmpty() },
                        cmd = effectiveReq.cmd,
                        positionMs = preservedPos,
                        durationMs = if (isDifferentEpisode) effectiveReq.expectedDurationMs else (existing?.durationMs ?: effectiveReq.expectedDurationMs),
                        seasonId = effectiveReq.seasonId.takeIf { it != "0" } ?: existing?.seasonId.orEmpty(),
                        episodeId = effectiveReq.episodeId.takeIf { it != "0" } ?: existing?.episodeId.orEmpty(),
                        episodeNumber = if (effectiveReq.episodeNumber > 0) effectiveReq.episodeNumber else (existing?.episodeNumber ?: 0),
                        episodeTitle = effectiveReq.episodeTitle.ifBlank { existing?.episodeTitle.orEmpty() },
                        lastPlayedAt = System.currentTimeMillis()
                    )
                )
            }
        }
        if (activeProfile?.isDemo == true || effectiveReq.cmd.startsWith("demo://") || effectiveReq.cmd.isBlank()) {
            ActivePlayerRegistry.releaseAllPreviews()
            playbackState = PlaybackState.Demo(effectiveReq)
            return
        }
        // Instant zero-rebuffer promotion when this channel is already rendering in the mini-preview
        if (attempt == 0 && !forceFreshAuth && effectiveReq.itemType == "CHANNEL") {
            val promoted = ActivePlayerRegistry.promotePreviewToFullscreen(effectiveReq.itemId)
            if (promoted != null) {
                handoffPreview = promoted.second to promoted.first
                playbackState = PlaybackState.Ready(effectiveReq, promoted.second, attempt = 0)
                return
            }
        }
        val matchingInFlight = if (attempt == 0 && !forceFreshAuth && effectiveReq.itemType == "CHANNEL") {
            inFlightPreviewResolve?.takeIf { it.first == effectiveReq.itemId }?.second
        } else null
        val releasedPreview = ActivePlayerRegistry.releaseAllPreviews()
        val resolving = PlaybackState.Resolving(effectiveReq, attempt)
        playbackState = resolving
        resolveStreamJob = scope.launch {
            val startMs = System.currentTimeMillis()
            try {
                // Debounce rapid Up/Down zaps AND give 1-stream-per-MAC providers a clean
                // socket-teardown gap when switching live channels.
                val settleDelayMs = maxOf(
                    resolveDelayMs,
                    if (releasedPreview && effectiveReq.itemType == "CHANNEL" && matchingInFlight == null) 150L else 0L,
                    if (hadActiveLiveStream) 250L else 0L
                )
                if (settleDelayMs > 0L) {
                    delay(settleDelayMs)
                }
                if (forceFreshAuth || attempt > 0) {
                    runSuspendCatching { apiClient.sessionManager.ensureAuthenticated(forceRefresh = true) }
                }
                var url: String? = null
                var lastResolveErr: Exception? = null
                for (resolveTry in 0..1) {
                    try {
                        val reusedUrl = if (resolveTry == 0 && effectiveReq.itemType == "CHANNEL" && matchingInFlight != null) {
                            runSuspendCatching { matchingInFlight.await() }.getOrNull()?.takeIf { it.isNotBlank() }
                        } else if (resolveTry == 0 && attempt == 0 && !forceFreshAuth && effectiveReq.itemType != "CHANNEL") {
                            linkPreResolver.consume(effectiveReq.sessionKey)
                        } else null

                        url = if (reusedUrl != null) {
                            val label = if (effectiveReq.itemType == "CHANNEL") "in-flight preview link" else "pre-resolved link"
                            PlaybackDiagnostics.log(
                                "TvAppPlayer",
                                "Reused $label type=${effectiveReq.itemType} id=${effectiveReq.itemId} in ${System.currentTimeMillis() - startMs}ms url=${PlaybackDiagnostics.redactStreamUrl(reusedUrl)}"
                            )
                            reusedUrl
                        } else when (effectiveReq.itemType) {
                            "CHANNEL" -> apiClient.createItvLink(effectiveReq.cmd)
                            "SERIES" -> apiClient.createSeriesLink(
                                cmd = effectiveReq.cmd,
                                episodeNumber = effectiveReq.episodeNumber,
                                seriesId = effectiveReq.itemId,
                                seasonId = effectiveReq.seasonId,
                                episodeId = effectiveReq.episodeId
                            )
                            else -> apiClient.createVodLink(effectiveReq.cmd, movieId = effectiveReq.itemId)
                        }
                        if (reusedUrl == null) {
                            PlaybackDiagnostics.log(
                                "TvAppPlayer",
                                "Resolved type=${effectiveReq.itemType} id=${effectiveReq.itemId} attempt=$attempt${if (resolveTry > 0) " resolveRetry=$resolveTry" else ""} in ${System.currentTimeMillis() - startMs}ms url=${PlaybackDiagnostics.redactStreamUrl(url.orEmpty())}"
                            )
                        }
                        break
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (err: Exception) {
                        lastResolveErr = err
                        if (resolveTry == 0 && PlaybackDiagnostics.isTransientResolveError(err)) {
                            PlaybackDiagnostics.log(
                                "TvAppPlayer",
                                "Transient create_link error type=${effectiveReq.itemType} id=${effectiveReq.itemId} (${err.message}) — retrying in 1200ms with fresh handshake"
                            )
                            delay(1_200L)
                            runSuspendCatching { apiClient.sessionManager.ensureAuthenticated(forceRefresh = true) }
                        } else {
                            throw err
                        }
                    }
                }
                val resolvedUrl = url ?: throw (lastResolveErr ?: IllegalStateException("Failed to create stream link"))
                if (playbackState === resolving) {
                    playbackState = PlaybackState.Ready(effectiveReq, resolvedUrl, attempt)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                PlaybackDiagnostics.log(
                    "TvAppPlayer",
                    "Failed to resolve stream type=${effectiveReq.itemType} id=${effectiveReq.itemId} attempt=$attempt after ${System.currentTimeMillis() - startMs}ms: ${err.message}"
                )
                if (playbackState === resolving) {
                    playbackState = PlaybackState.Error(effectiveReq, err.message ?: "Failed to create stream link", attempt)
                }
            }
        }
    }

    fun fetchShortEpgIfNeeded(ch: ChannelEntity) {
        if (profileId <= 0L || activeProfile?.isDemo == true) return
        val nowMs = System.currentTimeMillis()
        val lastFetched = epgFetchedAt[ch.id] ?: 0L
        if (nowMs - lastFetched < 15 * 60_000L || !epgByChannel[ch.id].isNullOrEmpty()) return
        shortEpgJob.value?.cancel()
        shortEpgJob.value = scope.launch {
            delay(350L)
            val fetchedRes = withContext(Dispatchers.IO) {
                runSuspendCatching { apiClient.getShortEpg(ch.id, size = 6) }
            }
            if (fetchedRes.isSuccess) {
                epgFetchedAt[ch.id] = System.currentTimeMillis()
                val fetched = fetchedRes.getOrDefault(emptyList())
                if (fetched.isNotEmpty()) {
                    val entities = fetched.map { e ->
                        EpgProgramEntity(
                            profileId = profileId,
                            channelId = ch.id,
                            title = e.title,
                            description = e.description,
                            startEpoch = e.startEpoch,
                            endEpoch = e.endEpoch
                        )
                    }
                    withContext(Dispatchers.IO) {
                        db.epgDao().upsertAll(entities)
                    }
                }
            }
        }
    }

    suspend fun resolvePreviewStream(ch: ChannelEntity): String? {
        if (activeProfile?.isDemo == true || ch.cmd.isBlank() || ch.cmd.startsWith("demo://")) return null
        val existing = inFlightPreviewResolve
        val deferred = if (existing != null && existing.first == ch.id && existing.second.isActive) {
            existing.second
        } else {
            val startMs = System.currentTimeMillis()
            val created = scope.async(Dispatchers.IO) {
                try {
                    val url = apiClient.createItvLink(ch.cmd)
                    PlaybackDiagnostics.log(
                        "TvAppPreview",
                        "Resolved preview chId=${ch.id} in ${System.currentTimeMillis() - startMs}ms url=${PlaybackDiagnostics.redactStreamUrl(url)}"
                    )
                    url
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Exception) {
                    PlaybackDiagnostics.log(
                        "TvAppPreview",
                        "Failed preview resolve chId=${ch.id} after ${System.currentTimeMillis() - startMs}ms: ${err.message}"
                    )
                    null
                }
            }
            inFlightPreviewResolve = ch.id to created
            created
        }
        return try {
            val url = deferred.await()
            if (!url.isNullOrBlank()) {
                lastPreviewStream.value = ch.id to url
            }
            url
        } finally {
            if (inFlightPreviewResolve?.second === deferred && !deferred.isActive) {
                inFlightPreviewResolve = null
            }
        }
    }

    fun openSeriesDetail(item: MediaItemEntity) {
        seriesLoadJob?.cancel()
        episodesLoadJob?.cancel()
        ActivePlayerRegistry.releaseAllPreviews()
        if (activeProfile?.isDemo == true) {
            val seasons = listOf(
                StalkerSeason("1", item.id, 1, "Season 1", "demo://s1", listOf(1, 2, 3)),
                StalkerSeason("2", item.id, 2, "Season 2", "demo://s2", listOf(1, 2, 3, 4))
            )
            val eps = (1..3).map {
                StalkerEpisode("${item.id}_s1_e$it", item.id, "1", it, "Episode $it", "Sample episode synopsis", "demo://ep/$it", 50)
            }
            seriesDetailState = SeriesDetailState.Loaded(item, seasons, 0, eps, isLoadingEpisodes = false)
            return
        }
        seriesDetailState = SeriesDetailState.LoadingSeasons(item)
        val savedSeasonId = seriesProgressById[item.id]?.seasonId.orEmpty()
        seriesLoadJob = scope.launch {
            val seasons = runSuspendCatching { apiClient.getSeasons(item.id, item.cmd) }.getOrDefault(emptyList())
            if (seriesDetailState.activeSeries?.id != item.id) return@launch
            if (seasons.isEmpty()) {
                seriesDetailState = SeriesDetailState.Loaded(item, emptyList(), 0, emptyList(), isLoadingEpisodes = false)
                return@launch
            }
            val initialSeasonIdx = if (savedSeasonId.isNotBlank()) {
                seasons.indexOfFirst { it.id == savedSeasonId }.takeIf { it >= 0 } ?: 0
            } else 0
            seriesDetailState = SeriesDetailState.Loaded(item, seasons, initialSeasonIdx, emptyList(), isLoadingEpisodes = true)
            val eps = runSuspendCatching { apiClient.getEpisodes(item.id, seasons[initialSeasonIdx]) }.getOrDefault(emptyList())
            val cur = seriesDetailState
            if (cur is SeriesDetailState.Loaded && cur.series.id == item.id && cur.selectedSeasonIndex == initialSeasonIdx) {
                seriesDetailState = cur.copy(episodes = eps, isLoadingEpisodes = false)
                val savedEpId = seriesProgressById[item.id]?.episodeId.orEmpty()
                val primaryEp = eps.firstOrNull { it.id == savedEpId } ?: eps.firstOrNull()
                val season = seasons[initialSeasonIdx]
                if (primaryEp != null) {
                    val epKey = "SERIES:${item.id}:${season.id}:${primaryEp.id}"
                    val epCmd = primaryEp.cmd.ifBlank { item.cmd }
                    if (epCmd.isNotBlank() && !epCmd.startsWith("demo://")) {
                        linkPreResolver.schedule(scope, epKey, debounceMs = 150L) {
                            apiClient.createSeriesLink(
                                cmd = epCmd,
                                episodeNumber = primaryEp.episodeNumber,
                                seriesId = item.id,
                                seasonId = season.id,
                                episodeId = primaryEp.id
                            )
                        }
                    }
                }
            }
        }
    }

    fun openSeriesById(id: String, title: String, subtitle: String, cmd: String) {
        val pid = latestProfileId
        scope.launch {
            val ser = latestVodSeries.firstOrNull { it.id == id }
                ?: withContext(Dispatchers.IO) {
                    db.mediaItemDao().getById(pid, CategoryType.SERIES, id)
                }
                ?: MediaItemEntity(
                    profileId = pid,
                    type = CategoryType.SERIES,
                    id = id,
                    categoryId = "",
                    name = title,
                    cleanName = title,
                    description = "",
                    year = subtitle,
                    rating = "",
                    durationMinutes = 0,
                    posterUrl = "",
                    cmd = cmd,
                    isSeries = true,
                    genresStr = ""
                )
            openSeriesDetail(ser)
        }
    }

    LaunchedEffect(setupServer) {
        launch {
            setupServer.remotePlayCommands.collect { cmd ->
                dismissAllOverlays()
                if (cmd.itemType == "SERIES") {
                    openSeriesById(cmd.itemId, cmd.title, cmd.subtitle, cmd.cmd)
                } else {
                    val resumePos = if (cmd.itemType == "MOVIE") {
                        latestMovieProgress[cmd.itemId]?.positionMs ?: 0L
                    } else 0L
                    val resolvedCmd = if (cmd.itemType == "CHANNEL") {
                        cmd.cmd.ifBlank { latestChannelById[cmd.itemId]?.cmd.orEmpty() }
                    } else cmd.cmd
                    val resolvedImg = if (cmd.itemType == "CHANNEL") {
                        latestChannelById[cmd.itemId]?.logoUrl.orEmpty()
                    } else {
                        latestMediaPosterById[cmd.itemId].orEmpty()
                    }
                    resolveAndPlay(
                        PlaybackRequest(
                            itemType = cmd.itemType,
                            itemId = cmd.itemId,
                            title = cmd.title,
                            subtitle = cmd.subtitle,
                            imageUrl = resolvedImg,
                            cmd = resolvedCmd,
                            isLive = cmd.isLive,
                            initialPositionMs = resumePos
                        )
                    )
                }
            }
        }
        launch {
            setupServer.remotePinCommands.collect { cmd ->
                val pid = latestProfileId
                if (pid > 0L) {
                    val resolvedImg = if (cmd.entityType == PinEntityType.CHANNEL) {
                        latestChannelById[cmd.entityId]?.logoUrl.orEmpty()
                    } else {
                        latestMediaPosterById[cmd.entityId].orEmpty()
                    }
                    pinRepo.togglePinHome(
                        profileId = pid,
                        entityType = cmd.entityType,
                        entityId = cmd.entityId,
                        title = cmd.title,
                        subtitle = cmd.subtitle,
                        imageUrl = resolvedImg,
                        cmd = cmd.cmd
                    )
                }
            }
        }
    }

    val latestSeriesDetailState by rememberUpdatedState(seriesDetailState)
    val latestActiveModal by rememberUpdatedState(activeModal)
    val latestPlayerBackInterceptor by rememberUpdatedState(playerBackInterceptor)

    // Single ordered overlay Back dispatcher: Player drawer -> Close Player -> Modal -> Series Detail
    DisposableEffect(Unit) {
        registerOverlayBackHandler {
            when {
                latestPlaybackState !is PlaybackState.Idle -> {
                    val handledByPlayer = latestPlayerBackInterceptor?.invoke() == true
                    if (!handledByPlayer) {
                        closePlayback()
                        restoreFocusTick++
                    }
                    true
                }
                latestActiveModal !is ActiveModal.None -> {
                    activeModal = ActiveModal.None
                    restoreFocusTick++
                    true
                }
                latestSeriesDetailState !is SeriesDetailState.Closed -> {
                    closeSeriesDetail()
                    restoreFocusTick++
                    true
                }
                else -> false
            }
        }
        onDispose {
            registerOverlayBackHandler(null)
        }
    }

    val isModalOpen = activeModal !is ActiveModal.None
    val hasSeriesOpen = seriesDetailState !is SeriesDetailState.Closed
    val hasPlaybackOpen = playbackState !is PlaybackState.Idle

    // Guaranteed focus recovery on cold start & ON_RESUME so cursor is never lost
    LaunchedEffect(resumeTick) {
        delay(120L)
        if (!rootHasFocus && !hasPlaybackOpen && !hasSeriesOpen && !isModalOpen) {
            runCatching { sidebarSelectedFocusRequester.requestFocus() }
        }
    }

    // Root hierarchical Back navigation: clear active search -> pop back stack -> Exit confirm dialog on Home
    BackHandler(enabled = !hasPlaybackOpen && !hasSeriesOpen && !isModalOpen) {
        when {
            destination == TvDestination.LIVE && liveSearchQuery.isNotBlank() -> liveSearchQuery = ""
            destination == TvDestination.SPORTS && sportsSearchQuery.isNotBlank() -> sportsSearchQuery = ""
            destination == TvDestination.MOVIES && moviesSearchQuery.isNotBlank() -> moviesSearchQuery = ""
            destination == TvDestination.SERIES && seriesSearchQuery.isNotBlank() -> seriesSearchQuery = ""
            destination == TvDestination.SEARCH && searchQuery.isNotBlank() -> searchQuery = ""
            destination != TvDestination.HOME -> {
                val prev = navBackStack.removeLastOrNull() ?: TvDestination.HOME
                navigateTo(prev, pushHistory = false)
            }
            else -> activeModal = ActiveModal.ExitConfirm
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { rootHasFocus = it.hasFocus }
    ) {
        TvAppShell(
            selected = destination,
            onSelect = { navigateTo(it) },
            sidebarSelectedFocusRequester = sidebarSelectedFocusRequester,
            contentFocusRequester = contentFocusRequester
        ) {
            when (destination) {
                TvDestination.HOME -> HomeScreen(
                    state = HomeUiState(
                        profile = activeProfile,
                        pinnedChannels = homePins
                            .filter { it.entityType == PinEntityType.CHANNEL }
                            .map { pin ->
                                if (pin.imageUrl.isNotBlank()) pin
                                else pin.copy(imageUrl = channelById[pin.entityId]?.logoUrl.orEmpty())
                            },
                        pinnedCategories = homePins.filter { it.entityType == PinEntityType.CATEGORY },
                        pinnedWatchlist = homePins
                            .filter { it.entityType == PinEntityType.MOVIE || it.entityType == PinEntityType.SERIES }
                            .map { pin ->
                                if (pin.imageUrl.isNotBlank()) pin
                                else pin.copy(imageUrl = mediaPosterById[pin.entityId].orEmpty())
                            },
                        pinnedSearches = homePins.filter { it.entityType == PinEntityType.SAVED_SEARCH },
                        customShelves = collections.mapNotNull { col ->
                            val items = allPins.filter { it.collectionId == col.id }.map { pin ->
                                if (pin.imageUrl.isNotBlank()) pin
                                else when (pin.entityType) {
                                    PinEntityType.CHANNEL -> pin.copy(imageUrl = channelById[pin.entityId]?.logoUrl.orEmpty())
                                    PinEntityType.MOVIE, PinEntityType.SERIES -> pin.copy(imageUrl = mediaPosterById[pin.entityId].orEmpty())
                                    else -> pin
                                }
                            }
                            if (items.isEmpty()) null else CustomShelfUi(col, items)
                        },
                        continueWatching = continueWatching.map { wp ->
                            if (wp.imageUrl.isNotBlank()) wp
                            else wp.copy(imageUrl = mediaPosterById[wp.itemId].orEmpty())
                        },
                        recentChannels = recentChannels.map { wp ->
                            if (wp.imageUrl.isNotBlank()) wp
                            else wp.copy(imageUrl = channelById[wp.itemId]?.logoUrl.orEmpty())
                        },
                        liveEpgByChannelId = liveEpgTitles,
                        isSyncing = isSyncing
                    ),
                    restoreFocusTick = restoreFocusTick,
                    contentFocusRequester = contentFocusRequester,
                    sidebarSelectedFocusRequester = sidebarSelectedFocusRequester,
                    onPlayChannel = { id, title, cmd ->
                        val ch = channelById[id]
                        val realCmd = cmd.ifBlank { ch?.cmd.orEmpty() }
                        resolveAndPlay(
                            PlaybackRequest("CHANNEL", id, title, liveEpgTitles[id].orEmpty(), ch?.logoUrl.orEmpty(), realCmd, isLive = true)
                        )
                    },
                    onOpenCategory = { type, catId ->
                        when (type) {
                            CategoryType.LIVE -> { selectedLiveCategory = catId; navigateTo(TvDestination.LIVE) }
                            CategoryType.VOD -> {
                                selectedVodCategory = catId
                                selectedMoviePlatform = StreamingPlatform.ALL
                                movieDiscoverMessage = ""
                                navigateTo(TvDestination.MOVIES)
                            }
                            else -> {
                                selectedSeriesCategory = catId
                                selectedSeriesPlatform = StreamingPlatform.ALL
                                seriesDiscoverMessage = ""
                                navigateTo(TvDestination.SERIES)
                            }
                        }
                    },
                    onResumeContinueWatching = { wp ->
                        if (wp.itemType == "SERIES") {
                            // Open Series Detail with last-watched season & "Resume E##" pre-focused
                            // so 1 more click resumes and Back/Exit returns to the episode list.
                            openSeriesById(wp.itemId, wp.title, wp.subtitle, wp.cmd)
                        } else {
                            val movie = vodMovies.firstOrNull { it.id == wp.itemId }
                            resolveAndPlay(
                                PlaybackRequest(
                                    itemType = "MOVIE",
                                    itemId = wp.itemId,
                                    title = wp.title,
                                    subtitle = wp.subtitle.ifBlank { movie?.year.orEmpty() },
                                    imageUrl = wp.imageUrl.ifBlank { movie?.posterUrl.orEmpty() },
                                    cmd = wp.cmd.ifBlank { movie?.cmd.orEmpty() },
                                    isLive = false,
                                    initialPositionMs = wp.positionMs.coerceAtLeast(0L),
                                    expectedDurationMs = wp.durationMs.takeIf { it > 0L }
                                        ?: ((movie?.durationMinutes ?: 0).coerceAtLeast(0) * 60_000L)
                                )
                            )
                        }
                    },
                    onOpenMedia = { isSeries, id, title, cmd ->
                        if (isSeries) {
                            openSeriesById(id, title, "", cmd)
                        } else {
                            val movie = vodMovies.firstOrNull { it.id == id }
                            resolveAndPlay(
                                PlaybackRequest(
                                    itemType = "MOVIE",
                                    itemId = id,
                                    title = title,
                                    subtitle = movie?.year.orEmpty(),
                                    imageUrl = movie?.posterUrl.orEmpty(),
                                    cmd = cmd.ifBlank { movie?.cmd.orEmpty() },
                                    isLive = false,
                                    initialPositionMs = movieProgressById[id]?.positionMs ?: 0L,
                                    expectedDurationMs = (movie?.durationMinutes ?: 0).coerceAtLeast(0) * 60_000L
                                )
                            )
                        }
                    },
                    onRunSavedSearch = { q ->
                        searchQuery = q
                        searchFilter = SearchFilter.ALL
                        navigateTo(TvDestination.SEARCH)
                    },
                    onOpenSetup = { navigateTo(TvDestination.SETTINGS) },
                    onOpenSearch = { navigateTo(TvDestination.SEARCH) },
                    onRequestPinMenu = { activeModal = ActiveModal.PinMenu(it) },
                    pendingUpdate = pendingUpdate,
                    onTriggerPendingUpdate = { triggerPendingUpdate() },
                    onDismissPendingUpdate = { pendingUpdate = PendingUpdateState.None }
                )

                TvDestination.SEARCH -> SearchScreen(
                    query = searchQuery,
                    filter = searchFilter,
                    results = searchResults,
                    enrichmentsByKey = enrichmentsByKey,
                    categoryTitleById = mediaCategoryTitleById,
                    recentChannelTimestamps = recentChannelTimestamps,
                    movieProgressById = movieProgressById,
                    seriesProgressById = seriesProgressById,
                    autocompleteSuggestions = autocompleteSuggestions,
                    vocabulary = autocompleteVocabulary,
                    recentSearches = recentSearches.map { it.query },
                    pinnedKeys = pinnedKeys,
                    isCurrentQueryPinned = "${PinEntityType.SAVED_SEARCH}:${searchQuery.trim().lowercase()}" in pinnedKeys,
                    phoneCompanionUrl = qrSetupUrl,
                    restoreFocusTick = restoreFocusTick,
                    contentFocusRequester = contentFocusRequester,
                    sidebarSelectedFocusRequester = sidebarSelectedFocusRequester,
                    onQueryChange = { searchQuery = it },
                    onFilterChange = { searchFilter = it },
                    onFocusMediaItem = { item ->
                        scope.launch { enrichmentRepo.enrichItem(item) }
                    },
                    onPinCurrentSearch = {
                        scope.launch { pinRepo.pinSavedSearch(profileId, searchQuery) }
                    },
                    onSubmitRecent = { term ->
                        val clean = term.trim()
                        if (clean.isNotEmpty()) {
                            lastSubmittedQuery = clean
                            searchSubmitTick++
                            if (profileId > 0L) {
                                scope.launch { db.recentSearchDao().upsert(RecentSearchEntity(profileId, clean)) }
                            }
                        }
                    },
                    onPlayChannel = { id, title, cmd ->
                        val ch = channelById[id]
                        resolveAndPlay(PlaybackRequest("CHANNEL", id, title, liveEpgTitles[id].orEmpty(), ch?.logoUrl.orEmpty(), cmd.ifBlank { ch?.cmd.orEmpty() }, isLive = true))
                    },
                    onOpenMedia = { isSeries, id, title, cmd ->
                        if (isSeries) {
                            openSeriesById(id, title, "", cmd)
                        } else {
                            val movie = vodMovies.firstOrNull { it.id == id }
                            resolveAndPlay(
                                PlaybackRequest(
                                    itemType = "MOVIE",
                                    itemId = id,
                                    title = title,
                                    subtitle = movie?.year.orEmpty(),
                                    imageUrl = movie?.posterUrl.orEmpty(),
                                    cmd = cmd.ifBlank { movie?.cmd.orEmpty() },
                                    isLive = false,
                                    initialPositionMs = movieProgressById[id]?.positionMs ?: 0L,
                                    expectedDurationMs = (movie?.durationMinutes ?: 0).coerceAtLeast(0) * 60_000L
                                )
                            )
                        }
                    },
                    onOpenCategory = { type, catId ->
                        when (type) {
                            CategoryType.LIVE -> { selectedLiveCategory = catId; navigateTo(TvDestination.LIVE) }
                            CategoryType.VOD -> {
                                selectedVodCategory = catId
                                selectedMoviePlatform = StreamingPlatform.ALL
                                movieDiscoverMessage = ""
                                navigateTo(TvDestination.MOVIES)
                            }
                            else -> {
                                selectedSeriesCategory = catId
                                selectedSeriesPlatform = StreamingPlatform.ALL
                                seriesDiscoverMessage = ""
                                navigateTo(TvDestination.SERIES)
                            }
                        }
                    },
                    onOpenPhoneModal = { activeModal = ActiveModal.PhoneQr },
                    onRequestPinMenu = { activeModal = ActiveModal.PinMenu(it) }
                )

                TvDestination.SPORTS -> SportsScreen(
                    categories = liveCategories,
                    precomputedSports = precomputedSports,
                    epgByChannel = epgByChannel,
                    recentChannelTimestamps = recentChannelTimestamps,
                    recentLeagueTimestamps = recentSportLeagueTimestamps,
                    pinnedKeys = pinnedKeys,
                    httpClient = container.mediaHttpClient,
                    streamHeadersProvider = { apiClient.sessionManager.streamHeaders() },
                    isPreviewEnabled = !hasPlaybackOpen && !hasSeriesOpen && !isModalOpen && destination == TvDestination.SPORTS,
                    isDemoMode = activeProfile?.isDemo == true,
                    quickSearchQuery = sportsSearchQuery,
                    onQuickSearchQueryChange = { sportsSearchQuery = it },
                    onOpenQuickSearch = { activeModal = ActiveModal.QuickSearch(TvDestination.SPORTS) },
                    restoreFocusTick = restoreFocusTick,
                    contentFocusRequester = contentFocusRequester,
                    sidebarSelectedFocusRequester = sidebarSelectedFocusRequester,
                    onFocusChannel = { fetchShortEpgIfNeeded(it) },
                    onResolvePreviewUrl = { resolvePreviewStream(it) },
                    onSelectLeague = { lg ->
                        if (lg != SportLeague.ALL) {
                            touchRecentBucket("SPORT_LEAGUE", lg.name, lg.label)
                        }
                    },
                    onPlayChannel = { ch, nowTitle ->
                        resolveAndPlay(
                            PlaybackRequest("CHANNEL", ch.id, ch.cleanName, nowTitle, ch.logoUrl, ch.cmd, isLive = true)
                        )
                    },
                    onRequestPinMenu = { activeModal = ActiveModal.PinMenu(it) }
                )

                TvDestination.LIVE -> LiveTvScreen(
                    categories = liveCategories,
                    selectedCategoryId = selectedLiveCategory,
                    channels = allChannels,
                    channelsByGenre = channelsByGenre,
                    epgByChannel = epgByChannel,
                    recentChannelTimestamps = recentChannelTimestamps,
                    recentCategoryTimestamps = recentLiveCategoryTimestamps,
                    pinnedKeys = pinnedKeys,
                    httpClient = container.mediaHttpClient,
                    streamHeadersProvider = { apiClient.sessionManager.streamHeaders() },
                    isPreviewEnabled = !hasPlaybackOpen && !hasSeriesOpen && !isModalOpen && destination == TvDestination.LIVE,
                    isDemoMode = activeProfile?.isDemo == true,
                    quickSearchQuery = liveSearchQuery,
                    onQuickSearchQueryChange = { liveSearchQuery = it },
                    onOpenQuickSearch = { activeModal = ActiveModal.QuickSearch(TvDestination.LIVE) },
                    restoreFocusTick = restoreFocusTick,
                    contentFocusRequester = contentFocusRequester,
                    sidebarSelectedFocusRequester = sidebarSelectedFocusRequester,
                    onFocusChannel = { fetchShortEpgIfNeeded(it) },
                    onResolvePreviewUrl = { resolvePreviewStream(it) },
                    onSelectCategory = { catId ->
                        selectedLiveCategory = catId
                        if (catId != null) {
                            val title = liveCategories.firstOrNull { it.id == catId }?.cleanTitle ?: catId
                            touchRecentBucket("CATEGORY_LIVE", catId, title)
                        }
                    },
                    onPlayChannel = { ch ->
                        resolveAndPlay(
                            PlaybackRequest("CHANNEL", ch.id, ch.cleanName, liveEpgTitles[ch.id].orEmpty(), ch.logoUrl, ch.cmd, isLive = true)
                        )
                    },
                    onRequestPinMenu = { activeModal = ActiveModal.PinMenu(it) }
                )

                TvDestination.MOVIES -> VodBrowseScreen(
                    title = "Movies (VOD)",
                    isSeries = false,
                    categories = vodCategories,
                    selectedCategoryId = selectedVodCategory,
                    items = vodMovies,
                    watchProgressById = movieProgressById,
                    recentCategoryTimestamps = recentVodCategoryTimestamps,
                    enrichmentsByKey = enrichmentsByKey,
                    selectedPlatform = selectedMoviePlatform,
                    onSelectPlatform = { pf ->
                        selectedMoviePlatform = pf
                        movieDiscoverMessage = ""
                    },
                    onFocusItem = { item ->
                        scope.launch { enrichmentRepo.enrichItem(item) }
                        if (activeProfile?.isDemo != true && !item.isSeries && item.cmd.isNotBlank() && !item.cmd.startsWith("demo://")) {
                            linkPreResolver.schedule(
                                scope = scope,
                                sessionKey = "MOVIE:${item.id}:0:0",
                                debounceMs = 750L
                            ) {
                                apiClient.createVodLink(item.cmd, movieId = item.id)
                            }
                        }
                    },
                    isDiscoveringPlatform = isDiscoveringMovies,
                    discoverStatusMessage = movieDiscoverMessage,
                    hasMoreDiscoverPages = discoverExhaustedByPlatform["false:${selectedMoviePlatform.name}"] != true,
                    onDiscoverOnPortal = if (activeProfile?.isDemo == false && tmdbTokenStore.isConfigured()) {
                        {
                            val targetPid = profileId
                            val targetPlatform = selectedMoviePlatform
                            val discoverKey = "false:${targetPlatform.name}"
                            if (!isDiscoveringMovies &&
                                targetPlatform != StreamingPlatform.ALL &&
                                discoverExhaustedByPlatform[discoverKey] != true
                            ) {
                                val nextPage = (discoverPageByPlatform[discoverKey] ?: 0) + 1
                                scope.launch {
                                    isDiscoveringMovies = true
                                    movieDiscoverMessage = if (nextPage == 1) {
                                        "Searching TMDB & portal for ${targetPlatform.label}…"
                                    } else {
                                        "Loading ${targetPlatform.label} page $nextPage from TMDB & portal…"
                                    }
                                    try {
                                        val res = enrichmentRepo.discoverOnPortal(
                                            profileId = targetPid,
                                            isSeries = false,
                                            platform = targetPlatform,
                                            apiClient = apiClient,
                                            existingItems = vodMovies,
                                            page = nextPage
                                        )
                                        if (latestProfileId == targetPid) {
                                            vodMovies = withContext(Dispatchers.IO) {
                                                db.mediaItemDao().getByType(targetPid, CategoryType.VOD)
                                            }
                                            discoverPageByPlatform[discoverKey] = res.page
                                            if (!res.hasMorePages) discoverExhaustedByPlatform[discoverKey] = true
                                            movieDiscoverMessage = res.message
                                        }
                                    } finally {
                                        isDiscoveringMovies = false
                                    }
                                }
                            }
                        }
                    } else null,
                    pinnedKeys = pinnedKeys,
                    quickSearchQuery = moviesSearchQuery,
                    isSearchingSection = isSearchingMovies,
                    searchResultItems = moviesSectionSearchResults,
                    onQuickSearchQueryChange = { moviesSearchQuery = it },
                    onOpenQuickSearch = { activeModal = ActiveModal.QuickSearch(TvDestination.MOVIES) },
                    restoreFocusTick = restoreFocusTick,
                    contentFocusRequester = contentFocusRequester,
                    sidebarSelectedFocusRequester = sidebarSelectedFocusRequester,
                    isLoadingMore = isLoadingMoreVod,
                    totalPortalItems = vodTotalByCategory[effectiveVodCategoryId()],
                    hasMorePages = vodExhaustedCategories[effectiveVodCategoryId()] != true,
                    loadMoreError = vodLoadError,
                    onLoadMore = if (activeProfile?.isDemo == false) {
                        {
                            val targetCat = effectiveVodCategoryId()
                            val targetProfileId = profileId
                            if (!isLoadingMoreVod && vodExhaustedCategories[targetCat] != true) {
                                val startPage = (vodPagesByCategory[targetCat] ?: 0) + 1
                                loadMoreVodJob?.cancel()
                                loadMoreVodJob = scope.launch {
                                    isLoadingMoreVod = true
                                    vodLoadError = null
                                    try {
                                        val now = System.currentTimeMillis()
                                        val batchEntities = mutableListOf<MediaItemEntity>()
                                        var lastLoadedPage = vodPagesByCategory[targetCat] ?: 0
                                        var exhausted = false
                                        val knownTotal = vodTotalByCategory[targetCat]
                                        val pagesToFetch = if (knownTotal != null && knownTotal > 0 && startPage * 14 >= knownTotal) {
                                            listOf(startPage)
                                        } else {
                                            listOf(startPage, startPage + 1)
                                        }
                                        val results = coroutineScope {
                                            pagesToFetch.map { p ->
                                                async { p to runSuspendCatching { apiClient.getVodList(categoryId = targetCat, page = p) } }
                                            }.awaitAll()
                                        }
                                        for ((p, res) in results) {
                                            if (res.isFailure) {
                                                if (p == startPage) {
                                                    throw res.exceptionOrNull()!!
                                                }
                                                Log.w("TvAppCatalog", "Partial failure loading Movies cat=$targetCat page=$p: ${res.exceptionOrNull()?.message}")
                                                break
                                            }
                                            val pageRes = res.getOrThrow()
                                            if (pageRes.totalItems > 0) vodTotalByCategory[targetCat] = pageRes.totalItems
                                            if (pageRes.items.isEmpty()) {
                                                exhausted = true
                                                break
                                            }
                                            batchEntities.addAll(
                                                pageRes.items.mapIndexed { idx, item ->
                                                    item.toEntity(
                                                        profileId = targetProfileId,
                                                        type = if (item.isSeries) CategoryType.SERIES else CategoryType.VOD,
                                                        cachedAt = now,
                                                        fallbackCategoryId = targetCat,
                                                        portalIndex = p * 100 + idx
                                                    )
                                                }
                                            )
                                            lastLoadedPage = p
                                            if (pageRes.totalItems > 0 && p * pageRes.maxPageItems >= pageRes.totalItems) {
                                                exhausted = true
                                                break
                                            }
                                        }
                                        if (latestProfileId == targetProfileId) {
                                            if (batchEntities.isNotEmpty()) {
                                                withContext(Dispatchers.IO) {
                                                    db.mediaItemDao().upsertAll(batchEntities)
                                                }
                                                vodMovies = withContext(Dispatchers.IO) {
                                                    db.mediaItemDao().getByType(targetProfileId, CategoryType.VOD)
                                                }
                                            }
                                            vodPagesByCategory[targetCat] = lastLoadedPage
                                            if (exhausted) vodExhaustedCategories[targetCat] = true
                                        }
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (err: Exception) {
                                        Log.w("TvAppCatalog", "Failed to load more Movies cat=$targetCat startPage=$startPage: ${err.message}")
                                        if (latestProfileId == targetProfileId) {
                                            vodLoadError = err.message ?: "Failed to load more movies from portal."
                                        }
                                    } finally {
                                        isLoadingMoreVod = false
                                    }
                                }
                            }
                        }
                    } else null,
                    onSelectCategory = { catId ->
                        loadMoreVodJob?.cancel()
                        vodLoadError = null
                        selectedVodCategory = catId
                        selectedMoviePlatform = StreamingPlatform.ALL
                        movieDiscoverMessage = ""
                        if (catId != null) {
                            val title = vodCategories.firstOrNull { it.id == catId }?.cleanTitle ?: catId
                            touchRecentBucket("CATEGORY_VOD", catId, title)
                        }
                    },
                    onOpenItem = { item ->
                        resolveAndPlay(
                            PlaybackRequest(
                                itemType = "MOVIE",
                                itemId = item.id,
                                title = item.name,
                                subtitle = listOfNotNull(item.year.takeIf { it.isNotBlank() }, item.genresStr.takeIf { it.isNotBlank() }).joinToString(" • "),
                                imageUrl = item.posterUrl,
                                cmd = item.cmd,
                                isLive = false,
                                initialPositionMs = movieProgressById[item.id]?.positionMs ?: 0L,
                                expectedDurationMs = item.durationMinutes.coerceAtLeast(0) * 60_000L
                            )
                        )
                    },
                    onRequestPinMenu = { activeModal = ActiveModal.PinMenu(it) }
                )

                TvDestination.SERIES -> VodBrowseScreen(
                    title = "TV Series",
                    isSeries = true,
                    categories = seriesCategories,
                    selectedCategoryId = selectedSeriesCategory,
                    items = vodSeries,
                    watchProgressById = seriesProgressById,
                    recentCategoryTimestamps = recentSeriesCategoryTimestamps,
                    enrichmentsByKey = enrichmentsByKey,
                    selectedPlatform = selectedSeriesPlatform,
                    onSelectPlatform = { pf ->
                        selectedSeriesPlatform = pf
                        seriesDiscoverMessage = ""
                    },
                    onFocusItem = { item ->
                        scope.launch { enrichmentRepo.enrichItem(item) }
                    },
                    isDiscoveringPlatform = isDiscoveringSeries,
                    discoverStatusMessage = seriesDiscoverMessage,
                    hasMoreDiscoverPages = discoverExhaustedByPlatform["true:${selectedSeriesPlatform.name}"] != true,
                    onDiscoverOnPortal = if (activeProfile?.isDemo == false && tmdbTokenStore.isConfigured()) {
                        {
                            val targetPid = profileId
                            val targetPlatform = selectedSeriesPlatform
                            val discoverKey = "true:${targetPlatform.name}"
                            if (!isDiscoveringSeries &&
                                targetPlatform != StreamingPlatform.ALL &&
                                discoverExhaustedByPlatform[discoverKey] != true
                            ) {
                                val nextPage = (discoverPageByPlatform[discoverKey] ?: 0) + 1
                                scope.launch {
                                    isDiscoveringSeries = true
                                    seriesDiscoverMessage = if (nextPage == 1) {
                                        "Searching TMDB & portal for ${targetPlatform.label}…"
                                    } else {
                                        "Loading ${targetPlatform.label} page $nextPage from TMDB & portal…"
                                    }
                                    try {
                                        val res = enrichmentRepo.discoverOnPortal(
                                            profileId = targetPid,
                                            isSeries = true,
                                            platform = targetPlatform,
                                            apiClient = apiClient,
                                            existingItems = vodSeries,
                                            page = nextPage
                                        )
                                        if (latestProfileId == targetPid) {
                                            vodSeries = withContext(Dispatchers.IO) {
                                                db.mediaItemDao().getByType(targetPid, CategoryType.SERIES)
                                            }
                                            discoverPageByPlatform[discoverKey] = res.page
                                            if (!res.hasMorePages) discoverExhaustedByPlatform[discoverKey] = true
                                            seriesDiscoverMessage = res.message
                                        }
                                    } finally {
                                        isDiscoveringSeries = false
                                    }
                                }
                            }
                        }
                    } else null,
                    pinnedKeys = pinnedKeys,
                    quickSearchQuery = seriesSearchQuery,
                    isSearchingSection = isSearchingSeries,
                    searchResultItems = seriesSectionSearchResults,
                    onQuickSearchQueryChange = { seriesSearchQuery = it },
                    onOpenQuickSearch = { activeModal = ActiveModal.QuickSearch(TvDestination.SERIES) },
                    restoreFocusTick = restoreFocusTick,
                    contentFocusRequester = contentFocusRequester,
                    sidebarSelectedFocusRequester = sidebarSelectedFocusRequester,
                    isLoadingMore = isLoadingMoreSeries,
                    totalPortalItems = seriesTotalByCategory[effectiveSeriesCategoryId()],
                    hasMorePages = seriesExhaustedCategories[effectiveSeriesCategoryId()] != true,
                    loadMoreError = seriesLoadError,
                    onLoadMore = if (activeProfile?.isDemo == false) {
                        {
                            val targetCat = effectiveSeriesCategoryId()
                            val targetProfileId = profileId
                            if (!isLoadingMoreSeries && seriesExhaustedCategories[targetCat] != true) {
                                val startPage = (seriesPagesByCategory[targetCat] ?: 0) + 1
                                loadMoreSeriesJob?.cancel()
                                loadMoreSeriesJob = scope.launch {
                                    isLoadingMoreSeries = true
                                    seriesLoadError = null
                                    try {
                                        val now = System.currentTimeMillis()
                                        val batchEntities = mutableListOf<MediaItemEntity>()
                                        var lastLoadedPage = seriesPagesByCategory[targetCat] ?: 0
                                        var exhausted = false
                                        val knownTotal = seriesTotalByCategory[targetCat]
                                        val pagesToFetch = if (knownTotal != null && knownTotal > 0 && startPage * 14 >= knownTotal) {
                                            listOf(startPage)
                                        } else {
                                            listOf(startPage, startPage + 1)
                                        }
                                        val results = coroutineScope {
                                            pagesToFetch.map { p ->
                                                async { p to runSuspendCatching { apiClient.getSeriesList(categoryId = targetCat, page = p) } }
                                            }.awaitAll()
                                        }
                                        for ((p, res) in results) {
                                            if (res.isFailure) {
                                                if (p == startPage) {
                                                    throw res.exceptionOrNull()!!
                                                }
                                                Log.w("TvAppCatalog", "Partial failure loading Series cat=$targetCat page=$p: ${res.exceptionOrNull()?.message}")
                                                break
                                            }
                                            val pageRes = res.getOrThrow()
                                            if (pageRes.totalItems > 0) seriesTotalByCategory[targetCat] = pageRes.totalItems
                                            if (pageRes.items.isEmpty()) {
                                                exhausted = true
                                                break
                                            }
                                            batchEntities.addAll(
                                                pageRes.items.mapIndexed { idx, item ->
                                                    item.toEntity(
                                                        profileId = targetProfileId,
                                                        type = CategoryType.SERIES,
                                                        cachedAt = now,
                                                        fallbackCategoryId = targetCat,
                                                        portalIndex = p * 100 + idx
                                                    )
                                                }
                                            )
                                            lastLoadedPage = p
                                            if (pageRes.totalItems > 0 && p * pageRes.maxPageItems >= pageRes.totalItems) {
                                                exhausted = true
                                                break
                                            }
                                        }
                                        if (latestProfileId == targetProfileId) {
                                            if (batchEntities.isNotEmpty()) {
                                                withContext(Dispatchers.IO) {
                                                    db.mediaItemDao().upsertAll(batchEntities)
                                                }
                                                vodSeries = withContext(Dispatchers.IO) {
                                                    db.mediaItemDao().getByType(targetProfileId, CategoryType.SERIES)
                                                }
                                            }
                                            seriesPagesByCategory[targetCat] = lastLoadedPage
                                            if (exhausted) seriesExhaustedCategories[targetCat] = true
                                        }
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (err: Exception) {
                                        Log.w("TvAppCatalog", "Failed to load more Series cat=$targetCat startPage=$startPage: ${err.message}")
                                        if (latestProfileId == targetProfileId) {
                                            seriesLoadError = err.message ?: "Failed to load more series from portal."
                                        }
                                    } finally {
                                        isLoadingMoreSeries = false
                                    }
                                }
                            }
                        }
                    } else null,
                    onSelectCategory = { catId ->
                        loadMoreSeriesJob?.cancel()
                        seriesLoadError = null
                        selectedSeriesCategory = catId
                        selectedSeriesPlatform = StreamingPlatform.ALL
                        seriesDiscoverMessage = ""
                        if (catId != null) {
                            val title = seriesCategories.firstOrNull { it.id == catId }?.cleanTitle ?: catId
                            touchRecentBucket("CATEGORY_SERIES", catId, title)
                        }
                    },
                    onOpenItem = { openSeriesDetail(it) },
                    onRequestPinMenu = { activeModal = ActiveModal.PinMenu(it) }
                )

                TvDestination.SETTINGS -> SettingsScreen(
                    activeProfile = activeProfile,
                    qrSetupUrl = qrSetupUrl,
                    incomingPayload = incomingSetupPayload,
                    diagnostics = diagnostics,
                    isRunningDiagnostics = isRunningDiagnostics,
                    isSyncing = isSyncing,
                    syncStatusMessage = syncStatusMessage,
                    hiddenCategories = hiddenCategories,
                    tmdbCustomToken = tmdbCustomToken,
                    tmdbTokenHint = tmdbTokenHint,
                    tmdbStatusMessage = tmdbStatusMessage,
                    cacheStatusMessage = cacheStatusMessage,
                    githubRepo = githubRepo,
                    pendingUpdate = pendingUpdate,
                    isCheckingUpdates = isCheckingUpdates,
                    updateStatusMessage = updateStatusMessage,
                    onStartSetupServer = { setupServer.start(scope) },
                    onStopSetupServer = { setupServer.stop() },
                    onSaveProfile = { name, portalUrl, mac, stbModel, sn, deviceId, deviceId2, sig ->
                        profileOpJob?.cancel()
                        profileOpJob = scope.launch {
                            saveAndSyncProfile(
                                name = name,
                                portalUrl = portalUrl,
                                mac = mac,
                                stbModel = stbModel,
                                sn = sn,
                                deviceId = deviceId,
                                deviceId2 = deviceId2,
                                sig = sig,
                                timezone = activeProfile?.timezone ?: "America/Chicago"
                            )
                        }
                    },
                    onRunDiagnostics = { triggerDiagnostics() },
                    onSyncCatalog = { triggerCatalogSync() },
                    onSwitchToDemo = { switchToDemoProfile() },
                    onUnhideCategory = { cat ->
                        scope.launch { pinRepo.setCategoryHidden(profileId, cat.type, cat.id, false) }
                    },
                    onSaveTmdbToken = { raw ->
                        tmdbTokenStore.setCustomOverride(raw)
                        tmdbCustomToken = tmdbTokenStore.getCustomOverride()
                        tmdbTokenHint = tmdbTokenStore.maskedHint()
                        tmdbStatusMessage = if (raw.isBlank()) "Reverted to built-in default TMDB token." else "Saved custom TMDB token."
                    },
                    onResetTmdbToken = {
                        tmdbTokenStore.setCustomOverride("")
                        tmdbCustomToken = ""
                        tmdbTokenHint = tmdbTokenStore.maskedHint()
                        tmdbStatusMessage = "Reverted to built-in default TMDB token."
                    },
                    onClearImageCache = {
                        scope.launch {
                            val app = context.applicationContext as TvAppApplication
                            val clearedImg = app.clearImageCache()
                            val clearedVid = withContext(Dispatchers.IO) { MediaStreamCache.clearCache(context) }
                            val imgMb = clearedImg / (1024.0 * 1024.0)
                            val vidMb = clearedVid / (1024.0 * 1024.0)
                            val stats = withContext(Dispatchers.IO) { MediaStreamCache.stats(context) }
                            val capMb = stats.maxBytes / (1024L * 1024L)
                            cacheStatusMessage = "Cleared %.1f MB images & %.1f MB video cache (Video cap: %d MB).".format(imgMb, vidMb, capMb)
                        }
                    },
                    onSaveGitHubRepo = { raw ->
                        tmdbTokenStore.setGitHubRepo(raw)
                        githubRepo = tmdbTokenStore.getGitHubRepo()
                        updateStatusMessage = "GitHub repo set to $githubRepo"
                    },
                    onCheckForUpdates = { checkForGitHubUpdates(silent = false) },
                    onTriggerPendingUpdate = { triggerPendingUpdate() }
                )
            }
        }

        // Mutually exclusive root modal overlays (Quick Search, Pin Menu, Exit Confirm, Phone QR)
        when (val modal = activeModal) {
            ActiveModal.None -> Unit
            is ActiveModal.QuickSearch -> {
                val sec = modal.section
                val (secName, hint, currentQ) = when (sec) {
                    TvDestination.LIVE -> Triple("Live TV", "cnn, espn, 4k", liveSearchQuery)
                    TvDestination.SPORTS -> Triple("Sports", "willow, espn, cricket", sportsSearchQuery)
                    TvDestination.MOVIES -> Triple("Movies", "matrix, dune, 4k", moviesSearchQuery)
                    TvDestination.SERIES -> Triple("TV Series", "severance, breaking bad", seriesSearchQuery)
                    else -> Triple(sec.label, "", "")
                }
                SectionQuickSearchOverlay(
                    sectionName = secName,
                    exampleHint = hint,
                    initialQuery = currentQ,
                    onSubmitQuery = { submitted ->
                        when (sec) {
                            TvDestination.LIVE -> liveSearchQuery = submitted
                            TvDestination.SPORTS -> sportsSearchQuery = submitted
                            TvDestination.MOVIES -> moviesSearchQuery = submitted
                            TvDestination.SERIES -> seriesSearchQuery = submitted
                            else -> Unit
                        }
                    },
                    onDismiss = {
                        activeModal = ActiveModal.None
                        restoreFocusTick++
                    }
                )
            }
            is ActiveModal.PinMenu -> {
                PinActionDialog(
                    target = modal.target,
                    collections = collections,
                    onDismiss = {
                        activeModal = ActiveModal.None
                        restoreFocusTick++
                    },
                    onTogglePinHome = { t ->
                        scope.launch {
                            pinRepo.togglePinHome(
                                profileId = profileId,
                                entityType = t.entityType,
                                entityId = t.entityId,
                                title = t.title,
                                subtitle = t.subtitle,
                                imageUrl = t.imageUrl,
                                extraCategoryType = t.extraCategoryType,
                                cmd = t.cmd
                            )
                        }
                    },
                    onPinToCollection = { t, colId ->
                        scope.launch {
                            pinRepo.pinToCollection(
                                profileId = profileId,
                                collectionId = colId,
                                entityType = t.entityType,
                                entityId = t.entityId,
                                title = t.title,
                                subtitle = t.subtitle,
                                imageUrl = t.imageUrl,
                                extraCategoryType = t.extraCategoryType,
                                cmd = t.cmd
                            )
                        }
                    },
                    onCreateCollectionAndPin = { t, colName ->
                        scope.launch {
                            val col = pinRepo.createCollection(profileId, colName)
                            pinRepo.pinToCollection(
                                profileId = profileId,
                                collectionId = col.id,
                                entityType = t.entityType,
                                entityId = t.entityId,
                                title = t.title,
                                subtitle = t.subtitle,
                                imageUrl = t.imageUrl,
                                extraCategoryType = t.extraCategoryType,
                                cmd = t.cmd
                            )
                        }
                    },
                    onMoveOrder = { t, delta ->
                        val colId = t.collectionId ?: PinnedItemEntity.DEFAULT_COLLECTION_HOME
                        scope.launch {
                            pinRepo.movePin(profileId, colId, t.entityType, t.entityId, delta)
                        }
                    },
                    onHideCategory = { t ->
                        scope.launch {
                            pinRepo.setCategoryHidden(
                                profileId = profileId,
                                type = t.extraCategoryType.ifBlank { CategoryType.LIVE },
                                categoryId = t.entityId,
                                hidden = true
                            )
                        }
                    }
                )
            }
            ActiveModal.ExitConfirm -> {
                ExitConfirmDialog(
                    onStay = {
                        activeModal = ActiveModal.None
                        restoreFocusTick++
                    },
                    onConfirmExit = {
                        activeModal = ActiveModal.None
                        onExitToLauncher()
                    }
                )
            }
            ActiveModal.PhoneQr -> {
                PhoneCompanionQrDialog(
                    phoneCompanionUrl = qrSetupUrl,
                    onDismiss = {
                        activeModal = ActiveModal.None
                        restoreFocusTick++
                    }
                )
            }
        }

        // Series Detail overlay driven by explicit SeriesDetailState
        val curSeriesState = seriesDetailState
        if (curSeriesState !is SeriesDetailState.Closed) {
            val ser = curSeriesState.activeSeries!!
            val loaded = curSeriesState as? SeriesDetailState.Loaded
            val seasons = loaded?.seasons.orEmpty()
            val selectedSeasonIdx = loaded?.selectedSeasonIndex ?: 0
            val episodes = loaded?.episodes.orEmpty()
            val isLoadingSeasons = curSeriesState is SeriesDetailState.LoadingSeasons
            val isLoadingEpisodes = loaded?.isLoadingEpisodes == true
            val meta = listOfNotNull(
                ser.year.takeIf { it.isNotBlank() },
                ser.rating.takeIf { it.isNotBlank() }?.let { "★ $it" },
                ser.genresStr.takeIf { it.isNotBlank() }
            ).joinToString(" • ")
            val isPinned = "${PinEntityType.SERIES}:${ser.id}" in pinnedKeys
            val watchedEpisodeIds = remember(allWatchProgress, ser.id) {
                val prefix = "${ser.id}:"
                allWatchProgress
                    .filter {
                        it.itemType == "EPISODE" &&
                            it.itemId.startsWith(prefix) &&
                            it.durationMs > 0L &&
                            it.positionMs >= (it.durationMs * 0.85).toLong()
                    }
                    .mapNotNull { it.episodeId.takeIf { epId -> epId.isNotBlank() } }
                    .toSet()
            }
            val isTopOverlay = !hasPlaybackOpen && !isModalOpen
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (isTopOverlay) {
                            Modifier.focusProperties { exit = { FocusRequester.Cancel } }
                        } else Modifier
                    )
            ) {
                val serEnr = enrichmentsByKey[NameNormalizer.tmdbCacheKey("tv", ser.name, ser.originalName, ser.year)]
                SeriesDetailScreen(
                    title = ser.name,
                    description = ser.description.ifBlank { serEnr?.overview.orEmpty() },
                    meta = meta,
                    platformBadge = TmdbPlatformNormalizer.formatBadge(serEnr),
                    isPinned = isPinned,
                    seasons = seasons,
                    selectedSeasonIndex = selectedSeasonIdx,
                    episodes = episodes,
                    watchedEpisodeIds = watchedEpisodeIds,
                    resumeEpisodeId = seriesProgressById[ser.id]?.episodeId.orEmpty(),
                    isLoadingSeasons = isLoadingSeasons,
                    isLoadingEpisodes = isLoadingEpisodes,
                    isTopOverlay = isTopOverlay,
                    restoreFocusTick = restoreFocusTick,
                    onSelectSeason = { idx ->
                        val cur = seriesDetailState as? SeriesDetailState.Loaded ?: return@SeriesDetailScreen
                        val season = cur.seasons.getOrNull(idx) ?: return@SeriesDetailScreen
                        episodesLoadJob?.cancel()
                        if (activeProfile?.isDemo == true) {
                            val demoEps = season.episodeNumbers.map {
                                StalkerEpisode("${ser.id}_s${season.seasonNumber}_e$it", ser.id, season.id, it, "Episode $it", "Sample episode synopsis", "demo://ep/$it", 50)
                            }
                            seriesDetailState = cur.copy(selectedSeasonIndex = idx, episodes = demoEps, isLoadingEpisodes = false)
                        } else {
                            seriesDetailState = cur.copy(selectedSeasonIndex = idx, episodes = emptyList(), isLoadingEpisodes = true)
                            episodesLoadJob = scope.launch {
                                val eps = runSuspendCatching { apiClient.getEpisodes(ser.id, season) }.getOrDefault(emptyList())
                                val after = seriesDetailState
                                if (after is SeriesDetailState.Loaded && after.series.id == ser.id && after.selectedSeasonIndex == idx) {
                                    seriesDetailState = after.copy(episodes = eps, isLoadingEpisodes = false)
                                }
                            }
                        }
                    },
                    onPlayEpisode = { season, ep ->
                        val epProgress = allWatchProgress.firstOrNull {
                            it.itemType == "EPISODE" && it.itemId == "${ser.id}:${ep.id}"
                        }
                        resolveAndPlay(
                            PlaybackRequest(
                                itemType = "SERIES",
                                itemId = ser.id,
                                title = ser.name,
                                subtitle = "S${season.seasonNumber.toString().padStart(2, '0')} E${ep.episodeNumber.toString().padStart(2, '0')} • ${ep.title}",
                                imageUrl = ser.posterUrl,
                                cmd = ep.cmd.ifBlank { ser.cmd },
                                isLive = false,
                                initialPositionMs = epProgress?.positionMs ?: 0L,
                                expectedDurationMs = ep.durationMinutes.coerceAtLeast(0) * 60_000L,
                                episodeNumber = ep.episodeNumber,
                                seasonId = season.id,
                                episodeId = ep.id,
                                episodeTitle = ep.title
                            )
                        )
                    },
                    onTogglePin = {
                        scope.launch {
                            pinRepo.togglePinHome(
                                profileId = profileId,
                                entityType = PinEntityType.SERIES,
                                entityId = ser.id,
                                title = ser.name,
                                subtitle = meta,
                                imageUrl = ser.posterUrl,
                                cmd = ser.cmd
                            )
                        }
                    },
                    onBack = {
                        closeSeriesDetail()
                        restoreFocusTick++
                    }
                )
            }
        }

        // Fullscreen Player overlay driven by explicit PlaybackState
        val curPlayback = playbackState
        val activeReq = curPlayback.activeRequest
        if (curPlayback !is PlaybackState.Idle && activeReq != null) {
            val pinnedChannels = homePins.filter { it.entityType == PinEntityType.CHANNEL }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .focusProperties { exit = { FocusRequester.Cancel } }
            ) {
                PlayerScreen(
                    playbackState = curPlayback,
                    httpClient = container.mediaHttpClient,
                    streamHeadersProvider = { apiClient.sessionManager.streamHeaders() },
                    isPinned = "${if (activeReq.itemType == "CHANNEL") PinEntityType.CHANNEL else activeReq.itemType}:${activeReq.itemId}" in pinnedKeys,
                    pinnedChannels = pinnedChannels,
                    handoffPlayer = handoffPreview?.second,
                    handoffStreamUrl = handoffPreview?.first,
                    onRetryFreshLink = { nextAttempt, resumePosMs ->
                        val retryReq = if (!activeReq.isLive && resumePosMs != null && resumePosMs > 0L) {
                            activeReq.copy(initialPositionMs = resumePosMs)
                        } else {
                            activeReq
                        }
                        resolveAndPlay(retryReq, attempt = nextAttempt, forceFreshAuth = true)
                    },
                    onReportError = { msg ->
                        playbackState = PlaybackState.Error(activeReq, msg, curPlayback.activeAttempt)
                    },
                    onTogglePin = {
                        scope.launch {
                            pinRepo.togglePinHome(
                                profileId = profileId,
                                entityType = if (activeReq.itemType == "CHANNEL") PinEntityType.CHANNEL else activeReq.itemType,
                                entityId = activeReq.itemId,
                                title = activeReq.title,
                                subtitle = activeReq.subtitle,
                                imageUrl = activeReq.imageUrl,
                                cmd = activeReq.cmd
                            )
                        }
                    },
                    onSwitchPinnedChannel = { pin ->
                        val ch = channelById[pin.entityId]
                        resolveAndPlay(
                            PlaybackRequest(
                                itemType = "CHANNEL",
                                itemId = pin.entityId,
                                title = pin.title,
                                subtitle = liveEpgTitles[pin.entityId].orEmpty().ifBlank { pin.subtitle },
                                imageUrl = pin.imageUrl.ifBlank { ch?.logoUrl.orEmpty() },
                                cmd = pin.cmd.ifBlank { ch?.cmd.orEmpty() },
                                isLive = true
                            ),
                            resolveDelayMs = 250L
                        )
                    },
                    onZapChannel = { delta ->
                        val idx = allChannels.indexOfFirst { it.id == activeReq.itemId }
                        if (idx >= 0 && allChannels.isNotEmpty()) {
                            val next = allChannels[(idx + delta + allChannels.size) % allChannels.size]
                            resolveAndPlay(
                                PlaybackRequest(
                                    itemType = "CHANNEL",
                                    itemId = next.id,
                                    title = next.cleanName,
                                    subtitle = liveEpgTitles[next.id].orEmpty(),
                                    imageUrl = next.logoUrl,
                                    cmd = next.cmd,
                                    isLive = true
                                ),
                                resolveDelayMs = 350L
                            )
                        }
                    },
                    onSaveProgress = { savedReq, pos, dur ->
                        if (profileId > 0L && !savedReq.isLive && pos > 0L) {
                            scope.launch {
                                val now = System.currentTimeMillis()
                                if (savedReq.itemType == "SERIES" && savedReq.episodeId.isNotBlank() && savedReq.episodeId != "0") {
                                    // Per-episode bookmark for resume & WATCHED badges
                                    pinRepo.saveWatchProgress(
                                        WatchProgressEntity(
                                            profileId = profileId,
                                            itemType = "EPISODE",
                                            itemId = "${savedReq.itemId}:${savedReq.episodeId}",
                                            title = savedReq.title,
                                            subtitle = savedReq.subtitle,
                                            imageUrl = savedReq.imageUrl,
                                            cmd = savedReq.cmd,
                                            positionMs = pos,
                                            durationMs = dur,
                                            seasonId = savedReq.seasonId,
                                            episodeId = savedReq.episodeId,
                                            episodeNumber = savedReq.episodeNumber,
                                            episodeTitle = savedReq.episodeTitle,
                                            lastPlayedAt = now
                                        )
                                    )
                                }
                                // Parent Movie / Series Continue Watching row
                                pinRepo.saveWatchProgress(
                                    WatchProgressEntity(
                                        profileId = profileId,
                                        itemType = savedReq.itemType,
                                        itemId = savedReq.itemId,
                                        title = savedReq.title,
                                        subtitle = savedReq.subtitle,
                                        imageUrl = savedReq.imageUrl,
                                        cmd = savedReq.cmd,
                                        positionMs = pos,
                                        durationMs = dur,
                                        seasonId = savedReq.seasonId.takeIf { it != "0" }.orEmpty(),
                                        episodeId = savedReq.episodeId.takeIf { it != "0" }.orEmpty(),
                                        episodeNumber = savedReq.episodeNumber,
                                        episodeTitle = savedReq.episodeTitle,
                                        lastPlayedAt = now
                                    )
                                )
                            }
                        }
                    },
                    onRegisterBackInterceptor = { cb -> playerBackInterceptor = cb },
                    onClose = {
                        closePlayback()
                        restoreFocusTick++
                    }
                )
            }
        }
    }
}
