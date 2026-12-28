package com.tvapp.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import com.tvapp.ui.components.TvPrimaryButton
import com.tvapp.ui.components.TvSecondaryButton
import com.tvapp.ui.components.TvTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.tvapp.BuildConfig
import com.tvapp.data.companion.QrCodeGenerator
import com.tvapp.data.companion.SubmittedProfilePayload
import com.tvapp.data.local.CategoryEntity
import com.tvapp.data.local.ProfileEntity
import com.tvapp.data.stalker.DiagnosticStepResult
import com.tvapp.data.update.PendingUpdateState
import com.tvapp.ui.components.SectionHeader
import com.tvapp.ui.theme.TvColors

@Composable
fun SettingsScreen(
    activeProfile: ProfileEntity?,
    qrSetupUrl: String?,
    incomingPayload: SubmittedProfilePayload?,
    diagnostics: List<DiagnosticStepResult>,
    isRunningDiagnostics: Boolean,
    isSyncing: Boolean,
    syncStatusMessage: String,
    hiddenCategories: List<CategoryEntity>,
    tmdbCustomToken: String = "",
    tmdbTokenHint: String = "Not configured",
    tmdbStatusMessage: String = "",
    cacheStatusMessage: String = "",
    githubRepo: String = "aman2500/AtlasTV",
    pendingUpdate: PendingUpdateState = PendingUpdateState.None,
    isCheckingUpdates: Boolean = false,
    updateStatusMessage: String = "",
    onStartSetupServer: () -> Unit,
    onStopSetupServer: () -> Unit,
    onSaveProfile: (
        name: String,
        portalUrl: String,
        mac: String,
        stbModel: String,
        sn: String,
        deviceId: String,
        deviceId2: String,
        signature: String
    ) -> Unit,
    onRunDiagnostics: () -> Unit,
    onSyncCatalog: () -> Unit,
    onSwitchToDemo: () -> Unit,
    onUnhideCategory: (CategoryEntity) -> Unit,
    onSaveTmdbToken: (String) -> Unit = {},
    onResetTmdbToken: () -> Unit = {},
    onClearImageCache: () -> Unit = {},
    onSaveGitHubRepo: (String) -> Unit = {},
    onCheckForUpdates: () -> Unit = {},
    onTriggerPendingUpdate: () -> Unit = {}
) {
    var tmdbTokenInput by remember(tmdbCustomToken) { mutableStateOf(tmdbCustomToken) }
    var githubRepoInput by remember(githubRepo) { mutableStateOf(githubRepo) }
    val settingsContext = LocalContext.current
    val settingsLifecycle = LocalLifecycleOwner.current
    var canAutoRestartOverlay by remember {
        mutableStateOf(Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(settingsContext))
    }
    DisposableEffect(settingsLifecycle, settingsContext) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canAutoRestartOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(settingsContext)
            }
        }
        settingsLifecycle.lifecycle.addObserver(observer)
        onDispose { settingsLifecycle.lifecycle.removeObserver(observer) }
    }
    var name by remember(activeProfile?.id) { mutableStateOf(activeProfile?.name ?: "My IPTV") }
    var portalUrl by remember(activeProfile?.id) {
        mutableStateOf(if (activeProfile?.isDemo == true) "" else activeProfile?.portalUrl.orEmpty())
    }
    var mac by remember(activeProfile?.id) {
        mutableStateOf(if (activeProfile?.isDemo == true) "" else activeProfile?.macAddress.orEmpty())
    }
    var stbModel by remember(activeProfile?.id) { mutableStateOf(activeProfile?.stbModel ?: "MAG254") }
    var sn by remember(activeProfile?.id) { mutableStateOf(activeProfile?.serialNumber.orEmpty()) }
    var deviceId by remember(activeProfile?.id) { mutableStateOf(activeProfile?.deviceId.orEmpty()) }
    var deviceId2 by remember(activeProfile?.id) { mutableStateOf(activeProfile?.deviceId2.orEmpty()) }
    var signature by remember(activeProfile?.id) { mutableStateOf(activeProfile?.signature.orEmpty()) }
    var showAdvanced by remember { mutableStateOf(false) }

    // Auto-populate form when the user sends credentials from their phone via QR code
    LaunchedEffect(incomingPayload) {
        if (incomingPayload != null) {
            name = incomingPayload.name.ifBlank { name }
            portalUrl = incomingPayload.portalUrl
            mac = incomingPayload.macAddress
            stbModel = incomingPayload.stbModel.ifBlank { "MAG254" }
            sn = incomingPayload.serialNumber
            deviceId = incomingPayload.deviceId
            deviceId2 = incomingPayload.deviceId2
            signature = incomingPayload.signature
            if (sn.isNotBlank() || deviceId.isNotBlank() || signature.isNotBlank()) {
                showAdvanced = true
            }
        }
    }

    LaunchedEffect(Unit) {
        onStartSetupServer()
    }

    val setupQrUrl = remember(qrSetupUrl) {
        qrSetupUrl?.let { it.trimEnd('/') + "/setup" }
    }

    val qrBitmap = remember(setupQrUrl) {
        setupQrUrl?.let { QrCodeGenerator.generate(it, sizePx = 280) }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background),
        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Settings & StbEmu Profile",
                    color = TvColors.TextPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Enter your exact StbEmu Portal URL + MAC address, or scan the QR code to paste from your phone.",
                    color = TvColors.TextSecondary,
                    fontSize = 13.sp
                )
            }
        }

        // Top row: QR Companion Card + Profile Form
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.Top
            ) {
                // QR Setup Card
                Column(
                    modifier = Modifier
                        .weight(0.36f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(TvColors.Surface)
                        .border(1.dp, TvColors.Border, RoundedCornerShape(14.dp))
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "Quick Setup via Phone",
                        color = TvColors.Accent,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (qrBitmap != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White)
                                .padding(8.dp)
                        ) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = "Setup QR Code",
                                modifier = Modifier.size(168.dp)
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .size(180.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(TvColors.SurfaceElevated),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Starting LAN server…", color = TvColors.TextMuted, fontSize = 12.sp)
                        }
                    }
                    Text(
                        text = setupQrUrl ?: "Connect TV & phone to same Wi-Fi",
                        color = TvColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Scan to open Phone Settings directly on the same Wi-Fi.",
                        color = TvColors.TextMuted,
                        fontSize = 11.sp
                    )
                }

                // Credentials Form
                Column(
                    modifier = Modifier
                        .weight(0.64f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(TvColors.Surface)
                        .border(1.dp, TvColors.Border, RoundedCornerShape(14.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "StbEmu Credentials",
                        color = TvColors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    SetupField(label = "Profile Name", value = name, onValueChange = { name = it })
                    SetupField(
                        label = "Portal URL (from StbEmu → Portal settings)",
                        value = portalUrl,
                        placeholder = "http://provider.example:8080/c/",
                        onValueChange = { portalUrl = it }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SetupField(
                            label = "Emulated MAC Address",
                            value = mac,
                            placeholder = "00:1A:79:XX:XX:XX",
                            onValueChange = { mac = it },
                            modifier = Modifier.weight(1.4f)
                        )
                        SetupField(
                            label = "STB Model",
                            value = stbModel,
                            placeholder = "MAG254",
                            onValueChange = { stbModel = it },
                            modifier = Modifier.weight(0.8f)
                        )
                    }

                    if (showAdvanced) {
                        SetupField("Serial Number (SN, optional)", sn, onValueChange = { sn = it })
                        SetupField("Device ID (optional)", deviceId, onValueChange = { deviceId = it })
                        SetupField("Device ID2 (optional)", deviceId2, onValueChange = { deviceId2 = it })
                        SetupField("Signature (optional)", signature, onValueChange = { signature = it })
                    }

                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TvPrimaryButton(
                            text = "Save & Connect",
                            onClick = {
                                onSaveProfile(name, portalUrl, mac, stbModel, sn, deviceId, deviceId2, signature)
                            }
                        )
                        TvSecondaryButton(text = "Test Diagnostics", onClick = onRunDiagnostics)
                        TvSecondaryButton(
                            text = if (showAdvanced) "Hide Advanced" else "Device IDs / SN",
                            onClick = { showAdvanced = !showAdvanced }
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TvSecondaryButton(
                            text = if (isSyncing) "Syncing…" else "Refresh Catalog",
                            onClick = onSyncCatalog
                        )
                        TvSecondaryButton(text = "Load Demo Mode", onClick = onSwitchToDemo)
                    }
                    if (syncStatusMessage.isNotBlank()) {
                        Text(syncStatusMessage, color = TvColors.Accent, fontSize = 12.sp)
                    }
                }
            }
        }

        // Connection Diagnostics output
        if (diagnostics.isNotEmpty() || isRunningDiagnostics) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(TvColors.Surface)
                        .border(1.dp, TvColors.Border, RoundedCornerShape(14.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SectionHeader("Connection Diagnostics")
                        if (isRunningDiagnostics) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = TvColors.Accent)
                        }
                    }
                    diagnostics.forEach { step ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (step.success) Icons.Rounded.CheckCircle else Icons.Rounded.Error,
                                contentDescription = null,
                                tint = if (step.success) TvColors.Success else TvColors.LiveRed,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "${step.step}: ",
                                color = TvColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "${step.detail} (${step.durationMs} ms)",
                                color = if (step.success) TvColors.TextSecondary else TvColors.LiveRed,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }
        }

        // TMDB Streaming Enrichment & Storage Cache card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(TvColors.Surface)
                    .border(1.dp, TvColors.Border, RoundedCornerShape(14.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader("TMDB Streaming Enrichment & Storage Cache")
                    Text(
                        text = tmdbTokenHint,
                        color = TvColors.Accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(
                    text = "Adds Netflix, HBO / Max, Hulu, Prime, StarPlus/JioHotstar, SonyLIV, ZEE5 & Colors badges and filtering. Accepts a v4 Read Access Token (JWT) or v3 API key.",
                    color = TvColors.TextSecondary,
                    fontSize = 12.sp
                )
                SetupField(
                    label = "Custom TMDB Token / API Key (leave blank for built-in default)",
                    value = tmdbTokenInput,
                    placeholder = "Paste Bearer JWT or v3 api_key…",
                    onValueChange = { tmdbTokenInput = it }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvPrimaryButton(
                        text = "Save TMDB Token",
                        onClick = { onSaveTmdbToken(tmdbTokenInput) }
                    )
                    TvSecondaryButton(
                        text = "Use Default",
                        onClick = {
                            tmdbTokenInput = ""
                            onResetTmdbToken()
                        }
                    )
                    TvSecondaryButton(
                        text = "Clear Video & Image Cache",
                        onClick = onClearImageCache
                    )
                }
                if (tmdbStatusMessage.isNotBlank()) {
                    Text(tmdbStatusMessage, color = TvColors.Accent, fontSize = 12.sp)
                }
                if (cacheStatusMessage.isNotBlank()) {
                    Text(cacheStatusMessage, color = TvColors.Success, fontSize = 12.sp)
                }
            }
        }

        // App Updates (GitHub Releases & Wi-Fi) card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(TvColors.Surface)
                    .border(1.dp, TvColors.Border, RoundedCornerShape(14.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader("App Updates (GitHub Releases & Wi-Fi)")
                    Text(
                        text = "v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                        color = TvColors.Accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(
                    text = "Check public GitHub Releases remotely (no PC on Wi-Fi needed) or push updates over Wi-Fi. Uses Android's compact overlay installer and preserves your profile, pins, and saved TMDB key.",
                    color = TvColors.TextSecondary,
                    fontSize = 12.sp
                )
                SetupField(
                    label = "GitHub Releases Repository (owner/repo)",
                    value = githubRepoInput,
                    placeholder = "aman2500/AtlasTV",
                    onValueChange = { githubRepoInput = it }
                )
                if (pendingUpdate is PendingUpdateState.Downloading) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Downloading ${pendingUpdate.versionLabel}… ${pendingUpdate.progressPercent}%",
                            color = TvColors.Accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        LinearProgressIndicator(
                            progress = { (pendingUpdate.progressPercent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                            color = TvColors.Accent,
                            trackColor = TvColors.Background
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Single persistent primary button across all update states so D-pad focus
                    // never drops when clicking Check -> Download & Install -> Downloading -> Install.
                    val primaryUpdateLabel = when (val cur = pendingUpdate) {
                        is PendingUpdateState.ReadyToInstall -> "Install ${cur.versionLabel}"
                        is PendingUpdateState.AvailableOnGitHub -> "Download & Install ${cur.release.tagName}"
                        is PendingUpdateState.Downloading -> "Downloading… ${cur.progressPercent}%"
                        PendingUpdateState.None -> if (isCheckingUpdates) "Checking…" else "Check for Updates"
                    }
                    TvPrimaryButton(
                        text = primaryUpdateLabel,
                        onClick = {
                            when (pendingUpdate) {
                                is PendingUpdateState.ReadyToInstall,
                                is PendingUpdateState.AvailableOnGitHub -> onTriggerPendingUpdate()
                                is PendingUpdateState.Downloading -> Unit
                                PendingUpdateState.None -> if (!isCheckingUpdates) {
                                    if (githubRepoInput.trim() != githubRepo) {
                                        onSaveGitHubRepo(githubRepoInput)
                                    }
                                    onCheckForUpdates()
                                }
                            }
                        }
                    )
                    if (pendingUpdate !is PendingUpdateState.None && pendingUpdate !is PendingUpdateState.Downloading) {
                        TvSecondaryButton(
                            text = if (isCheckingUpdates) "Checking…" else "Re-check GitHub",
                            onClick = {
                                if (!isCheckingUpdates) {
                                    if (githubRepoInput.trim() != githubRepo) {
                                        onSaveGitHubRepo(githubRepoInput)
                                    }
                                    onCheckForUpdates()
                                }
                            }
                        )
                    }
                    if (githubRepoInput.trim() != githubRepo) {
                        TvSecondaryButton(
                            text = "Save Repo",
                            onClick = { onSaveGitHubRepo(githubRepoInput) }
                        )
                    }
                }
                if (updateStatusMessage.isNotBlank()) {
                    Text(updateStatusMessage, color = TvColors.Accent, fontSize = 12.sp)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (canAutoRestartOverlay) {
                                "Auto-Restart After Updates: Enabled"
                            } else {
                                "Auto-Restart After Updates: Needs Permission"
                            },
                            color = if (canAutoRestartOverlay) TvColors.Success else TvColors.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (canAutoRestartOverlay) {
                                "AtlasTV will automatically reopen as soon as an update finishes installing."
                            } else {
                                "Allow 'Display over other apps' for AtlasTV so Google TV lets it reopen automatically after updating."
                            },
                            color = TvColors.TextSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                    if (!canAutoRestartOverlay && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        TvSecondaryButton(
                            text = "Enable Auto-Restart",
                            onClick = {
                                val pkgUri = Uri.parse("package:${settingsContext.packageName}")
                                val overlayIntent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                val launched = runCatching {
                                    settingsContext.startActivity(overlayIntent)
                                    true
                                }.getOrDefault(false)
                                if (!launched) {
                                    runCatching {
                                        settingsContext.startActivity(
                                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }

        // Hidden categories manager
        if (hiddenCategories.isNotEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(TvColors.Surface)
                        .border(1.dp, TvColors.Border, RoundedCornerShape(14.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SectionHeader("Hidden Categories", "${hiddenCategories.size}")
                    hiddenCategories.forEach { cat ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${cat.cleanTitle} (${cat.type})", color = TvColors.TextPrimary, fontSize = 14.sp)
                            TvSecondaryButton(text = "Unhide", onClick = { onUnhideCategory(cat) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupField(
    label: String,
    value: String,
    placeholder: String = "",
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth()
) {
    TvTextField(
        value = value,
        onValueChange = onValueChange,
        label = label,
        placeholder = placeholder,
        containerColor = TvColors.Background,
        modifier = modifier
    )
}
