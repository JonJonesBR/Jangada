package io.github.jonjonesbr.jangada.lan

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.jonjonesbr.jangada.AgentPrefs
import io.github.jonjonesbr.jangada.LatestVersionCache
import io.github.jonjonesbr.jangada.ProjectData
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.SecretStore
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.agents.Versions
import io.github.jonjonesbr.jangada.chat.AcpChat
import io.github.jonjonesbr.jangada.chat.AgentChat
import io.github.jonjonesbr.jangada.chat.Attachments
import io.github.jonjonesbr.jangada.chat.ChatDrafts
import io.github.jonjonesbr.jangada.chat.ChatEngine
import io.github.jonjonesbr.jangada.chat.ChatItem
import io.github.jonjonesbr.jangada.chat.ClaudeModels
import io.github.jonjonesbr.jangada.chat.EffortGuard
import io.github.jonjonesbr.jangada.chat.PermissionCard
import io.github.jonjonesbr.jangada.chat.noticeId
import io.github.jonjonesbr.jangada.chat.readOnlyCopy
import io.github.jonjonesbr.jangada.chat.PlanLimitsStore
import io.github.jonjonesbr.jangada.linux.FileContent
import io.github.jonjonesbr.jangada.linux.Fs
import io.github.jonjonesbr.jangada.linux.DataRetention
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.ProjectFiles
import io.github.jonjonesbr.jangada.linux.ProjectOps
import io.github.jonjonesbr.jangada.linux.Projects
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.linux.Worktrees
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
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
    private val mainDispatcher = MainThreadDispatcher(main)
    /** Slot exclusivo de backup, restauração e exclusão de anexos pela web. */
    private val backupRunning = AtomicBoolean(false)
    private val limitsStore by lazy { PlanLimitsStore(service) }
    private val settings by lazy { AppSettings(service) }
    private val secretStore by lazy { SecretStore(service) }
    private val agentNames: Map<String, String> by lazy {
        AgentCatalog.load(service).associate { it.id to it.name }
    }
    private val gitHandler by lazy { LanGitHandler(service) }
    private val backupHandler by lazy { LanBackupHandler(service, main, mainDispatcher, backupRunning) }
    private val settingsHandler by lazy {
        LanSettingsHandler(service, mainDispatcher, settings, secretStore, { agentNames }, ::listProjects)
    }
    private val toolsHandler by lazy { LanToolsHandler(service, mainDispatcher, settings, secretStore) }
    private val historyHandler by lazy {
        LanHistoryHandler(service, main, mainDispatcher, backupRunning) { agentNames }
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
                choices = ClaudeModels.ALIASES.map { it to ClaudeModels.label(it) { res -> service.getString(res) } },
            ),
            LanJson.ConfigOptionDto(
                id = "claude_effort",
                name = service.getString(R.string.lan_effort_label),
                category = "thought_level",
                current = chat.effectiveEffort,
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
        val permissionView: (ChatItem.Permission) -> LanJson.PermissionView,
    )

    /** Textos, opções e risco dos pedidos de [chat], iguais aos do cartão do celular. */
    private fun permissionViewFor(chat: AgentChat): (ChatItem.Permission) -> LanJson.PermissionView {
        val acp = chat is AcpChat
        val project = chat.cwd
        return { item ->
            val risk = PermissionCard.risk(item, project)
            LanJson.PermissionView(
                offered = PermissionCard.offered(item, acp, risk.high),
                risks = risk.reasons.map { service.getString(PermissionCard.riskLabel(it)) },
                label = { option -> PermissionCard.label(item, option).resolve(service) },
            )
        }
    }

    override fun snapshot(): JSONObject {
        val (chatEntries, termsArr) = onMain {
            val now = SystemClock.elapsedRealtime()
            val entries = service.chats.map { (key, slot) ->
                // O estado e os itens mutáveis do chat pertencem à thread principal: só a cópia da
                // lista (referências) fica aqui; o JSON de todos os itens é montado no worker da LAN.
                val permissionView = permissionViewFor(slot.chat)
                ChatEntry(
                    key,
                    slot.agentId,
                    LanJson.chatToJson(
                        key = key,
                        agentId = slot.agentId,
                        agentName = agentNames[slot.agentId] ?: slot.agentId,
                        folder = slot.folder,
                        chat = slot.chat,
                        permissionView = permissionView,
                        includeItems = false,
                        configOptions = configOptionsFor(slot.chat),
                        nowElapsedMs = now,
                    ),
                    slot.chat.items.toList().map { it.readOnlyCopy() },
                    permissionView,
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
                arr.put(LanJson.itemToJson(index, item, entry.permissionView))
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

    override fun openProjectFile(project: String, folder: List<String>, name: String): FileContent? {
        if (!Workspace.isListable(project)) return null
        val linux = LinuxEnv(service)
        if (!linux.isReady) return null
        return runCatching { ProjectFiles(linux.rootfs, project).open(folder, name) }.getOrNull()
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

    override fun listHistory(agentId: String, folder: String, query: String?): JSONArray =
        historyHandler.listHistory(agentId, folder, query)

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
        val key = TerminalService.chatKey(agentId, cleanFolder)
        val name = agentNames[agentId] ?: agentId
        // Serializa o chat dentro da thread principal para não ler `chat.items` concorrendo com o streaming.
        val chatJson = onMain {
            if (!service.makeRoomFor(agentId, cleanFolder)) {
                return@onMain null
            }
            val opened = service.openChat(
                agentId = agentId,
                folder = cleanFolder,
                resume = resume,
                restart = restart,
            )
            LanJson.chatToJson(
                key = key,
                agentId = agentId,
                agentName = name,
                folder = cleanFolder,
                chat = opened,
                permissionView = permissionViewFor(opened),
                includeItems = true,
                configOptions = configOptionsFor(opened),
                limits = limits,
                nowElapsedMs = SystemClock.elapsedRealtime(),
            )
        }
        if (chatJson == null) {
            return JSONObject().put("ok", false).put("error", "max_chats_reached")
        }
        return JSONObject()
            .put("ok", true)
            .put("key", key)
            .put("chat", chatJson)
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
        // Libera o slot uma única vez: um callback atrasado não pode apagar a posse de um backup novo.
        val released = AtomicBoolean(false)
        val release = { if (released.compareAndSet(false, true)) endBackup() }
        val started = onMain {
            // Usa o mesmo slot para impedir um backup simultâneo à exclusão.
            if (!beginBackup()) return@onMain false
            var scheduled = false
            try {
                scheduled = service.deleteAttachments(entries, fromLan = true) { count ->
                    release()
                    result.set(count)
                    done.countDown()
                }
                scheduled
            } finally {
                if (!scheduled) release()
            }
        }
        if (!started) return null
        if (!done.await(15, TimeUnit.SECONDS)) {
            // A exclusão pode seguir em segundo plano; solta o slot para não travar backup/restauração.
            release()
            return null
        }
        return result.get()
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
        // Só vale o que o cartão oferece: "Sempre permitir" num pedido de alto risco não passa por aqui.
        val option = permissionViewFor(chat)(item).offered.firstOrNull { it.id == optionId } ?: return@onMain false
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
                val effortOverride: String?
                when (optionId) {
                    "claude_model" -> {
                        if (value !in ClaudeModels.ALIASES) {
                            return@onMain JSONObject().put("ok", false).put("error", "invalid_value")
                        }
                        settings.chatModel = value
                        effortOverride = chat.effectiveEffort.takeIf(EffortGuard::isExtremeEffort)
                    }
                    "claude_effort" -> {
                        if (value !in AppSettings.CHAT_EFFORTS) {
                            return@onMain JSONObject().put("ok", false).put("error", "invalid_value")
                        }
                        if (!EffortGuard.isExtremeEffort(value)) settings.chatEffort = value
                        effortOverride = value
                    }
                    else -> return@onMain JSONObject().put("ok", false).put("error", "option_not_found")
                }
                if (!chat.busy) {
                    service.openChat(
                        slot.agentId,
                        slot.folder,
                        resume = chat.sessionId,
                        restart = true,
                        effortOverride = effortOverride,
                    )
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

    override fun backupReady(): Boolean = backupHandler.backupReady()

    /** Toma a posse do slot de backup (CAS). Quem consegue deve chamar [endBackup] no fim. */
    override fun beginBackup(): Boolean = backupHandler.beginBackup()

    override fun endBackup() = backupHandler.endBackup()

    /** JSON de recusa para as mudanças de estado durante backup ou restauração. */
    private fun backupBusy(): JSONObject? = backupBusyError(backupRunning)

    override fun exportBackup(out: OutputStream, password: String?) =
        backupHandler.exportBackup(out, password)

    override fun restoreBackup(input: InputStream, length: Int): JSONObject =
        backupHandler.restoreBackup(input, length)

    override fun repairLinux(): JSONObject = backupHandler.repairLinux()

    override fun reinstallLinux(): JSONObject = backupHandler.reinstallLinux()

    override fun gitStatus(folder: String): JSONObject = gitHandler.gitStatus(folder)

    override fun gitDiff(folder: String, path: String?): JSONObject = gitHandler.gitDiff(folder, path)

    override fun gitCommit(folder: String, message: String, paths: Set<String>?): JSONObject =
        gitHandler.gitCommit(folder, message, paths)

    override fun gitSync(folder: String, action: String): JSONObject = gitHandler.gitSync(folder, action)

    override fun runTool(action: String, request: JSONObject): JSONObject =
        backupBusy() ?: toolsHandler.run(action, request)

    override fun createTerminal(folder: String): JSONObject {
        backupBusy()?.let { return it }
        val linux = LinuxEnv(service)
        val clean = if (linux.isReady) Workspace.existing(linux.rootfs, folder) else ""
        return onMain {
            val s = service.createSession(folder = clean)
                ?: return@onMain JSONObject().put("ok", false).put("error", "max_terminals_reached")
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

    override fun getSettings(): JSONObject = settingsHandler.getSettings()

    override fun updateSettings(patch: JSONObject): JSONObject = settingsHandler.updateSettings(patch)

    override fun clearAcpDefaults(agentId: String): Boolean = settingsHandler.clearAcpDefaults(agentId)

    override fun putSecret(name: String, value: String): JSONObject = settingsHandler.putSecret(name, value)

    override fun deleteSecret(name: String): Boolean = settingsHandler.deleteSecret(name)

    override fun systemInfo(): JSONObject = settingsHandler.systemInfo()

    override fun systemStorage(): JSONObject = settingsHandler.systemStorage()

    override fun cleanCaches(): JSONObject = settingsHandler.cleanCaches()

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
            // Sem o fechamento confirmado não dá para mexer na pasta: ela pode ter chats gravando.
            if (!closed.await(6, TimeUnit.SECONDS)) return JSONObject().put("ok", false).put("error", "timeout")
            validateRenameProject(oldClean, newClean, Workspace.list(linux))?.let { return it }
            val res = Projects.rename(linux, oldClean, newClean)
            if (res == Projects.Renamed.OK || res == Projects.Renamed.HISTORY_KEPT) {
                onMain { ProjectData.moved(service, oldClean, newClean) }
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
            // Sem o fechamento confirmado não dá para apagar a pasta: chats/terminais podem estar abertos.
            if (!closed.await(6, TimeUnit.SECONDS)) return JSONObject().put("ok", false).put("error", "timeout")
            val freshListing = Workspace.list(linux)
            validateDeleteProject(clean, freshListing)?.let { return it }
            val folder = freshListing.first { it.name == clean }
            val res = Projects.delete(linux, folder)
            if (res is Projects.Deleted.Ok) {
                onMain { ProjectData.removed(service, clean) }
            }
            JSONObject()
                .put("ok", res is Projects.Deleted.Ok)
                .put("output", (res as? Projects.Deleted.Failed)?.output ?: JSONObject.NULL)
        } finally {
            onMain { service.releaseFolder(clean) }
        }
    }

    override fun exportChat(key: String): Pair<String, String>? = historyHandler.exportChat(key)

    override fun deleteHistory(agentId: String, folder: String, conversationId: String): Boolean =
        historyHandler.deleteHistory(agentId, folder, conversationId)

    override fun exportHistory(agentId: String, folder: String, id: String, title: String): Pair<String, String>? =
        historyHandler.exportHistory(agentId, folder, id, title)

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

    override fun handoffSummary(key: String): JSONObject = historyHandler.handoffSummary(key)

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

    private fun <T> onMain(timeoutMs: Long = MainThreadDispatcher.DEFAULT_TIMEOUT_MS, block: () -> T): T =
        mainDispatcher.run(timeoutMs, block)

    companion object {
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
