package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.format.DateUtils
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.chat.AcpChat
import io.github.jonjonesbr.jangada.chat.ChatExport
import io.github.jonjonesbr.jangada.chat.ChatHistory
import io.github.jonjonesbr.jangada.chat.ChatItem
import io.github.jonjonesbr.jangada.chat.LocalAcpHistory
import io.github.jonjonesbr.jangada.chat.LocalMessageEdits
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.ProjectSize
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.ui.Sheet
import io.github.jonjonesbr.jangada.ui.showBatchSelection
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Histórico por pasta, acessível sem abrir ou trocar os chats em uso. */
internal class ProjectHistoryFlow(
    private val activity: JangadaActivity,
    private val linux: () -> LinuxEnv,
    private val service: () -> TerminalService?,
) {
    private data class Entry(
        val agent: AgentRecipe,
        val conversation: ChatHistory.Conversation,
        val canDelete: Boolean,
        val canDownload: Boolean,
        val localHistoryDeletion: LocalAcpHistory? = null,
    )

    private val main = Handler(Looper.getMainLooper())
    private val alive get() = !activity.isFinishing && !activity.isDestroyed
    private val appVersion by lazy {
        activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "?"
    }
    private var pendingDownload: File? = null
    private val downloadPicker = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val file = pendingDownload ?: return@registerForActivityResult
        pendingDownload = null
        if (uri == null) {
            file.delete()
            return@registerForActivityResult
        }
        thread(name = "jangada-save-history") {
            val saved = runCatching {
                val output = activity.contentResolver.openOutputStream(uri, "w") ?: error("No output stream")
                output.use { out -> file.inputStream().use { it.copyTo(out) } }
            }.isSuccess
            file.delete()
            main.post { toast(if (saved) R.string.chat_export_done else R.string.chat_export_failed) }
        }
    }

    fun saveState(state: Bundle) = state.putString("project_history_download", pendingDownload?.name)

    fun restoreState(state: Bundle?) {
        pendingDownload = state?.getString("project_history_download")
            ?.takeIf { it.startsWith(DOWNLOAD_PREFIX) && File(it).name == it }
            ?.let { File(activity.cacheDir, it) }
    }

    fun show(folder: String) {
        val env = linux()
        val catalog = AgentCatalog.load(activity)
        val installed = AgentPrefs.installedCommands(activity).orEmpty()
        val agents = catalog.filter { it.acp != null && it.command in installed }.iterator()
        val claude = catalog.first { it.id == TerminalService.CLAUDE }
        val cwd = Workspace.path(folder)
        val entries = mutableListOf<Entry>()
        val unavailable = mutableListOf<String>()
        val progress = AlertDialog.Builder(activity)
            .setMessage(R.string.chat_history_loading)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        var cancelAgent: (() -> Unit)? = null
        progress.setOnDismissListener { cancelAgent?.invoke() }

        fun next() {
            if (!alive || !progress.isShowing) return
            if (!agents.hasNext()) {
                progress.dismiss()
                showList(folder, entries.sortedByDescending { it.conversation.updatedAt }, unavailable)
                return
            }
            val agent = agents.next()
            progress.setMessage(activity.getString(R.string.project_history_loading_agent, agent.name))
            cancelAgent = withAgent<List<Entry>>(folder, agent, action = { acp, finish ->
                acp.listSessions { sessions ->
                    finish(sessions?.takeIf { acp.supportsHistory }?.map {
                        Entry(agent, it, acp.canDeleteSession(it.id), acp.canLoadHistory, acp.localHistoryDeletion)
                    })
                }
            }) { found ->
                cancelAgent = null
                if (found == null) unavailable += agent.name else entries += found
                next()
            }
        }

        thread(name = "jangada-project-history") {
            val exists = Workspace.existing(env.rootfs, folder) == folder
            val stored = if (exists) runCatching { ChatHistory.listForProject(env, cwd) }.getOrNull() else null
            main.post {
                if (!alive || !progress.isShowing) return@post
                if (!exists) {
                    progress.dismiss()
                    toast(R.string.projects_gone)
                    return@post
                }
                if (stored == null) unavailable += claude.name
                else entries += stored.map { Entry(claude, it, canDelete = true, canDownload = true) }
                next()
            }
        }
    }

    private fun showList(folder: String, entries: List<Entry>, unavailable: List<String>) {
        val place = folder.ifEmpty { activity.getString(R.string.chat_folder_root) }
        val title = activity.getString(R.string.projects_conversations_title, place)
        val coverage = unavailable.takeIf { it.isNotEmpty() }?.let {
            activity.getString(R.string.project_history_unavailable, it.joinToString(", "))
        }
        val sheet = Sheet(activity).title(title)
        if (entries.isNotEmpty()) sheet.row(Sheet.Row(title = activity.getString(R.string.chat_history_search), icon = "🔎") {
            askSearch(folder, entries, unavailable)
        })
        if (coverage != null) sheet.message(coverage)
        else if (entries.isEmpty()) sheet.message(activity.getString(R.string.chat_history_empty))
        val deletable = entries.filter { canDelete(folder, it) }
        fun afterDeletion(deleted: Set<Entry>) = showList(folder, entries.filterNot { it in deleted }, unavailable)
        if (deletable.size > 1) {
            sheet.row(Sheet.Row(activity.getString(R.string.chat_history_delete_row), destructive = true) {
                showBatchSelection(
                    activity, R.string.chat_history_delete_title, R.string.batch_delete_selection, deletable,
                    label = ::titleOf,
                    description = ::descriptionOf,
                    onCancel = { afterDeletion(emptySet()) },
                ) { confirmDelete(folder, it, ::afterDeletion) }
            })
        }
        val claude = deletable.filter { it.agent.id == TerminalService.CLAUDE }
        val staleIds = ProjectSize.staleIds(
            claude.map { ProjectSize.Conv(it.conversation.id, it.conversation.updatedAt) },
            System.currentTimeMillis(),
        ).toSet()
        val stale = claude.filter { it.conversation.id in staleIds }
        if (stale.isNotEmpty()) {
            val title = activity.resources.getQuantityString(R.plurals.projects_conversations_clean, stale.size, stale.size)
            val message = activity.resources.getQuantityString(R.plurals.projects_conversations_clean_confirm, stale.size, stale.size)
            sheet.row(Sheet.Row(title, destructive = true) {
                confirmDelete(folder, stale, ::afterDeletion, title, message)
            })
        }
        sheet.rows(entries.map { entry ->
            Sheet.Row(titleOf(entry), descriptionOf(entry)) {
                showActions(folder, entry, ::afterDeletion)
            }
        }).show()
    }

    /** Busca nas conversas já carregadas: título em todos os agentes e conteúdo nas do Claude. */
    private fun askSearch(folder: String, entries: List<Entry>, unavailable: List<String>) {
        val field = EditText(activity).apply {
            setSingleLine(true)
            hint = activity.getString(R.string.chat_history_search_hint)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.chat_history_search)
            .setView(field)
            .setPositiveButton(R.string.chat_history_search_go) { _, _ ->
                val text = field.text.toString().trim()
                if (text.isNotEmpty()) searchConversations(folder, entries, unavailable, text)
                else main.post { if (alive) showList(folder, entries, unavailable) }
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                main.post { if (alive) showList(folder, entries, unavailable) }
            }
            .setOnCancelListener { main.post { if (alive) showList(folder, entries, unavailable) } }
            .show()
    }

    private fun searchConversations(folder: String, entries: List<Entry>, unavailable: List<String>, query: String) {
        if (!entries.any { it.agent.id == TerminalService.CLAUDE }) {
            showSearchResults(folder, entries, unavailable, query, emptyList())
            return
        }
        val cancelled = AtomicBoolean(false)
        val progress = AlertDialog.Builder(activity)
            .setMessage(R.string.chat_history_loading)
            .setNegativeButton(android.R.string.cancel) { _, _ -> cancelled.set(true) }
            .setOnCancelListener { cancelled.set(true) }
            .show()
        thread(name = "project-history-search") {
            val matches = runCatching {
                ChatHistory.search(linux(), Workspace.path(folder), query, cancelled = { cancelled.get() || !alive })
            }.getOrDefault(emptyList())
            main.post {
                if (!alive) return@post
                if (progress.isShowing) progress.dismiss()
                if (!cancelled.get()) showSearchResults(folder, entries, unavailable, query, matches)
            }
        }
    }

    /** Título em qualquer agente, mais o trecho das conversas do Claude em que a palavra apareceu. */
    private fun showSearchResults(
        folder: String,
        entries: List<Entry>,
        unavailable: List<String>,
        query: String,
        claudeMatches: List<ChatHistory.Match>,
    ) {
        val hits = LinkedHashMap<Entry, String?>()
        entries.filter { it.conversation.title.contains(query, ignoreCase = true) }.forEach { hits[it] = null }
        for (match in claudeMatches) {
            val entry = entries.firstOrNull {
                it.agent.id == TerminalService.CLAUDE && it.conversation.id == match.conversation.id
            } ?: continue
            if (entry !in hits) hits[entry] = match.snippet
        }
        if (hits.isEmpty()) {
            toast(R.string.chat_history_search_none)
            return
        }
        val ordered = hits.keys.sortedByDescending { it.conversation.updatedAt }
        val afterDeletion: (Set<Entry>) -> Unit = { deleted -> showList(folder, entries.filterNot { it in deleted }, unavailable) }
        Sheet(activity).title(activity.getString(R.string.chat_history_search_results, query))
            .rows(ordered.map { entry ->
                Sheet.Row(titleOf(entry), description = hits[entry] ?: descriptionOf(entry)) {
                    showActions(folder, entry, afterDeletion)
                }
            })
            .show()
    }

    private fun showActions(folder: String, entry: Entry, afterDeletion: (Set<Entry>) -> Unit) {
        val back = { afterDeletion(emptySet()) }
        val canDelete = canDelete(folder, entry)
        Sheet(activity).title(titleOf(entry)).message(descriptionOf(entry)).rows(listOf(
            Sheet.Row(
                activity.getString(R.string.project_history_resume),
                description = if (!entry.canDownload) activity.getString(R.string.project_history_action_unavailable) else null,
                enabled = entry.canDownload,
            ) {
                resume(folder, entry, back)
            },
            Sheet.Row(
                activity.getString(R.string.project_history_download),
                description = if (!entry.canDownload) activity.getString(R.string.project_history_action_unavailable) else null,
                enabled = entry.canDownload,
            ) { prepareDownload(folder, entry, back) },
            Sheet.Row(
                activity.getString(R.string.chat_delete),
                description = when {
                    !entry.canDelete -> activity.getString(R.string.project_history_action_unavailable)
                    !canDelete -> activity.getString(R.string.project_history_delete_busy)
                    else -> null
                },
                enabled = canDelete,
                destructive = true,
            ) { confirmDelete(folder, listOf(entry), afterDeletion) },
        )).onDismiss(back).show()
    }

    private fun resume(folder: String, entry: Entry, back: () -> Unit) {
        if (Workspace.existing(linux().rootfs, folder) != folder) {
            toast(R.string.projects_gone)
            return
        }
        val current = service()?.chat(entry.agent.id, folder)
        val sameConversation = current?.sessionId == entry.conversation.id
        val blocked = when {
            sameConversation -> null
            current?.busy == true -> R.string.chat_wait_turn
            current?.running == true && current.background.isNotEmpty() -> R.string.chat_wait_background
            else -> null
        }
        if (blocked != null) {
            toast(blocked)
            back()
            return
        }
        val intent = Intent(activity, ChatActivity::class.java)
            .putExtra(ChatActivity.EXTRA_AGENT_ID, entry.agent.id)
            .putExtra(ChatActivity.EXTRA_FOLDER, folder)
        if (!sameConversation) intent.putExtra(ChatActivity.EXTRA_RESUME, entry.conversation.id)
        activity.startActivity(intent)
    }

    private fun titleOf(entry: Entry): String = entry.conversation.title.ifBlank {
        activity.getString(R.string.project_history_untitled)
    }

    private fun descriptionOf(entry: Entry): String {
        val updatedAt = entry.conversation.updatedAt
        val date = if (updatedAt > 0) DateUtils.getRelativeTimeSpanString(updatedAt).toString() else null
        return listOfNotNull(entry.agent.name, date).joinToString(" · ")
    }

    private fun canDelete(folder: String, entry: Entry): Boolean {
        val svc = service() ?: return false
        return entry.canDelete && !svc.folderBusy(folder) && !inUse(svc, folder, entry)
    }

    private fun inUse(svc: TerminalService, folder: String, entry: Entry): Boolean =
        folder in svc.sessionFolder.values || svc.chats.values.any { slot ->
            slot.agentId == entry.agent.id &&
                (slot.chat.sessionId == entry.conversation.id || (slot.folder == folder && slot.chat.sessionId == null))
        }

    private fun confirmDelete(
        folder: String,
        entries: List<Entry>,
        afterDeletion: (Set<Entry>) -> Unit,
        title: String = activity.resources.getQuantityString(R.plurals.chat_history_delete_selected, entries.size, entries.size),
        message: String = activity.getString(R.string.batch_delete_confirm),
    ) {
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel) { _, _ -> afterDeletion(emptySet()) }
            .setOnCancelListener { afterDeletion(emptySet()) }
            .setPositiveButton(R.string.chat_delete) { _, _ -> delete(folder, entries, afterDeletion) }
            .show()
    }

    private fun delete(folder: String, entries: List<Entry>, afterDeletion: (Set<Entry>) -> Unit) {
        val svc = service()
        if (Workspace.existing(linux().rootfs, folder) != folder) {
            toast(R.string.projects_gone)
            return
        }
        if (svc == null || entries.any { !canDelete(folder, it) } || !svc.reserveProjectFiles(folder)) {
            toast(R.string.project_history_delete_busy)
            afterDeletion(emptySet())
            return
        }
        val progress = AlertDialog.Builder(activity).setMessage(R.string.project_history_deleting).setCancelable(false).show()
        val groups = entries.groupBy { it.agent }.iterator()
        val removed = mutableSetOf<Entry>()

        fun next() {
            if (!groups.hasNext()) {
                svc.releaseFolder(folder)
                if (alive) {
                    progress.dismiss()
                    toast(if (removed.size == entries.size) R.string.chat_history_deleted_all else R.string.chat_history_delete_all_failed)
                    afterDeletion(removed)
                }
                return
            }
            val (agent, group) = groups.next()
            val ids = group.map { it.conversation.id }
            fun record(work: () -> List<String>) {
                thread(name = "jangada-delete-history") {
                    val deleted = runCatching(work).getOrDefault(emptyList())
                    runCatching { LocalMessageEdits(activity).removeConversations(agent.id, deleted) }
                    val deletedIds = deleted.toSet()
                    main.post {
                        removed += group.filter { it.conversation.id in deletedIds }
                        next()
                    }
                }
            }
            val localDeletion = group.first().localHistoryDeletion
            if (agent.id == TerminalService.CLAUDE) {
                record { ChatHistory.deleteSelected(linux(), Workspace.path(folder), ids) }
            } else if (localDeletion != null) {
                val env = linux()
                record { localDeletion.delete(env, Workspace.path(folder), ids) }
            } else {
                val deleted = mutableListOf<String>()
                withAgent<Unit>(folder, agent, action = { acp, finish ->
                    val pending = group.iterator()
                    fun removeNext() {
                        if (!pending.hasNext() || !acp.running) {
                            finish(Unit)
                            return
                        }
                        val entry = pending.next()
                        if (inUse(svc, folder, entry) || !acp.canDeleteSession(entry.conversation.id)) {
                            main.post { removeNext() }
                            return
                        }
                        acp.deleteSession(entry.conversation.id) { error ->
                            if (error == null) deleted += entry.conversation.id
                            main.post { removeNext() }
                        }
                    }
                    removeNext()
                }) {
                    val confirmed = deleted.toList()
                    record { confirmed }
                }
            }
        }
        next()
    }

    private fun prepareDownload(folder: String, entry: Entry, back: () -> Unit) {
        if (Workspace.existing(linux().rootfs, folder) != folder) {
            toast(R.string.projects_gone)
            return
        }
        val progress = AlertDialog.Builder(activity).setMessage(R.string.project_history_preparing).setCancelable(false).show()
        val title = titleOf(entry)
        val userLabel = activity.getString(R.string.chat_export_you)
        fun prepare(items: List<ChatItem>?) {
            val file = if (items == null) null else runCatching {
                val text = ChatExport.markdown(title, items, userLabel, entry.agent.name)
                File.createTempFile(DOWNLOAD_PREFIX, ".md", activity.cacheDir).also {
                    try {
                        it.writeText(text)
                    } catch (e: Exception) {
                        it.delete()
                        throw e
                    }
                }
            }.getOrNull()
            main.post {
                if (!alive) {
                    file?.delete()
                    return@post
                }
                progress.dismiss()
                if (file == null) {
                    toast(R.string.chat_export_failed)
                } else {
                    pendingDownload = file
                    val name = title.replace(Regex("[^\\p{L}\\p{N}._-]+"), "-").trim('-', '.').take(60).ifEmpty { entry.agent.id }
                    runCatching { downloadPicker.launch("$name.md") }.onFailure {
                        pendingDownload = null
                        file.delete()
                        toast(R.string.chat_export_failed)
                    }
                }
                back()
            }
        }
        if (entry.agent.id == TerminalService.CLAUDE) {
            thread(name = "jangada-read-history") {
                val items = ChatHistory.file(linux(), Workspace.path(folder), entry.conversation.id)?.let {
                    ChatHistory.read(it, Int.MAX_VALUE)
                }
                prepare(items?.takeIf { it.isNotEmpty() })
            }
        } else {
            withAgent<List<ChatItem>>(folder, entry.agent, action = { acp, finish ->
                acp.readHistory(entry.conversation.id, finish)
            }) { items ->
                thread(name = "jangada-export-history") { prepare(items?.takeIf { it.isNotEmpty() }) }
            }
        }
    }

    /** Uma conexão temporária por vez, sem cadastrar (nem criar) uma conversa. */
    private fun <T> withAgent(
        folder: String,
        agent: AgentRecipe,
        action: (AcpChat, (T?) -> Unit) -> Unit,
        done: (T?) -> Unit,
    ): () -> Unit {
        val command = requireNotNull(agent.acp).command
        val acp = AcpChat(linux(), command, appVersion, cwd = Workspace.path(folder), agentId = agent.id)
        var finished = false
        lateinit var timeout: Runnable
        fun finish(result: T?) {
            if (finished) return
            finished = true
            main.removeCallbacks(timeout)
            // Respostas ACP chegam dentro da máquina de estados. Encerra após aplicar os efeitos.
            main.post { acp.stop { done(result) } }
        }
        timeout = Runnable { finish(null) }
        main.postDelayed(timeout, HISTORY_TIMEOUT_MS)
        acp.startHistory { ok ->
            if (!finished && ok) action(acp, ::finish) else finish(null)
        }
        return { finish(null) }
    }

    private fun toast(message: Int) {
        Toast.makeText(activity.applicationContext, message, Toast.LENGTH_LONG).show()
    }

    private companion object {
        const val DOWNLOAD_PREFIX = "jangada-history-"
        const val HISTORY_TIMEOUT_MS = 15_000L
    }
}
