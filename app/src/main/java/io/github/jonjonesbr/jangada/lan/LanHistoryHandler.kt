package io.github.jonjonesbr.jangada.lan

import android.os.Handler
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.chat.AcpChat
import io.github.jonjonesbr.jangada.chat.ChatExport
import io.github.jonjonesbr.jangada.chat.ChatHandoff
import io.github.jonjonesbr.jangada.chat.ChatHistory
import io.github.jonjonesbr.jangada.chat.ChatItem
import io.github.jonjonesbr.jangada.chat.LocalMessageEdits
import io.github.jonjonesbr.jangada.chat.SecretScan
import io.github.jonjonesbr.jangada.chat.readOnlyCopy
import io.github.jonjonesbr.jangada.linux.Fs
import io.github.jonjonesbr.jangada.linux.Git
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Workspace
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Histórico, exportação e resumo de continuidade (handoff) do painel LAN. */
internal class LanHistoryHandler(
    private val service: TerminalService,
    private val main: Handler,
    private val mainDispatcher: MainThreadDispatcher,
    private val backupRunning: AtomicBoolean,
    private val agentNames: () -> Map<String, String>,
) {

    fun listHistory(agentId: String, folder: String, query: String?): JSONArray {
        if (agentId != TerminalService.CLAUDE) return listAcpHistory(agentId, folder, query)
        val arr = JSONArray()
        val linux = LinuxEnv(service)
        if (!linux.isReady) return arr
        val cleanFolder = Workspace.existing(linux.rootfs, folder)
        if (cleanFolder != folder) return arr
        val cwd = Workspace.path(cleanFolder)
        if (query.isNullOrBlank()) {
            for (conv in ChatHistory.list(linux, cwd)) {
                arr.put(LanJson.conversationToJson(conv).put("canExport", true))
            }
        } else {
            for (match in ChatHistory.search(linux, cwd, query)) {
                arr.put(LanJson.conversationToJson(match.conversation).put("snippet", match.snippet).put("canExport", true))
            }
        }
        return arr
    }

    /** Histórico de um agente ACP pelo protocolo (session/list); sem agente rodando, lista vazia. */
    private fun listAcpHistory(agentId: String, folder: String, query: String?): JSONArray {
        val chat = mainDispatcher.run {
            service.chats[TerminalService.chatKey(agentId, folder)]?.chat as? AcpChat
        } ?: return JSONArray()
        if (!chat.running || !chat.supportsHistory) return JSONArray()
        // A callback do session/list chega na thread principal; a resposta HTTP é montada nesta
        // thread, que espera a lista (com limite) para o navegador não receber o histórico pela metade.
        val latch = CountDownLatch(1)
        val result = AtomicReference<List<ChatHistory.Conversation>?>(null)
        mainDispatcher.run {
            chat.listSessions { sessions ->
                result.set(sessions)
                latch.countDown()
            }
        }
        // Interrupção (servidor encerrando) ou agente que não responde: lista vazia, sem derrubar a conexão.
        val done = runCatching { latch.await(10, TimeUnit.SECONDS) }.getOrDefault(false)
        if (!done) return JSONArray()
        val entries = LanJson.sessionsToJson(result.get(), query)
        mainDispatcher.run {
            val current = chat.running && service.chat(agentId, folder) === chat
            val canExport = chat.running && chat.canLoadHistory
            for (i in 0 until entries.length()) {
                val entry = entries.getJSONObject(i)
                entry.put("canDelete", current && chat.canDeleteSession(entry.getString("id")))
                    .put("canExport", canExport)
            }
        }
        return entries
    }

    fun exportChat(key: String): Pair<String, String>? {
        val names = agentNames()
        // A cópia dos itens sai da main; montar o Markdown de uma conversa longa não trava a interface.
        val (fileName, title, items, agentName, you) = mainDispatcher.run {
            val slot = service.chats[key] ?: return@run null
            val name = names[slot.agentId] ?: slot.agentId
            val folderName = slot.folder.ifEmpty { service.getString(R.string.lan_root_slug) }
            ExportJob(
                "jangada-${slot.agentId}-$folderName.md",
                "$name · $folderName",
                slot.chat.items.toList().map { it.readOnlyCopy() },
                name,
                service.getString(R.string.chat_export_you),
            )
        } ?: return null
        return fileName to ChatExport.markdown(title, items, you, agentName)
    }

    private data class ExportJob(
        val fileName: String,
        val title: String,
        val items: List<ChatItem>,
        val agentName: String,
        val you: String,
    )

    fun deleteHistory(agentId: String, folder: String, conversationId: String): Boolean {
        if (backupRunning.get() || conversationId.isBlank()) return false
        val linux = LinuxEnv(service)
        if (!linux.isReady || Workspace.existing(linux.rootfs, folder) != folder) return false
        val claudeDir = if (agentId == TerminalService.CLAUDE) ChatHistory.dir(linux, Workspace.path(folder)) else null
        fun safeClaudeDirectory() = claudeDir != null && generateSequence(claudeDir) { it.parentFile }
            .takeWhile { it != linux.rootfs }.all { Fs.isDir(it.toPath()) }
        if (claudeDir != null) {
            if (!safeClaudeDirectory()) return false
            val ids = runCatching { ChatHistory.idsIn(claudeDir) }.getOrDefault(emptyList())
            if (conversationId !in ids) return false
        }

        val done = CountDownLatch(1)
        val expired = AtomicBoolean(false)
        val deleted = AtomicBoolean(false)
        val started = mainDispatcher.run {
            val chat = service.chat(agentId, folder)
            val current = chat?.sessionId == conversationId
            if (current && chat != null && (chat.busy || chat.background.isNotEmpty())) return@run false
            if (folder in service.sessionFolder.values) return@run false
            if (claudeDir == null && (chat !is AcpChat || !chat.running || !chat.canDeleteSession(conversationId))) return@run false
            if (!service.reserveProjectFiles(folder)) return@run false
            if (claudeDir != null) {
                if (current) service.closeChat(agentId, folder) { done.countDown() } else done.countDown()
            } else if (chat is AcpChat) {
                chat.listSessions { sessions ->
                    if (expired.get() || sessions?.any { it.id == conversationId } != true ||
                        service.chat(agentId, folder) !== chat || !chat.running ||
                        (current && (chat.busy || chat.background.isNotEmpty()))
                    ) {
                        done.countDown()
                    } else {
                        val remove = {
                            if (expired.get()) {
                                done.countDown()
                            } else {
                                chat.deleteSession(conversationId) { error ->
                                    deleted.set(error == null)
                                    if (error == null && current && service.chat(agentId, folder) === chat) {
                                        main.post {
                                            if (service.chat(agentId, folder) === chat) {
                                                service.closeChat(agentId, folder) { done.countDown() }
                                            } else {
                                                done.countDown()
                                            }
                                        }
                                    } else {
                                        done.countDown()
                                    }
                                }
                            }
                        }
                        if (current && chat.localHistoryDeletion != null) service.closeChat(agentId, folder, remove)
                        else remove()
                    }
                }
            }
            true
        }
        if (!started) return false
        try {
            if (!done.await(15, TimeUnit.SECONDS)) return false
            if (claudeDir != null) {
                deleted.set(safeClaudeDirectory() &&
                    runCatching { ChatHistory.deleteIn(claudeDir, conversationId) }.getOrDefault(false))
            }
            if (deleted.get()) LocalMessageEdits(service).removeConversations(agentId, listOf(conversationId))
            return deleted.get()
        } finally {
            expired.set(true)
            mainDispatcher.run { service.releaseFolder(folder) }
        }
    }

    fun exportHistory(agentId: String, folder: String, id: String, title: String): Pair<String, String>? {
        if (id.isBlank()) return null
        val linux = LinuxEnv(service)
        if (!linux.isReady || Workspace.existing(linux.rootfs, folder) != folder) return null
        val recipe = AgentCatalog.load(service).firstOrNull { it.id == agentId } ?: return null
        val items = if (agentId == TerminalService.CLAUDE) {
            readClaudeHistory(linux, folder, id)
        } else {
            if (recipe.acp == null) return null
            readAcpHistory(linux, recipe, folder, id)
        } ?: return null
        if (items.isEmpty()) return null
        val exportTitle = title.trim().take(120).ifEmpty {
            "${recipe.name} · ${folder.ifEmpty { service.getString(R.string.lan_root_slug) }}"
        }
        val md = ChatExport.markdown(exportTitle, items, service.getString(R.string.chat_export_you), recipe.name)
        val name = exportTitle.replace(Regex("[^\\p{L}\\p{N}._-]+"), "-").trim('-', '.').take(60).ifEmpty { agentId }
        return "$name.md" to md
    }

    /**
     * Conversa do Claude lida do .jsonl. A pasta do histórico e o próprio arquivo não podem ser
     * links: fora do proot um link apontaria para um caminho do Android.
     */
    private fun readClaudeHistory(linux: LinuxEnv, folder: String, id: String): List<ChatItem>? {
        if (!validHistoryFileId(id)) return null
        val dir = ChatHistory.dir(linux, Workspace.path(folder))
        val safeDir = generateSequence(dir) { it.parentFile }
            .takeWhile { it != linux.rootfs }
            .all { Fs.isDir(it.toPath()) }
        if (!safeDir) return null
        val file = File(dir, "$id.jsonl")
        val path = file.toPath()
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null
        // Teto de tamanho: um histórico enorme não pode estourar a memória do processo ao exportar.
        if (runCatching { Files.size(path) }.getOrDefault(Long.MAX_VALUE) > MAX_EXPORT_BYTES) return null
        return runCatching {
            Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).bufferedReader(Charsets.UTF_8).useLines { lines ->
                ChatHistory.parse(lines, MAX_EXPORT_ITEMS)
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Histórico ACP por uma instância temporária: nunca usa a conversa aberta nem cria uma nova.
     * Confere o id na lista da pasta, lê com limite de tempo e encerra o agente ao final.
     */
    private fun readAcpHistory(linux: LinuxEnv, recipe: AgentRecipe, folder: String, id: String): List<ChatItem>? {
        val command = recipe.acp?.command ?: return null
        val appVersion = runCatching {
            service.packageManager.getPackageInfo(service.packageName, 0).versionName
        }.getOrNull() ?: "?"
        val acp = mainDispatcher.run { AcpChat(linux, command, appVersion, cwd = Workspace.path(folder), agentId = recipe.id) }
        val latch = CountDownLatch(1)
        val result = AtomicReference<List<ChatItem>?>(null)
        val finished = AtomicBoolean(false)
        lateinit var timeout: Runnable
        fun finish(items: List<ChatItem>?) {
            if (!finished.compareAndSet(false, true)) return
            main.removeCallbacks(timeout)
            // Respostas ACP chegam na thread principal; encerra depois de aplicar os efeitos.
            main.post { acp.stop { result.set(items); latch.countDown() } }
        }
        mainDispatcher.run {
            timeout = Runnable { finish(null) }
            main.postDelayed(timeout, HISTORY_EXPORT_TIMEOUT_MS)
            acp.startHistory { ok ->
                if (finished.get() || !ok) {
                    finish(null)
                    return@startHistory
                }
                acp.listSessions { sessions ->
                    if (finished.get() || sessions?.any { it.id == id } != true) {
                        finish(null)
                    } else {
                        acp.readHistory(id) { items -> finish(items) }
                    }
                }
            }
        }
        val done = runCatching {
            latch.await(HISTORY_EXPORT_TIMEOUT_MS + 5_000, TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
        if (!done) {
            // Sem resposta no prazo: encerra a instância temporária para não deixar agente órfão.
            mainDispatcher.run { acp.stop(null) }
            return null
        }
        return result.get()?.takeIf { it.isNotEmpty() }
    }

    fun handoffSummary(key: String): JSONObject {
        val (agentId, folder, items) = mainDispatcher.run {
            val slot = service.chats[key] ?: return@run null
            Triple(slot.agentId, slot.folder, slot.chat.items.map { it.readOnlyCopy() })
        } ?: return JSONObject().put("ok", false).put("error", "not_found")
        if (!ChatHandoff.hasConversation(items)) {
            return JSONObject().put("ok", false).put("error", "empty_conversation")
        }
        val agentName = agentNames()[agentId] ?: agentId
        val linux = LinuxEnv(service)
        val cwd = Workspace.path(folder)
        val hostDir = Workspace.hostPath(linux.rootfs, cwd)
        val branch = if (linux.isReady) Workspace.gitBranch(linux.rootfs, hostDir) else null
        val isolated = if (linux.isReady) Workspace.worktreeOf(hostDir) != null else false
        val changedFiles = if (linux.isReady) {
            val res = runCatching { Git.status(linux, cwd) }.getOrNull()
            if (res != null && res.code == 0) {
                val entries = Git.parseStatus(res.output)
                (if (res.cut) entries.dropLast(1) else entries).map { it.path }
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }
        val diffStat = if (linux.isReady) {
            val withHead = Git.run(linux, cwd, "--no-optional-locks", "diff", "HEAD", "--stat")
            if (withHead.code == 0) withHead.output else {
                val plain = Git.run(linux, cwd, "--no-optional-locks", "diff", "--stat")
                if (plain.code == 0) plain.output else ""
            }
        } else {
            ""
        }
        val labels = ChatHandoff.Labels(
            header = service.getString(R.string.chat_handoff_header, agentName),
            originalTitle = service.getString(R.string.chat_handoff_original),
            recentTitle = service.getString(R.string.chat_handoff_recent),
            filesTitle = service.getString(R.string.chat_handoff_files),
            moreFiles = service.getString(R.string.chat_handoff_more),
            closing = service.getString(R.string.chat_handoff_closing),
            branchLine = service.getString(R.string.chat_handoff_branch),
            isolatedNote = service.getString(R.string.chat_handoff_isolated),
            errorTitle = service.getString(R.string.chat_handoff_error),
            planTitle = service.getString(R.string.chat_handoff_plan),
            diffTitle = service.getString(R.string.chat_handoff_diff),
        )
        val prompt = ChatHandoff.summary(
            items = items,
            userLabel = service.getString(R.string.chat_export_you),
            fromAgent = agentName,
            changedFiles = changedFiles,
            labels = labels,
            plan = ChatHandoff.lastPlan(items),
            pendingError = ChatHandoff.lastFailure(items),
            diffStat = diffStat,
            branch = branch,
            isolated = isolated,
        )
        val foundSecrets = SecretScan.find(prompt)
        val secretWarning = if (foundSecrets.isEmpty()) null else {
            val listed = foundSecrets.joinToString(", ") { f ->
                val kindLabel = service.getString(
                    when (f.kind) {
                        SecretScan.Kind.API_KEY -> R.string.chat_handoff_secret_api_key
                        SecretScan.Kind.TOKEN -> R.string.chat_handoff_secret_token
                        SecretScan.Kind.PRIVATE_KEY -> R.string.chat_handoff_secret_private_key
                        SecretScan.Kind.PASSWORD -> R.string.chat_handoff_secret_password
                        SecretScan.Kind.SECRET -> R.string.chat_handoff_secret_secret
                    },
                )
                service.getString(R.string.chat_handoff_secret_item, kindLabel, f.snippet)
            }
            service.getString(R.string.chat_handoff_secret, listed)
        }
        return JSONObject()
            .put("ok", true)
            .put("folder", folder)
            .put("prompt", prompt)
            .put("secretWarning", secretWarning ?: JSONObject.NULL)
    }

    /** O id do histórico do Claude vai no nome do arquivo. */
    private fun validHistoryFileId(id: String): Boolean =
        id.isNotBlank() && id.length <= 200 && id != "." && id != ".." &&
            '/' !in id && '\\' !in id && '\u0000' !in id

    companion object {
        private const val MAX_EXPORT_BYTES = 32L * 1024 * 1024
        private const val MAX_EXPORT_ITEMS = 20_000
        private const val HISTORY_EXPORT_TIMEOUT_MS = 15_000L
    }
}
