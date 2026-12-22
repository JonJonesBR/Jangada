package io.github.jonjonesbr.jangada

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import io.github.jonjonesbr.jangada.ui.ServiceBind
import io.github.jonjonesbr.jangada.ui.Sheet
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Fluxo de backup e restauração da [SettingsActivity] (projetos/ambiente completo e backup
 * cifrado do aparelho), usando a Activity Result API.
 */
internal class SettingsBackupFlow(
    private val activity: SettingsActivity,
    private val onLinuxSizeChanged: () -> Unit,
) {
    private var backupEverything = false
    private var pendingDeviceBackupPassword: String? = null

    private val exportLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) return@registerForActivityResult
        runBackupTask(R.string.backup_working) {
            val bytes = Backup.export(activity, uri, backupEverything)
            activity.getString(R.string.backup_done, String.format(Locale.getDefault(), "%.1f", bytes / 1_048_576.0)) +
                if (backupEverything) "\n\n" + activity.getString(R.string.backup_logins_warning) else ""
        }
    }

    private val importLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) return@registerForActivityResult
        confirmImportBackup(uri)
    }

    private val deviceExportLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val pwd = pendingDeviceBackupPassword.also { pendingDeviceBackupPassword = null }
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null || pwd == null) return@registerForActivityResult
        runDeviceExport(uri, pwd)
    }

    private val deviceImportLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val pwd = pendingDeviceBackupPassword.also { pendingDeviceBackupPassword = null }
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null || pwd == null) return@registerForActivityResult
        runDeviceImport(uri, pwd)
    }

    fun restoreState(savedInstanceState: Bundle?) {
        // A escolha do backup sobrevive se o Android recriar a tela enquanto o seletor de arquivos está aberto.
        backupEverything = savedInstanceState?.getBoolean(STATE_BACKUP_EVERYTHING) ?: false
    }

    fun saveState(outState: Bundle) {
        outState.putBoolean(STATE_BACKUP_EVERYTHING, backupEverything)
    }

    fun chooseBackup() {
        // Escolha entre só os projetos ou tudo: abre num painel, como as outras escolhas da tela.
        Sheet(activity)
            .title(activity.getString(R.string.backup_choose_title))
            .rows(
                listOf(
                    Sheet.Row(title = activity.getString(R.string.backup_projects)) { startExport(false) },
                    Sheet.Row(title = activity.getString(R.string.backup_everything)) { startExport(true) },
                ),
            )
            .show()
    }

    fun pickBackup() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        runCatching { importLauncher.launch(intent) }
    }

    fun startDeviceBackupExport() {
        askBackupPassword(R.string.device_backup_export, requireMinLen = true) { pwd ->
            pendingDeviceBackupPassword = pwd
            val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream")
                .putExtra(Intent.EXTRA_TITLE, "jangada-device-$stamp.jgbk")
            runCatching { deviceExportLauncher.launch(intent) }.onFailure { pendingDeviceBackupPassword = null }
        }
    }

    fun startDeviceBackupImport() {
        askBackupPassword(R.string.device_backup_import, requireMinLen = false) { pwd ->
            pendingDeviceBackupPassword = pwd
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            runCatching { deviceImportLauncher.launch(intent) }.onFailure { pendingDeviceBackupPassword = null }
        }
    }

    private fun startExport(everything: Boolean) {
        backupEverything = everything
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/gzip")
            .putExtra(Intent.EXTRA_TITLE, "jangada-backup-$stamp.tar.gz")
        runCatching { exportLauncher.launch(intent) }
    }

    private fun askBackupPassword(titleRes: Int, requireMinLen: Boolean, onPassword: (String) -> Unit) {
        val field = EditText(activity).apply {
            hint = activity.getString(R.string.device_backup_password_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        AlertDialog.Builder(activity)
            .setTitle(titleRes)
            .setView(field)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val pwd = field.text?.toString().orEmpty()
                if (requireMinLen && pwd.length < EncryptedBackup.MIN_PASSWORD_LENGTH) {
                    Toast.makeText(activity, R.string.device_backup_password_short, Toast.LENGTH_LONG).show()
                } else if (pwd.isNotEmpty()) {
                    onPassword(pwd)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun runDeviceExport(uri: Uri, pwd: String) {
        AppExecutors.io.execute {
            val ok = runCatching {
                val store = SecretStore(activity)
                val secrets = store.names().mapNotNull { n -> store.get(n)?.let { n to it } }.toMap()
                val bytes = EncryptedBackup.encrypt(
                    EncryptedBackup.Payload(AppSettings(activity).exportPreferences(), secrets),
                    pwd,
                )
                activity.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("stream")
            }.isSuccess
            activity.runOnUiThread {
                if (!activity.isDestroyed && !activity.isFinishing) {
                    Toast.makeText(
                        activity,
                        if (ok) R.string.device_backup_exported else R.string.device_backup_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    private fun runDeviceImport(uri: Uri, pwd: String) {
        AppExecutors.io.execute {
            val ok = runCatching {
                val bytes = activity.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("stream")
                val payload = EncryptedBackup.decrypt(bytes, pwd)
                AppSettings(activity).importPreferences(payload.settings)
                val store = SecretStore(activity)
                for ((k, v) in payload.secrets) store.put(k, v)
            }.isSuccess
            activity.runOnUiThread {
                if (!activity.isDestroyed && !activity.isFinishing) {
                    Toast.makeText(
                        activity,
                        if (ok) R.string.device_backup_imported else R.string.device_backup_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                    if (ok) activity.recreate()
                }
            }
        }
    }

    private fun confirmImportBackup(uri: Uri) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.backup_restore_title)
            .setMessage(R.string.backup_restore_message)
            .setPositiveButton(R.string.backup_import) { _, _ -> validateAndRestoreBackup(uri) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun validateAndRestoreBackup(uri: Uri) {
        // Confere o arquivo antes de fechar o serviço: backup inválido não derruba chats nem terminais.
        val checking = AlertDialog.Builder(activity).setMessage(R.string.backup_validating).setCancelable(false).show()
        thread(name = "backup-check") {
            val error = runCatching { Backup.validate(activity, uri) }.exceptionOrNull()
            activity.runOnUiThread {
                runCatching { checking.dismiss() }
                if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                if (error != null) {
                    AlertDialog.Builder(activity)
                        .setMessage(activity.getString(R.string.backup_failed, error.message ?: error.javaClass.simpleName))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                    return@runOnUiThread
                }
                val progress = AlertDialog.Builder(activity).setMessage(R.string.backup_restoring).setCancelable(false).show()
                ServiceCloser(activity) { resetService, resetToken ->
                    runCatching { progress.dismiss() }
                    runBackupTask(R.string.backup_restoring) {
                        try {
                            Backup.restore(activity, uri)
                        } finally {
                            if (resetService != null) resetService.resumeCallServerAfterReset(resetToken)
                        }
                        activity.getString(R.string.backup_restored)
                    }
                }.start()
            }
        }
    }

    /**
     * Roda backup/restauração em segundo plano com um aviso de progresso (se a tela ainda existir).
     * Enquanto roda, o serviço fica em primeiro plano ([ForegroundHold]): sair do app não mata o tar no meio.
     */
    private fun runBackupTask(workingText: Int, work: () -> String) {
        val progress = if (activity.isDestroyed || activity.isFinishing) {
            null
        } else {
            AlertDialog.Builder(activity).setMessage(workingText).setCancelable(false).show()
        }
        ForegroundHold { release ->
            thread(name = "backup") {
                val message = runCatching(work).getOrElse {
                    activity.getString(R.string.backup_failed, it.message ?: it.javaClass.simpleName)
                }
                activity.runOnUiThread {
                    // Solta o serviço mesmo com a tela destruída (runOnUiThread roda assim mesmo).
                    release()
                    progress?.let { runCatching { it.dismiss() } }
                    if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                    AlertDialog.Builder(activity).setMessage(message).setPositiveButton(android.R.string.ok, null).show()
                    onLinuxSizeChanged()
                }
            }
        }.start()
    }

    /**
     * Liga-se ao serviço (pelo contexto do app, para o bind sobreviver à tela) e o segura em primeiro plano
     * ([TerminalService.holdForeground]) antes de chamar [then], na thread principal. [then] recebe a função
     * que solta o serviço e desfaz o bind (uma vez só). Sem serviço, [then] roda assim mesmo, sem primeiro plano.
     */
    private inner class ForegroundHold(private val then: (release: () -> Unit) -> Unit) {
        private var started = false
        private var service: TerminalService? = null
        private var held = false
        private var released = false
        private val appContext = activity.applicationContext
        private val link = ServiceBind(
            appContext,
            onConnected = { binder ->
                service = (binder as? TerminalService.LocalBinder)?.service
                held = service?.holdForeground() == true
                begin()
            },
            // O processo do serviço caiu: a tarefa segue (ou já caiu junto); só não há o que soltar.
            onDisconnected = {
                service = null
                held = false
                begin()
            },
        )

        fun start() {
            if (!link.bind(Intent(appContext, TerminalService::class.java))) begin()
        }

        private fun begin() {
            if (started) return
            started = true
            then(::release)
        }

        private fun release() {
            if (released) return
            released = true
            if (held) service?.releaseForeground()
            service = null
            held = false
            link.unbind()
        }
    }

    private companion object {
        const val STATE_BACKUP_EVERYTHING = "backup_everything"
    }
}
