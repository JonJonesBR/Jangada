package io.github.jonjonesbr.jangada.lan

import android.app.ActivityManager
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import io.github.jonjonesbr.jangada.AgentLimit
import io.github.jonjonesbr.jangada.AgentPrefs
import io.github.jonjonesbr.jangada.LatestVersionCache
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.Backup
import io.github.jonjonesbr.jangada.MemoryReport
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.SecretStore
import io.github.jonjonesbr.jangada.SetupActivity
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.agents.Versions
import io.github.jonjonesbr.jangada.chat.AcpChat
import io.github.jonjonesbr.jangada.chat.AgentChat
import io.github.jonjonesbr.jangada.chat.Attachments
import io.github.jonjonesbr.jangada.chat.AgyEconomy
import io.github.jonjonesbr.jangada.chat.AutoCompact
import io.github.jonjonesbr.jangada.chat.ChatDrafts
import io.github.jonjonesbr.jangada.chat.ChatEngine
import io.github.jonjonesbr.jangada.chat.ChatExport
import io.github.jonjonesbr.jangada.chat.ChatHandoff
import io.github.jonjonesbr.jangada.chat.ChatHistory
import io.github.jonjonesbr.jangada.chat.ChatItem
import io.github.jonjonesbr.jangada.chat.noticeId
import io.github.jonjonesbr.jangada.chat.readOnlyCopy
import io.github.jonjonesbr.jangada.chat.CodeMode
import io.github.jonjonesbr.jangada.chat.Conciseness
import io.github.jonjonesbr.jangada.chat.OpenCodeEconomy
import io.github.jonjonesbr.jangada.chat.PlanLimitsStore
import io.github.jonjonesbr.jangada.chat.LocalMessageEdits
import io.github.jonjonesbr.jangada.chat.SecretScan
import io.github.jonjonesbr.jangada.linux.Fs
import io.github.jonjonesbr.jangada.linux.DataRetention
import io.github.jonjonesbr.jangada.linux.Git
import io.github.jonjonesbr.jangada.linux.HeadlessAgent
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.ProjectFiles
import io.github.jonjonesbr.jangada.linux.ProjectOps
import io.github.jonjonesbr.jangada.linux.Projects
import io.github.jonjonesbr.jangada.linux.Setup
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.linux.Worktrees
import io.github.jonjonesbr.jangada.linux.measure
import io.github.jonjonesbr.jangada.terminal.TerminalThemes
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Implementação de [LanBridge] ligada ao [TerminalService].
 * Leituras de disco (`Workspace.list`, `ChatHistory.list`) rodam na thread do servidor HTTP;
 * acessos a `service.chats` e [AgentChat] são sempre despachados para a thread principal.
 */
class TerminalLanBridge(private val service: TerminalService) : LanBridge {

    private val main = Handler(Looper.getMainLooper())
    /** Slot exclusivo de backup, restauração e exclusão de anexos pela web. */
    private val backupRunning = AtomicBoolean(false)
    private val limitsStore by lazy { PlanLimitsStore(service) }
    private val settings by lazy { AppSettings(service) }
    private val secretStore by lazy { SecretStore(service) }
    private val agentNames: Map<String, String> by lazy {
        AgentCatalog.load(service).associate { it.id to it.name }
    }

    private fun configOptionsFor(chat: AgentChat): List<LanJson.ConfigOptionDto> = when (chat) {
        is AcpChat -> chat.configOptions.map {
            LanJson.ConfigOptionDto(it.id, it.name, it.category, it.current, it.choices)
        }
        is ChatEngine -> listOf(
            LanJson.ConfigOptionDto(
                id = "claude_model",
                name = service.getString(R.string.lan_model_label),
                category = "model",
                current = settings.chatModel,
                choices = listOf(
                    "" to service.getString(R.string.lan_default_label),
                    "opus" to "Opus",
                    "sonnet" to "Sonnet",
                    "haiku" to "Haiku",
                ),
            ),
            LanJson.ConfigOptionDto(
                id = "claude_effort",
                name = service.getString(R.string.lan_effort_label),
                category = "thought_level",
                current = settings.chatEffort,
                choices = listOf(
                    "" to service.getString(R.string.lan_default_label),
                    "low" to service.getString(R.string.effort_low),
                    "medium" to service.getString(R.string.effort_medium),
                    "high" to service.getString(R.string.effort_high),
                    "xhigh" to service.getString(R.string.effort_xhigh),
                    "max" to service.getString(R.string.effort_max),
                ),
            ),
        )
        else -> emptyList()
    }

    /** Um chat já com o estado leve pronto; os itens são serializados fora da main (ver [snapshot]). */
    private class ChatEntry(
        val key: String,
        val agentId: String,
        val json: JSONObject,
        val items: List<ChatItem>,
    )

    override fun snapshot(): JSONObject {
        val (chatEntries, termsArr) = onMain {
            val now = SystemClock.elapsedRealtime()
            val entries = service.chats.map { (key, slot) ->
                // O estado e os itens mutáveis do chat pertencem à thread principal: só a cópia da
                // lista (referências) fica aqui; o JSON de todos os itens é montado no worker da LAN.
                ChatEntry(
                    key,
                    slot.agentId,
                    LanJson.chatToJson(
                        key = key,
                        agentId = slot.agentId,
                        agentName = agentNames[slot.agentId] ?: slot.agentId,
                        folder = slot.folder,
                        chat = slot.chat,
                        includeItems = false,
                        configOptions = configOptionsFor(slot.chat),
                        nowElapsedMs = now,
                    ),
                    slot.chat.items.toList().map { it.readOnlyCopy() },
                )
            }
            val terms = JSONArray()
            for (s in service.sessions) {
                val handle = s.mHandle
                terms.put(
                    JSONObject()
                        .put("handle", handle)
                        .put("title", s.title ?: TerminalService.DEFAULT_TITLE)
                        .put("folder", service.sessionFolder[handle].orEmpty())
                        .put("running", s.isRunning),
                )
            }
            entries to terms
        }
        val chatsArr = JSONArray()
        // Avisos que o painel já recebe na conversa (dentro do orçamento do snapshot) não se repetem.
        val shownNotices = HashSet<String>()
        for (entry in chatEntries) {
            // Visão ao vivo: cada mudança leva só o trecho que cabe no orçamento (ver LanSnapshot).
            val start = LanSnapshot.itemsStart(entry.items)
            val arr = JSONArray()
            for (index in start until entry.items.size) {
                val item = entry.items[index]
                arr.put(LanJson.itemToJson(index, item))
                if (item is ChatItem.Info) shownNotices += noticeId(entry.key, item.text, item.isError)
            }
            entry.json.put("pendingPermissions", entry.items.count { it is ChatItem.Permission && it.chosen == null })
            entry.json.put("items", arr)
            if (start > 0) entry.json.put("itemsFrom", start)
            val limits = limitsStore.load(entry.agentId)
            chatsArr.put(entry.json.put("limits", limits?.let { LanJson.limitsToJson(it) } ?: JSONObject.NULL))
        }
        val noticesArr = JSONArray()
        for (notice in service.chatNotices.recent()) {
            if (noticeId(notice.key, notice.text, notice.isError) in shownNotices) continue
            noticesArr.put(
                JSONObject()
                    .put("at", notice.at)
                    .put("agentId", notice.agentId)
                    .put("agentName", agentNames[notice.agentId] ?: notice.agentId)
                    .put("folder", notice.folder)
                    .put("text", notice.text)
                    .put("isError", notice.isError),
            )
        }
        return JSONObject()
            .put("chats", chatsArr)
            .put("terminals", termsArr)
            .put("notices", noticesArr)
    }

