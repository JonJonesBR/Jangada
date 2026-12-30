package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.graphics.Typeface
import android.text.InputType
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.linux.Worktrees
import io.github.jonjonesbr.jangada.ui.Sheet
import io.github.jonjonesbr.jangada.ui.askCloneRepo
import io.github.jonjonesbr.jangada.ui.askNewProject
import io.github.jonjonesbr.jangada.ui.askWorktreeName
import io.github.jonjonesbr.jangada.ui.showCloneFailure
import io.github.jonjonesbr.jangada.ui.showCloneProgress
import kotlin.concurrent.thread

/**
 * Fluxo de "Novo trabalho" da [HomeActivity]: escolha de agente (com chat ou só terminal),
 * escolha/criação/clone de pasta e criação opcional de worktree antes de abrir o trabalho.
 */
internal class NewJobFlow(private val activity: HomeActivity) {

    private fun getString(id: Int) = activity.getString(id)
    private fun getString(id: Int, vararg args: Any) = activity.getString(id, *args)

    /** Agentes instalados (com chat ou só terminal): os que o Novo trabalho oferece. */
    fun jobAgents(): List<AgentRecipe> {
        val known = activity.installed ?: return emptyList()
        return activity.recipes.filter { it.command in known }
    }

    /** Começa o Novo trabalho ou Nova conversa. Com um agente só, pula a escolha dele. */
    fun startNewJob(fresh: Boolean = false) {
        chooseAgent(jobAgents()) { chooseJobFolder(it, fresh) }
    }

    fun chooseAgent(agents: List<AgentRecipe>, onSelect: (AgentRecipe) -> Unit) {
        if (agents.isEmpty()) return
        if (agents.size == 1) {
            onSelect(agents[0])
            return
        }
        Sheet(activity)
            .title(getString(R.string.home_job_pick_agent))
            .rows(agents.map { recipe ->
                val version = activity.installedVersions[recipe.command]
                val description = when {
                    version != null -> getString(R.string.agent_version, version)
                    recipe.hasChat -> getString(R.string.home_job_chat)
                    else -> getString(R.string.agent_terminal)
                }
                Sheet.Row(title = recipe.name, description = description) { onSelect(recipe) }
            })
            .show()
    }

    /** Cria um projeto direto da tela inicial e abre a conversa nele. */
    fun createProjectDirect() {
        activity.askNewProject(activity.linux) { created, gitOutput, hostOutput ->
            if (hostOutput != null) {
                Toast.makeText(activity, R.string.host_new_failed, Toast.LENGTH_LONG).show()
            } else if (gitOutput != null) {
                Toast.makeText(activity, R.string.project_git_failed, Toast.LENGTH_LONG).show()
            }
            openNewProject(created)
        }
    }

    /**
     * Projeto novo pronto: abre a conversa nele, perguntando o agente se há mais de um. Se a pessoa fechar a
     * pergunta, a pasta já é a do próximo trabalho.
     */
    private fun openNewProject(folder: String) {
        AppSettings(activity).chatFolder = folder
        Toast.makeText(activity, getString(R.string.project_ready, folder), Toast.LENGTH_SHORT).show()
        chooseAgent(jobAgents()) { activity.openJob(it, folder) }
    }

    /** Clona um repositório direto da tela inicial (sem precisar passar por "Novo trabalho"). */
    fun cloneProjectDirect() {
        val svc = activity.service ?: return
        activity.askCloneRepo(activity.linux.rootfs) { url, folder ->
            val currentSvc = activity.service ?: svc
            val task = currentSvc.runClone("", url, folder)
            if (task == null) {
                Toast.makeText(activity, R.string.clone_busy, Toast.LENGTH_LONG).show()
                return@askCloneRepo
            }
            activity.showCloneProgress(currentSvc, task) { done ->
                if (done.state == TerminalService.CloneTask.State.OK) {
                    openNewProject(done.folder)
                } else {
                    activity.showCloneFailure(done)
                }
            }
        }
    }

    /** Lê as pastas de trabalho numa thread e mostra o painel de escolha. */
    fun chooseJobFolder(recipe: AgentRecipe, fresh: Boolean) {
        // O toque responde já: o painel abre "lendo" e é trocado quando a leitura termina.
        var ready = false
        var cancelled = false
        val loading = Sheet(activity)
            .title(getString(R.string.home_job_pick_folder))
            .rows(listOf(Sheet.Row(title = getString(R.string.projects_loading), enabled = false) {}))
            .onDismiss { if (!ready) cancelled = true }
            .show()
        loadFolders { folders ->
            ready = true
            loading?.dismiss()
            if (!cancelled) showJobFolders(recipe, folders, fresh)
        }
    }

