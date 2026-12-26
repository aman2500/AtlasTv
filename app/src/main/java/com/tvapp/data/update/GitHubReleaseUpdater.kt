package com.tvapp.data.update

import android.content.Context
import com.tvapp.data.stalker.StalkerJson
import com.tvapp.data.stalker.str
import com.tvapp.domain.awaitResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

data class GitHubReleaseInfo(
    val tagName: String,
    val title: String,
    val notes: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val htmlUrl: String
) {
    val cleanVersion: String
        get() = tagName.trim().removePrefix("v").removePrefix("V")
}

sealed interface PendingUpdateState {
    data object None : PendingUpdateState
    data class AvailableOnGitHub(val release: GitHubReleaseInfo) : PendingUpdateState
    data class Downloading(val versionLabel: String, val progressPercent: Int) : PendingUpdateState
    data class ReadyToInstall(
        val apkFile: File,
        val versionLabel: String,
        val sourceLabel: String,
        val notes: String = ""
    ) : PendingUpdateState
}

/**
 * Checks public GitHub Releases (`https://api.github.com/repos/<owner>/<repo>/releases/latest`)
 * and downloads the latest `.apk` asset cleanly into `cacheDir/pending_update.apk`.
 */
class GitHubReleaseUpdater(
    private val apiHttpClient: OkHttpClient,
    private val downloadHttpClient: OkHttpClient,
    private val apiBaseUrl: String = "https://api.github.com"
) {
    suspend fun checkLatestRelease(
        repoSlug: String,
        currentVersionName: String
    ): Result<GitHubReleaseInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanRepo = repoSlug.trim().removePrefix("https://github.com/").removeSuffix("/").removeSuffix(".git")
            require(cleanRepo.contains("/")) { "Invalid GitHub repo (expected owner/repo)." }

            val req = Request.Builder()
                .url("${apiBaseUrl.trimEnd('/')}/repos/$cleanRepo/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "AtlasTV-AndroidTV/$currentVersionName")
                .get()
                .build()

            apiHttpClient.newCall(req).awaitResponse().use { resp ->
                if (resp.code == 404) return@runCatching null // No releases published yet
                if (!resp.isSuccessful) {
                    throw IllegalStateException("GitHub API HTTP ${resp.code}")
                }
                val raw = resp.body?.string().orEmpty()
                val obj = StalkerJson.parseToJsonElement(raw) as? JsonObject ?: return@runCatching null
                val release = parseReleaseJson(obj) ?: return@runCatching null
                if (isNewerVersion(release.tagName, currentVersionName)) release else null
            }
        }
    }

    suspend fun downloadReleaseApk(
        context: Context,
        release: GitHubReleaseInfo,
        onProgress: (percent: Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(release.apkDownloadUrl)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", "AtlasTV-AndroidTV")
                .get()
                .build()

            val partFile = File(context.applicationContext.cacheDir, "pending_update.apk.part")
            val finalFile = File(context.applicationContext.cacheDir, "pending_update.apk")
            if (partFile.exists()) partFile.delete()

            downloadHttpClient.newCall(req).awaitResponse().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Download failed (HTTP ${resp.code})")
                }
                val body = resp.body ?: throw IllegalStateException("Empty APK response")
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes
                if (totalBytes > MAX_APK_BYTES) {
                    throw IllegalStateException("APK exceeds 150 MB safety limit.")
                }
                var downloaded = 0L
                var lastPct = -1
                val buf = ByteArray(32 * 1024)
                var checkedMagic = false
                body.byteStream().use { input ->
                    partFile.outputStream().buffered(64 * 1024).use { out ->
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            if (!checkedMagic) {
                                checkedMagic = true
                                if (read < 2 || buf[0] != 0x50.toByte() || buf[1] != 0x4B.toByte()) {
                                    throw IllegalStateException("Downloaded file is not a valid APK (ZIP header missing).")
                                }
                            }
                            out.write(buf, 0, read)
                            downloaded += read
                            if (downloaded > MAX_APK_BYTES) {
                                throw IllegalStateException("APK download exceeded 150 MB limit.")
                            }
                            if (totalBytes > 0L) {
                                val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                    }
                }
            }
            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }
            onProgress(100)
            finalFile
        }
    }

    companion object {
        private const val MAX_APK_BYTES = 150L * 1024L * 1024L

        fun parseReleaseJson(obj: JsonObject): GitHubReleaseInfo? {
            val tag = obj.str("tag_name")
            if (tag.isBlank()) return null
            val assets = obj["assets"] as? JsonArray ?: return null
            val apkAsset = assets.mapNotNull { it as? JsonObject }.firstOrNull { asset ->
                asset.str("name").endsWith(".apk", ignoreCase = true) &&
                    asset.str("browser_download_url").startsWith("http")
            } ?: return null

            val sizeBytes = apkAsset["size"]?.jsonPrimitive?.longOrNull ?: 0L
            return GitHubReleaseInfo(
                tagName = tag,
                title = obj.str("name").ifBlank { tag },
                notes = obj.str("body").trim().take(240),
                apkName = apkAsset.str("name"),
                apkDownloadUrl = apkAsset.str("browser_download_url"),
                apkSizeBytes = sizeBytes,
                htmlUrl = obj.str("html_url")
            )
        }

        fun parseVersionParts(raw: String): List<Int> {
            val cleaned = raw.trim().removePrefix("v").removePrefix("V")
                .substringBefore('-')
                .substringBefore('+')
            return cleaned.split('.')
                .mapNotNull { it.trim().toIntOrNull() }
        }

        fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
            val remote = parseVersionParts(remoteTag)
            val current = parseVersionParts(currentVersion)
            if (remote.isEmpty() || current.isEmpty()) return false
            val maxLen = maxOf(remote.size, current.size)
            for (i in 0 until maxLen) {
                val r = remote.getOrElse(i) { 0 }
                val c = current.getOrElse(i) { 0 }
                if (r != c) return r > c
            }
            return false
        }
    }
}