    override fun listProjects(): JSONArray {
        val linux = LinuxEnv(service)
        val arr = JSONArray()
        if (!linux.isReady) return arr
        for (folder in Workspace.list(linux)) {
            arr.put(LanJson.folderToJson(folder))
        }
        return arr
    }

    override fun projectFiles(request: JSONObject): JSONObject {
        val project = request.opt("project") as? String
        if (project == null || !Workspace.isListable(project)) return fileOperationError("bad_request")
        val linux = LinuxEnv(service)
        if (!linux.isReady) return fileOperationError("linux_not_ready")
        return runProjectFileOperation(ProjectFiles(linux.rootfs, project), request) { action ->
            backupBusy()?.let { return@runProjectFileOperation it }
            if (!onMain { service.reserveProjectFiles(project) }) {
                return@runProjectFileOperation fileOperationError("folder_busy")
            }
            try {
                action()
            } finally {
                onMain { service.releaseFolder(project) }
            }
        }
    }

    override fun listAgents(): JSONArray {
        val recipes = AgentCatalog.load(service)
        val installed = AgentPrefs.installedCommands(service)
        val arr = JSONArray()
        for (r in recipes) {
            val supportsChat = r.id == TerminalService.CLAUDE || r.acp != null
            if (!supportsChat) continue
            if (installed != null && r.command !in installed) continue
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("name", r.name)
                    .put("supportsHistory", r.id == TerminalService.CLAUDE),
            )
        }
        return arr
    }

    override fun listHistory(agentId: String, folder: String, query: String?): JSONArray {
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
        val chat = onMain {
            service.chats[TerminalService.chatKey(agentId, folder)]?.chat as? AcpChat
        } ?: return JSONArray()
        if (!chat.running || !chat.supportsHistory) return JSONArray()
        // A callback do session/list chega na thread principal; a resposta HTTP é montada nesta
        // thread, que espera a lista (com limite) para o navegador não receber o histórico pela metade.
        val latch = CountDownLatch(1)
        val result = AtomicReference<List<ChatHistory.Conversation>?>(null)
        onMain {
            chat.listSessions { sessions ->
                result.set(sessions)
                latch.countDown()
            }
        }
        // Interrupção (servidor encerrando) ou agente que não responde: lista vazia, sem derrubar a conexão.
        val done = runCatching { latch.await(10, TimeUnit.SECONDS) }.getOrDefault(false)
        if (!done) return JSONArray()
        val entries = LanJson.sessionsToJson(result.get(), query)
        onMain {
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

    override fun closeChat(key: String): Boolean = onMain {
        val slot = service.chats[key] ?: return@onMain false
        service.closeChat(slot.agentId, slot.folder)
        true
    }

    override fun sleepChat(key: String): Boolean = onMain {
        val chat = service.chats[key]?.chat ?: return@onMain false
        chat.sleep()
    }

    override fun createProject(name: String, gitInit: Boolean): JSONObject {
        backupBusy()?.let { return it }
        val linux = LinuxEnv(service)
        if (!linux.isReady) return JSONObject().put("ok", false).put("error", "linux_not_ready")
        val clean = name.trim()
        if (!Workspace.isValidName(clean)) return JSONObject().put("ok", false).put("error", "invalid_name")
        return when (val res = Projects.create(linux, clean, gitInit)) {
            is Projects.Result.Created -> JSONObject()
                .put("ok", true)
                .put("folder", res.folder)
                .put("gitOutput", res.gitOutput ?: JSONObject.NULL)
            Projects.Result.Exists -> JSONObject().put("ok", false).put("error", "exists")
            Projects.Result.Failed -> JSONObject().put("ok", false).put("error", "failed")
        }
    }

    override fun cloneProject(url: String, folder: String): JSONObject {
        backupBusy()?.let { return it }
        val linux = LinuxEnv(service)
        if (!linux.isReady) return JSONObject().put("ok", false).put("error", "linux_not_ready")
        val cleanUrl = url.trim()
        if (!Projects.isCloneUrl(cleanUrl)) return JSONObject().put("ok", false).put("error", "invalid_url")
        val targetFolder = folder.trim().ifEmpty { deriveFolderName(cleanUrl) }
        if (!Workspace.isValidName(targetFolder)) return JSONObject().put("ok", false).put("error", "invalid_name")
        return onMain {
            val task = service.runClone(agentId = "", url = cleanUrl, folder = targetFolder)
            JSONObject()
                .put("ok", task != null)
                .put("folder", targetFolder)
                .put("error", if (task == null) "clone_busy_or_invalid" else JSONObject.NULL)
        }
    }

    private fun deriveFolderName(url: String): String {
        val raw = url.trimEnd('/').substringAfterLast('/').substringAfterLast(':').removeSuffix(".git")
        val sanitized = raw.replace(Regex("[^A-Za-z0-9._-]"), "-").trimStart('.')
        return sanitized.take(64).ifEmpty { "repo" }
    }

    override fun openChat(agentId: String, folder: String, resume: String?, restart: Boolean): JSONObject {
        backupBusy()?.let { return it }
        val linux = LinuxEnv(service)
        if (!linux.isReady) {
            return JSONObject().put("ok", false).put("error", "linux_not_ready")
        }
        val cleanFolder = Workspace.existing(linux.rootfs, folder)
        val validAgent = AgentCatalog.load(service).any {
            it.id == agentId && (it.id == TerminalService.CLAUDE || it.acp != null)
        }
        if (!validAgent) {
            return JSONObject().put("ok", false).put("error", "invalid_agent")
        }
        val limits = limitsStore.load(agentId)
        val (chat, opts) = onMain {
            if (!service.makeRoomFor(agentId, cleanFolder)) {
                return@onMain null to emptyList()
            }
            val opened = service.openChat(
                agentId = agentId,
                folder = cleanFolder,
                resume = resume,
                restart = restart,
            )
            opened to configOptionsFor(opened)
        }
        if (chat == null) {
            return JSONObject().put("ok", false).put("error", "max_chats_reached")
        }
        val key = TerminalService.chatKey(agentId, cleanFolder)
        val name = agentNames[agentId] ?: agentId
        return JSONObject()
            .put("ok", true)
            .put("key", key)
            .put(
                "chat",
                LanJson.chatToJson(
                    key = key,
                    agentId = agentId,
                    agentName = name,
                    folder = cleanFolder,
                    chat = chat,
                    includeItems = true,
                    configOptions = opts,
                    limits = limits,
                    nowElapsedMs = SystemClock.elapsedRealtime(),
                ),
            )
    }

    override fun uploadAttachment(name: String, mimeType: String, bytes: ByteArray): JSONObject {
        val linux = LinuxEnv(service)
        if (!linux.isReady) {
            return JSONObject().put("ok", false).put("error", "linux_not_ready")
        }
        return runCatching {
            val att = Attachments.prepareBytes(linux, name, mimeType, bytes)
            JSONObject()
                .put("ok", true)
                .put("name", att.name)
                .put("guestPath", att.guestPath)
                .put("mimeType", att.mimeType)
                .put("isImage", att.imageBase64 != null)
        }.getOrElse {
            JSONObject().put("ok", false).put("error", it.message ?: "upload_failed")
        }
    }

    override fun listAttachments(): JSONArray {
        val files = JSONArray()
        val linux = LinuxEnv(service)
        if (!linux.isReady) return files
        val protected = ChatDrafts(service).pendingAttachmentPaths()
        DataRetention.listAttachments(linux.rootfs).forEach { file ->
            val entry = StoredAttachment(file.name, file.bytes, file.modifiedAt)
            files.put(JSONObject()
                .put("name", file.name)
                .put("bytes", file.bytes)
                .put("modifiedAt", file.modifiedAt)
                .put("protected", file.guestPath in protected)
                .put("previewType", entry.previewType))
        }
        return files
    }

    override fun openAttachment(file: StoredAttachment): InputStream? {
        val linux = LinuxEnv(service)
        if (!linux.isReady) return null
        return try {
            DataRetention.openAttachment(linux.rootfs, DataRetention.AttachmentFile(file.name, file.bytes, file.modifiedAt))
        } catch (_: IOException) {
            null
        }
    }

    override fun deleteAttachments(files: List<StoredAttachment>): Long? {
        val entries = files.map { DataRetention.AttachmentFile(it.name, it.bytes, it.modifiedAt) }
        val result = AtomicReference<Long>()
        val done = CountDownLatch(1)
        val started = onMain {
            // Usa o mesmo slot para impedir um backup simultâneo à exclusão.
            if (!beginBackup()) return@onMain false
            var scheduled = false
            try {
                scheduled = service.deleteAttachments(entries, fromLan = true) { count ->
                    endBackup()
                    result.set(count)
                    done.countDown()
                }
                scheduled
            } finally {
                if (!scheduled) endBackup()
            }
        }
        return if (started && done.await(15, TimeUnit.SECONDS)) result.get() else null
    }

    override fun sendMessage(key: String, text: String, attachments: List<JSONObject>): Boolean {
        val restored = if (attachments.isNotEmpty()) {
            val linux = LinuxEnv(service)
            attachments.mapNotNull { obj ->
                val name = obj.optString("name", "")
                val guestPath = obj.optString("guestPath", "")
                val mime = obj.optString("mimeType", "application/octet-stream")
                if (name.isEmpty() || guestPath.isEmpty()) null
                else Attachments.restore(linux, name, guestPath, mime)
            }
        } else {
            emptyList()
        }
        return onMain {
            val slot = service.chats[key] ?: return@onMain false
            if (restored.size != attachments.size || (text.isBlank() && restored.isEmpty())) return@onMain false
            val chat = slot.chat
            chat.sendMessage(text, restored)
            true
        }
    }

    override fun stopChat(key: String): Boolean = onMain {
        val chat = service.chats[key]?.chat ?: return@onMain false
        chat.interrupt()
        true
    }

    override fun answerPermission(
        key: String,
        requestId: String,
        optionId: String?,
        answers: Map<String, String>?,
    ): Boolean = onMain {
        val chat = service.chats[key]?.chat ?: return@onMain false
        val item = chat.items.firstOrNull {
            it is ChatItem.Permission && it.chosen == null && it.requestId.toString() == requestId
        } as? ChatItem.Permission ?: return@onMain false

        if (answers != null && chat is ChatEngine) {
            chat.answerQuestions(item, answers)
            return@onMain true
        }
        val option = item.options.firstOrNull { it.id == optionId } ?: return@onMain false
        chat.answer(item, option)
        true
    }

    override fun setMode(key: String, modeId: String): Boolean = onMain {
        val chat = service.chats[key]?.chat ?: return@onMain false
        if (chat.modeChoices.none { it.first == modeId }) return@onMain false
        chat.setMode(modeId)
        true
    }

    override fun setAutoApprove(key: String, enabled: Boolean): Boolean = onMain {
        val chat = service.chats[key]?.chat ?: return@onMain false
        chat.setAutoApprove(enabled)
        true
    }

    override fun setOption(key: String, optionId: String, value: String): JSONObject = onMain {
        val slot = service.chats[key] ?: return@onMain JSONObject().put("ok", false).put("error", "not_found")
        when (val chat = slot.chat) {
            is AcpChat -> {
                val opt = chat.configOptions.firstOrNull { it.id == optionId }
                    ?: return@onMain JSONObject().put("ok", false).put("error", "option_not_found")
                if (opt.choices.none { it.first == value }) {
                    return@onMain JSONObject().put("ok", false).put("error", "invalid_value")
                }
                chat.setOption(opt, value)
                JSONObject().put("ok", true)
            }
            is ChatEngine -> {
                when (optionId) {
                    "claude_model" -> settings.chatModel = value
                    "claude_effort" -> settings.chatEffort = value
                    else -> return@onMain JSONObject().put("ok", false).put("error", "option_not_found")
                }
                if (!chat.busy) {
                    service.openChat(slot.agentId, slot.folder, resume = chat.sessionId, restart = true)
                }
                JSONObject().put("ok", true).put("restarted", !chat.busy)
            }
            else -> JSONObject().put("ok", false).put("error", "unsupported")
        }
    }

    override fun stopBackground(key: String, taskId: String): Boolean = onMain {
        val chat = service.chats[key]?.chat ?: return@onMain false
        chat.stopBackground(taskId)
        true
    }

    override fun continueChat(key: String): Boolean = onMain {
        val chat = service.chats[key]?.chat ?: return@onMain false
        chat.continueStuck()
        if (chat.interrupted) {
            chat.sendMessage("Continue")
        }
        true
    }

    override fun listCatalog(): JSONObject {
        val recipes = AgentCatalog.load(service)
        val installed = AgentPrefs.installedCommands(service)
        val versions = AgentPrefs.installedVersions(service)
        LatestVersionCache.refresh(recipes.filter { it.command in installed.orEmpty() })
        return onMain {
            val arr = JSONArray()
            for (r in recipes) {
                val task = service.tasks[r.id]
                val queued = service.queued(r.id) != null
                val limits = limitsStore.load(r.id)
                val isInstalled = when {
                    task?.state == TerminalService.AgentTask.State.OK -> !task.uninstalling
                    else -> installed != null && r.command in installed
                }
                val showLine = task != null &&
                    (task.state == TerminalService.AgentTask.State.RUNNING ||
                        (task.state == TerminalService.AgentTask.State.FAILED && !task.cancelled))
                val cleanLine = if (showLine) {
                    task!!.lastLine.trim().takeIf { it.isNotEmpty() && !it.equals("logout", ignoreCase = true) }
                } else {
                    null
                }
                val taskAction = when {
                    task == null -> null
                    task.uninstalling -> "uninstall"
                    task.updating -> "update"
                    else -> "install"
                }
                val version = versions[r.command]
                val latest = if (r.npm != null) LatestVersionCache.versions[r.id] else null
                val updateVersion = latest?.takeIf {
                    isInstalled && version != null && Versions.isNewer(it, version)
                }
                arr.put(
                    JSONObject()
                        .put("id", r.id)
                        .put("name", r.name)
                        .put("description", r.description())
                        .put("installedVersion", version ?: JSONObject.NULL)
                        .put("updateVersion", updateVersion ?: JSONObject.NULL)
                        .put("command", r.command)
                        .put("installed", isInstalled)
                        .put("supportsChat", r.id == TerminalService.CLAUDE || r.acp != null)
                        .put("queued", queued)
                        .put("taskState", task?.state?.name ?: JSONObject.NULL)
                        .put("taskAction", taskAction ?: JSONObject.NULL)
                        .put("taskLine", cleanLine ?: JSONObject.NULL)
                        .put("limits", limits?.let { LanJson.limitsToJson(it) } ?: JSONObject.NULL),
                )
            }
            JSONObject().put("agents", arr).put("checkingVersions", LatestVersionCache.checking)
        }
    }

    override fun runAgentTask(agentId: String, action: String): JSONObject {
        backupBusy()?.let { return it }
        return onMain {
            val recipe = AgentCatalog.load(service).firstOrNull { it.id == agentId }
                ?: return@onMain JSONObject().put("ok", false).put("error", "invalid_agent")
            if (action == "cancel") {
                service.cancelTask(agentId)
                return@onMain JSONObject().put("ok", true)
            }
            service.runAgentTask(recipe, updating = action == "update", uninstalling = action == "uninstall")
            JSONObject().put("ok", true)
        }
    }

    override fun backupReady(): Boolean =
        LinuxEnv(service).isReady && !backupRunning.get()

    /** Toma a posse do slot de backup (CAS). Quem consegue deve chamar [endBackup] no fim. */
    override fun beginBackup(): Boolean = tryBeginBackup(backupRunning)

    override fun endBackup() {
        backupRunning.set(false)
    }

    /** JSON de recusa para as mudanças de estado durante backup ou restauração. */
    private fun backupBusy(): JSONObject? = backupBusyError(backupRunning)

    override fun exportBackup(out: OutputStream, everything: Boolean) {
        // A posse do slot já foi tomada por beginBackup (LanServer).
        Backup.writeArchive(service, out, everything)
    }

    override fun restoreBackup(input: InputStream, length: Int): JSONObject {
        var cleanupFinished = false
        var resetToken = 0L
        var staged: File? = null
        try {
            // Copia e confere o .tar.gz antes de fechar qualquer coisa: upload truncado ou arquivo
            // trocado falha aqui, sem encerrar chats, terminais e instalações do usuário.
            val archive = stageRestore(input, length)
            staged = archive
            archive.inputStream().use { Backup.validate(service, it) }
            // Como na tela do Android: fecha chats, terminais e instalações antes de extrair.
            // O servidor LAN segue no ar para a resposta chegar ao navegador.
            val closed = CountDownLatch(1)
            main.post {
                service.closeEverything(keepLanServer = true) { token ->
                    resetToken = token
                    closed.countDown()
                }
            }
            // Pior caso interno: ~5 s por chat/worker + 60 s do cacheCleaner e 60 s do legacyCleanup.
            if (!closed.await(150, TimeUnit.SECONDS)) {
                return JSONObject().put("ok", false).put("error", service.getString(R.string.lan_error_close_timeout))
            }
            cleanupFinished = true
            archive.inputStream().use { Backup.readArchive(service, it) }
            return JSONObject().put("ok", true)
        } catch (e: Exception) {
            return JSONObject().put("ok", false).put("error", e.message ?: e.javaClass.simpleName)
        } finally {
            staged?.delete()
            if (cleanupFinished) service.resumeCallServerAfterReset(resetToken)
        }
    }

    /**
     * Guarda o upload em `/tmp` do Debian e confere que é um .tar.gz completo com `tar -tzf`.
     * Devolve o arquivo no disco do Android (visível como `/tmp/<nome>` dentro do proot); quem
     * chamou apaga no fim.
     */
    private fun stageRestore(input: InputStream, length: Int): File {
        if (length <= 0) throw IOException(service.getString(R.string.backup_error_invalid))
        val linux = LinuxEnv(service)
        val tmp = File(linux.rootfs, "tmp").apply { mkdirs() }
        if (length.toLong() + RESTORE_HEADROOM_BYTES > tmp.usableSpace) {
            throw IOException(service.getString(R.string.backup_error_space))
        }
        val host = File(tmp, "jangada-restore-${UUID.randomUUID().toString().take(8)}.tar.gz")
        try {
            host.outputStream().use { input.copyTo(it, 64 * 1024) }
            val errors = StringBuilder()
            val code = linux.run("tar -tzf '/tmp/${host.name}' >/dev/null") { line ->
                if (errors.isEmpty()) errors.append(line)
            }
            if (code != 0) {
                val why = errors.lines().firstOrNull { it.isNotBlank() }
                throw IOException(why ?: service.getString(R.string.backup_error_invalid))
            }
            return host
        } catch (e: Exception) {
            host.delete()
            throw e
        }
    }

    override fun repairLinux(): JSONObject = runCatching {
        if (backupRunning.get()) {
            return@runCatching JSONObject().put("ok", false).put("error", "backup_busy")
        }
        onMain {
            LinuxEnv(service).clearBaseMarker()
            Setup.reset()
            // targetSdk 28 de propósito: o serviço pode abrir a tela de preparação.
            service.startActivity(Intent(service, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            JSONObject().put("ok", true)
        }
    }.getOrElse { JSONObject().put("ok", false).put("error", it.message ?: it.javaClass.simpleName) }

    override fun reinstallLinux(): JSONObject {
        if (!backupReady() || !beginBackup()) {
            return JSONObject().put("ok", false).put("error", "backup_busy")
        }
        // A resposta HTTP sai antes; 800 ms dão tempo de ela chegar ao navegador antes do teardown.
        main.postDelayed({
            // O apagar é longo: segura o serviço em primeiro plano até a preparação abrir.
            service.holdForeground()
            service.closeEverything { resetToken ->
                thread(name = "linux-erase") {
                    try {
                        val linux = LinuxEnv(service)
                        linux.clearMarkers()
                        runCatching { Fs.deleteTree(linux.linuxDir.toPath()) }
                    } finally {
                        main.post {
                            Setup.reset()
                            service.resumeCallServerAfterReset(resetToken)
                            runCatching {
                                service.startActivity(
                                    Intent(service, SetupActivity::class.java)
                                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                            runCatching { service.releaseForeground() }
                            endBackup()
                        }
                    }
                }
            }
        }, 800)
        return JSONObject().put("ok", true)
    }

    private fun gitCwd(folder: String): Pair<LinuxEnv, String>? {
        val linux = LinuxEnv(service)
        if (!linux.isReady) return null
        val clean = Workspace.existing(linux.rootfs, folder)
        return linux to Workspace.path(clean)
    }

    /**
     * Caminho relativo de um arquivo do projeto, ou null se ele puder sair da pasta: absoluto,
     * com ".."/"." ou com qualquer trecho que seja link simbólico. O diff não pode ler
     * `/root/.claude.json` nem seguir um link do repositório para fora dele.
     */
    private fun safeDiffPath(linux: LinuxEnv, cwd: String, path: String): String? {
        if (path.length > 4096 || path.startsWith("/") || '\u0000' in path) return null
        val parts = path.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        var host = Workspace.hostPath(linux.rootfs, cwd)
        for ((index, part) in parts.withIndex()) {
            host = File(host, part)
            if (Files.isSymbolicLink(host.toPath())) return null
            if (index < parts.lastIndex && !Fs.isDir(host.toPath())) return null
        }
        return path
    }

    override fun gitStatus(folder: String): JSONObject {
        val (linux, cwd) = gitCwd(folder) ?: return JSONObject()
            .put("ok", false)
            .put("error", "linux_not_ready")
        val inside = Git.run(linux, cwd, "rev-parse", "--is-inside-work-tree")
        if (inside.code != 0) {
            return JSONObject()
                .put("ok", true)
                .put("isRepo", false)
                .put("branch", JSONObject.NULL)
                .put("changes", JSONArray())
        }
        val branch = Git.branchName(Git.run(linux, cwd, "symbolic-ref", "-q", "--short", "HEAD"))
        val statusRes = Git.status(linux, cwd)
        val parsed = Git.parseStatus(statusRes.output)
        val list = if (statusRes.cut && parsed.isNotEmpty()) parsed.dropLast(1) else parsed
        val arr = JSONArray()
        for (c in list) {
            arr.put(
                JSONObject()
                    .put("path", c.path)
                    .put("code", c.code)
                    .put("from", c.from ?: JSONObject.NULL)
                    .put("isUntrackedDir", c.isUntrackedDir),
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("isRepo", true)
            .put("branch", branch ?: JSONObject.NULL)
            .put("changes", arr)
            .put("cut", statusRes.cut)
    }

    override fun gitDiff(folder: String, path: String?): JSONObject {
        val (linux, cwd) = gitCwd(folder) ?: return JSONObject()
            .put("ok", false)
            .put("error", "linux_not_ready")
        val safePath = if (path.isNullOrBlank()) null else safeDiffPath(linux, cwd, path)
        if (!path.isNullOrBlank() && safePath == null) {
            return JSONObject().put("ok", false).put("error", "invalid_path")
        }
        val res = if (safePath == null) {
            val head = Git.run(linux, cwd, "diff", "HEAD")
            if (head.code == 0) head else Git.run(linux, cwd, "diff")
        } else {
            val head = Git.run(linux, cwd, "diff", "HEAD", "--", safePath)
            if (head.code == 0 && head.output.isNotBlank()) {
                head
            } else {
                val cached = Git.run(linux, cwd, "diff", "--cached", "--", safePath)
                if (cached.code == 0 && cached.output.isNotBlank()) {
                    cached
                } else {
                    Git.run(linux, cwd, "diff", "--no-index", "--", "/dev/null", safePath)
                }
            }
        }
        return JSONObject()
            .put("ok", true)
            .put("diff", res.shown)
            .put("cut", res.cut)
    }

    override fun gitCommit(folder: String, message: String): JSONObject {
        val (linux, cwd) = gitCwd(folder) ?: return JSONObject()
            .put("ok", false)
            .put("output", service.getString(R.string.lan_error_linux_not_ready))
            .put("identityMissing", false)
        val addRes = Git.run(linux, cwd, "add", "-A")
        if (addRes.code != 0) {
            return JSONObject()
                .put("ok", false)
                .put("output", addRes.shown)
                .put("identityMissing", false)
        }
        val commitRes = Git.run(linux, cwd, "commit", "-m", message.trim())
        return JSONObject()
            .put("ok", commitRes.code == 0)
            .put("output", commitRes.shown)
            .put("identityMissing", Git.identityMissing(commitRes.output))
    }

    override fun gitSync(folder: String, action: String): JSONObject {
        val (linux, cwd) = gitCwd(folder) ?: return JSONObject()
            .put("ok", false)
            .put("output", service.getString(R.string.lan_error_linux_not_ready))
        val res = Git.run(linux, cwd, *Projects.SAFE_NETWORK, action)
        return JSONObject()
            .put("ok", res.code == 0)
            .put("output", res.shown)
    }

    override fun createTerminal(folder: String): JSONObject {
        backupBusy()?.let { return it }
        val linux = LinuxEnv(service)
        val clean = if (linux.isReady) Workspace.existing(linux.rootfs, folder) else ""
        return onMain {
            val s = service.createSession(folder = clean)
            if (s.emulator == null) {
                s.initializeEmulator(100, 32, 0, 0)
            }
            JSONObject()
                .put("ok", true)
                .put("handle", s.mHandle)
                .put("title", s.title ?: TerminalService.DEFAULT_TITLE)
                .put("folder", clean)
                .put("running", s.isRunning)
        }
    }

    override fun closeTerminal(handle: String): Boolean = onMain {
        if (service.session(handle) == null) return@onMain false
        service.closeSession(handle)
        true
    }

    override fun terminalScreen(handle: String): JSONObject? {
        // A tela é capturada na main (inclusive criá-la, se preciso); o texto é montado fora dela.
        // O TerminalBuffer é sincronizado nas escritas do emulador e nesta leitura.
        val (title, folder, running, screen) = onMain {
            val s = service.session(handle) ?: return@onMain null
            if (s.emulator == null) {
                s.initializeEmulator(100, 32, 0, 0)
            }
            Quad(
                s.title ?: TerminalService.DEFAULT_TITLE,
                service.sessionFolder[handle].orEmpty(),
                s.isRunning,
                s.emulator?.screen,
            )
        } ?: return null
        val raw = screen?.transcriptTail(300).orEmpty()
        return JSONObject()
            .put("handle", handle)
            .put("title", title)
            .put("folder", folder)
            .put("running", running)
            .put("text", raw)
    }

    private data class Quad(
        val title: String,
        val folder: String,
        val running: Boolean,
        val screen: com.termux.terminal.TerminalBuffer?,
    )

    override fun terminalInput(handle: String, data: String): Boolean = onMain {
        val s = service.session(handle) ?: return@onMain false
        if (!s.isRunning) return@onMain false
        val bytes = data.toByteArray(Charsets.UTF_8)
        s.write(bytes, 0, bytes.size)
        true
    }

    override fun terminalResize(handle: String, cols: Int, rows: Int): Boolean = onMain {
        val s = service.session(handle) ?: return@onMain false
        s.updateSize(cols, rows, 0, 0)
        true
    }

    override fun subscribeTerminal(onText: (String) -> Unit): () -> Unit {
        val listener: (String) -> Unit = { handle -> onText(handle) }
        onMain { service.addTerminalTextListener(listener) }
        return { main.post { service.removeTerminalTextListener(listener) } }
    }

    private fun totalMemBytes(): Long = runCatching {
        val info = ActivityManager.MemoryInfo()
        service.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        info.totalMem
    }.getOrDefault(0L)

    override fun getSettings(): JSONObject {
        val acpArr = JSONArray()
        for ((agent, list) in settings.acpDefaults()) {
            acpArr.put(
                JSONObject()
                    .put("agentId", agent)
                    .put("agentName", agentNames[agent] ?: agent)
                    .put("summary", list.joinToString(" · ") { it.third }),
            )
        }
        // Opções de "Dormir após inatividade" vêm do app para a web não divergir da lista do Android.
        val sleepArr = JSONArray()
        for (minutes in AppSettings.SLEEP_AFTER_MINUTES) sleepArr.put(minutes)
        // Papéis fixos dos agentes chamados, na ordem de HeadlessAgent.AGENTS e só com receitas existentes.
        val callRolesArr = JSONArray()
        for (id in HeadlessAgent.AGENTS) {
            if (id !in agentNames) continue
            callRolesArr.put(
                JSONObject()
                    .put("agentId", id)
                    .put("agentName", agentNames[id] ?: id)
                    .put("role", settings.callRole(id)),
            )
        }
        return JSONObject()
            .put("simpleMode", settings.simpleMode)
            .put("enterSends", settings.enterSends)
            .put("askPermissions", settings.askPermissions)
            .put("rememberApproveAll", settings.rememberApproveAll)
            .put("chatModel", settings.chatModel)
            .put("chatEffort", settings.chatEffort)
            .put("chatView", settings.chatView)
            .put("autoCompact", settings.autoCompact)
            .put("codeMode", settings.codeMode)
            .put("maxAgents", settings.maxAgents)
            .put("autoAgents", AgentLimit.auto(totalMemBytes()))
            .put("maxAgentsLimit", AgentLimit.MAX)
            .put("sleepAfterMinutes", settings.sleepAfterMinutes)
            .put("sleepAfterOptions", sleepArr)
            .put("chatStallSeconds", settings.chatStallSeconds)
            .put("chatTextScale", settings.chatTextScale.toDouble())
            .put("conciseness", settings.conciseness)
            .put("openCodeEconomy", settings.openCodeEconomy)
            .put("agyEconomy", settings.agyEconomy)
            .put("agentCalls", settings.agentCalls)
            .put("callRoles", callRolesArr)
            .put("keepCpuAwake", settings.keepCpuAwake)
            .put("keepScreenOn", settings.keepScreenOn)
            .put("showExtraKeys", settings.showExtraKeys)
            .put("hapticOnFinish", settings.hapticOnFinish)
            .put("agentMemoryTips", settings.agentMemoryTips)
            .put("autoClean", settings.autoClean)
            .put("retentionDaysOptions", JSONArray(AppSettings.RETENTION_DAYS))
            .put("attachmentRetentionDays", settings.attachmentRetentionDays)
            .put("claudeRetentionDays", settings.claudeRetentionDays)
            .put("appTheme", settings.appTheme)
            .put("terminalTheme", settings.terminalTheme)
            .put("acpDefaults", acpArr)
            .put("secretNames", JSONArray(secretStore.names()))
    }

    override fun updateSettings(patch: JSONObject): JSONObject {
        if (patch.has("simpleMode")) settings.simpleMode = patch.optBoolean("simpleMode", settings.simpleMode)
        if (patch.has("enterSends")) settings.enterSends = patch.optBoolean("enterSends", settings.enterSends)
        if (patch.has("askPermissions")) settings.askPermissions = patch.optBoolean("askPermissions", settings.askPermissions)
        if (patch.has("rememberApproveAll")) settings.rememberApproveAll = patch.optBoolean("rememberApproveAll", settings.rememberApproveAll)
        if (patch.has("chatModel")) settings.chatModel = patch.optString("chatModel", "")
        if (patch.has("chatEffort")) settings.chatEffort = patch.optString("chatEffort", "")
        if (patch.has("chatView")) settings.chatView = patch.optString("chatView", settings.chatView)
        if (patch.has("autoCompact")) settings.autoCompact = AutoCompact.normalizeGeneral(patch.optString("autoCompact", AutoCompact.DEFAULT))
        if (patch.has("codeMode")) settings.codeMode = CodeMode.normalizeGeneral(patch.optString("codeMode", CodeMode.OFF))
        if (patch.has("maxAgents")) {
            val v = patch.optInt("maxAgents", 0)
            settings.maxAgents = if (v in 1..AgentLimit.MAX) v else 0
        }
        if (patch.has("sleepAfterMinutes")) {
            val v = patch.optInt("sleepAfterMinutes", 30)
            if (v in AppSettings.SLEEP_AFTER_MINUTES) settings.sleepAfterMinutes = v
        }
        if (patch.has("chatStallSeconds")) {
            settings.chatStallSeconds = patch.optInt("chatStallSeconds", 120).coerceIn(30, 900)
        }
        if (patch.has("chatTextScale")) {
            val v = patch.optDouble("chatTextScale", 1.0).toFloat()
            if (v in AppSettings.CHAT_TEXT_SCALES) settings.chatTextScale = v
        }
        if (patch.has("conciseness")) {
            settings.conciseness = Conciseness.normalizeGeneral(patch.optString("conciseness", Conciseness.NORMAL))
            refreshAgentIntegration()
        }
        if (patch.has("openCodeEconomy")) {
            settings.openCodeEconomy =
                OpenCodeEconomy.normalizeGeneral(patch.optString("openCodeEconomy", OpenCodeEconomy.OFF))
        }
        if (patch.has("agyEconomy")) {
            settings.agyEconomy = AgyEconomy.normalizeGeneral(patch.optString("agyEconomy", AgyEconomy.OFF))
            refreshAgentIntegration()
        }
        if (patch.has("agentCalls")) {
            settings.agentCalls = patch.optBoolean("agentCalls", settings.agentCalls)
            refreshAgentIntegration()
        }
        if (patch.has("callRoles")) {
            val roles = patch.optJSONObject("callRoles")
            if (roles != null) {
                for (agentId in roles.keys()) settings.setCallRole(agentId, roles.optString(agentId, ""))
            }
        }
        if (patch.has("keepCpuAwake")) settings.keepCpuAwake = patch.optBoolean("keepCpuAwake", settings.keepCpuAwake)
        if (patch.has("keepScreenOn")) settings.keepScreenOn = patch.optBoolean("keepScreenOn", settings.keepScreenOn)
        if (patch.has("showExtraKeys")) settings.showExtraKeys = patch.optBoolean("showExtraKeys", settings.showExtraKeys)
        if (patch.has("hapticOnFinish")) settings.hapticOnFinish = patch.optBoolean("hapticOnFinish", settings.hapticOnFinish)
        if (patch.has("agentMemoryTips")) settings.agentMemoryTips = patch.optBoolean("agentMemoryTips", settings.agentMemoryTips)
        if (patch.has("autoClean")) settings.autoClean = patch.optBoolean("autoClean", settings.autoClean)
        var retentionTightened = false
        val attachmentDays = patch.optInt("attachmentRetentionDays", -1)
        if (attachmentDays in AppSettings.RETENTION_DAYS) {
            if (attachmentDays > 0 && attachmentDays != settings.attachmentRetentionDays) retentionTightened = true
            settings.attachmentRetentionDays = attachmentDays
        }
        val claudeDays = patch.optInt("claudeRetentionDays", -1)
        if (claudeDays in AppSettings.RETENTION_DAYS) {
            if (claudeDays > 0 && claudeDays != settings.claudeRetentionDays) retentionTightened = true
            settings.claudeRetentionDays = claudeDays
        }
        if (retentionTightened) onMain { service.triggerDataExpiration() }
        if (patch.has("appTheme")) settings.appTheme = patch.optString("appTheme", AppSettings.THEME_SYSTEM)
        if (patch.has("terminalTheme")) {
            val theme = patch.optString("terminalTheme", TerminalThemes.DEFAULT)
            settings.terminalTheme = theme
            onMain { TerminalThemes.apply(theme) }
        }
        return getSettings().put("ok", true)
    }

    /**
     * Refaz a integração do Linux em segundo plano: a concisão, a economia do agy e as chamadas
     * entre agentes entram no bloco de instruções, como na SettingsActivity.
     */
    private fun refreshAgentIntegration() {
        thread(name = "lan-agent-settings") { runCatching { LinuxEnv(service).refreshIntegration() } }
    }

    override fun clearAcpDefaults(agentId: String): Boolean {
        settings.clearAcpDefaults(agentId)
        return true
    }

    override fun putSecret(name: String, value: String): JSONObject {
        val clean = name.trim().uppercase()
        if (!SecretStore.VALID_NAME.matches(clean) || SecretStore.isReserved(clean)) {
            return JSONObject().put("ok", false).put("error", "invalid_name")
        }
        return runCatching {
            secretStore.put(clean, value)
            JSONObject().put("ok", true).put("name", clean)
        }.getOrElse {
            JSONObject().put("ok", false).put("error", "keystore_error")
        }
    }

    override fun deleteSecret(name: String): Boolean {
        secretStore.remove(name.trim())
        return true
    }

    override fun systemInfo(): JSONObject {
        val linux = LinuxEnv(service)
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { service.getSystemService(ActivityManager::class.java).getMemoryInfo(memInfo) }
        val overview = MemoryReport.Overview(memInfo.totalMem, memInfo.availMem, memInfo.threshold, 0L)
        val stat = runCatching { StatFs(linux.rootfs.path) }.getOrNull()
        val appVersion = runCatching {
            service.packageManager.getPackageInfo(service.packageName, 0).versionName
        }.getOrNull() ?: "?"

        return JSONObject()
            .put("linuxReady", linux.isReady)
            .put("hasStorageAccess", linux.hasStorageAccess)
            .put("appVersion", appVersion)
            .put("cleaningCaches", service.cleaningCaches())
            .put(
                "memory",
                JSONObject()
                    .put("totalBytes", overview.totalBytes)
                    .put("availBytes", overview.availBytes)
                    .put("thresholdBytes", overview.thresholdBytes)
                    .put("agentsBytes", overview.agentsBytes)
                    .put("otherBytes", overview.otherBytes)
                    .put("usableBytes", overview.usableBytes),
            )
            .put(
                "disk",
                stat?.let {
                    JSONObject()
                        .put("totalBytes", it.totalBytes)
                        .put("freeBytes", it.availableBytes)
                } ?: JSONObject.NULL,
            )
            .put("projects", listProjects())
    }

    private var storageCache: Pair<Long, JSONObject>? = null

    @Synchronized
    override fun systemStorage(): JSONObject {
        val linux = LinuxEnv(service)
        if (!linux.isReady) return JSONObject().put("ok", false).put("error", "linux_not_ready")
        // A varredura do rootfs é cara: chamadas seguidas (e simultâneas, pelo @Synchronized) reaproveitam o resultado.
        storageCache?.let { (at, json) ->
            if (android.os.SystemClock.elapsedRealtime() - at < STORAGE_CACHE_MS) return JSONObject(json.toString())
        }
        val b = measure(linux.rootfs) { false }
            ?: return JSONObject().put("ok", false).put("error", "measure_failed")
        val topArr = JSONArray()
        for ((dir, bytes) in b.topDirs) {
            topArr.put(JSONObject().put("path", dir).put("bytes", bytes))
        }
        return JSONObject()
            .put("ok", true)
            .put("linuxBytes", b.linuxBytes)
            .put("projectsBytes", b.projectsBytes)
            .put("conversationsBytes", b.conversationsBytes)
            .put("cachesBytes", b.cachesBytes)
            .put("systemBytes", b.systemBytes)
            .put("topDirs", topArr)
            .also { storageCache = android.os.SystemClock.elapsedRealtime() to JSONObject(it.toString()) }
    }

    override fun cleanCaches(): JSONObject {
        val latch = CountDownLatch(1)
        var freedKb = 0L
        val started = onMain {
            service.cleanCaches { kb ->
                freedKb = kb
                latch.countDown()
            }
        }
        if (!started) return JSONObject().put("ok", false).put("error", "busy")
        if (!latch.await(90, TimeUnit.SECONDS)) {
            return JSONObject().put("ok", false).put("error", "timeout")
        }
        storageCache = null
        return JSONObject().put("ok", true).put("freedKb", freedKb)
    }

    override fun renameProject(oldName: String, newName: String): JSONObject {
        backupBusy()?.let { return it }
        val linux = LinuxEnv(service)
        if (!linux.isReady) return JSONObject().put("ok", false).put("error", "linux_not_ready")
        val oldClean = oldName.trim()
        val newClean = newName.trim()
        validateRenameProject(oldClean, newClean, Workspace.list(linux))?.let { return it }
        val closed = CountDownLatch(1)
        val accepted = onMain { service.closeFolder(oldClean) { closed.countDown() } }
        if (!accepted) return JSONObject().put("ok", false).put("error", "folder_busy")
        return try {
            closed.await(6, TimeUnit.SECONDS)
            validateRenameProject(oldClean, newClean, Workspace.list(linux))?.let { return it }
            val res = Projects.rename(linux, oldClean, newClean)
            if (res == Projects.Renamed.OK || res == Projects.Renamed.HISTORY_KEPT) {
                settings.moveFolder(oldClean, newClean)
            }
            JSONObject()
                .put("ok", res == Projects.Renamed.OK || res == Projects.Renamed.HISTORY_KEPT)
                .put("status", res.name)
        } finally {
            onMain { service.releaseFolder(oldClean) }
        }
    }

    override fun deleteProject(name: String): JSONObject {
        backupBusy()?.let { return it }
        val linux = LinuxEnv(service)
        if (!linux.isReady) return JSONObject().put("ok", false).put("error", "linux_not_ready")
        val clean = name.trim()
        validateDeleteProject(clean, Workspace.list(linux))?.let { return it }
        val closed = CountDownLatch(1)
        val accepted = onMain { service.closeFolder(clean) { closed.countDown() } }
        if (!accepted) return JSONObject().put("ok", false).put("error", "folder_busy")
        return try {
            closed.await(6, TimeUnit.SECONDS)
            val freshListing = Workspace.list(linux)
            validateDeleteProject(clean, freshListing)?.let { return it }
            val folder = freshListing.first { it.name == clean }
            val res = Projects.delete(linux, folder)
            if (res is Projects.Deleted.Ok) {
                settings.forgetFolder(clean)
            }
            JSONObject()
                .put("ok", res is Projects.Deleted.Ok)
                .put("output", (res as? Projects.Deleted.Failed)?.output ?: JSONObject.NULL)
        } finally {
            onMain { service.releaseFolder(clean) }
        }
    }

    override fun exportChat(key: String): Pair<String, String>? {
        // A cópia dos itens sai da main; montar o Markdown de uma conversa longa não trava a interface.
        val (fileName, title, items, agentName, you) = onMain {
            val slot = service.chats[key] ?: return@onMain null
            val name = agentNames[slot.agentId] ?: slot.agentId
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

    override fun deleteHistory(agentId: String, folder: String, conversationId: String): Boolean {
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
        val started = onMain {
            val chat = service.chat(agentId, folder)
            val current = chat?.sessionId == conversationId
            if (current && chat != null && (chat.busy || chat.background.isNotEmpty())) return@onMain false
            if (folder in service.sessionFolder.values) return@onMain false
            if (claudeDir == null && (chat !is AcpChat || !chat.running || !chat.canDeleteSession(conversationId))) return@onMain false
            if (!service.reserveProjectFiles(folder)) return@onMain false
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
            onMain { service.releaseFolder(folder) }
        }
    }

    override fun exportHistory(agentId: String, folder: String, id: String, title: String): Pair<String, String>? {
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
        val acp = onMain { AcpChat(linux, command, appVersion, cwd = Workspace.path(folder), agentId = recipe.id) }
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
        onMain {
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
            onMain { acp.stop(null) }
            return null
        }
        return result.get()?.takeIf { it.isNotEmpty() }
    }

    override fun createWorktree(repo: String, name: String): JSONObject {
        backupBusy()?.let { return it }
        val linux = LinuxEnv(service)
        if (!linux.isReady) return JSONObject().put("ok", false).put("error", "linux_not_ready")
        val cleanRepo = repo.trim()
        val cleanName = name.trim()
        if (Workspace.worktreeFolder(cleanRepo, cleanName) == null) {
            return JSONObject().put("ok", false).put("error", "invalid_name")
        }
        return when (val res = Worktrees.create(linux, cleanRepo, cleanName)) {
            is Worktrees.Result.Created -> JSONObject().put("ok", true).put("folder", res.folder)
            is Worktrees.Result.Failed -> JSONObject().put("ok", false).put("output", res.output)
        }
    }

    override fun copyProject(source: String, target: String): JSONObject {
        backupBusy()?.let { return it }
        val linux = LinuxEnv(service)
        if (!linux.isReady) return JSONObject().put("ok", false).put("error", "linux_not_ready")
        val src = source.trim()
        val dst = target.trim()
        validateCopyProject(src, dst, Workspace.list(linux))?.let { return it }
        if (Fs.exists(Workspace.hostPath(linux.rootfs, Workspace.path(dst)).toPath())) {
            return JSONObject().put("ok", false).put("error", "exists")
        }
        return onMain {
            val task = service.runCopy(src, dst)
            if (task == null) {
                JSONObject().put("ok", false).put("error", "folder_busy")
            } else {
                JSONObject().put("ok", true).put("folder", dst)
            }
        }
    }

    override fun handoffSummary(key: String): JSONObject {
        val (agentId, folder, items) = onMain {
            val slot = service.chats[key] ?: return@onMain null
            Triple(slot.agentId, slot.folder, slot.chat.items.toList())
        } ?: return JSONObject().put("ok", false).put("error", "not_found")
        if (!ChatHandoff.hasConversation(items)) {
            return JSONObject().put("ok", false).put("error", "empty_conversation")
        }
        val agentName = agentNames[agentId] ?: agentId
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

    override fun readAsset(path: String): ByteArray? = runCatching {
        service.assets.open(path).use { it.readBytes() }
    }.getOrNull()

    override fun subscribe(onUpdate: () -> Unit): () -> Unit {
        val tracked = HashMap<AgentChat, () -> Unit>()

        fun syncChats() {
            val active = service.chats.values.mapTo(HashSet()) { it.chat }
            val toRemove = tracked.keys.filter { it !in active }
            for (chat in toRemove) {
                tracked.remove(chat)?.let { chat.removeChangeListener(it) }
            }
            for (chat in active) {
                if (chat !in tracked) {
                    val listener: () -> Unit = { onUpdate() }
                    tracked[chat] = listener
                    chat.addChangeListener(listener)
                }
            }
        }

        val sessionsListener: () -> Unit = {
            syncChats()
            onUpdate()
        }

        onMain {
            syncChats()
            service.addSessionsListener(sessionsListener)
        }

        return {
            main.post {
                service.removeSessionsListener(sessionsListener)
                for ((chat, listener) in tracked) {
                    chat.removeChangeListener(listener)
                }
                tracked.clear()
            }
        }
    }

    /** O id do histórico do Claude vai no nome do arquivo. */
    private fun validHistoryFileId(id: String): Boolean =
        id.isNotBlank() && id.length <= 200 && id != "." && id != ".." &&
            '/' !in id && '\\' !in id && '\u0000' !in id

    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return block()
        }
        var result: Result<T>? = null
        val latch = CountDownLatch(1)
        main.post {
            result = runCatching(block)
            latch.countDown()
        }
        if (!latch.await(5, TimeUnit.SECONDS)) {
            throw IllegalStateException("Timeout waiting for main thread")
        }
        return result!!.getOrThrow()
    }

    companion object {
        private const val MAX_EXPORT_BYTES = 32L * 1024 * 1024
        private const val MAX_EXPORT_ITEMS = 20_000
        private const val STORAGE_CACHE_MS = 30_000L
        private const val HISTORY_EXPORT_TIMEOUT_MS = 15_000L

        /** Folga de disco para a cópia de conferência do backup em /tmp. */
        private const val RESTORE_HEADROOM_BYTES = 8L * 1024 * 1024

        internal fun tryBeginBackup(flag: AtomicBoolean): Boolean = flag.compareAndSet(false, true)

        internal fun backupBusyError(flag: AtomicBoolean): JSONObject? =
            if (flag.get()) fail("backup_busy") else null

        internal fun refusalError(refusal: ProjectOps.Refusal): String = when (refusal) {
            ProjectOps.Refusal.NOT_PROJECT -> "not_found"
            ProjectOps.Refusal.HAS_WORKTREES -> "has_worktrees"
            ProjectOps.Refusal.IS_WORKTREE -> "is_worktree"
            ProjectOps.Refusal.INVALID_NAME -> "invalid_name"
            ProjectOps.Refusal.SAME_NAME -> "same_name"
            ProjectOps.Refusal.EXISTS -> "exists"
        }

        private fun fail(error: String): JSONObject = JSONObject().put("ok", false).put("error", error)

        internal fun validateRenameProject(
            oldName: String,
            newName: String,
            listing: List<Workspace.Folder>,
        ): JSONObject? = ProjectOps.renameRefusal(oldName, newName, listing)?.let { fail(refusalError(it)) }

        internal fun validateDeleteProject(
            name: String,
            listing: List<Workspace.Folder>,
        ): JSONObject? = ProjectOps.deleteRefusal(name, listing)?.let { fail(refusalError(it)) }

        internal fun validateCopyProject(
            source: String,
            target: String,
            listing: List<Workspace.Folder>,
        ): JSONObject? {
            ProjectOps.duplicateRefusal(source, listing)?.let { return fail(refusalError(it)) }
            if (!Workspace.isValidName(target)) return fail("invalid_name")
            if (target == source) return fail("same_name")
            if (listing.any { it.name.equals(target, ignoreCase = true) }) return fail("exists")
            return null
        }
    }
}
