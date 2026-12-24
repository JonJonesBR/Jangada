package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputFilter
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.chat.ChatHistory
import io.github.jonjonesbr.jangada.chat.LocalMessageEdits
import io.github.jonjonesbr.jangada.linux.Fs
import io.github.jonjonesbr.jangada.linux.Git
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.ProjectFiles
import io.github.jonjonesbr.jangada.linux.ProjectOps
import io.github.jonjonesbr.jangada.linux.ProjectSize
import io.github.jonjonesbr.jangada.linux.Projects
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.ui.ServiceBind
import io.github.jonjonesbr.jangada.ui.Sheet
import io.github.jonjonesbr.jangada.ui.askCloneRepo
import io.github.jonjonesbr.jangada.ui.askNewProject
import io.github.jonjonesbr.jangada.ui.showCloneFailure
import io.github.jonjonesbr.jangada.ui.resumeCloneProgress
import io.github.jonjonesbr.jangada.ui.showCloneProgress
import java.io.File
import java.nio.file.Path
import kotlin.concurrent.thread

/**
 * Projetos: as pastas de ~/projetos, com Renomear, Duplicar e Excluir. Tocar num projeto abre o painel de
 * ações. Antes de mexer numa pasta, o serviço fecha os chats e terminais dela (closeFolder), e a
 * pasta fica ocupada até o fim da operação. As regras estão em [ProjectOps]. Leituras de disco
 * rodam em threads; as views mudam só na thread principal.
 */
class ProjectsActivity : JangadaActivity() {

    private val linux by lazy { LinuxEnv(this) }

    /** Serviço ligado (entre onStart e onStop): dono dos chats e terminais abertos. */
    private var service: TerminalService? = null

    private lateinit var list: LinearLayout
    private lateinit var empty: TextView
    private lateinit var retry: Button
    private lateinit var search: EditText

    /** Última leitura de ~/projetos. */
    private var listing: List<Workspace.Folder> = emptyList()

    /** A última leitura de ~/projetos falhou (pasta ilegível): a tela mostra erro, não "nenhum projeto". */
    private var loadFailed = false

    /** Conta as leituras: só a mais nova atualiza a tela. */
    private var loadSeq = 0

    /** A primeira leitura de ~/projetos já chegou (antes disso, a lista vazia não é mostrada). */
    private var loaded = false

    /** Tamanho medido de cada projeto (chave: nome). Só a thread principal mexe; não é apagado ao recarregar. */
    private val sizes = HashMap<String, ProjectSize.Sizes>()

    /** Arquivos com mudança sem commit de cada repositório (chave: nome); some da linha se 0. Só a principal escreve. */
    private val dirtyFiles = HashMap<String, Int>()

    /** Só as linhas do filtro atual. Uma medição não precisa reconstruir os outros cartões. */
    private class Metrics(val size: TextView, val changes: TextView)
    private val visibleMetrics = HashMap<String, Metrics>()

    /** Geração da medição: cada nova medição (ou sair da tela) soma 1 e a antiga para sozinha. Só a principal escreve. */
    @Volatile private var measuring = 0

    private val projectHistory = ProjectHistoryFlow(this, { linux }, { service })
    private val fileExport = ProjectFileExport(this) { linux.rootfs }

