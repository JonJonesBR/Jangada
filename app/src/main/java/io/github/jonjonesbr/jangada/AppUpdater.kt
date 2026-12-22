package io.github.jonjonesbr.jangada

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Consulta novas versões do Jangada no GitHub Releases (canal estável ou nightly), baixa o APK
 * conferindo o SHA-256 quando publicado e dispara o instalador do Android via FileProvider.
 */
internal object AppUpdater {

    private const val API_LATEST = "https://api.github.com/repos/JonJonesBR/Jangada/releases/latest"
    private const val API_NIGHTLY = "https://api.github.com/repos/JonJonesBR/Jangada/releases/tags/nightly"
    private const val APK_NAME = "Jangada.apk"
    private const val SHA_NAME = "Jangada.apk.sha256"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val DOWNLOAD_READ_TIMEOUT_MS = 30_000
    private const val MAX_REDIRECTS = 5
    private const val NIGHTLY_TOLERANCE_MS = 2 * 60_000L

    private val ALLOWED_HOSTS = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    data class ReleaseInfo(
        val tag: String,
        val name: String,
        val channel: String,
        val apkUrl: String,
        val apkSize: Long,
        val sha256Url: String?,
        val updatedAt: String,
        val htmlUrl: String,
    ) {
        /** Identificador estável da build (usado no cache local e na detecção de nightly já instalada). */
        val stamp: String get() = "$channel|$tag|$updatedAt|$apkSize"
    }

    sealed class CheckResult {
        data class Available(val release: ReleaseInfo) : CheckResult()
        data class UpToDate(val currentVersion: String) : CheckResult()
        data class Error(val message: String) : CheckResult()
    }

    sealed class InstallLaunch {
        data object Launched : InstallLaunch()
        data object NeedsPermission : InstallLaunch()
        data class Failed(val reason: String) : InstallLaunch()
    }

    /** Verifica se há atualização disponível no canal escolhido. Deve rodar fora da thread principal. */
    fun check(
        channel: String,
        currentVersion: String,
        installedAtMs: Long,
        lastInstalledStamp: String,
    ): CheckResult {
        val url = if (channel == AppSettings.UPDATE_CHANNEL_NIGHTLY) API_NIGHTLY else API_LATEST
        return try {
            val body = httpGetText(url, accept = "application/vnd.github+json")
                ?: return CheckResult.Error("HTTP error")
            val release = parseReleaseJson(body, channel)
                ?: return CheckResult.Error("Release asset missing")
            if (isNewer(release, currentVersion, installedAtMs, lastInstalledStamp)) {
                CheckResult.Available(release)
            } else {
                CheckResult.UpToDate(currentVersion)
            }
        } catch (e: IOException) {
            CheckResult.Error(e.message ?: "Network error")
        } catch (e: Exception) {
            CheckResult.Error(e.message ?: "Unexpected error")
        }
    }

