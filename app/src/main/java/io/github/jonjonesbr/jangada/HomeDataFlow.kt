package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.os.Bundle
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import io.github.jonjonesbr.jangada.chat.ChatDrafts
import io.github.jonjonesbr.jangada.linux.DataRetention
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.ui.Sheet
import io.github.jonjonesbr.jangada.ui.showBatchSelection
import kotlin.concurrent.thread

/** Acesso ao histórico por agente e projeto e limpeza manual das cópias de anexos. */
internal class HomeDataFlow(private val activity: HomeActivity, private val jobs: NewJobFlow) {
    private var pendingCopy: DataRetention.AttachmentFile? = null
    private val copyPicker = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = pendingCopy
        pendingCopy = null
        if (uri == null || file == null) return@registerForActivityResult
        thread(name = "jangada-copy-attachment") {
            val copied = runCatching {
                DataRetention.openAttachment(activity.linux.rootfs, file).use { input ->
                    val output = activity.contentResolver.openOutputStream(uri, "w") ?: error("No output stream")
                    output.use { input.copyTo(it) }
                }
            }.isSuccess
            activity.runOnUiThread {
                val message = if (copied) R.string.home_attachment_saved else R.string.home_attachment_save_failed
                Toast.makeText(activity.applicationContext, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun saveState(state: Bundle) {
        val file = pendingCopy ?: return
        state.putString("attachment_copy_name", file.name)
        state.putLong("attachment_copy_bytes", file.bytes)
        state.putLong("attachment_copy_modified", file.modifiedAt)
    }

    fun restoreState(state: Bundle?) {
        val name = state?.getString("attachment_copy_name") ?: return
        pendingCopy = DataRetention.AttachmentFile(name, state.getLong("attachment_copy_bytes"), state.getLong("attachment_copy_modified"))
    }

    fun show() {
        val agents = jobs.jobAgents().filter { it.hasChat }
        Sheet(activity).title(activity.getString(R.string.home_chat_data)).rows(
            listOf(
                Sheet.Row(
                    title = activity.getString(R.string.chat_menu_history),
                    description = activity.getString(R.string.chat_menu_history_desc),
                    enabled = agents.isNotEmpty(),
                ) { jobs.chooseAgent(agents) { chooseHistoryFolder(it.id) } },
                Sheet.Row(title = activity.getString(R.string.home_chat_attachments)) { listAttachments() },
            ),
        ).show()
    }

    private fun chooseHistoryFolder(agentId: String) {
        jobs.loadFolders { folders ->
            val rows = listOf(Sheet.Row(activity.getString(R.string.chat_folder_root)) {
                activity.openChat(agentId, "", showHistory = true)
            }) + folders.map { folder ->
                Sheet.Row(folder.name, Workspace.describe(activity, folder)) {
                    activity.openChat(agentId, folder.name, showHistory = true)
                }
            }
            Sheet(activity).title(activity.getString(R.string.home_job_pick_folder)).rows(rows).show()
        }
    }

    private fun listAttachments() {
        thread(name = "jangada-list-attachments") {
            val protected = ChatDrafts(activity).pendingAttachmentPaths()
            val files = DataRetention.listAttachments(activity.linux.rootfs)
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) showAttachments(files, protected)
            }
        }
    }

    private fun showAttachments(files: List<DataRetention.AttachmentFile>, protected: Set<String>) {
        val sheet = Sheet(activity).title(activity.getString(R.string.home_chat_attachments))
        if (files.isEmpty()) {
            sheet.message(activity.getString(R.string.home_attachments_empty)).show()
            return
        }
        sheet.message(activity.getString(R.string.home_attachments_hint))
        val deletable = files.filterNot { it.guestPath in protected }
        if (deletable.size > 1) {
            sheet.row(Sheet.Row(
                title = activity.getString(R.string.home_attachments_delete_all),
                value = Formatter.formatShortFileSize(activity, deletable.sumOf { it.bytes }),
                destructive = true,
            ) { confirmDelete(deletable, all = true) })
        }
        if (deletable.isNotEmpty()) {
            sheet.row(Sheet.Row(activity.getString(R.string.home_attachments_delete_selection), destructive = true) {
                showBatchSelection(
                    activity, R.string.home_attachments_select_title, R.string.batch_delete_selection, deletable,
                    label = { it.name },
                ) { selected -> confirmDelete(selected) }
            })
        }
        sheet.rows(files.map { file ->
            Sheet.Row(
                title = file.name,
                description = if (file.guestPath in protected) activity.getString(R.string.home_attachment_in_draft) else null,
                value = Formatter.formatShortFileSize(activity, file.bytes),
            ) { showAttachment(file, file.guestPath in protected) }
        }).show()
    }

    private fun showAttachment(file: DataRetention.AttachmentFile, inDraft: Boolean) {
        Sheet(activity).title(file.name).rows(listOf(
            Sheet.Row(activity.getString(R.string.home_attachment_save)) {
                pendingCopy = file
                copyPicker.launch(file.name)
            },
            Sheet.Row(
                title = activity.getString(R.string.chat_delete),
                description = if (inDraft) activity.getString(R.string.home_attachment_in_draft) else null,
                enabled = !inDraft,
                destructive = true,
            ) { confirmDelete(listOf(file)) },
        )).onDismiss { listAttachments() }.show()
    }

    private fun confirmDelete(files: List<DataRetention.AttachmentFile>, all: Boolean = false) {
        val name = when {
            all -> activity.getString(R.string.home_attachments_delete_all)
            files.size == 1 -> files.single().name
            else -> activity.resources.getQuantityString(R.plurals.home_attachments_delete_selected, files.size, files.size)
        }
        AlertDialog.Builder(activity)
            .setTitle(name)
            .setMessage(R.string.home_attachments_confirm)
            .setOnCancelListener { listAttachments() }
            .setNegativeButton(android.R.string.cancel) { _, _ -> listAttachments() }
            .setPositiveButton(R.string.chat_delete) { _, _ ->
                val started = activity.service?.deleteAttachments(files) { deleted ->
                    if (activity.isFinishing || activity.isDestroyed) return@deleteAttachments
                    val message = if (deleted == files.size.toLong()) R.string.home_attachments_deleted
                    else R.string.home_attachments_delete_incomplete
                    Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                    listAttachments()
                } == true
                if (!started) {
                    Toast.makeText(activity, R.string.home_attachments_busy, Toast.LENGTH_LONG).show()
                    listAttachments()
                }
            }
            .show()
    }
}
