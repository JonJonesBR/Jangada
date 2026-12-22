package io.github.jonjonesbr.jangada

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection

class AppUpdaterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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
        assertEquals(hash, AppUpdater.parseSha256Text("  $hash \t Jangada.apk\r\n"))
        assertEquals(hash, AppUpdater.parseSha256Text(hash.uppercase()))
        assertNull(AppUpdater.parseSha256Text("not-a-hash  Jangada.apk"))
        assertNull(AppUpdater.parseSha256Text("a1b2  Jangada.apk"))
        assertNull(AppUpdater.parseSha256Text(""))
        assertNull(AppUpdater.parseSha256Text("   \n"))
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

    @Test
    fun resolveInstalledStampPromotesOnlyAfterUpdateTimeAdvances() {
        assertEquals(
            "nightly|n|t2|10" to true,
            AppUpdater.resolveInstalledStamp(
                currentInstalledAtMs = 2_000L,
                lastInstalledStamp = "old",
                pendingStamp = "nightly|n|t2|10",
                pendingBaseTimeMs = 1_000L,
            ),
        )
        // User cancelled installer: installedAtMs unchanged -> do NOT promote
        assertEquals(
            "old" to false,
            AppUpdater.resolveInstalledStamp(
                currentInstalledAtMs = 1_000L,
                lastInstalledStamp = "old",
                pendingStamp = "nightly|n|t2|10",
                pendingBaseTimeMs = 1_000L,
            ),
        )
        // Empty pending stamp or invalid base time -> do NOT promote
        assertEquals(
            "old" to false,
            AppUpdater.resolveInstalledStamp(2_000L, "old", "", 1_000L),
        )
        assertEquals(
            "old" to false,
            AppUpdater.resolveInstalledStamp(2_000L, "old", "nightly|n|t2|10", 0L),
        )
    }

    @Test
    fun resolveExpectedSha256FailsClosedWhenChecksumUrlPresentAndInvalidOrMissing() {
        val validHex = "a1b2c3d4e5f60718293a4b5c6d7e8f90123456789abcdef0123456789abcdef0"
        val url = "https://github.com/JonJonesBR/Jangada/releases/download/v1.53.0/Jangada.apk.sha256"

        val noUrl = AppUpdater.resolveExpectedSha256(null) { error("should not fetch") }
        assertTrue(noUrl.isSuccess)
        assertNull(noUrl.getOrThrow())

        val valid = AppUpdater.resolveExpectedSha256(url) { "$validHex  Jangada.apk" }
        assertTrue(valid.isSuccess)
        assertEquals(validHex, valid.getOrThrow())

        val nullBody = AppUpdater.resolveExpectedSha256(url) { null }
        assertTrue(nullBody.isFailure)
        assertEquals("sha256_fetch_failed", nullBody.exceptionOrNull()?.message)

        val badBody = AppUpdater.resolveExpectedSha256(url) { "<html>404</html>" }
        assertTrue(badBody.isFailure)
        assertEquals("sha256_fetch_failed", badBody.exceptionOrNull()?.message)

        val networkError = AppUpdater.resolveExpectedSha256(url) { throw IOException("timeout") }
        assertTrue(networkError.isFailure)
        assertEquals("sha256_fetch_failed", networkError.exceptionOrNull()?.message)
    }

    @Test
    fun readTextLimitedAllowsUpToLimitAndRejectsOversize() {
        val ok = ByteArray(1024) { 'a'.code.toByte() }
        assertEquals(1024, AppUpdater.readTextLimited(ByteArrayInputStream(ok), maxBytes = 1024).length)

        val tooBig = ByteArray(1025) { 'a'.code.toByte() }
        val thrown = runCatching {
            AppUpdater.readTextLimited(ByteArrayInputStream(tooBig), maxBytes = 1024)
        }.exceptionOrNull()
        assertTrue(thrown is IOException)
        assertEquals("Response too large", thrown?.message)
    }

    @Test
    fun clearUpdatesDirRemovesApkPartAndStampFiles() {
        val dir = tempFolder.newFolder("updates")
        val apk = File(dir, "Jangada.apk").apply { writeText("apk") }
        val part = File(dir, "Jangada.apk.part").apply { writeText("part") }
        val tempPart = File(dir, "Jangada-12345.apk.part").apply { writeText("temp") }
        val stamp = File(dir, "Jangada.apk.stamp").apply { writeText("stamp") }
        val unrelated = File(dir, "keep.txt").apply { writeText("keep") }

        AppUpdater.clearUpdatesDir(dir)

        assertFalse(apk.exists())
        assertFalse(part.exists())
        assertFalse(tempPart.exists())
        assertFalse(stamp.exists())
        assertTrue(unrelated.exists())
    }

    @Test
    fun checkWithFetcherHandlesEtagAnd304NotModified() {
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
                }
              ]
            }
        """.trimIndent()
        var savedEtag = ""
        var savedJson = ""
        val first = AppUpdater.checkWithFetcher(
            channel = AppSettings.UPDATE_CHANNEL_STABLE,
            currentVersion = "1.52.1",
            installedAtMs = 0L,
            lastInstalledStamp = "",
            cachedEtag = savedEtag,
            cachedJson = savedJson,
            onHttpCacheUpdate = { etag, body ->
                savedEtag = etag
                savedJson = body
            },
        ) { ifNoneMatch ->
            assertNull(ifNoneMatch)
            AppUpdater.HttpTextResponse(HttpURLConnection.HTTP_OK, json, "\"etag-1\"")
        }
        assertTrue(first is AppUpdater.CheckResult.Available)
        assertEquals("\"etag-1\"", savedEtag)
        assertEquals(json, savedJson)

        val second = AppUpdater.checkWithFetcher(
            channel = AppSettings.UPDATE_CHANNEL_STABLE,
            currentVersion = "1.52.1",
            installedAtMs = 0L,
            lastInstalledStamp = "",
            cachedEtag = savedEtag,
            cachedJson = savedJson,
            onHttpCacheUpdate = { etag, body ->
                savedEtag = etag
                savedJson = body
            },
        ) { ifNoneMatch ->
            assertEquals("\"etag-1\"", ifNoneMatch)
            AppUpdater.HttpTextResponse(HttpURLConnection.HTTP_NOT_MODIFIED, null, "\"etag-1\"")
        }
        assertTrue(second is AppUpdater.CheckResult.Available)
        assertEquals("v1.53.0", (second as AppUpdater.CheckResult.Available).release.tag)

        // With cachedEtag but empty cachedJson, If-None-Match must NOT be sent
        val missingCache = AppUpdater.checkWithFetcher(
            channel = AppSettings.UPDATE_CHANNEL_STABLE,
            currentVersion = "1.53.0",
            installedAtMs = 0L,
            lastInstalledStamp = "",
            cachedEtag = "\"etag-1\"",
            cachedJson = "",
        ) { ifNoneMatch ->
            assertNull(ifNoneMatch)
            AppUpdater.HttpTextResponse(HttpURLConnection.HTTP_OK, json, "\"etag-2\"")
        }
        assertTrue(missingCache is AppUpdater.CheckResult.UpToDate)
    }

    @Test
    fun canalDeTesteTambemRecebeAsVersoesOficiais() {
        fun available(channel: String, updatedAt: String) = AppUpdater.CheckResult.Available(
            AppUpdater.ReleaseInfo("t", "n", channel, "https://github.com/x", 1L, null, updatedAt, ""),
        )
        val test = available(AppSettings.UPDATE_CHANNEL_NIGHTLY, "2026-12-22T10:00:00Z")
        val newer = available(AppSettings.UPDATE_CHANNEL_STABLE, "2026-12-23T10:00:00Z")
        val older = available(AppSettings.UPDATE_CHANNEL_STABLE, "2026-12-21T10:00:00Z")
        val upToDate = AppUpdater.CheckResult.UpToDate("1.53.0")
        val error = AppUpdater.CheckResult.Error("HTTP error")

        assertEquals(newer, AppUpdater.newest(test, newer))
        assertEquals(test, AppUpdater.newest(test, older))
        assertEquals(test, AppUpdater.newest(test, upToDate))
        // Versão de teste parada ou apagada: a oficial aparece do mesmo jeito.
        assertEquals(newer, AppUpdater.newest(upToDate, newer))
        assertEquals(newer, AppUpdater.newest(error, newer))
        assertEquals(upToDate, AppUpdater.newest(upToDate, error))
    }
}
