package com.tvapp.data.tmdb

import android.content.Context
import com.tvapp.BuildConfig

/**
 * Stores an optional user-provided TMDB Read Access Token (JWT) or v3 API key in
 * SharedPreferences, falling back to [BuildConfig.DEFAULT_TMDB_TOKEN] injected from
 * the gitignored `local.properties` file.
 *
 * Also persists any previously bundled `DEFAULT_TMDB_TOKEN` into private TV-local
 * SharedPreferences so installing a clean public GitHub Release APK (built without
 * private tokens) retains the TV's existing TMDB API key automatically.
 */
class TmdbTokenStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        val bundled = BuildConfig.DEFAULT_TMDB_TOKEN.trim()
        if (bundled.isNotBlank() && prefs.getString(KEY_PERSISTED_DEFAULT, "").orEmpty() != bundled) {
            prefs.edit().putString(KEY_PERSISTED_DEFAULT, bundled).apply()
        }
    }

    fun getCustomOverride(): String = prefs.getString(KEY_OVERRIDE, "").orEmpty().trim()

    fun isUsingCustom(): Boolean = getCustomOverride().isNotBlank()

    fun getEffectiveToken(): String {
        val override = getCustomOverride()
        if (override.isNotBlank()) return override
        val bundled = BuildConfig.DEFAULT_TMDB_TOKEN.trim()
        if (bundled.isNotBlank()) return bundled
        return prefs.getString(KEY_PERSISTED_DEFAULT, "").orEmpty().trim()
    }

    fun isConfigured(): Boolean = getEffectiveToken().isNotBlank()

    fun setCustomOverride(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            prefs.edit().remove(KEY_OVERRIDE).apply()
        } else {
            prefs.edit().putString(KEY_OVERRIDE, trimmed).apply()
        }
    }

    fun maskedHint(): String {
        val custom = getCustomOverride()
        val bundled = BuildConfig.DEFAULT_TMDB_TOKEN.trim()
        val persisted = prefs.getString(KEY_PERSISTED_DEFAULT, "").orEmpty().trim()
        val effective = custom.ifBlank { bundled.ifBlank { persisted } }
        if (effective.isBlank()) return "Not configured"
        val masked = if (effective.length <= 10) {
            "••••"
        } else {
            "${effective.take(4)}…${effective.takeLast(4)}"
        }
        return when {
            custom.isNotBlank() -> "Custom ($masked)"
            bundled.isNotBlank() -> "Built-in default ($masked)"
            else -> "Saved on TV ($masked)"
        }
    }

    fun getEnrichmentCacheVersion(): Int = prefs.getInt(KEY_ENRICHMENT_CACHE_VERSION, 1)

    fun setEnrichmentCacheVersion(version: Int) {
        prefs.edit().putInt(KEY_ENRICHMENT_CACHE_VERSION, version).apply()
    }

    fun getGitHubRepo(): String =
        prefs.getString(KEY_GITHUB_REPO, DEFAULT_GITHUB_REPO).orEmpty().trim().ifBlank { DEFAULT_GITHUB_REPO }

    fun setGitHubRepo(repo: String) {
        val clean = repo.trim().removePrefix("https://github.com/").removeSuffix("/").removeSuffix(".git")
        if (clean.isEmpty()) {
            prefs.edit().remove(KEY_GITHUB_REPO).apply()
        } else {
            prefs.edit().putString(KEY_GITHUB_REPO, clean).apply()
        }
    }

    companion object {
        const val DEFAULT_GITHUB_REPO = "aman2500/AtlasTV"
        private const val PREFS_NAME = "tvapp_prefs"
        private const val KEY_OVERRIDE = "tmdb_token_override"
        private const val KEY_PERSISTED_DEFAULT = "tmdb_token_persisted_default"
        private const val KEY_ENRICHMENT_CACHE_VERSION = "enrichment_cache_version"
        private const val KEY_GITHUB_REPO = "github_release_repo"
    }
}
