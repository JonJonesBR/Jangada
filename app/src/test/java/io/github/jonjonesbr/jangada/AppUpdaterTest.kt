package io.github.jonjonesbr.jangada

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun compareSemverHandlesPrefixesAndSuffixes() {
        assertTrue(AppUpdater.compareSemver("v1.53.0", "1.52.1") > 0)
        assertTrue(AppUpdater.compareSemver("v1.52.10", "1.52.2") > 0)
        assertEquals(0, AppUpdater.compareSemver("v1.52.1", "1.52.1"))
        assertEquals(0, AppUpdater.compareSemver("v1.52.1", "1.52.1-dev"))
        assertTrue(AppUpdater.compareSemver("v1.52.0", "1.52.1") < 0)
        assertTrue(AppUpdater.compareSemver("v2.0.0", "1.99.99") > 0)
    }

    @Test
    fun parseReleaseJsonExtractsApkAndSha256() {
        val json = """
            {
              "tag_name": "v1.53.0",
              "name": "v1.53.0",
              "published_at": "2026-12-22T01:00:00Z",
              "html_url": "https://github.com/JonJonesBR/Jangada/releases/tag/v1.53.0",
              "assets": [
                {
                  "name": "Jangada.apk",
                  "size": 2289115,
                  "updated_at": "2026-12-22T01:02:03Z",
                  "browser_download_url": "https://github.com/JonJonesBR/Jangada/releases/download/v1.53.0/Jangada.apk"
                },
                {
                  "name": "Jangada.apk.sha256",
                  "size": 78,
                  "updated_at": "2026-12-22T01:02:02Z",
                  "browser_download_url": "https://github.com/JonJonesBR/Jangada/releases/download/v1.53.0/Jangada.apk.sha256"
                }
              ]
            }
        """.trimIndent()
        val info = AppUpdater.parseReleaseJson(json, AppSettings.UPDATE_CHANNEL_STABLE)
        assertNotNull(info)
        assertEquals("v1.53.0", info!!.tag)
        assertEquals(2289115L, info.apkSize)
        assertEquals("2026-12-22T01:02:03Z", info.updatedAt)
        assertEquals("https://github.com/JonJonesBR/Jangada/releases/download/v1.53.0/Jangada.apk", info.apkUrl)
        assertEquals("https://github.com/JonJonesBR/Jangada/releases/download/v1.53.0/Jangada.apk.sha256", info.sha256Url)
    }

    @Test
    fun parseReleaseJsonRejectsUntrustedDownloadUrl() {
        val json = """
            {
              "tag_name": "v1.53.0",
              "assets": [
                {
                  "name": "Jangada.apk",
                  "size": 100,
                  "browser_download_url": "https://evil.example/Jangada.apk"
                }
              ]
            }
        """.trimIndent()
        assertNull(AppUpdater.parseReleaseJson(json, AppSettings.UPDATE_CHANNEL_STABLE))
    }

    @Test
    fun parseSha256TextExtractsValidHex() {
        val hash = "a1b2c3d4e5f60718293a4b5c6d7e8f90123456789abcdef0123456789abcdef0"
        assertEquals(hash, AppUpdater.parseSha256Text("$hash  Jangada.apk\n"))
        assertEquals(hash, AppUpdater.parseSha256Text(hash.uppercase()))
        assertNull(AppUpdater.parseSha256Text("not-a-hash  Jangada.apk"))
        assertNull(AppUpdater.parseSha256Text(""))
    }

    @Test
    fun isAllowedDownloadUrlEnforcesHttpsAndGitHubHosts() {
        assertTrue(AppUpdater.isAllowedDownloadUrl("https://github.com/JonJonesBR/Jangada/releases/download/v1.52.1/Jangada.apk"))
        assertTrue(AppUpdater.isAllowedDownloadUrl("https://objects.githubusercontent.com/some/path"))
        assertTrue(AppUpdater.isAllowedDownloadUrl("https://release-assets.githubusercontent.com/some/path"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("http://github.com/JonJonesBR/Jangada/releases/download/v1.52.1/Jangada.apk"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("https://github.com.evil.com/Jangada.apk"))
    }

    @Test
    fun isNewerHandlesStableAndNightly() {
        val stable = AppUpdater.ReleaseInfo(
            tag = "v1.53.0",
            name = "v1.53.0",
            channel = AppSettings.UPDATE_CHANNEL_STABLE,
            apkUrl = "https://github.com/JonJonesBR/Jangada/releases/download/v1.53.0/Jangada.apk",
            apkSize = 1000L,
            sha256Url = null,
            updatedAt = "2026-12-22T03:00:00Z",
            htmlUrl = "",
        )
        assertTrue(AppUpdater.isNewer(stable, "1.52.1", 0L, ""))
        assertFalse(AppUpdater.isNewer(stable, "1.53.0", 0L, ""))

        val nightly = stable.copy(
            tag = "nightly",
            name = "Build mais recente",
            channel = AppSettings.UPDATE_CHANNEL_NIGHTLY,
            updatedAt = "2026-12-22T03:00:00Z",
        )
        val remoteMs = AppUpdater.parseIsoUtc("2026-12-22T03:00:00Z")!!
        // Installed 10 minutes before remote nightly -> newer
        assertTrue(AppUpdater.isNewer(nightly, "1.52.1", remoteMs - 10 * 60_000L, ""))
        // Installed 1 minute before remote nightly (within tolerance) -> not newer
        assertFalse(AppUpdater.isNewer(nightly, "1.52.1", remoteMs - 60_000L, ""))
        // Already installed this exact stamp -> not newer
        assertFalse(AppUpdater.isNewer(nightly, "1.52.1", 0L, nightly.stamp))
    }
}
