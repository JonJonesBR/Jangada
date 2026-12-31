package io.github.jonjonesbr.jangada.chat

import android.app.AlertDialog
import android.content.Intent
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.Toast
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.ui.Sheet
import io.github.jonjonesbr.jangada.ui.showBatchSelection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.IdentityHashMap
import java.util.Locale
import io.github.jonjonesbr.jangada.AppExecutors

/**
 * Ações por mensagem (copiar, compartilhar, editar/apagar/restaurar localmente) e exportação da conversa em Markdown.
 */
internal class ChatMessageActionsFlow(
    private val activity: ChatActivity,
    private val messageEditsProvider: () -> LocalMessageEdits,
    private val messageSources: IdentityHashMap<ChatItem, ChatItem>,
    private val voice: ChatVoiceFlow,
    private val launchExport: (filename: String, text: String) -> Unit,
) {
    private val messageEdits: LocalMessageEdits get() = messageEditsProvider()
    private val engine: AgentChat? get() = activity.engine

    fun messageSession(): String? =
        engine?.sessionId?.takeIf { it.isNotBlank() }?.let { LocalMessageEdits.sessionKey(activity.agentId, it) }

    fun canManageMessage(item: ChatItem): Boolean =
        messageSession() != null && engine?.reloading != true && LocalMessageEdits.textOf(item) != null

    fun canShowMessageActions(item: ChatItem): Boolean =
        LocalMessageEdits.textOf(item) != null

    /**
     * Salva a conversa deste trabalho como Markdown, no arquivo que o usuário escolher. O texto é
     * montado fora da thread principal antes de abrir o seletor.
     */
    fun exportConversation() {
        val items = engine?.items?.toList().orEmpty().map { it.readOnlyCopy() }
        val session = messageSession()
        val place = if (activity.folder.isEmpty()) activity.displayPath(Workspace.ROOT) else activity.folder
        val title = "${activity.agentName} · $place"
        val you = activity.getString(R.string.chat_export_you)
        val agent = activity.agentName
        val stamp = SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date())
        AppExecutors.io.execute {
            val edited = messageEdits.apply(session, items)
            val text = if (edited.isEmpty()) null else ChatExport.markdown(title, edited, you, agent)
            activity.runOnUiThread {
                if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                if (text == null) {
                    Toast.makeText(activity, R.string.chat_export_empty, Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                launchExport("conversa-$stamp.md", text)
            }
        }
    }

    fun showMessageActions(item: ChatItem) {
        val text = LocalMessageEdits.textOf(item) ?: return
        // Compartilhar e copiar não dependem de edição: a mensagem pode estar em recarga ou sem sessão local.
        if (!canManageMessage(item)) {
            Sheet(activity).title(activity.getString(R.string.chat_message_actions)).rows(listOfNotNull(
                pointRow(item),
                Sheet.Row(activity.getString(R.string.chat_copy_answer)) { activity.copy(text) },
                Sheet.Row(activity.getString(R.string.chat_share_answer)) { shareText(text) },
                voiceRow(text),
            )).show()
            return
        }
        val session = messageSession() ?: return
        val source = messageSources[item] ?: item
        val key = messageEdits.keyOf(engine?.items?.toList().orEmpty(), source) ?: return
        val save = { replacement: String? ->
            if (messageSession() == session && messageEdits.keyOf(engine?.items?.toList().orEmpty(), source) == key) {
                messageEdits.save(session, key, replacement)
                activity.refresh()
            }
        }
        Sheet(activity).title(activity.getString(R.string.chat_message_actions)).rows(listOfNotNull(
            pointRow(item),
            Sheet.Row(activity.getString(R.string.chat_copy_answer)) { activity.copy(text) },
            Sheet.Row(activity.getString(R.string.chat_share_answer)) { shareText(text) },
            voiceRow(text),
            Sheet.Row(activity.getString(R.string.chat_message_edit)) {
                val input = EditText(activity).apply {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    gravity = Gravity.TOP or Gravity.START
                    minLines = 4
                    maxLines = 12
                    setText(text)
                    setSelection(length())
                }
                val dialog = AlertDialog.Builder(activity)
                    .setTitle(R.string.chat_message_edit)
                    .setMessage(R.string.chat_message_local_note)
                    .setView(input)
                    .setPositiveButton(R.string.chat_message_save, null)
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val replacement = input.text.toString()
                    if (replacement.isNotBlank()) {
                        save(replacement)
                        dialog.dismiss()
                    } else {
                        input.error = activity.getString(R.string.chat_message_empty)
                    }
                }
            },
            Sheet.Row(activity.getString(R.string.chat_message_delete), destructive = true) {
                AlertDialog.Builder(activity)
                    .setTitle(R.string.chat_message_delete_confirm)
                    .setMessage(R.string.chat_message_local_note)
                    .setPositiveButton(R.string.chat_delete) { _, _ -> save(null) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            },
        )).show()
    }

    fun hasDeletableMessages(): Boolean {
        val session = messageSession() ?: return false
        val chat = engine ?: return false
        return !chat.reloading && messageEdits.visibleMessages(session, chat.items.toList()).any()
    }

    fun showDeleteMessages() {
        val session = messageSession() ?: return
        val chat = engine ?: return
        if (chat.reloading) return
        val messages = messageEdits.visibleMessages(session, chat.items.toList()).toList().asReversed()
        showBatchSelection(
            activity, R.string.chat_messages_select_title, R.string.batch_delete_selection, messages,
            label = { message ->
                val author = if (message.fromUser) activity.getString(R.string.chat_message_preview_you) else activity.agentName
                val preview = message.text.trim().take(120).replace('\n', ' ')
                activity.getString(R.string.chat_message_preview, author, preview)
            },
        ) { selected ->
            AlertDialog.Builder(activity)
                .setTitle(activity.resources.getQuantityString(R.plurals.chat_messages_delete_selected, selected.size, selected.size))
                .setMessage(R.string.chat_message_local_note)
                .setPositiveButton(R.string.chat_delete) { _, _ ->
                    if (engine !== chat || messageSession() != session || chat.reloading) return@setPositiveButton
                    val currentKeys = messageEdits.visibleMessages(session, chat.items.toList()).map { it.key }.toSet()
                    messageEdits.save(session, selected.map { it.key }.filter { it in currentKeys }, null)
                    activity.refresh()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    fun hasLocalMessageEdits(): Boolean = messageEdits.hasChanges(messageSession())

    fun restoreLocalMessages() {
        val session = messageSession() ?: return
        AlertDialog.Builder(activity)
            .setTitle(R.string.chat_message_restore)
            .setMessage(R.string.chat_message_restore_confirm)
            .setPositiveButton(R.string.chat_message_restore) { _, _ ->
                messageEdits.restore(session)
                activity.refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Só nas mensagens do usuário já enviadas, e num projeto: na raiz ficam todos juntos. */
    private fun pointRow(item: ChatItem): Sheet.Row? {
        val message = (messageSources[item] ?: item) as? ChatItem.User ?: return null
        if (activity.folder.isEmpty() || message.queued || message.dropped) return null
        return Sheet.Row(activity.getString(R.string.points_from_message)) { activity.points.showFor(message) }
    }

    private fun voiceRow(text: String): Sheet.Row = if (voice.speaking) {
        Sheet.Row(activity.getString(R.string.chat_voice_stop)) { voice.stopSpeaking() }
    } else {
        Sheet.Row(activity.getString(R.string.chat_voice_read)) { voice.speak(text) }
    }

    private fun shareText(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        val shared = runCatching {
            activity.startActivity(Intent.createChooser(send, activity.getString(R.string.chat_share_answer)))
        }.isSuccess
        if (!shared) Toast.makeText(activity, R.string.chat_share_failed, Toast.LENGTH_SHORT).show()
    }
}