    fun loadFolders(onLoaded: (List<Workspace.Folder>) -> Unit) {
        AppExecutors.io.execute {
            val folders = runCatching { Workspace.list(activity.linux) }.getOrDefault(emptyList())
            activity.runOnUiThread {
                if (!activity.isDestroyed && !activity.isFinishing) onLoaded(folders)
            }
        }
    }

    /** Painel de pastas: a última usada primeiro, a raiz, cada subpasta (com o branch) e busca quando há muitas. */
    private fun showJobFolders(recipe: AgentRecipe, folders: List<Workspace.Folder>, fresh: Boolean, query: String = "") {
        val last = AppSettings(activity).chatFolder
        val ordered = if (last.isEmpty()) folders else {
            val (recent, others) = folders.partition { it.name == last }
            recent + others
        }
        val shown = if (query.isBlank()) ordered else ordered.filter { it.name.contains(query, ignoreCase = true) }
        val rows = mutableListOf<Sheet.Row>()
        if (folders.size >= SEARCH_FROM || query.isNotBlank()) {
            rows += Sheet.Row(
                title = if (query.isBlank()) getString(R.string.home_job_search_folder)
                else getString(R.string.home_job_search_filter, query),
                description = if (query.isBlank()) getString(R.string.home_job_search_desc)
                else getString(R.string.home_job_search_clear),
                icon = "🔍",
            ) {
                if (query.isBlank()) askSearchFolder(recipe, folders, fresh)
                else showJobFolders(recipe, folders, fresh)
            }
        }
        if (query.isBlank()) {
            // Em vez de um segundo botão na Home, a escolha de começar do zero fica aqui, explícita.
            rows += Sheet.Row(
                title = getString(R.string.home_start_fresh),
                description = getString(R.string.home_start_fresh_desc),
                checked = fresh,
            ) { showJobFolders(recipe, folders, !fresh) }
            // Sem nenhum projeto ainda, criar um vem antes da pasta geral, que não tem "Voltar a um ponto".
            val general = jobFolderRow(recipe, null, checked = last.isEmpty() && folders.isNotEmpty(), fresh = fresh)
            if (folders.isNotEmpty()) rows += general
            // Novo projeto: pasta nova em ~/projetos (com git, se marcado) e o trabalho abre nela.
            rows += Sheet.Row(
                title = getString(R.string.project_new),
                icon = "＋",
                description = getString(R.string.project_new_desc),
            ) {
                activity.askNewProject(activity.linux) { created, gitOutput, hostOutput ->
                    if (hostOutput != null) {
                        Toast.makeText(activity, R.string.host_new_failed, Toast.LENGTH_LONG).show()
                    } else if (gitOutput != null) {
                        Toast.makeText(activity, R.string.project_git_failed, Toast.LENGTH_LONG).show()
                    }
                    activity.openJob(recipe, created, fresh)
                }
            }
            rows += Sheet.Row(
                title = getString(R.string.clone_new),
                icon = "⇣",
                description = getString(R.string.clone_new_desc),
            ) { startClone(recipe, fresh) }
            if (folders.isEmpty()) rows += general
        }
        if (shown.isEmpty() && query.isNotBlank()) {
            rows += Sheet.Row(getString(R.string.home_job_search_none), enabled = false) {}
        }
        for (item in shown) rows += jobFolderRow(recipe, item, checked = item.name == last, fresh = fresh)
        Sheet(activity).title(getString(R.string.home_job_pick_folder)).rows(rows).show()
    }

