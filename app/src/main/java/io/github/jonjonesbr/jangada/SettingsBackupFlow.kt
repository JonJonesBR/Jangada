package io.github.jonjonesbr.jangada

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import io.github.jonjonesbr.jangada.service.ScheduleHost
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
    /** Backup completo com senha: a senha é pedida depois de escolher o arquivo. */
    private var backupSealed = false
    private var pendingDeviceBackupPassword: String? = null

    private val exportLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) return@registerForActivityResult
        if (backupSealed) {
            val chosen = pendingDeviceBackupPassword.also { pendingDeviceBackupPassword = null }
            // O Android pode ter recriado a tela durante a escolha do arquivo, e a senha não vai para o disco.
            if (chosen != null) exportSealed(uri, chosen) else {
                askBackupPassword(R.string.backup_complete, creating = true) { exportSealed(uri, it) }
            }
        } else {
            val warning = if (backupEverything) R.string.backup_logins_warning else null
            runBackupTask(R.string.backup_working) { exportMessage(Backup.export(activity, uri, backupEverything), warning) }
        }
    }

    private val importLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) return@registerForActivityResult
        chooseImport(uri)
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
        backupSealed = savedInstanceState?.getBoolean(STATE_BACKUP_SEALED) ?: false
    }

    fun saveState(outState: Bundle) {
        outState.putBoolean(STATE_BACKUP_EVERYTHING, backupEverything)
        outState.putBoolean(STATE_BACKUP_SEALED, backupSealed)
    }

    fun chooseBackup() {
        // Escolha entre só os projetos ou tudo: abre num painel, como as outras escolhas da tela.
        Sheet(activity)
            .title(activity.getString(R.string.backup_choose_title))
            .rows(
                listOf(
                    Sheet.Row(
                        title = activity.getString(R.string.backup_complete),
                        description = activity.getString(R.string.backup_complete_desc),
                    ) { askBackupPassword(R.string.backup_complete, creating = true, ::startSealedExport) },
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
        askBackupPassword(R.string.device_backup_export, creating = true) { pwd ->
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
        askBackupPassword(R.string.device_backup_import, creating = false) { pwd ->
            pendingDeviceBackupPassword = pwd
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            runCatching { deviceImportLauncher.launch(intent) }.onFailure { pendingDeviceBackupPassword = null }
        }
    }

    private fun exportMessage(result: Backup.Result, warning: Int?): String = buildString {
        append(activity.getString(R.string.backup_done, String.format(Locale.getDefault(), "%.1f", result.bytes / 1_048_576.0)))
        if (result.unreadable.isNotEmpty()) {
            append("\n\n")
            append(activity.getString(R.string.backup_unreadable, result.unreadable.size, result.unreadable.take(3).joinToString("\n")))
        }
        if (warning != null) append("\n\n").append(activity.getString(warning))
    }

    private fun exportSealed(uri: Uri, password: String) = runBackupTask(R.string.backup_working) {
        exportMessage(Backup.exportSealed(activity, uri, password), R.string.backup_password_warning)
    }

    private fun startSealedExport(password: String) {
        pendingDeviceBackupPassword = password
        backupSealed = true
        backupEverything = true
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream")
            .putExtra(Intent.EXTRA_TITLE, "jangada-completo-$stamp.jgbk")
        runCatching { exportLauncher.launch(intent) }.onFailure { pendingDeviceBackupPassword = null }
    }

    /** Um botão só para restaurar: o tipo do arquivo diz se precisa de senha e o que volta. */
    private fun chooseImport(uri: Uri) {
        thread(name = "backup-kind") {
            val kind = runCatching { Backup.kindOf(activity, uri) }.getOrDefault(EncryptedBackup.Kind.PLAIN)
            activity.runOnUiThread {
                if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                when (kind) {
                    EncryptedBackup.Kind.PLAIN -> confirmImportBackup(R.string.backup_restore_message, ArchiveSource(uri, null))
                    EncryptedBackup.Kind.DEVICE ->
                        askBackupPassword(R.string.device_backup_import, creating = false) { runDeviceImport(uri, it) }
                    EncryptedBackup.Kind.COMPLETE ->
                        askBackupPassword(R.string.backup_restore_title, creating = false) { password ->
                            confirmImportBackup(R.string.backup_restore_complete_message, ArchiveSource(uri, password))
                        }
                }
            }
        }
    }

    /** O arquivo a restaurar; [password] só no backup completo cifrado. */
    private inner class ArchiveSource(private val uri: Uri, private val password: String?) {
        val isSealed get() = password != null

        fun validate() = if (password == null) Backup.validate(activity, uri) else Backup.validateSealed(activity, uri, password)

        fun restore() = if (password == null) Backup.restore(activity, uri) else Backup.restoreSealed(activity, uri, password)
    }

    private fun startExport(everything: Boolean) {
        backupSealed = false
        backupEverything = everything
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/gzip")
            .putExtra(Intent.EXTRA_TITLE, "jangada-backup-$stamp.tar.gz")
        runCatching { exportLauncher.launch(intent) }
    }

    /** Pede a senha. Com [creating], pede duas vezes: um erro de digitação deixaria o backup sem abrir. */
    private fun askBackupPassword(titleRes: Int, creating: Boolean, onPassword: (String) -> Unit) {
        fun field(hintRes: Int) = EditText(activity).apply {
            hint = activity.getString(hintRes)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        val first = field(R.string.device_backup_password_hint)
        val second = if (creating) field(R.string.backup_password_repeat) else null
        val fields = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val side = (20 * resources.displayMetrics.density).toInt()
            setPadding(side, 0, side, 0)
            addView(first)
            second?.let { addView(it) }
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(titleRes)
            .setView(fields)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        // O diálogo só fecha com uma senha que serve.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val password = first.text.toString()
            when {
                creating && password.length < EncryptedBackup.MIN_PASSWORD_LENGTH ->
                    first.error = activity.getString(R.string.device_backup_password_short)
                second != null && second.text.toString() != password ->
                    second.error = activity.getString(R.string.backup_password_mismatch)
                password.isNotEmpty() -> {
                    dialog.dismiss()
                    onPassword(password)
                }
            }
        }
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
                    if (ok) settingsRestored()
                }
            }
        }
    }

    private fun settingsRestored() {
        ScheduleHost.refresh(activity, warnMissed = false)
        activity.recreate()
    }

    private fun confirmImportBackup(message: Int, source: ArchiveSource) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.backup_restore_title)
            .setMessage(message)
            .setPositiveButton(R.string.backup_import) { _, _ -> validateAndRestoreBackup(source) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun validateAndRestoreBackup(source: ArchiveSource) {
        // Confere o arquivo antes de fechar o serviço: backup inválido não derruba chats nem terminais.
        val checking = AlertDialog.Builder(activity).setMessage(R.string.backup_validating).setCancelable(false).show()
        thread(name = "backup-check") {
            val error = runCatching { source.validate() }.exceptionOrNull()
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
                    // Os ajustes mudaram: a tela se refaz para mostrar os novos, e as tarefas ganham o alarme.
                    runBackupTask(R.string.backup_restoring, onClosed = { if (source.isSealed) settingsRestored() }) {
                        try {
                            source.restore()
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
    private fun runBackupTask(workingText: Int, onClosed: () -> Unit = {}, work: () -> String) {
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
                    AlertDialog.Builder(activity)
                        .setMessage(message)
                        .setPositiveButton(android.R.string.ok, null)
                        .setOnDismissListener { if (!activity.isDestroyed && !activity.isFinishing) onClosed() }
                        .show()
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
        const val STATE_BACKUP_SEALED = "backup_sealed"
    }
}