    /** Pasta do clone ou cópia que falhou (extra do aviso), esperando o serviço para mostrar o log. */
    private var pendingCloneFailure: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        projectHistory.restoreState(savedInstanceState)
        fileExport.restoreState(savedInstanceState)
        // Atalhos do topo: criar um projeto e clonar um repositório sem passar pela tela inicial
        // (é para cá que o estado vazio aponta).
        val newProject = Button(this).apply {
            text = "＋ ${getString(R.string.project_new)}"
            isAllCaps = false
            textSize = 14f
            minHeight = dp(48)
            backgroundTintList = ColorStateList.valueOf(getColor(R.color.key_active))
            setTextColor(getColor(R.color.setup_on_accent))
            setOnClickListener { createProject() }
        }
        val clone = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "⇣ ${getString(R.string.clone_new)}"
            isAllCaps = false
            textSize = 14f
            minHeight = dp(48)
            setTextColor(getColor(R.color.accent_text))
            setOnClickListener { cloneRepository() }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                newProject,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) },
            )
            addView(clone, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        search = EditText(this).apply {
            hint = getString(R.string.projects_search_hint)
            setSingleLine()
            // Sem mexer na folga do campo: é ela que separa o texto da linha de baixo.
            minHeight = dp(48)
            visibility = View.GONE
            doAfterTextChanged { if (loaded) render() }
        }
        // Com os botões acima, o texto ganha folga em cima. Mostra o aviso de carregando antes da
        // primeira leitura e, depois dela, a explicação quando não há projeto (render cuida disso).
        empty = label(getString(R.string.projects_empty), 15f, R.color.setup_muted_text, top = 16)
            .apply { visibility = View.GONE }
        // Só aparece quando a leitura falha; fica logo abaixo do aviso de erro.
        retry = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            setText(R.string.projects_retry)
            isAllCaps = false
            textSize = 14f
            minHeight = dp(48)
            setTextColor(getColor(R.color.accent_text))
            setOnClickListener {
                // A releitura pode demorar: o aviso troca na hora, em vez de parecer botão morto.
                retry.visibility = View.GONE
                empty.setText(R.string.projects_loading)
                reload()
            }
            visibility = View.GONE
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
            addView(header)
            addView(search)
            addView(list)
            addView(empty)
            addView(retry)
        }
        val back = TextView(this).apply {
            setText(R.string.projects_back)
            setTextColor(getColor(R.color.bar_text))
            textSize = 15f
            minHeight = dp(48)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener { finish() }
        }
        val title = TextView(this).apply {
            text = getString(R.string.projects_title)
            setTextColor(getColor(R.color.bar_text))
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(getColor(R.color.bar_bg))
            minimumHeight = dp(48)
            addView(back)
            addView(title)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.setup_bg))
        }
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(
            ScrollView(this).apply { addView(content) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )
        setContentView(root)
        // Aviso de cópia que falhou: a tela abre com o log (ver showPendingCloneFailure).
        if (savedInstanceState == null) takeCloneFailure(intent)
        // A leitura de ~/projetos começa no onStart: desenha já o aviso de carregando.
        render()
    }

    override fun onStart() {
        super.onStart()
        connection.bind(Intent(this, TerminalService::class.java))
        reload()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeCloneFailure(intent)
        showPendingCloneFailure()
    }

    /** Guarda a pasta do aviso de clone que falhou e tira o extra do intent (para não mostrar de novo). */
    private fun takeCloneFailure(intent: Intent?) {
        val target = intent ?: return
        val folder = target.getStringExtra(TerminalService.EXTRA_CLONE_FAILED) ?: return
        pendingCloneFailure = folder
        target.removeExtra(TerminalService.EXTRA_CLONE_FAILED)
    }

    /** Com o serviço ligado, mostra o log do clone que falhou (se ele ainda estiver como falho). */
    private fun showPendingCloneFailure() {
        val folder = pendingCloneFailure ?: return
        val svc = service ?: return
        pendingCloneFailure = null
        val task = svc.clones[folder] ?: return
        if (task.state != TerminalService.CloneTask.State.RUNNING && task.state != TerminalService.CloneTask.State.OK) {
            showCloneFailure(task)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        projectHistory.saveState(outState)
        fileExport.saveState(outState)
    }

    override fun onStop() {
        // Para a medição em andamento (a thread vê a geração mudada e para).
        measuring++
        service = null
        // Desfaz o bind sempre que foi feito, mesmo se a conexão ainda não chegou.
        connection.unbind()
        super.onStop()
    }

    /** Ligação ao serviço (onStart liga, onStop desliga). */
    private val connection = ServiceBind(
        this,
        // A tela já saiu da frente antes da conexão: a ligação é desfeita e nada é registrado.
        wanted = { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
        onConnected = { binder ->
            val svc = (binder as TerminalService.LocalBinder).service
            service = svc
            // Com o serviço na mão, a lista mostra quais projetos têm trabalho aberto.
            render()
            showPendingCloneFailure()
            // Cópia ou clone (sem agente) que seguia com a tela fora: o progresso volta.
            resumeCloneProgress(svc, { it.source != null || it.agentId.isEmpty() }) { done ->
                if (done.state == TerminalService.CloneTask.State.OK) {
                    if (done.source != null) toast(R.string.projects_copied)
                } else {
                    showCloneFailure(done)
                }
                reload()
            }
        },
        onDisconnected = {
            service = null
            render()
        },
    )

    /**
     * Novo projeto: cria a pasta (com git e host, se pedidos no diálogo) e só recarrega a lista;
     * aqui não há chat para abrir. Git ou site que falharam: o mesmo aviso da tela inicial.
     */
    private fun createProject() {
        askNewProject(linux) { _, gitOutput, hostOutput ->
            if (hostOutput != null) toast(R.string.host_new_failed)
            else if (gitOutput != null) toast(R.string.project_git_failed)
            reload()
        }
    }

    /**
     * Clona um repositório para uma pasta nova de ~/projetos. Sem agente: o clone não abre chat aqui.
     * A tela pode ter saído e voltado com o diálogo aberto: usa o serviço ligado agora.
     */
    private fun cloneRepository() {
        if (service == null) return noService()
        askCloneRepo(linux.rootfs) { url, folder ->
            val svc = service ?: return@askCloneRepo
            val task = svc.runClone("", url, folder)
            if (task == null) {
                toast(R.string.clone_busy)
                return@askCloneRepo
            }
            showCloneProgress(svc, task) { done ->
                // Recarrega nos dois casos: a pasta pode aparecer com a cópia parcial ou já completa.
                if (done.state == TerminalService.CloneTask.State.OK) reload()
                else {
                    showCloneFailure(done)
                    reload()
                }
            }
        }
    }

    /** Relê ~/projetos numa thread e redesenha a lista na principal. */
    private fun reload() {
        val seq = ++loadSeq
        thread(name = "jangada-projects-list") {
            // Nenhuma exceção de leitura pode derrubar o app: falha vira aviso com "Tentar de novo".
            val items = runCatching { Workspace.listOrNull(linux) }.getOrNull()
            runOnUiThread {
                if (isDestroyed || seq != loadSeq) return@runOnUiThread
                listing = items.orEmpty()
                loadFailed = items == null
                loaded = true
                render()
                if (items != null) measureAll(items)
            }
        }
    }

    /**
     * Mede o tamanho de cada projeto, um de cada vez, numa thread. Uma nova leitura (ou sair da tela)
     * troca a geração e esta medição para. Erro numa medida não derruba nada: o projeto fica sem tamanho.
     */
    private fun measureAll(items: List<Workspace.Folder>) {
        val gen = ++measuring
        thread(name = "jangada-projects-size") {
            for (item in items) {
                if (measuring != gen || isDestroyed) return@thread
                val size = runCatching {
                    ProjectSize.measure(Workspace.hostPath(linux.rootfs, Workspace.path(item.name)).toPath()) {
                        measuring != gen || isDestroyed
                    }
                }.getOrNull() ?: continue
                runOnUiThread {
                    if (!isDestroyed && measuring == gen) {
                        sizes[item.name] = size
                        updateMetrics(item.name)
                    }
                }
            }
            // Depois dos tamanhos (um de cada vez, para não pesar no proot): o estado do git de cada repositório.
            for (item in items) {
                if (item.branch == null) continue
                if (measuring != gen || isDestroyed) return@thread
                val count = dirtyCount(item)
                runOnUiThread {
                    if (!isDestroyed && measuring == gen && dirtyFiles[item.name] != count) {
                        dirtyFiles[item.name] = count
                        updateMetrics(item.name)
                    }
                }
            }
        }
    }

    /** Desenha uma linha por projeto (a lista já lida) e a explicação quando não há nenhum. */
    private fun render() {
        visibleMetrics.clear()
        list.removeAllViews()
        val query = search.text?.toString()?.trim().orEmpty()
        val visible = if (query.isEmpty()) listing else listing.filter { it.name.contains(query, ignoreCase = true) }
        search.visibility = if (loaded && !loadFailed && listing.isNotEmpty()) View.VISIBLE else View.GONE
        // Antes da primeira leitura, a tela mostra que está lendo; depois, o erro ou a explicação do vazio.
        if (!loaded) {
            empty.setText(R.string.projects_loading)
            empty.visibility = View.VISIBLE
            retry.visibility = View.GONE
        } else if (loadFailed) {
            empty.setText(R.string.projects_load_failed)
            empty.visibility = View.VISIBLE
            retry.visibility = View.VISIBLE
        } else {
            empty.setText(if (visible.isEmpty() && listing.isNotEmpty()) R.string.projects_search_none else R.string.projects_empty)
            empty.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
            retry.visibility = View.GONE
        }
        val open = openFolders()
        visible.forEach { list.addView(row(it, it.name in open)) }
    }

    /** Pastas com chat ou terminal aberto (quem sabe é o serviço). */
    private fun openFolders(): Set<String> {
        val svc = service ?: return emptySet()
        return svc.chats.values.map { it.folder }.toSet() + svc.sessionFolder.values
    }

    private fun row(item: Workspace.Folder, open: Boolean): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.card_bg)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        isClickable = true
        isFocusable = true
        setOnClickListener { showActions(item) }
        addView(label(item.name, 16f, R.color.setup_text, bold = true, top = 0))
        Workspace.describe(this@ProjectsActivity, item)?.let { addView(label(it, 14f, R.color.setup_muted_text)) }
        val metrics = Metrics(label("", 14f, R.color.setup_muted_text), label("", 14f, R.color.setup_muted_text))
        addView(metrics.size)
        addView(metrics.changes)
        visibleMetrics[item.name] = metrics
        updateMetrics(item.name)
        if (open) addView(label(getString(R.string.projects_open_work), 14f, R.color.setup_done_text))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(10) }
    }

    private fun updateMetrics(name: String) {
        val metrics = visibleMetrics[name] ?: return
        val size = sizes[name]
        metrics.size.visibility = if (size == null) View.GONE else View.VISIBLE
        if (size != null) metrics.size.text = Formatter.formatShortFileSize(this, size.total)
        val count = dirtyFiles[name] ?: 0
        metrics.changes.visibility = if (count > 0) View.VISIBLE else View.GONE
        if (count > 0) metrics.changes.text = resources.getQuantityString(R.plurals.changes_count, count, count)
    }

    /**
     * Painel de ações de um projeto. Renomear só some de vez quando a regra recusa (trabalho isolado
     * ou repositório com trabalhos ligados); Excluir, idem. A razão aparece na linha desligada.
     */
    private fun showActions(item: Workspace.Folder) {
        val name = item.name
        // Só os dois motivos que valem para renomear: outros (nome em uso, nome inválido) aparecem no diálogo.
        val renameBlock = ProjectOps.renameRefusal(name, "${name}x", listing)
            ?.takeIf { it == ProjectOps.Refusal.IS_WORKTREE || it == ProjectOps.Refusal.HAS_WORKTREES }
        val deleteBlock = ProjectOps.deleteRefusal(name, listing)
        val copyBlock = ProjectOps.duplicateRefusal(name, listing)
        val sheet = Sheet(this).title(name)
        sizes[name]?.let { s ->
            sheet.message(
                getString(
                    R.string.projects_size_detail,
                    Formatter.formatShortFileSize(this, s.total),
                    Formatter.formatShortFileSize(this, s.git),
                    Formatter.formatShortFileSize(this, s.deps),
                ),
            )
        }
        val rows = mutableListOf(
            Sheet.Row(getString(R.string.project_files)) {
                ProjectFilesFlow(
                    activity = this,
                    files = ProjectFiles(linux.rootfs, name),
                    project = name,
                    export = fileExport,
                    service = { service },
                    onModified = { reload() },
                ).browse()
            },
            Sheet.Row(
                getString(R.string.projects_rename),
                renameBlock?.let { blockReason(it, name, renaming = true) },
                enabled = renameBlock == null,
            ) { askRename(item) },
            Sheet.Row(
                getString(R.string.projects_copy),
                if (copyBlock == ProjectOps.Refusal.IS_WORKTREE) getString(R.string.projects_copy_worktree)
                else copyBlock?.let { getString(R.string.projects_gone) } ?: getString(R.string.projects_copy_desc),
                enabled = copyBlock == null,
            ) { askCopy(item) },
        )
        val installed = AgentPrefs.installedCommands(this).orEmpty()
        val agents = AgentCatalog.load(this).filter { it.command in installed }
        rows.add(0, Sheet.Row(getString(R.string.projects_conversations), getString(R.string.project_history_description)) {
            projectHistory.show(name)
        })
        if (agents.isNotEmpty()) {
            rows.add(0, Sheet.Row(getString(R.string.chat_new)) { chooseProjectAgent(name, agents) })
        }
        if (item.branch != null) {
            val changed = dirtyFiles[name] ?: 0
            val description = if (changed > 0) resources.getQuantityString(R.plurals.changes_count, changed, changed) else null
            rows.add(rows.indexOfFirst { it.title == getString(R.string.project_files) }, Sheet.Row(getString(R.string.changes_title), description) {
                startActivity(Intent(this, ChangesActivity::class.java).putExtra(ChangesActivity.EXTRA_FOLDER, name))
            })
        }
        // Dependências (node_modules, .venv…) se refazem: apagar libera espaço sem perder código.
        val deps = sizes[name]?.deps ?: 0L
        if (deps > 0L) {
            rows += Sheet.Row(
                getString(R.string.projects_deps_clean),
                getString(R.string.projects_deps_clean_desc, Formatter.formatShortFileSize(this, deps)),
                destructive = true,
            ) { askCleanDeps(item) }
        }
        rows += Sheet.Row(
            getString(R.string.projects_delete),
            deleteBlock?.let { blockReason(it, name, renaming = false) },
            enabled = deleteBlock == null,
            destructive = true,
        ) { askDelete(item) }
        sheet.rows(rows).show()
    }

    private fun chooseProjectAgent(folder: String, agents: List<AgentRecipe>) {
        val rows = agents.map { agent ->
            Sheet.Row(agent.name) {
                if (Workspace.existing(linux.rootfs, folder) != folder) {
                    toast(R.string.projects_gone)
                    reload()
                    return@Row
                }
                if (agent.hasChat) {
                    val intent = Intent(this, ChatActivity::class.java)
                        .putExtra(ChatActivity.EXTRA_AGENT_ID, agent.id)
                        .putExtra(ChatActivity.EXTRA_FOLDER, folder)
                        .putExtra(ChatActivity.EXTRA_NEW, true)
                    startActivity(intent)
                } else {
                    AppSettings(this).chatFolder = folder
                    val intent = Intent(this, MainActivity::class.java)
                        .putExtra(MainActivity.EXTRA_TITLE, agent.name)
                        .putExtra(MainActivity.EXTRA_SCRIPT, agent.launchScript(Workspace.path(folder)))
                        .putExtra(MainActivity.EXTRA_FOLDER, folder)
                        .putExtra(MainActivity.EXTRA_AGENT, agent.id)
                    startActivity(intent)
                }
            }
        }
        if (rows.size == 1) rows[0].action()
        else if (rows.isNotEmpty()) Sheet(this).title(getString(R.string.home_job_pick_agent)).rows(rows).show()
    }

    /** Texto da linha desligada: o motivo da regra (trabalhos isolados listados, quando há). */
    private fun blockReason(refusal: ProjectOps.Refusal, name: String, renaming: Boolean): String {
        val dependents = ProjectOps.dependentsOf(name, listing).joinToString(", ")
        return when (refusal) {
            ProjectOps.Refusal.IS_WORKTREE -> getString(R.string.projects_rename_worktree)
            ProjectOps.Refusal.HAS_WORKTREES ->
                if (renaming) getString(R.string.projects_rename_has_worktrees, dependents)
                else getString(R.string.projects_delete_has_worktrees, dependents)
            else -> getString(R.string.projects_gone)
        }
    }

    /** Acha as pastas de dependências do projeto (fora da principal) e pede a confirmação de apagar. */
    private fun askCleanDeps(item: Workspace.Folder) {
        val name = item.name
        if (name in openFolders() || service?.folderBusy(name) == true) {
            toast(R.string.projects_conversations_clean_open)
            return
        }
        val root = Workspace.hostPath(linux.rootfs, Workspace.path(name)).toPath()
        thread(name = "jangada-projects-info") {
            val found = runCatching { ProjectSize.depDirs(root) }.getOrDefault(emptyList())
            runOnUiThread { if (!isDestroyed) showCleanDeps(item, root, found) }
        }
    }

    private fun showCleanDeps(item: Workspace.Folder, root: Path, found: List<Path>) {
        if (found.isEmpty()) {
            toast(R.string.projects_deps_none)
            return
        }
        val shown = found.take(15).joinToString("\n") { root.relativize(it).toString() } +
            if (found.size > 15) "\n\u2026" else ""
        AlertDialog.Builder(this)
            .setTitle(R.string.projects_deps_clean)
            .setMessage(getString(R.string.projects_deps_confirm, shown))
            .setPositiveButton(R.string.projects_conversations_clean_ok) { _, _ -> cleanDeps(item, found) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Apaga as pastas de dependências (uma a uma, fora da principal) e remede o projeto. */
    private fun cleanDeps(item: Workspace.Folder, found: List<Path>) {
        val name = item.name
        // Um chat pode ter aberto no projeto depois do aviso: não apaga com trabalho aberto.
        if (name in openFolders() || service?.folderBusy(name) == true) {
            toast(R.string.projects_conversations_clean_open)
            return
        }
        thread(name = "jangada-projects-info") {
            var failed = 0
            for (dir in found) {
                // Fs.deleteTree não segue links; conta como falha se a pasta continuar existindo.
                val gone = runCatching { Fs.deleteTree(dir) }.isSuccess && !Fs.exists(dir)
                if (!gone) failed++
            }
            runOnUiThread {
                if (!isDestroyed) {
                    toast(if (failed == 0) R.string.projects_deps_cleaned else R.string.projects_deps_clean_failed)
                    sizes.remove(name)
                    reload()
                }
            }
        }
    }

    /** Pede a confirmação de excluir. Os dados (arquivos sem commit, conversas do Claude) são lidos fora da principal. */
    private fun askDelete(item: Workspace.Folder) {
        if (service == null) return noService()
        thread(name = "jangada-projects-info") {
            val dirty = dirtyCount(item)
            val history = runCatching { Projects.claudeHistoryDir(linux, item.name) != null }.getOrDefault(false)
            runOnUiThread { if (!isDestroyed) showDelete(item, dirty, history) }
        }
    }

    /** Arquivos sem commit da pasta (0 se não é repositório ou o git não respondeu). Fora da principal. */
    private fun dirtyCount(item: Workspace.Folder): Int {
        if (item.branch == null) return 0
        return runCatching {
            val status = Git.status(linux, Workspace.path(item.name))
            if (status.code == 0) Git.parseStatus(status.output).size else 0
        }.getOrDefault(0)
    }

    private fun showDelete(item: Workspace.Folder, dirty: Int, history: Boolean) {
        val name = item.name
        // Num trabalho isolado, a branch que o app criou (jangada/...) também é apagada: a tela diz qual.
        val branch = item.branch?.takeIf { item.worktreeOf != null && it.startsWith(WORKTREE_BRANCH) }
        val explain = label(
            if (branch != null) getString(R.string.projects_delete_worktree, branch)
            else getString(R.string.projects_delete_message),
            14f,
            R.color.setup_muted_text,
            top = 0,
        )
        val field = EditText(this).apply {
            hint = getString(R.string.projects_confirm_hint)
            setSingleLine(true)
        }
        val historyBox = CheckBox(this).apply {
            text = getString(R.string.projects_delete_history)
            isChecked = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(explain)
            if (dirty > 0) {
                addView(label(resources.getQuantityString(R.plurals.projects_dirty_files, dirty, dirty), 14f, R.color.setup_error_text, top = 8))
            }
            addView(field)
            if (history) addView(historyBox)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.projects_delete_title, name))
            .setView(content)
            .setPositiveButton(R.string.projects_delete_confirm, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        // O Excluir só liga com o nome exato digitado; o clique é ligado depois de mostrar o diálogo.
        dialog.setOnShowListener {
            val ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            ok.isEnabled = false
            field.doAfterTextChanged { ok.isEnabled = ProjectOps.confirmMatches(it?.toString().orEmpty(), name) }
            ok.setOnClickListener {
                val wantsHistory = history && historyBox.isChecked
                dialog.dismiss()
                startDelete(item, wantsHistory)
            }
        }
        dialog.show()
    }

    /** Fecha os chats da pasta e exclui o projeto. A regra é conferida de novo no disco (a lista pode ter mudado). */
    private fun startDelete(item: Workspace.Folder, alsoHistory: Boolean) {
        val svc = service ?: return noService()
        val name = item.name
        val started = closeAndRun(
            svc,
            name,
            work = {
                val now = Workspace.list(linux)
                val fresh = now.firstOrNull { it.name == name }
                if (fresh == null || ProjectOps.deleteRefusal(name, now) != null) {
                    Removal(Projects.Deleted.Failed(""), historyFailed = false)
                } else {
                    val deleted = Projects.delete(linux, fresh)
                    val historyFailed = if (alsoHistory && deleted is Projects.Deleted.Ok) {
                        val ids = runCatching {
                            Projects.claudeHistoryDir(linux, name)?.toFile()?.let(ChatHistory::idsIn).orEmpty()
                        }.getOrDefault(emptyList())
                        if (Projects.deleteClaudeHistory(linux, name)) {
                            LocalMessageEdits(applicationContext).removeConversations(TerminalService.CLAUDE, ids)
                            false
                        } else true
                    } else false
                    Removal(deleted, historyFailed)
                }
            },
            then = { res ->
                val removal = res.getOrNull() ?: Removal(Projects.Deleted.Failed(""), historyFailed = false)
                val deleted = removal.deleted
                // Rascunhos e ajustes do projeto somem junto (mesmo com a tela fechada).
                if (deleted is Projects.Deleted.Ok) {
                    ProjectData.removed(applicationContext, name)
                }
                if (!isDestroyed && !isFinishing) {
                    when (deleted) {
                        is Projects.Deleted.Ok -> toast(if (removal.historyFailed) R.string.projects_deleted_history_kept else R.string.projects_deleted)
                        is Projects.Deleted.Failed -> {
                            val output = deleted.output.ifBlank { getString(R.string.projects_delete_failed) }
                            AlertDialog.Builder(this)
                                .setTitle(R.string.projects_delete_failed_title)
                                .setMessage(output)
                                .setPositiveButton(android.R.string.ok, null)
                                .show()
                        }
                    }
                    reload()
                }
            },
        )
        if (!started) toast(R.string.projects_folder_busy) else toast(R.string.projects_closing)
    }

    /** Pede o novo nome. O erro aparece no campo a cada tecla; o botão só liga com um nome que serve. */
    private fun askRename(item: Workspace.Folder) {
        if (service == null) return noService()
        val name = item.name
        val field = EditText(this).apply {
            setText(name)
            setSingleLine(true)
            filters = arrayOf(InputFilter.LengthFilter(NAME_MAX))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(label(getString(R.string.projects_rename_message), 14f, R.color.setup_muted_text, top = 0))
            addView(field)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.projects_rename_title, name))
            .setView(content)
            .setPositiveButton(R.string.projects_rename_confirm, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            val ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            fun check() {
                val typed = field.text.toString().trim()
                val refusal = ProjectOps.renameRefusal(name, typed, listing)
                ok.isEnabled = refusal == null
                field.error = when (refusal) {
                    ProjectOps.Refusal.INVALID_NAME -> if (typed.isEmpty()) null else getString(R.string.chat_folder_invalid)
                    ProjectOps.Refusal.EXISTS -> getString(R.string.project_exists)
                    else -> null
                }
            }
            field.doAfterTextChanged { check() }
            check()
            ok.setOnClickListener {
                val newName = field.text.toString().trim()
                dialog.dismiss()
                startRename(name, newName)
            }
        }
        dialog.show()
    }

    /** Fecha os chats da pasta e renomeia o projeto (com as conversas do Claude). */
    private fun startRename(old: String, new: String) {
        val svc = service ?: return noService()
        val started = closeAndRun(
            svc,
            old,
            work = {
                val now = Workspace.list(linux)
                when (ProjectOps.renameRefusal(old, new, now)) {
                    null -> Projects.rename(linux, old, new)
                    ProjectOps.Refusal.EXISTS -> Projects.Renamed.EXISTS
                    else -> Projects.Renamed.FAILED
                }
            },
            then = { res ->
                val outcome = res.getOrNull() ?: Projects.Renamed.FAILED
                // Rascunhos e ajustes seguem o nome novo (mesmo com a tela fechada).
                if (outcome == Projects.Renamed.OK || outcome == Projects.Renamed.HISTORY_KEPT) {
                    ProjectData.moved(applicationContext, old, new)
                }
                if (!isDestroyed && !isFinishing) {
                    toast(
                        when (outcome) {
                            Projects.Renamed.OK -> R.string.projects_renamed
                            Projects.Renamed.HISTORY_KEPT -> R.string.projects_renamed_history_kept
                            Projects.Renamed.EXISTS -> R.string.project_exists
                            Projects.Renamed.FAILED -> R.string.projects_rename_failed
                        },
                    )
                    reload()
                }
            },
        )
        if (!started) toast(R.string.projects_folder_busy) else toast(R.string.projects_closing)
    }

    /**
     * Pede o nome da cópia (sugere "<nome>-copia") e duplica pelo serviço, com o mesmo andamento
     * do clone (Cancelar, Em segundo plano). A cópia leva tudo, também o que não está no git.
     */
    private fun askCopy(item: Workspace.Folder) {
        if (service == null) return noService()
        val name = item.name
        val taken = listing.map { it.name }
        val field = EditText(this).apply {
            setText(ProjectOps.copyName(name, getString(R.string.projects_copy_suffix), taken).orEmpty())
            setSingleLine(true)
            filters = arrayOf(InputFilter.LengthFilter(NAME_MAX))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(label(getString(R.string.projects_copy_message), 14f, R.color.setup_muted_text, top = 0))
            addView(field)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.projects_copy_title, name))
            .setView(content)
            .setPositiveButton(R.string.projects_copy_confirm, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            val ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            fun check() {
                val typed = field.text.toString().trim()
                val valid = Workspace.isValidName(typed)
                val exists = taken.any { it.equals(typed, ignoreCase = true) }
                ok.isEnabled = valid && !exists
                field.error = when {
                    typed.isEmpty() -> null
                    !valid -> getString(R.string.chat_folder_invalid)
                    exists -> getString(R.string.project_exists)
                    else -> null
                }
            }
            field.doAfterTextChanged { check() }
            check()
            ok.setOnClickListener {
                val newName = field.text.toString().trim()
                dialog.dismiss()
                startCopy(name, newName)
            }
        }
        dialog.show()
    }

    /** Começa a cópia no serviço e acompanha; terminando com a tela aberta, recarrega a lista. */
    private fun startCopy(source: String, folder: String) {
        val svc = service ?: return noService()
        val task = svc.runCopy(source, folder)
        if (task == null) {
            toast(R.string.projects_folder_busy)
            return
        }
        showCloneProgress(svc, task) { done ->
            if (done.state == TerminalService.CloneTask.State.OK) toast(R.string.projects_copied) else showCloneFailure(done)
            reload()
        }
    }

    /**
     * Fecha os chats e terminais de [folder] pelo serviço, roda [work] numa thread e entrega o
     * resultado a [then] na principal. A pasta fica ocupada até o fim, com sucesso ou falha
     * (releaseFolder é chamado sempre, mesmo com a tela fechada). Falso se a pasta já está ocupada:
     * nesse caso nada começa.
     */
    private fun <T> closeAndRun(svc: TerminalService, folder: String, work: () -> T, then: (Result<T>) -> Unit): Boolean =
        svc.closeFolder(folder) {
            thread(name = "jangada-projeto-op") {
                val result = runCatching(work)
                runOnUiThread {
                    svc.releaseFolder(folder)
                    then(result)
                }
            }
        }

    private fun noService() = toast(R.string.projects_no_service)

    private fun toast(message: Int) = Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false, top: Int = 4) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(getColor(color))
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(0f, 1.15f)
        setPadding(0, dp(top), 0, 0)
    }

    /** Resultado de excluir: o que o git/a pasta fizeram, e se as conversas do Claude ficaram. */
    private class Removal(val deleted: Projects.Deleted, val historyFailed: Boolean)

    private fun dp(value: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private companion object {
        /** Mesmo limite de [Workspace] para o nome de uma pasta. */
        const val NAME_MAX = 64

        /** Prefixo das branches dos trabalhos isolados criados pelo app (ver Worktrees). */
        const val WORKTREE_BRANCH = "jangada/"
    }
}
