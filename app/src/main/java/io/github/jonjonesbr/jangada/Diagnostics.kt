package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.app.NotificationManager
import android.os.Build
import android.os.PowerManager
import android.text.InputFilter
import android.text.InputType
import android.text.format.Formatter
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import io.github.jonjonesbr.jangada.chat.ProcessChat
import io.github.jonjonesbr.jangada.ui.LanAccessSheet

private fun SettingsActivity.basicReport(): String {
    fun status(check: () -> Boolean): String = runCatching {
        getString(if (check()) R.string.diag_yes else R.string.diag_no)
    }.getOrDefault("?")
    val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
    val exempt = status { getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) }
    val notifications = status { getSystemService(NotificationManager::class.java).areNotificationsEnabled() }
    return listOf(
        "Jangada ${version ?: "?"}",
        "${Build.MANUFACTURER} ${Build.MODEL}",
        "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        "ABI: ${Build.SUPPORTED_ABIS.joinToString()}",
        "${getString(R.string.diag_space)}: ${Formatter.formatFileSize(this, filesDir.usableSpace)}",
        "${getString(R.string.diag_doze)}: $exempt",
        "${getString(R.string.diag_notifications)}: $notifications",
    ).joinToString("\n")
}

internal fun SettingsActivity.showDiagnostics(): AlertDialog {
    val report = EditText(this).apply {
        id = android.R.id.edit
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        filters = arrayOf(InputFilter.LengthFilter(24_000))
        textSize = 15f
        maxLines = 12
        setText(basicReport())
    }
    val dialog = AlertDialog.Builder(this)
        .setTitle(R.string.settings_diagnostics)
        .setMessage(R.string.diag_warning)
        .setView(report)
        .setNeutralButton(R.string.diag_add, null)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.copy) { _, _ ->
            LanAccessSheet.copyText(this, "Jangada", report.text.toString(), R.string.setup_copied)
        }
        .create()
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    dialog.show()

    // Só consulta os trabalhos ao pedir os logs. A cópia sempre usa o texto revisado.
    val add = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
    add.setOnClickListener {
        val logs = buildString {
            JangadaApp.lastCrashPreview?.let {
                append("\n\n", getString(R.string.diag_crash), "\n", DiagnosticSanitizer.redact(it))
            }
            for (slot in TerminalService.diagnosticJobs()) {
                val error = (slot.chat as? ProcessChat)?.diagnosticStderr() ?: continue
                if (error.isNotBlank()) {
                    append("\n\n", slot.agentId, " · stderr\n", DiagnosticSanitizer.redact(error))
                }
                if (length >= 18_000) break
            }
        }
        report.append(logs.ifEmpty { "\n\n" + getString(R.string.diag_empty) })
        add.visibility = View.GONE
    }
    return dialog
}