    /** Analisa o JSON da API de Releases do GitHub e extrai o APK e o checksum. */
    internal fun parseReleaseJson(json: String, channel: String): ReleaseInfo? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val tag = root.optString("tag_name", "").trim()
        if (tag.isEmpty()) return null
        val name = root.optString("name", tag).trim().ifEmpty { tag }
        val htmlUrl = root.optString("html_url", "").trim()
        val assets = root.optJSONArray("assets") ?: return null
        var apkUrl: String? = null
        var apkSize = -1L
        var updatedAt = root.optString("published_at", "").trim()
        var shaUrl: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val assetName = asset.optString("name", "")
            val downloadUrl = asset.optString("browser_download_url", "").trim()
            if (assetName == APK_NAME && isAllowedDownloadUrl(downloadUrl)) {
                apkUrl = downloadUrl
                apkSize = asset.optLong("size", -1L)
                asset.optString("updated_at", "").trim().takeIf { it.isNotEmpty() }?.let { updatedAt = it }
            } else if (assetName == SHA_NAME && isAllowedDownloadUrl(downloadUrl)) {
                shaUrl = downloadUrl
            }
        }
        val finalApkUrl = apkUrl ?: return null
        return ReleaseInfo(
            tag = tag,
            name = name,
            channel = channel,
            apkUrl = finalApkUrl,
            apkSize = apkSize,
            sha256Url = shaUrl,
            updatedAt = updatedAt,
            htmlUrl = htmlUrl,
        )
    }

    /** Extrai o hash SHA-256 (64 hex) de um arquivo `.sha256` (ex.: `<hash>  Jangada.apk`). */
    internal fun parseSha256Text(text: String): String? {
        val token = text.trim().split(Regex("\\s+")).firstOrNull()?.lowercase(Locale.US) ?: return null
        if (token.length != 64 || !token.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return token
    }

    /** Só aceita HTTPS nos domínios oficiais do GitHub para baixar o APK ou o checksum. */
    internal fun isAllowedDownloadUrl(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        return host in ALLOWED_HOSTS
    }

    /** Compara versões semânticas (aceita prefixo `v` e sufixo `-dev`); >0 se [remote] é mais nova. */
    internal fun compareSemver(remote: String, current: String): Int {
        fun parts(raw: String): List<Int> {
            val clean = raw.trim().removePrefix("v").removePrefix("V").substringBefore('-')
            return clean.split('.').map { it.toIntOrNull() ?: 0 }
        }
        val a = parts(remote)
        val b = parts(current)
        val max = maxOf(a.size, b.size)
        for (i in 0 until max) {
            val ai = a.getOrElse(i) { 0 }
            val bi = b.getOrElse(i) { 0 }
            if (ai != bi) return ai.compareTo(bi)
        }
        return 0
    }

    /** Decide se [release] é mais nova do que a versão instalada no aparelho. */
    internal fun isNewer(
        release: ReleaseInfo,
        currentVersion: String,
        installedAtMs: Long,
        lastInstalledStamp: String,
    ): Boolean {
        if (release.channel == AppSettings.UPDATE_CHANNEL_NIGHTLY) {
            if (lastInstalledStamp.isNotEmpty() && lastInstalledStamp == release.stamp) return false
            val remoteMs = parseIsoUtc(release.updatedAt) ?: return true
            if (installedAtMs <= 0L) return true
            return remoteMs > installedAtMs + NIGHTLY_TOLERANCE_MS
        }
        return compareSemver(release.tag, currentVersion) > 0
    }

    internal fun parseIsoUtc(iso: String): Long? {
        if (iso.isBlank()) return null
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return runCatching { fmt.parse(iso.trim())?.time }.getOrNull()
    }

    /** Devolve o APK já baixado no cache se ele corresponde exatamente a [release]. */
    fun cachedApkFor(context: Context, release: ReleaseInfo): File? {
        val dir = File(context.cacheDir, "updates")
        val apk = File(dir, APK_NAME)
        val stamp = File(dir, "$APK_NAME.stamp")
        if (!apk.isFile || !stamp.isFile) return null
        val saved = runCatching { stamp.readText().trim() }.getOrDefault("")
        if (saved != release.stamp) return null
        if (release.apkSize > 0 && apk.length() != release.apkSize) return null
        return apk
    }

    /**
     * Baixa o APK para `cacheDir/updates/Jangada.apk`, valida o SHA-256 (se publicado) e grava
     * o marcador de cache. Deve rodar fora da thread principal.
     */
    fun download(
        context: Context,
        release: ReleaseInfo,
        cancelled: AtomicBoolean,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Result<File> {
        cachedApkFor(context, release)?.let { return Result.success(it) }
        val expectedSha = release.sha256Url?.let { url ->
            runCatching { httpGetText(url)?.let(::parseSha256Text) }.getOrNull()
        }
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val part = File(dir, "$APK_NAME.part")
        val dest = File(dir, APK_NAME)
        val stamp = File(dir, "$APK_NAME.stamp")
        runCatching { part.delete() }
        return try {
            val conn = openFollowingAllowedRedirects(release.apkUrl, DOWNLOAD_READ_TIMEOUT_MS)
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    return Result.failure(IOException("HTTP $code"))
                }
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.apkSize
                val digest = MessageDigest.getInstance("SHA-256")
                var readTotal = 0L
                var lastReportAt = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(part).use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            if (cancelled.get()) throw IOException("cancelled")
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n == 0) continue
                            out.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            readTotal += n
                            val now = System.currentTimeMillis()
                            if (now - lastReportAt >= 120L || (total > 0 && readTotal >= total)) {
                                lastReportAt = now
                                onProgress(readTotal, total)
                            }
                        }
                    }
                }
                if (cancelled.get()) {
                    runCatching { part.delete() }
                    return Result.failure(IOException("cancelled"))
                }
                if (expectedSha != null) {
                    val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                        runCatching { part.delete() }
                        return Result.failure(IOException("sha256_mismatch"))
                    }
                }
                if (dest.exists()) dest.delete()
                if (!part.renameTo(dest)) {
                    part.copyTo(dest, overwrite = true)
                    part.delete()
                }
                stamp.writeText(release.stamp)
                Result.success(dest)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            runCatching { part.delete() }
            Result.failure(e)
        }
    }

    /** True se a rede ativa é sem medição (Wi-Fi/Ethernet), usada pelo download automático. */
    fun isUnmeteredNetwork(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** Abre o instalador do sistema para [apkFile] ou informa que falta a permissão de fontes desconhecidas. */
    fun installApk(activity: Activity, apkFile: File): InstallLaunch {
        if (!apkFile.isFile) return InstallLaunch.Failed("APK missing")
        if (!activity.packageManager.canRequestPackageInstalls()) {
            return InstallLaunch.NeedsPermission
        }
        return try {
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
            InstallLaunch.Launched
        } catch (e: Exception) {
            InstallLaunch.Failed(e.message ?: "Install error")
        }
    }

    /** Abre a tela de permissão "Instalar apps desconhecidos" para o próprio Jangada. */
    fun openInstallPermissionSettings(activity: Activity): Boolean {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${activity.packageName}"),
        )
        return runCatching { activity.startActivity(intent) }.isSuccess
    }

    /** Versão instalada e horário da última atualização do pacote no aparelho. */
    fun installedInfo(context: Context): Pair<String, Long> {
        val info = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
        val version = info?.versionName ?: "0.0.0"
        val updatedAt = info?.lastUpdateTime ?: 0L
        return version to updatedAt
    }

    private fun httpGetText(url: String, accept: String? = null): String? {
        val conn = openFollowingAllowedRedirects(url, READ_TIMEOUT_MS, accept = accept)
        return try {
            if (conn.responseCode !in 200..299) null
            else conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun openFollowingAllowedRedirects(
        initialUrl: String,
        readTimeoutMs: Int,
        accept: String? = null,
    ): HttpURLConnection {
        var current = initialUrl
        for (attempt in 0..MAX_REDIRECTS) {
            if (!isAllowedApiOrDownloadUrl(current)) throw IOException("Blocked redirect host")
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Jangada-Android")
                if (accept != null) setRequestProperty("Accept", accept)
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IOException("Empty redirect")
                current = URL(URL(current), location).toString()
                continue
            }
            return conn
        }
        throw IOException("Too many redirects")
    }

    private fun isAllowedApiOrDownloadUrl(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        return host == "api.github.com" || host in ALLOWED_HOSTS
    }
}
