package com.tvapp.data.update

import com.tvapp.data.stalker.StalkerJson
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReleaseUpdaterTest {

    @Test
    fun isNewerVersionComparesSemverCorrectly() {
        assertTrue(GitHubReleaseUpdater.isNewerVersion("v1.2.0", "1.1.0"))
        assertTrue(GitHubReleaseUpdater.isNewerVersion("v1.10.0", "1.2.0"))
        assertTrue(GitHubReleaseUpdater.isNewerVersion("2.0.0", "1.9.9"))
        assertTrue(GitHubReleaseUpdater.isNewerVersion("v1.1.1", "1.1.0"))
        assertFalse(GitHubReleaseUpdater.isNewerVersion("v1.1.0", "1.1.0"))
        assertFalse(GitHubReleaseUpdater.isNewerVersion("v1.0.9", "1.1.0"))
        assertFalse(GitHubReleaseUpdater.isNewerVersion("invalid", "1.1.0"))
    }

    @Test
    fun parseReleaseJsonExtractsApkAsset() {
        val raw = """
            {
              "tag_name": "v1.2.0",
              "name": "AtlasTV 1.2.0",
              "body": "Added smart search and 400MB disk cache.",
              "html_url": "https://github.com/aman2500/AtlasTV/releases/tag/v1.2.0",
              "assets": [
                {"name": "checksums.txt", "browser_download_url": "https://example.com/checksums.txt", "size": 120},
                {"name": "AtlasTV-v1.2.0.apk", "browser_download_url": "https://github.com/aman2500/AtlasTV/releases/download/v1.2.0/AtlasTV-v1.2.0.apk", "size": 22500000}
              ]
            }
        """.trimIndent()
        val obj = StalkerJson.parseToJsonElement(raw) as JsonObject
        val parsed = GitHubReleaseUpdater.parseReleaseJson(obj)
        assertNotNull(parsed)
        assertEquals("v1.2.0", parsed!!.tagName)
        assertEquals("1.2.0", parsed.cleanVersion)
        assertEquals("AtlasTV-v1.2.0.apk", parsed.apkName)
        assertEquals(22500000L, parsed.apkSizeBytes)
    }

    @Test
    fun parseReleaseJsonReturnsNullWhenNoApkAsset() {
        val raw = """
            {
              "tag_name": "v1.2.0",
              "assets": [
                {"name": "notes.txt", "browser_download_url": "https://example.com/notes.txt", "size": 50}
              ]
            }
        """.trimIndent()
        val obj = StalkerJson.parseToJsonElement(raw) as JsonObject
        assertNull(GitHubReleaseUpdater.parseReleaseJson(obj))
    }
}
