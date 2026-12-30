package io.github.jonjonesbr.jangada.lan

import io.github.jonjonesbr.jangada.AgentPrefs
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.SecretStore
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.chat.McpServer
import io.github.jonjonesbr.jangada.chat.McpServers
import io.github.jonjonesbr.jangada.linux.Cancellation
import io.github.jonjonesbr.jangada.linux.Checkpoints
import io.github.jonjonesbr.jangada.linux.Discard
import io.github.jonjonesbr.jangada.linux.Git
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Projects
import io.github.jonjonesbr.jangada.linux.ReviewRequests
import io.github.jonjonesbr.jangada.linux.Skills
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.service.ScheduleHost
import io.github.jonjonesbr.jangada.service.ScheduledTask
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.util.UUID

/**
 * O que no app tem tela própria e no painel abre numa janela: tarefas agendadas, pontos, servidores MCP,
 * skills, descartar mudanças e abrir PR. Cada ação recebe e devolve JSON; os erros vão como código, e o
 * painel os traduz. Roda na thread do servidor HTTP; o que mexe no estado do app passa por [main].
 */
internal class LanToolsHandler(
    private val service: TerminalService,
    private val main: MainThreadDispatcher,
    private val settings: AppSettings,
    private val secrets: SecretStore,
) {
    private val linux get() = LinuxEnv(service)

    fun run(action: String, request: JSONObject): JSONObject = when (action) {
        "schedules" -> schedules()
        "schedule-save" -> saveSchedule(request)
        "schedule-toggle" -> toggleSchedule(request)
        "schedule-delete" -> main.run {
            ScheduleHost.delete(service, request.optString("id"))
            ok()
        }
        "points" -> inProject(request) { folder -> points(folder) }
        "point-preview" -> inProject(request) { folder -> withPoint(request, folder) { previewPoint(folder, it) } }
        "point-restore" -> inProject(request) { folder -> withPoint(request, folder) { restorePoint(request, folder, it) } }
        "mcp" -> servers(request.optString("folder"))
        "mcp-add" -> addServers(request)
        "mcp-toggle" -> toggleServer(request)
        "mcp-reset" -> resetFolderServers(request)
        "mcp-delete" -> deleteServer(request)
        "skills" -> skills(request.optString("folder"))
        "skill-read" -> withSkill(request) { all, skill -> ok().put("text", all.read(skill).orEmpty()) }
        "skill-create" -> createSkill(request)
        "skill-delete" -> withSkill(request) { all, skill ->
            all.delete(skill)
            ok()
        }
        "discard" -> discard(request)
        "review-prepare" -> prepareReview(request)
        "review-create" -> createReview(request)
        else -> fail("unsupported")
    }

    // ---- Tarefas agendadas ----

    private fun schedules(): JSONObject = main.run {
        val list = JSONArray()
        for (task in settings.scheduledTasks) {
            list.put(
                JSONObject().put("id", task.id).put("agentId", task.agentId).put("agentName", task.agentName)
                    .put("folder", task.folder).put("text", task.text).put("minute", task.minuteOfDay)
                    .put("days", JSONArray(task.days.map { it.value }.sorted())).put("enabled", task.enabled)
                    .put("next", if (task.enabled) task.nextRunMs else 0L).put("last", task.lastRunMs)
                    .put("result", task.lastResult?.let { ScheduleHost.message(service, it) }.orEmpty())
                    .put("approveAll", ScheduleHost.approvesAll(service, task)),
            )
        }
        ok().put("tasks", list)
    }

    private fun saveSchedule(request: JSONObject): JSONObject {
        val installed = AgentPrefs.installedCommands(service)
        val agents = AgentCatalog.load(service).filter { it.hasChat && installed?.contains(it.command) != false }
        val folder = request.optString("folder")
        val folderAvailable = runCatching { folderExists(folder) }.getOrDefault(false)
        return main.run {
            val old = settings.scheduledTasks.firstOrNull { it.id == request.optString("id") }
            if (request.optString("id").isNotEmpty() && old == null) return@run fail("not_found")
            if (old == null && !folderAvailable) return@run fail("folder_missing")
            val base = old ?: agents.firstOrNull { it.id == request.optString("agentId") }
                ?.let { ScheduledTask(UUID.randomUUID().toString(), it.id, it.name, folder, "", 0) }
                ?: return@run fail("agent_missing")
            val task = edited(base, request) ?: return@run fail("bad_request")
            ScheduleHost.save(service, task)
            ok()
        }
    }

    private fun toggleSchedule(request: JSONObject): JSONObject = main.run {
        val task = settings.scheduledTasks.firstOrNull { it.id == request.optString("id") } ?: return@run fail("not_found")
        ScheduleHost.save(service, task.copy(enabled = request.optBoolean("enabled")))
        ok()
    }

    // ---- Pontos ----

    private fun points(folder: String): JSONObject {
        val list = JSONArray()
        for (point in Checkpoints.list(linux.rootfs, folder).asReversed()) {
            list.put(JSONObject().put("time", point.timeMs).put("tree", point.tree).put("label", point.label))
        }
        return ok().put("points", list).put("skipped", Checkpoints.isSkipped(folder))
    }

    private fun previewPoint(folder: String, point: Checkpoints.Point): JSONObject =
        when (val result = Checkpoints.preview(linux, folder, point)) {
            is Checkpoints.Preview.Failed -> fail(code(result.reason))
            is Checkpoints.Preview.Ready -> ok().put("now", result.changes.now)
                .put("changed", JSONArray(result.changes.changed)).put("restored", JSONArray(result.changes.restored))
                .put("removed", JSONArray(result.changes.removed))
        }

    private fun restorePoint(request: JSONObject, folder: String, point: Checkpoints.Point): JSONObject {
        val undo = service.getString(R.string.points_undo_label, point.label)
        val failure = Checkpoints.restore(linux, folder, point, request.optString("now"), undo)
        if (failure != null) return fail(code(failure))
        return ok().put("suggest", service.getString(R.string.points_tell_agent, point.label))
    }

    /** O ponto pedido, se ele ainda está na lista e nenhum agente está mexendo na pasta. */
    private fun withPoint(request: JSONObject, folder: String, block: (Checkpoints.Point) -> JSONObject): JSONObject {
        val point = Checkpoints.list(linux.rootfs, folder)
            .firstOrNull { it.timeMs == request.optLong("time") && it.tree == request.optString("tree") }
            ?: return fail("expired")
        val busy = main.run { service.folderBusy(folder) || service.chats.values.any { it.folder == folder && it.chat.busy } }
        return if (busy) fail("folder_busy") else block(point)
    }

    private fun code(failure: Checkpoints.Failure): String = when (failure) {
        Checkpoints.Failure.EXPIRED -> "expired"
        Checkpoints.Failure.CHANGED -> "changes_moved"
        Checkpoints.Failure.OTHER -> "failed"
    }

    // ---- MCP ----

    /** Sem os valores (cabeçalhos e variáveis): podem ser senhas, e a lista não precisa deles. */
    private fun servers(rawFolder: String): JSONObject {
        val folder = rawFolder.takeIf(::folderExists).orEmpty()
        val overrides = settings.mcpOverridesFor(folder)
        val list = JSONArray()
        for (server in settings.mcpServers) {
            val override = overrides[server.name]
            val effectiveEnabled = override ?: server.enabled
            list.put(
                JSONObject().put("name", server.name).put("target", server.target).put("enabled", effectiveEnabled)
                    .put("override", override != null && override != server.enabled)
                    .put("values", JSONArray(server.values.keys.toList()))
                    .put("missing", JSONArray(McpServers.missingKeys(server, secrets::has))),
            )
        }
        return ok().put("servers", list).put("folder", folder)
    }

    private fun addServers(request: JSONObject): JSONObject {
        val added = try {
            val snippet = request.optString("snippet")
            if (snippet.isNotBlank()) {
                McpServers.parseSnippet(snippet)
            } else {
                listOf(McpServers.parse(request.optString("name").trim(), request.optString("target"), request.optString("values")))
            }
        } catch (e: McpServers.Invalid) {
            return fail("mcp_" + e.reason.name.lowercase())
        }
        return main.run {
            val current = settings.mcpServers
            if (added.any { new -> current.any { it.name == new.name } }) return@run fail("mcp_exists")
            settings.mcpServers = current + added
            ok()
        }
    }

    private fun toggleServer(request: JSONObject): JSONObject = main.run {
        val name = request.optString("name")
        if (settings.mcpServers.none { it.name == name }) return@run fail("not_found")
        val enabled = request.optBoolean("enabled")
        val rawFolder = request.optString("folder")
        if (rawFolder.isNotEmpty()) {
            if (!folderExists(rawFolder)) return@run fail("folder_missing")
            settings.setMcpEnabledForFolder(rawFolder, name, enabled)
        } else {
            settings.mcpServers = settings.mcpServers.map { if (it.name == name) it.copy(enabled = enabled) else it }
        }
        ok()
    }

    private fun resetFolderServers(request: JSONObject): JSONObject = main.run {
        val folder = request.optString("folder").takeIf(::folderExists).orEmpty()
        if (folder.isEmpty()) return@run fail("folder_missing")
        settings.clearMcpOverridesForFolder(folder)
        ok()
    }

    private fun deleteServer(request: JSONObject): JSONObject = main.run {
        val name = request.optString("name")
        if (settings.mcpServers.none { it.name == name }) return@run fail("not_found")
        settings.mcpServers = settings.mcpServers.filterNot { it.name == name }
        settings.renameMcpServerOverrides(name, null)
        ok()
    }

    // ---- Skills ----

    private fun skills(folder: String): JSONObject {
        if (!linux.isReady) return fail("linux_not_ready")
        val list = JSONArray()
        for (skill in Skills(linux.rootfs).list(folder.takeIf(::folderExists).orEmpty())) {
            list.put(
                JSONObject().put("name", skill.name).put("description", skill.description)
                    .put("project", skill.project.orEmpty()).put("path", skill.guestPath),
            )
        }
        return ok().put("skills", list)
    }

    /** Só mexe numa skill que a própria lista mostra: o caminho que vem da página nunca é usado direto. */
    private fun withSkill(request: JSONObject, block: (Skills, Skills.Skill) -> JSONObject): JSONObject {
        if (!linux.isReady) return fail("linux_not_ready")
        val all = Skills(linux.rootfs)
        val folder = request.optString("folder").takeIf(::folderExists).orEmpty()
        val skill = all.list(folder).firstOrNull { it.guestPath == request.optString("path") } ?: return fail("not_found")
        return runCatching { block(all, skill) }.getOrElse { fail("failed") }
    }

    private fun createSkill(request: JSONObject): JSONObject {
        if (!linux.isReady) return fail("linux_not_ready")
        val instructions = request.optString("instructions")
        if (instructions.isBlank()) return fail("skill_instructions")
        val problem = runCatching {
            Skills(linux.rootfs).create(request.optString("name").trim(), request.optString("description"), instructions)
        }.getOrElse { return fail("failed") }
        return if (problem == null) ok() else fail("skill_" + problem.name.lowercase())
    }

    // ---- Git ----

    /** O arquivo é procurado no estado de agora: se mudou desde que a página o mostrou, nada é apagado. */
    private fun discard(request: JSONObject): JSONObject = inRepository(request) { linux, cwd ->
        val status = Git.status(linux, cwd)
        if (status.code != 0) return@inRepository fail("failed").put("output", status.shown)
        val change = Git.parseStatus(status.output).let { if (status.cut) it.dropLast(1) else it }
            .firstOrNull { it.path == request.optString("path") && it.code == request.optString("code") }
            ?: return@inRepository fail("changes_moved")
        when (Discard.refusal(change, hasHead(linux, cwd))) {
            Discard.Refusal.RENAME -> return@inRepository fail("discard_rename")
            Discard.Refusal.NO_HEAD -> return@inRepository fail("no_commit")
            null -> Unit
        }
        val result = Discard.run(linux, cwd, change)
        if (result.code == 0) ok() else fail("failed").put("output", result.shown)
    }

    private fun prepareReview(request: JSONObject): JSONObject = inRepository(request) { linux, cwd ->
        val repo = origin(linux, cwd) ?: return@inRepository fail("review_origin")
        if (!hasHead(linux, cwd)) return@inRepository fail("no_commit")
        val result = ReviewRequests.prepare(linux, cwd, repo, null, Cancellation())
        val draft = result.draft ?: return@inRepository fail("review_prepare").put("tool", repo.host.tool).put("output", result.error)
        ok().put("branch", draft.branch).put("base", draft.base).put("title", draft.title)
            .put("repository", "${repo.hostname}/${repo.path}")
    }

    /** A branch vem da tela que a pessoa confirmou: se mudou desde então, [ReviewRequests.create] recusa. */
    private fun createReview(request: JSONObject): JSONObject = inRepository(request) { linux, cwd ->
        val repo = origin(linux, cwd) ?: return@inRepository fail("review_origin")
        val title = request.optString("title").trim()
        val base = request.optString("base").trim()
        val draft = ReviewRequests.Draft(repo, request.optString("branch"), base, title)
        if (title.isEmpty() || base.isEmpty() || base == draft.branch) return@inRepository fail("bad_request")
        val result = ReviewRequests.create(linux, cwd, draft, base, title, request.optString("body"), Cancellation())
        if (result.created) return@inRepository ok().put("url", result.url.orEmpty())
        val hint = Projects.authHint(result.error)?.let { service.getString(it) }
        fail(if (result.pushed) "review_pushed" else if (result.error.isBlank()) "review_refs" else "failed")
            .put("output", listOfNotNull(hint, result.error.takeIf { it.isNotBlank() }).joinToString("\n\n"))
    }

    private fun hasHead(linux: LinuxEnv, cwd: String) = Git.run(linux, cwd, "rev-parse", "--verify", "-q", "HEAD").code == 0

    private fun origin(linux: LinuxEnv, cwd: String): ReviewRequests.Repository? =
        Git.run(linux, cwd, "remote", "get-url", "origin").takeIf { it.code == 0 }?.output?.let(ReviewRequests::repository)

    private fun inRepository(request: JSONObject, block: (LinuxEnv, String) -> JSONObject): JSONObject {
        val folder = request.optString("folder")
        val env = linux
        if (!env.isReady) return fail("linux_not_ready")
        return if (folderExists(folder)) block(env, Workspace.path(folder)) else fail("folder_missing")
    }

    // ---- Peças ----

    private fun inProject(request: JSONObject, block: (String) -> JSONObject): JSONObject {
        val folder = request.optString("folder")
        if (!linux.isReady) return fail("linux_not_ready")
        return if (folder.isNotEmpty() && folderExists(folder)) block(folder) else fail("folder_missing")
    }

    /** [Workspace.existing] devolve a raiz para uma pasta que sumiu: aqui isso é erro, e não outra pasta. */
    private fun folderExists(folder: String): Boolean = Workspace.existing(linux.rootfs, folder) == folder

    companion object {
        private fun ok() = JSONObject().put("ok", true)
        private fun fail(code: String) = JSONObject().put("ok", false).put("error", code)

        /** [base] com o que veio do formulário, ligada; null se falta o pedido ou a hora não existe. */
        internal fun edited(base: ScheduledTask, request: JSONObject): ScheduledTask? {
            val text = request.optString("text").trim()
            val minute = request.optInt("minute", -1)
            val days = request.optJSONArray("days") ?: JSONArray()
            if (text.isEmpty() || minute !in 0..1439) return null
            val chosen = (0 until days.length()).map { days.optInt(it) }
            if (chosen.any { it !in 1..7 }) return null
            return base.copy(
                text = text, minuteOfDay = minute, days = chosen.map(DayOfWeek::of).toSet(),
                enabled = true, approveAll = request.optBoolean("approveAll"),
            )
        }
    }
}
