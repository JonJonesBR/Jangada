package io.github.jonjonesbr.jangada.chat

import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.format.DateUtils
import android.widget.EditText
import android.widget.Toast
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.ui.Sheet
import io.github.jonjonesbr.jangada.ui.showBatchSelection
import kotlin.concurrent.thread

/**
 * Histórico de conversas da [ChatActivity]: lista, busca, retomar e apagar (Claude e agentes ACP).
 * Fica fora da tela para que ela não cresça; a tela só chama [showHistory].
 */
internal class HistoryFlow(private val activity: ChatActivity) {
    /** Os recursos e a conversa ficam com a tela; lidos a cada uso, pois só existem depois da criação. */
    private val linux: LinuxEnv get() = activity.linux
    private val service get() = activity.service
    private val engine get() = activity.engine
    private val folder get() = activity.folder
    private val agentId get() = activity.agentId
    private val agentName get() = activity.agentName
    private val isClaude get() = activity.isClaude
    private val chatCwd: String get() = activity.chatCwd

    private fun getString(id: Int) = activity.getString(id)

    /**
     * Lista pedida ao agente ainda sem resposta. O agente pode demorar (o agy, com o login vencido, só responde
     * depois de renová-lo): toques repetidos não pedem outra lista nem abrem vários painéis.
     */
    private var listing = false
    private var deleting = false

    private fun getString(id: Int, vararg args: Any) = activity.getString(id, *args)

    /** Conversas anteriores: toque para retomar ou escolha quais apagar. */
    fun showHistory() {
        if (listing || deleting) return
        val chat = engine
        if (isClaude) {
            val cwd = chatCwd
            listing = true
            thread(name = "chat-history") {
                // Falha de leitura (pasta sumiu, sem permissão) vira lista vazia, sem derrubar o app.
                val found = runCatching { ChatHistory.list(linux, cwd) }.getOrDefault(emptyList())
                activity.runOnUiThread {
                    listing = false
                    if (!activity.isDestroyed) showHistoryDialog(found)
                }
            }
        } else if (chat is AcpChat && chat.supportsHistory && !chat.running) {
            Toast.makeText(activity, getString(R.string.chat_history_asleep, agentName), Toast.LENGTH_LONG).show()
        } else if (chat is AcpChat && chat.supportsHistory) {
            Toast.makeText(activity, R.string.chat_history_loading, Toast.LENGTH_SHORT).show()
            listing = true
            chat.listSessions { sessions ->
                activity.runOnUiThread { listing = false }
                if (activity.isDestroyed) return@listSessions
                // Lista nula = falhou (agente parado ou erro): não mostra "sem conversas".
                if (sessions == null) activity.runOnUiThread { Toast.makeText(activity, R.string.chat_history_list_failed, Toast.LENGTH_LONG).show() }
                else showHistoryDialog(sessions, chat)
            }
        } else {
            Toast.makeText(activity, getString(R.string.chat_history_unsupported, agentName), Toast.LENGTH_LONG).show()
        }
    }

