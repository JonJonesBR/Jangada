package io.github.jonjonesbr.jangada

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Abre no lugar da tela inicial quando o app fechou sozinho duas vezes seguidas ao abrir (ver [StartupGuard]).
 * Não usa os ajustes, o serviço nem as outras telas, porque qualquer um deles pode ser a causa: por isso também
 * não é uma [JangadaActivity] e segue o idioma e o tema do sistema.
 */
class RecoveryActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(20)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(40), pad, pad)
        }
        content.addView(text(getString(R.string.recovery_title), 22f, R.color.setup_text).apply { typeface = Typeface.DEFAULT_BOLD })
        content.addView(text(getString(R.string.recovery_message), 15f, R.color.setup_muted_text))
        content.addView(button(R.string.recovery_retry) { retry() })
        content.addView(button(R.string.recovery_save_projects) { pickTarget() })
        content.addView(button(R.string.recovery_reset) { confirmReset() })
        val details = runCatching { JangadaApp.crashFile(this).readText() }.getOrDefault("")
        if (details.isNotBlank()) {
            content.addView(button(R.string.crash_copy) { copy(details) })
            content.addView(text(details.take(MAX_SHOWN), 12f, R.color.setup_muted_text).apply {
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
            })
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(getColor(R.color.setup_bg))
            isFillViewport = true
            addView(content)
        })
    }

    private fun retry() {
        StartupGuard.clear(this)
        startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle(R.string.recovery_reset)
            .setMessage(R.string.recovery_reset_message)
            .setPositiveButton(R.string.recovery_reset_confirm) { _, _ ->
                AppSettings.reset(this)
                retry()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun copy(details: String) {
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Jangada crash", details))
        Toast.makeText(this, R.string.setup_copied, Toast.LENGTH_SHORT).show()
    }

    private fun pickTarget() {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/gzip")
            .putExtra(Intent.EXTRA_TITLE, "jangada-backup-$stamp.tar.gz")
        runCatching { startActivityForResult(intent, REQUEST_TARGET) }
    }

    @Deprecated("A Activity Result API vem da ComponentActivity, que esta tela evita")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val target = data?.data
        if (requestCode == REQUEST_TARGET && resultCode == RESULT_OK && target != null) save(target)
    }

    private fun save(target: Uri) {
        val progress = AlertDialog.Builder(this).setMessage(R.string.backup_working).setCancelable(false).show()
        thread(name = "recovery-backup") {
            val message = runCatching {
                val result = Backup.export(applicationContext, target, everything = false)
                val size = String.format(Locale.getDefault(), "%.1f", result.bytes / 1_048_576.0)
                val done = getString(R.string.backup_done, size)
                if (result.unreadable.isEmpty()) done
                else done + "\n\n" + getString(R.string.backup_unreadable, result.unreadable.size, result.unreadable.take(3).joinToString("\n"))
            }.getOrElse { getString(R.string.backup_failed, it.message ?: it.javaClass.simpleName) }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                progress.dismiss()
                AlertDialog.Builder(this).setMessage(message).setPositiveButton(android.R.string.ok, null).show()
            }
        }
    }

    private fun button(label: Int, onClick: () -> Unit) = Button(this).apply {
        setText(label)
        isAllCaps = false
        minHeight = dp(48)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8) }
        setOnClickListener { onClick() }
    }

    private fun text(label: String, size: Float, color: Int) = TextView(this).apply {
        text = label
        textSize = size
        setTextColor(getColor(color))
        setPadding(0, 0, 0, dp(12))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQUEST_TARGET = 1
        private const val MAX_SHOWN = 6_000
    }
}
