package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.text.format.Formatter
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fluxo de atualização interna do app na [HomeActivity]: checagem automática ao abrir o app,
 * botão "Atualizar app", cartão de nova versão, download com verificação SHA-256 e instalação.
 */
internal class HomeUpdateFlow(
    private val activity: HomeActivity,
    private val openWorkCount: () -> Int,
) {
    class Views(
        val homeButton: Button,
        val card: View,
        val title: TextView,
        val body: TextView,
        val progress: ProgressBar,
        val action: Button,
        val secondary: Button,
    )

    private lateinit var views: Views
    private var checking = false
    private var downloading = false
    private var downloadGeneration = 0L
    private var downloadCancel: AtomicBoolean? = null
    private var availableRelease: AppUpdater.ReleaseInfo? = null
    private var downloadedApk: File? = null
    private var pendingInstallAfterPermission = false
    private var dismissedStamp: String? = null
    private var lastAutoCheckAtMs = 0L
    private var lastChannel: String? = null

    fun bind(views: Views) {
        this.views = views
        views.homeButton.setOnClickListener { onHomeButtonClick() }
        views.action.setOnClickListener { onCardActionClick() }
        views.secondary.setOnClickListener { onCardSecondaryClick() }
        render()
    }

    /**
     * Chamado ao abrir a Home (`onStart`): se a checagem automática estiver ligada, consulta novas
     * versões (com janela curta de proteção para não estourar o limite da API do GitHub ao alternar telas).
     */
    fun onAppOpened() {
        val settings = AppSettings(activity)
        if (promotePendingUpdate(settings).second) {
            availableRelease = null
            downloadedApk = null
            render()
        }
        val channel = settings.updateChannel
        if (lastChannel != null && lastChannel != channel) {
            availableRelease = null
            downloadedApk = null
            dismissedStamp = null
            lastAutoCheckAtMs = 0L
            render()
        }
        lastChannel = channel
        if (!settings.updateCheckOnOpen) return
        val now = System.currentTimeMillis()
        if (now - lastAutoCheckAtMs < AUTO_CHECK_COOLDOWN_MS) return
        lastAutoCheckAtMs = now
        checkForUpdate(manual = false)
    }

    /** Força checagem e início da atualização (ex.: disparado pelos Ajustes). */
    fun triggerManualCheck() {
        dismissedStamp = null
        checkForUpdate(manual = true)
    }

    /** Retoma a instalação caso o usuário tenha acabado de liberar "Instalar apps desconhecidos". */
    fun onResume() {
        if (!pendingInstallAfterPermission) return
        pendingInstallAfterPermission = false
        val apk = downloadedApk ?: return
        val release = availableRelease ?: return
        if (activity.packageManager.canRequestPackageInstalls()) {
            confirmAndInstall(release, apk)
        }
    }

    fun onDestroy() {
        downloadGeneration++
        downloadCancel?.set(true)
        downloadCancel = null
        downloading = false
    }

    private fun onHomeButtonClick() {
        if (downloading) {
            views.card.visibility = View.VISIBLE
            return
        }
        val release = availableRelease
        val apk = downloadedApk
        if (release != null && apk != null && apk.isFile) {
            dismissedStamp = null
            render()
            confirmAndInstall(release, apk)
            return
        }
        dismissedStamp = null
        checkForUpdate(manual = true)
    }

    private fun onCardActionClick() {
        if (downloading) return
        val release = availableRelease ?: return
        val apk = downloadedApk?.takeIf { it.isFile } ?: AppUpdater.cachedApkFor(activity, release)
        if (apk != null) {
            downloadedApk = apk
            confirmAndInstall(release, apk)
        } else {
            startDownload(release, autoPromptInstall = true)
        }
    }

    private fun onCardSecondaryClick() {
        if (downloading) {
            downloadGeneration++
            downloadCancel?.set(true)
            downloadCancel = null
            downloading = false
            render()
            return
        }
        dismissedStamp = availableRelease?.stamp
        render()
    }

    private fun checkForUpdate(manual: Boolean) {
        if (checking || downloading) return
        checking = true
        render()
        val settings = AppSettings(activity)
        val channel = settings.updateChannel
        val (currentVersion, installedAtMs) = AppUpdater.installedInfo(activity)
        val (lastStamp, _) = promotePendingUpdate(settings, installedAtMs)
        val cachedEtag = settings.updateCheckEtag(channel)
        val cachedJson = settings.updateCachedJson(channel)
        AppExecutors.network.execute {
            val result = AppUpdater.check(
                channel = channel,
                currentVersion = currentVersion,
                installedAtMs = installedAtMs,
                lastInstalledStamp = lastStamp,
                cachedEtag = cachedEtag,
                cachedJson = cachedJson,
                onHttpCacheUpdate = { etag, json -> settings.setUpdateHttpCache(channel, etag, json) },
            )
            if (result is AppUpdater.CheckResult.UpToDate) {
                AppUpdater.clearCachedApk(activity)
            }
            activity.runOnUiThread {
                checking = false
                if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                when (result) {
                    is AppUpdater.CheckResult.Available -> {
                        val release = result.release
                        availableRelease = release
                        downloadedApk = AppUpdater.cachedApkFor(activity, release)
                        if (manual) dismissedStamp = null
                        render()
                        if (manual) {
                            val cached = downloadedApk
                            if (cached != null) {
                                confirmAndInstall(release, cached)
                            } else {
                                startDownload(release, autoPromptInstall = true)
                            }
                        } else if (downloadedApk == null && settings.updateAutoDownload) {
                            val canAuto = !settings.updateWifiOnly || AppUpdater.isUnmeteredNetwork(activity)
                            if (canAuto) startDownload(release, autoPromptInstall = false)
                        }
                    }
                    is AppUpdater.CheckResult.UpToDate -> {
                        availableRelease = null
                        downloadedApk = null
                        render()
                        if (manual) {
                            Toast.makeText(
                                activity,
                                activity.getString(R.string.app_update_up_to_date, result.currentVersion),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                    is AppUpdater.CheckResult.Error -> {
                        render()
                        if (manual) {
                            Toast.makeText(activity, R.string.app_update_check_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }

    private fun startDownload(release: AppUpdater.ReleaseInfo, autoPromptInstall: Boolean) {
        if (downloading) return
        downloading = true
        val gen = ++downloadGeneration
        val cancel = AtomicBoolean(false)
        downloadCancel = cancel
        dismissedStamp = null
        views.progress.isIndeterminate = release.apkSize <= 0
        views.progress.progress = 0
        render()
        AppExecutors.network.execute {
            val result = AppUpdater.download(activity, release, cancel) { done, total ->
                activity.runOnUiThread {
                    if (activity.isDestroyed || activity.isFinishing || gen != downloadGeneration || !downloading) {
                        return@runOnUiThread
                    }
                    if (total > 0) {
                        views.progress.isIndeterminate = false
                        views.progress.max = 100
                        views.progress.progress = ((done * 100L) / total).toInt().coerceIn(0, 100)
                        views.body.text = activity.getString(
                            R.string.app_update_downloading_progress,
                            Formatter.formatShortFileSize(activity, done),
                            Formatter.formatShortFileSize(activity, total),
                        )
                    } else {
                        views.progress.isIndeterminate = true
                        views.body.text = activity.getString(R.string.app_update_downloading)
                    }
                }
            }
            activity.runOnUiThread {
                if (gen != downloadGeneration) return@runOnUiThread
                downloading = false
                if (downloadCancel === cancel) downloadCancel = null
                if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                result.onSuccess { file ->
                    downloadedApk = file
                    render()
                    if (autoPromptInstall) {
                        confirmAndInstall(release, file)
                    }
                }.onFailure { err ->
                    render()
                    if (cancel.get()) return@onFailure
                    val msg = if (err.message == "sha256_mismatch" || err.message == "sha256_fetch_failed") {
                        R.string.app_update_checksum_failed
                    } else {
                        R.string.app_update_download_failed
                    }
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun confirmAndInstall(release: AppUpdater.ReleaseInfo, apk: File) {
        if (activity.isDestroyed || activity.isFinishing) return
        val openWork = openWorkCount()
        if (openWork > 0) {
            AlertDialog.Builder(activity)
                .setTitle(R.string.app_update_install_title)
                .setMessage(activity.getString(R.string.app_update_install_active_work, openWork))
                .setPositiveButton(R.string.app_update_install_now) { _, _ -> launchInstall(release, apk) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        } else {
            launchInstall(release, apk)
        }
    }

    private fun promotePendingUpdate(
        settings: AppSettings,
        installedAtMs: Long = AppUpdater.installedInfo(activity).second,
    ): Pair<String, Boolean> {
        val (resolvedStamp, promoted) = AppUpdater.resolveInstalledStamp(
            currentInstalledAtMs = installedAtMs,
            lastInstalledStamp = settings.lastInstalledUpdateStamp,
            pendingStamp = settings.pendingUpdateStamp,
            pendingBaseTimeMs = settings.pendingUpdateBaseTimeMs,
        )
        if (promoted) {
            settings.lastInstalledUpdateStamp = resolvedStamp
            settings.pendingUpdateStamp = ""
            settings.pendingUpdateBaseTimeMs = 0L
            AppExecutors.io.execute { AppUpdater.clearCachedApk(activity) }
        }
        return resolvedStamp to promoted
    }

    private fun launchInstall(release: AppUpdater.ReleaseInfo, apk: File) {
        when (AppUpdater.installApk(activity, apk)) {
            AppUpdater.InstallLaunch.Launched -> {
                val settings = AppSettings(activity)
                settings.pendingUpdateStamp = release.stamp
                settings.pendingUpdateBaseTimeMs = AppUpdater.installedInfo(activity).second
            }
            AppUpdater.InstallLaunch.NeedsPermission -> {
                pendingInstallAfterPermission = true
                AlertDialog.Builder(activity)
                    .setTitle(R.string.app_update_permission_title)
                    .setMessage(R.string.app_update_permission_body)
                    .setPositiveButton(R.string.app_update_permission_open) { _, _ ->
                        if (!AppUpdater.openInstallPermissionSettings(activity)) {
                            pendingInstallAfterPermission = false
                            Toast.makeText(activity, R.string.app_update_install_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                    .setNegativeButton(android.R.string.cancel) { _, _ ->
                        pendingInstallAfterPermission = false
                    }
                    .show()
            }
            is AppUpdater.InstallLaunch.Failed -> {
                Toast.makeText(activity, R.string.app_update_install_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun render() {
        val release = availableRelease
        val readyApk = downloadedApk?.takeIf { it.isFile }
        views.homeButton.isEnabled = !checking
        views.homeButton.text = when {
            checking -> activity.getString(R.string.app_update_checking)
            downloading -> activity.getString(R.string.app_update_downloading)
            release != null && readyApk != null -> activity.getString(R.string.app_update_button_ready, labelFor(release))
            release != null -> activity.getString(R.string.app_update_button_available, labelFor(release))
            else -> activity.getString(R.string.app_update_button)
        }
        val showCard = release != null && (downloading || dismissedStamp != release.stamp)
        views.card.visibility = if (showCard) View.VISIBLE else View.GONE
        if (!showCard || release == null) return

        val label = labelFor(release)
        views.title.text = activity.getString(R.string.app_update_card_title, label)
        views.progress.visibility = if (downloading) View.VISIBLE else View.GONE
        if (downloading) {
            views.body.text = activity.getString(R.string.app_update_downloading)
            views.action.visibility = View.GONE
            views.secondary.setText(android.R.string.cancel)
        } else {
            views.action.visibility = View.VISIBLE
            val sizeText = if (release.apkSize > 0) Formatter.formatShortFileSize(activity, release.apkSize) else ""
            views.body.text = if (readyApk != null) {
                activity.getString(R.string.app_update_card_ready_body)
            } else if (sizeText.isNotEmpty()) {
                activity.getString(R.string.app_update_card_body_size, sizeText)
            } else {
                activity.getString(R.string.app_update_card_body)
            }
            views.action.setText(if (readyApk != null) R.string.app_update_install_now else R.string.app_update_download_install)
            views.secondary.setText(R.string.app_update_later)
        }
    }

    private fun labelFor(release: AppUpdater.ReleaseInfo): String =
        if (release.channel == AppSettings.UPDATE_CHANNEL_NIGHTLY) {
            activity.getString(R.string.app_update_channel_nightly_short)
        } else {
            release.tag
        }

    companion object {
        /** Evita bater na API pública do GitHub repetidamente ao alternar rápido entre telas. */
        private const val AUTO_CHECK_COOLDOWN_MS = 60_000L
    }
}
