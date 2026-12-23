package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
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

/** Abre no navegador um relato novo com o texto revisado. Grande demais para o endereço, ele vai pela área de transferência. */
private fun SettingsActivity.openIssue(report: String) {
    val sections = listOf(R.string.report_happened, R.string.report_expected, R.string.report_steps, R.string.report_agent).map { getString(it) }
    val (url, complete) = IssueReport.url(sections, getString(R.string.settings_diagnostics), report)
    if (!complete) LanAccessSheet.copyText(this, "Jangada", report, R.string.report_paste)
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

/** O diagnóstico, para copiar ou, com [toIssue], levar a um relato novo no GitHub. */
internal fun SettingsActivity.showDiagnostics(toIssue: Boolean = false): AlertDialog {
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
        .setTitle(if (toIssue) R.string.settings_report else R.string.settings_diagnostics)
        .setMessage(if (toIssue) R.string.report_warning else R.string.diag_warning)
        .setView(report)
        .setNeutralButton(R.string.diag_add, null)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(if (toIssue) R.string.report_continue else android.R.string.copy) { _, _ ->
            if (toIssue) {
                openIssue(report.text.toString())
            } else {
                LanAccessSheet.copyText(this, "Jangada", report.text.toString(), R.string.setup_copied)
            }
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
