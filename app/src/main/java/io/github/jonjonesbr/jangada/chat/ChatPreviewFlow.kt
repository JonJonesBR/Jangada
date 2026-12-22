package io.github.jonjonesbr.jangada.chat

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.lan.StaticSite
import io.github.jonjonesbr.jangada.linux.DevServers
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.ui.Sheet
import kotlin.concurrent.thread

/**
 * "Prévia do site": lista os servidores que o agente deixou rodando e as páginas prontas da pasta, e
 * abre a escolhida no navegador.
 */
internal class ChatPreviewFlow(private val activity: ChatActivity) {
    private var searching = false

    fun show() {
        if (searching) return
        searching = true
        Toast.makeText(activity, R.string.preview_searching, Toast.LENGTH_SHORT).show()
        val folder = activity.folder
        val ownPorts = setOfNotNull(activity.service?.lanStatus()?.port)
        val root = Workspace.hostPath(LinuxEnv(activity).rootfs, Workspace.path(folder))
        thread(name = "chat-preview") {
            val sites = runCatching { DevServers.find(Process.myUid(), ownPorts) }.getOrDefault(emptyList())
            // Na raiz ficam todos os projetos juntos: não vira um site.
            val pages = if (folder.isEmpty()) emptyList() else runCatching { StaticSite.pages(root) }.getOrDefault(emptyList())
            activity.runOnUiThread {
                searching = false
                if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                val rows = sites.map { site ->
                    Sheet.Row(title = site.title ?: site.url, description = site.url, icon = "🌐") { browse(site.url) }
                } + pages.map { page ->
                    Sheet.Row(title = page, description = activity.getString(R.string.preview_page_desc), icon = "📄") {
                        thread(name = "chat-preview-page") {
                            val url = runCatching { StaticSite.open(root, page) }.getOrNull()
                            activity.onUi { if (url == null) toast(R.string.preview_failed) else browse(url) }
                        }
                    }
                }
                val sheet = Sheet(activity).title(activity.getString(R.string.preview_title))
                if (rows.isEmpty()) sheet.message(activity.getString(R.string.preview_none))
                sheet.rows(rows)
                    .row(Sheet.Row(
                        title = activity.getString(R.string.preview_ask),
                        description = activity.getString(R.string.preview_ask_desc),
                        icon = "💬",
                    ) { activity.suggestText(activity.getString(R.string.preview_ask_prompt)) })
                    .row(Sheet.Row(title = activity.getString(R.string.preview_port), icon = "#") { askPort() })
                    .show()
            }
        }
    }

    private fun askPort() {
        val field = EditText(activity).apply {
            hint = "3000"
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.preview_port)
            .setView(field)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.preview_open, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val port = field.text.toString().toIntOrNull()?.takeIf { it in 1..65535 }
            if (port == null) {
                field.error = activity.getString(R.string.preview_port_invalid)
            } else {
                dialog.dismiss()
                browse("http://localhost:$port/")
            }
        }
    }

    private fun browse(url: String) {
        val opened = runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.isSuccess
        if (!opened) toast(R.string.preview_failed)
    }

    private fun toast(message: Int) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
}