    /** Pede o nome (ou parte do nome) da pasta e reabre o painel já filtrado. */
    private fun askSearchFolder(recipe: AgentRecipe, folders: List<Workspace.Folder>, fresh: Boolean) {
        val input = EditText(activity).apply {
            setSingleLine(true)
            hint = getString(R.string.home_job_search_hint)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        fun reopen(query: String) {
            activity.mainHandler.post {
                if (!activity.isFinishing && !activity.isDestroyed) showJobFolders(recipe, folders, fresh, query)
            }
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.home_job_search_title)
            .setView(input)
            .setPositiveButton(R.string.home_job_search_go) { _, _ -> reopen(input.text.toString().trim()) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> reopen("") }
            .setOnCancelListener { reopen("") }
            .show()
    }

    /**
     * Clonar um repositório para uma pasta nova de ~/projetos: pede o endereço, acompanha o clone e,
     * terminando bem, abre o chat do agente nessa pasta. Falhou, mostra o motivo.
     */
    private fun startClone(recipe: AgentRecipe, fresh: Boolean) {
        if (activity.service == null) return
        activity.askCloneRepo(activity.linux.rootfs) { url, folder ->
            // A tela pode ter saído e voltado com o diálogo aberto: usa o serviço ligado agora.
            val svc = activity.service ?: return@askCloneRepo
            val task = svc.runClone(recipe.id, url, folder)
            if (task == null) {
                Toast.makeText(activity, R.string.clone_busy, Toast.LENGTH_LONG).show()
                return@askCloneRepo
            }
            activity.showCloneProgress(svc, task) { done ->
                if (done.state == TerminalService.CloneTask.State.OK) activity.openJob(recipe, done.folder, fresh)
                else activity.showCloneFailure(done)
            }
        }
    }

    /** Uma linha do painel de pastas; [item] null é a raiz (todos os projetos). "aberto" se o agente já tem trabalho ali. */
    private fun jobFolderRow(recipe: AgentRecipe, item: Workspace.Folder?, checked: Boolean, fresh: Boolean): Sheet.Row {
        val folder = item?.name.orEmpty()
        val open = if (recipe.hasChat) {
            activity.service?.chats?.containsKey(TerminalService.chatKey(recipe.id, folder)) == true
        } else {
            activity.activeTerminal(recipe.id, folder) != null
        }
        return Sheet.Row(
            title = if (item == null) getString(R.string.chat_folder_root) else item.name,
            description = item?.let { Workspace.describe(activity, it) },
            value = if (open) getString(R.string.home_job_open) else null,
            checked = checked,
        ) {
            if (fresh) activity.openJob(recipe, folder, fresh = true)
            else pickJobFolder(recipe, folder, item)
        }
    }

    /**
     * A pasta escolhida. Agente só-terminal abre direto no terminal da pasta. Nos agentes com chat,
     * repositório que pode ter trabalho isolado pergunta antes como trabalhar; as outras pastas
     * (e a raiz) abrem o chat direto. Marcada com "Sempre direto", nem pergunta: a cópia isolada
     * continua no menu ⋮ do chat.
     */
    private fun pickJobFolder(recipe: AgentRecipe, folder: String, item: Workspace.Folder?) {
        // Agente só-terminal não tem chat nem trabalho isolado: abre direto no terminal da pasta.
        if (!recipe.hasChat) {
            activity.openTerminalJob(recipe, folder)
            return
        }
        val direct = AppSettings(activity).directFolder(folder)
        if (item == null || !Worktrees.canStart(item) || direct) {
            activity.openChat(recipe.id, folder)
            return
        }
        Sheet(activity)
            .title(getString(R.string.home_job_how_title, folder))
            .rows(
                listOf(
                    Sheet.Row(
                        title = getString(R.string.home_job_direct),
                        description = getString(R.string.home_job_direct_desc),
                    ) { activity.openChat(recipe.id, folder) },
                    Sheet.Row(
                        title = getString(R.string.home_job_worktree),
                        description = getString(R.string.home_job_worktree_desc),
                    ) { askJobWorktree(recipe, folder) },
                    Sheet.Row(
                        title = getString(R.string.home_job_always_direct),
                        description = getString(R.string.home_job_always_direct_desc),
                    ) {
                        // Lembra a escolha: as próximas vezes abrem direto, sem esta folha.
                        AppSettings(activity).setDirectFolder(folder, true)
                        activity.openChat(recipe.id, folder)
                    },
                ),
            )
            .show()
    }

    /**
     * Nome do trabalho isolado; depois, cria a cópia numa thread (com um diálogo de progresso) e
     * abre o chat nela. Falhou, mostra a saída do git e o diálogo do nome volta para tentar de novo.
     */
    private fun askJobWorktree(recipe: AgentRecipe, base: String) {
        activity.askWorktreeName(base) { name, done ->
            val progress = AlertDialog.Builder(activity)
                .setTitle(R.string.home_job_creating)
                .setView(ProgressBar(activity).apply {
                    isIndeterminate = true
                    setPadding(0, activity.dp(16), 0, activity.dp(16))
                })
                .setCancelable(false)
                .show()
            thread(name = "jangada-worktree-new") {
                val made = runCatching { Worktrees.create(activity.linux, base, name) }
                    .getOrElse { Worktrees.Result.Failed(it.message ?: it.javaClass.simpleName) }
                activity.runOnUiThread {
                    // O progresso e o diálogo do nome fecham em todo caminho, até com a tela já saindo.
                    progress.dismiss()
                    val alive = !activity.isDestroyed && !activity.isFinishing
                    when (made) {
                        is Worktrees.Result.Created -> {
                            done(true)
                            if (alive) activity.openChat(recipe.id, made.folder)
                        }
                        is Worktrees.Result.Failed -> {
                            done(false)
                            if (alive) showGitFailure(made.output)
                        }
                    }
                }
            }
        }
    }

    /** Saída do git que não deu certo, em texto que se pode selecionar e copiar. */
    private fun showGitFailure(output: String) {
        val text = TextView(activity).apply {
            this.text = output.ifBlank { getString(R.string.git_failed_title) }
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
            val pad = activity.dp(16)
            setPadding(pad, pad, pad, pad)
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.git_failed_title)
            .setView(ScrollView(activity).apply { addView(text) })
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private companion object {
        const val SEARCH_FROM = 6
    }
}