    private fun showHistoryDialog(found: List<ChatHistory.Conversation>, acp: AcpChat? = null) {
        val svc = service ?: return
        if (found.isEmpty() && !isClaude) {
            Toast.makeText(activity, R.string.chat_history_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val rows = found.map { conversation ->
            val isCurrent = conversation.id == engine?.sessionId
            Sheet.Row(
                title = conversation.title,
                description = if (conversation.updatedAt > 0) DateUtils.getRelativeTimeSpanString(conversation.updatedAt) else null,
                checked = isCurrent,
            ) {
                if (!isCurrent && !activity.busyBlocks()) activity.reopenChat(svc) {
                    svc.openChat(agentId, folder = folder, resume = conversation.id, restart = true)
                }
            }
        }.toMutableList()
        if (isClaude) rows.add(0, Sheet.Row(getString(R.string.chat_history_delete_all), destructive = true) {
            confirmDeleteAll()
        })
        val deletable = if (acp == null) emptyList() else found.filter { acp.canDeleteSession(it.id) }
        if (isClaude || deletable.isNotEmpty()) {
            rows.add(0, Sheet.Row(getString(R.string.chat_history_delete_row), destructive = true) {
                if (isClaude) loadClaudeHistoryForDeletion() else showDeleteHistory(deletable)
            })
        }
        // Busca nas conversas (só o Claude: a lista dos outros agentes é do próprio agente).
        if (isClaude) rows.add(0, Sheet.Row(title = getString(R.string.chat_history_search), icon = "🔍") { askSearch() })
        Sheet(activity).title(getString(R.string.chat_history)).rows(rows).show()
    }

    /** Busca nas conversas do Claude: pede as palavras e, com texto, procura (ver [searchHistory]). */
    private fun askSearch() {
        val field = EditText(activity).apply {
            setSingleLine(true)
            hint = getString(R.string.chat_history_search_hint)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.chat_history_search)
            .setView(field)
            .setPositiveButton(R.string.chat_history_search_go) { _, _ ->
                val text = field.text.toString().trim()
                if (text.isNotEmpty()) searchHistory(text)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Lê os arquivos da pasta fora da thread principal; falha conta como nada achado. */
    private fun searchHistory(text: String) {
        val cwd = chatCwd
        thread(name = "chat-search") {
            val found = runCatching {
                ChatHistory.search(linux, cwd, text, cancelled = { activity.isDestroyed || activity.isFinishing })
            }.getOrDefault(emptyList())
            activity.runOnUiThread { if (!activity.isDestroyed) showSearchResults(text, found) }
        }
    }

    /** Resultados da busca: tocar numa conversa faz o mesmo que na linha do Histórico. */
    private fun showSearchResults(query: String, found: List<ChatHistory.Match>) {
        val svc = service ?: return
        if (found.isEmpty()) {
            Toast.makeText(activity, R.string.chat_history_search_none, Toast.LENGTH_SHORT).show()
            return
        }
        val rows = found.map { match ->
            Sheet.Row(title = match.conversation.title, description = match.snippet) {
                val conversation = match.conversation
                val isCurrent = conversation.id == engine?.sessionId
                if (!isCurrent && !activity.busyBlocks()) activity.reopenChat(svc) {
                    svc.openChat(agentId, folder = folder, resume = conversation.id, restart = true)
                }
            }
        }
        val sheet = Sheet(activity).title(getString(R.string.chat_history_search_results, query))
        sheet.row(Sheet.Row(title = getString(R.string.chat_history_delete_row), destructive = true) {
            showDeleteHistory(found.map { it.conversation })
        }).rows(rows).show()
    }

    private fun loadClaudeHistoryForDeletion() {
        if (listing || deleting) return
        val cwd = chatCwd
        listing = true
        thread(name = "chat-list-for-delete") {
            val found = runCatching { ChatHistory.listForProject(linux, cwd).sortedByDescending { it.updatedAt } }
            activity.runOnUiThread {
                listing = false
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                val conversations = found.getOrNull()
                when {
                    conversations == null -> Toast.makeText(activity, R.string.chat_history_list_failed, Toast.LENGTH_LONG).show()
                    conversations.isEmpty() -> Toast.makeText(activity, R.string.chat_history_empty, Toast.LENGTH_SHORT).show()
                    else -> showDeleteHistory(conversations)
                }
            }
        }
    }

    private fun showDeleteHistory(conversations: List<ChatHistory.Conversation>) {
        showBatchSelection(
            activity, R.string.chat_history_delete_title, R.string.batch_delete_selection, conversations,
            label = { it.title.ifBlank { getString(R.string.project_history_untitled) } },
        ) { selected ->
            val includesCurrent = selected.any { it.id == engine?.sessionId }
            AlertDialog.Builder(activity)
                .setTitle(activity.resources.getQuantityString(
                    R.plurals.chat_history_delete_selected, selected.size, selected.size,
                ))
                .setMessage(if (includesCurrent) R.string.chat_history_delete_current_confirm else R.string.batch_delete_confirm)
                .setPositiveButton(R.string.chat_delete) { _, _ ->
                    val svc = service ?: return@setPositiveButton
                    if (deleting) return@setPositiveButton
                    val ids = selected.map { it.id }
                    val current = svc.chat(agentId, folder)
                    val currentId = current?.sessionId
                    val includesOpen = currentId != null && currentId in ids
                    val finish: (List<String>, Int?) -> Unit = { deleted, message ->
                        val closedForLocalDeletion = current is AcpChat && current.localHistoryDeletion != null &&
                            svc.chat(agentId, folder) == null
                        val reopen = currentId != null && includesOpen && (isClaude || currentId in deleted || closedForLocalDeletion)
                        val resume = currentId?.takeIf { closedForLocalDeletion && it !in deleted }
                        finishDeletion(svc, message ?: R.string.chat_history_deleted_all, reopen, resume)
                        val deletedIds = deleted.toSet()
                        val remaining = conversations.filterNot { it.id in deletedIds }
                        showDeleteHistory(remaining)
                    }
                    if (isClaude) {
                        val cwd = chatCwd
                        deleteClaude(svc, close = includesOpen, work = {
                            val deleted = ChatHistory.deleteSelected(linux, cwd, ids)
                            deleted to if (deleted.size == ids.size) null else R.string.chat_history_delete_all_failed
                        }, done = finish)
                    } else {
                        val acp = current as? AcpChat
                        if (acp == null || !acp.running || ids.any { !acp.canDeleteSession(it) }) {
                            finish(emptyList(), R.string.chat_history_delete_all_failed)
                        } else if (!includesOpen || !activity.busyBlocks(chat = acp)) {
                            deleteAcp(svc, acp, ids, finish)
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    /** Enumera após fechar o Claude, incluindo sessões antigas, sem título e fora do limite da lista. */
    private fun confirmDeleteAll() {
        AlertDialog.Builder(activity)
            .setTitle(R.string.chat_history_delete_all)
            .setMessage(R.string.chat_history_delete_all_confirm)
            .setPositiveButton(R.string.chat_delete) { _, _ ->
                val svc = service ?: return@setPositiveButton
                if (deleting) return@setPositiveButton
                val cwd = chatCwd
                deleteClaude(svc, close = true, work = {
                    val result = ChatHistory.deleteAll(linux, cwd)
                    result.deletedIds to if (result.allDeleted) null else R.string.chat_history_delete_all_failed
                }) { _, message ->
                    finishDeletion(svc, message ?: R.string.chat_history_deleted_all, reopen = true)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun deleteClaude(
        svc: TerminalService,
        close: Boolean,
        work: () -> Pair<List<String>, Int?>,
        done: (List<String>, Int?) -> Unit,
    ) {
        deleting = true
        val delete: () -> Unit = {
            thread(name = "chat-delete") {
                val (deleted, message) = runCatching(work)
                    .getOrElse { emptyList<String>() to R.string.chat_history_delete_all_failed }
                LocalMessageEdits(activity).removeConversations(agentId, deleted)
                activity.runOnUiThread { done(deleted, message) }
            }
        }
        if (close) svc.closeChat(agentId, folder, delete) else delete()
    }

    /** Usa a mesma conexão para o lote e deixa a conversa atual por último. */
    private fun deleteAcp(
        svc: TerminalService,
        acp: AcpChat,
        ids: List<String>,
        done: (List<String>, Int?) -> Unit,
    ) {
        val deletesLocally = acp.localHistoryDeletion != null
        if (deletesLocally && !svc.reserveProjectFiles(folder)) {
            done(emptyList(), R.string.project_history_delete_busy)
            return
        }
        deleting = true
        val currentId = acp.sessionId
        val pending = ids.sortedBy { it == currentId }.iterator()
        val deleted = mutableListOf<String>()
        val main = Handler(Looper.getMainLooper())
        fun next() {
            if (pending.hasNext() && svc.chat(agentId, folder) === acp && acp.running) {
                val id = pending.next()
                if (id != currentId || !activity.busyBlocks(chat = acp)) {
                    val remove = {
                        acp.deleteSession(id) { error ->
                            if (error == null) deleted += id
                            main.post { next() }
                        }
                    }
                    if (deletesLocally && id == currentId) svc.closeChat(agentId, folder, remove) else remove()
                    return
                }
            }
            if (deletesLocally) svc.releaseFolder(folder)
            LocalMessageEdits(activity).removeConversations(agentId, deleted)
            val message = if (deleted.size == ids.size) null else R.string.chat_history_delete_all_failed
            if (currentId != null && currentId in deleted && svc.chat(agentId, folder) === acp) {
                svc.closeChat(agentId, folder) { done(deleted, message) }
            } else {
                done(deleted, message)
            }
        }
        next()
    }

    private fun finishDeletion(svc: TerminalService, message: Int, reopen: Boolean, resume: String? = null) {
        deleting = false
        if (activity.isFinishing || activity.isDestroyed) return
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
        if (!reopen) return
        val chat = svc.chat(agentId, folder)
        if (chat == null) {
            activity.withRoom(svc) { activity.attach(svc.openChat(agentId, folder, resume = resume)) }
        } else if (chat !== engine) {
            activity.attach(chat)
        }
    }
}
