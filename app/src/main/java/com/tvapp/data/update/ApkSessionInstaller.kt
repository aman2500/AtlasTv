package com.tvapp.data.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import com.tvapp.MainActivity
import com.tvapp.ui.player.PlaybackDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

sealed interface ApkInstallEvent {
    data object Succeeded : ApkInstallEvent
    data object Cancelled : ApkInstallEvent
    data class Failed(val message: String) : ApkInstallEvent
}

/**
 * Installs APK updates via Android's [PackageInstaller.Session] API so Google TV displays a
 * compact system confirmation dialog overlaid on AtlasTV's dark UI instead of launching the
 * full-screen white legacy `ACTION_VIEW` PackageInstaller activity.
 *
 * Falls back cleanly to `FileProvider` + `ACTION_VIEW` only if an OEM rejects sessions.
 */
object ApkSessionInstaller {
    private const val PREFS_NAME = "tvapp_self_update"
    private const val KEY_PENDING_RELAUNCH_MS = "pending_relaunch_ms"
    private const val RELAUNCH_WINDOW_MS = 5L * 60_000L

    private val _events = MutableSharedFlow<ApkInstallEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<ApkInstallEvent> = _events.asSharedFlow()
    private val relaunchedInProcess = AtomicBoolean(false)

    internal fun emitEvent(event: ApkInstallEvent) {
        _events.tryEmit(event)
    }

    internal fun markPendingRelaunch(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_PENDING_RELAUNCH_MS, System.currentTimeMillis())
            .apply()
    }

    /**
     * Automatically relaunches AtlasTV after an in-app self-update finishes.
     * Guarded by a short-lived marker (or recent `pending_update.apk` in cacheDir) and an
     * in-process atomic flag so both `STATUS_SUCCESS` and `MY_PACKAGE_REPLACED` never double-launch.
     */
    internal fun tryAutoRelaunchAfterUpdate(context: Context, source: String) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val markedAt = prefs.getLong(KEY_PENDING_RELAUNCH_MS, 0L)
        val pendingApk = File(appCtx.cacheDir, "pending_update.apk")
        val githubApk = File(appCtx.cacheDir, "github_release_update.apk")
        val hasRecentMarker = markedAt > 0L && (now - markedAt) in 0L..RELAUNCH_WINDOW_MS
        val hasRecentApk = (pendingApk.exists() && (now - pendingApk.lastModified()) in 0L..RELAUNCH_WINDOW_MS) ||
            (githubApk.exists() && (now - githubApk.lastModified()) in 0L..RELAUNCH_WINDOW_MS)

        if (!hasRecentMarker && !hasRecentApk) return
        if (!relaunchedInProcess.compareAndSet(false, true)) return

        // Clear marker & staged APK files so future background/ADB updates don't unexpectedly pop open
        prefs.edit().remove(KEY_PENDING_RELAUNCH_MS).apply()
        runCatching { if (pendingApk.exists()) pendingApk.delete() }
        runCatching { if (githubApk.exists()) githubApk.delete() }

        val powerMgr = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (powerMgr != null && !powerMgr.isInteractive) {
            PlaybackDiagnostics.log("TvAppUpdate", "Skip auto-relaunch ($source): TV screen is off")
            return
        }

        val launchIntent = (
            appCtx.packageManager.getLeanbackLaunchIntentForPackage(appCtx.packageName)
                ?: appCtx.packageManager.getLaunchIntentForPackage(appCtx.packageName)
                ?: Intent(appCtx, MainActivity::class.java)
            ).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                )
            }
        val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(appCtx)
        runCatching {
            PlaybackDiagnostics.log("TvAppUpdate", "Auto-relaunching AtlasTV after update ($source, canDrawOverlays=$canOverlay)")
            Toast.makeText(appCtx, "AtlasTV updated — restarting…", Toast.LENGTH_SHORT).show()
            appCtx.startActivity(launchIntent)
        }.onFailure { err ->
            PlaybackDiagnostics.log("TvAppUpdate", "Auto-relaunch blocked ($source, canDrawOverlays=$canOverlay): ${err.message}")
            Toast.makeText(appCtx, "AtlasTV updated — ready to open!", Toast.LENGTH_LONG).show()
        }
    }

    suspend fun install(context: Context, apkFile: File): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(apkFile.exists() && apkFile.length() > 1024L) { "Update APK file is missing or empty." }
            val appCtx = context.applicationContext
            markPendingRelaunch(appCtx)
            val packageInstaller = appCtx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(appCtx.packageName)
                setSize(apkFile.length())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }
            val sessionId = packageInstaller.createSession(params)
            val session = packageInstaller.openSession(sessionId)
            try {
                session.openWrite("tvapp_update.apk", 0L, apkFile.length()).use { out ->
                    apkFile.inputStream().buffered(64 * 1024).use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                    session.fsync(out)
                }
                val callbackIntent = Intent(appCtx, ApkInstallResultReceiver::class.java).apply {
                    action = ApkInstallResultReceiver.ACTION_INSTALL_RESULT
                }
                val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }
                val pendingIntent = PendingIntent.getBroadcast(appCtx, sessionId, callbackIntent, flags)
                PlaybackDiagnostics.log("TvAppUpdate", "Committed PackageInstaller sessionId=$sessionId bytes=${apkFile.length()}")
                session.commit(pendingIntent.intentSender)
            } catch (ex: Exception) {
                runCatching { session.abandon() }
                throw ex
            } finally {
                runCatching { session.close() }
            }
        }.recoverCatching { sessionErr ->
            PlaybackDiagnostics.log("TvAppUpdate", "PackageInstaller.Session failed (${sessionErr.message}); falling back to ACTION_VIEW")
            withContext(Dispatchers.Main) {
                val apkUri: Uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(apkUri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(installIntent)
            }
        }
    }
}

class ApkInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_RESULT) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val statusMsg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirmIntent) }
                        .onFailure { err ->
                            PlaybackDiagnostics.log("TvAppUpdate", "Failed to launch confirm overlay: ${err.message}")
                            ApkSessionInstaller.emitEvent(ApkInstallEvent.Failed(err.message ?: "Unable to open installer prompt"))
                        }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                PlaybackDiagnostics.log("TvAppUpdate", "App update installed successfully")
                ApkSessionInstaller.emitEvent(ApkInstallEvent.Succeeded)
                ApkSessionInstaller.tryAutoRelaunchAfterUpdate(context, source = "STATUS_SUCCESS")
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                PlaybackDiagnostics.log("TvAppUpdate", "Update cancelled by user")
                ApkSessionInstaller.emitEvent(ApkInstallEvent.Cancelled)
            }
            else -> {
                val detail = statusMsg.ifBlank { "Install error code $status" }
                PlaybackDiagnostics.log("TvAppUpdate", "Update install failed: $detail")
                ApkSessionInstaller.emitEvent(ApkInstallEvent.Failed(detail))
                Toast.makeText(context, "Update failed: $detail", Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "com.tvapp.ACTION_APK_INSTALL_RESULT"
    }
}

/**
 * Triggered by Android right after AtlasTV replaces itself with a newer APK so the app
 * restarts automatically instead of leaving the user on the Google TV Home screen.
 */
class AppUpdateReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        ApkSessionInstaller.tryAutoRelaunchAfterUpdate(context, source = "MY_PACKAGE_REPLACED")
    }
}
