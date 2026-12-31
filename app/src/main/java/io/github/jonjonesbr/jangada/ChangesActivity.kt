package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.util.Patterns
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import io.github.jonjonesbr.jangada.chat.CodeHighlight
import io.github.jonjonesbr.jangada.chat.CodeSpans
import io.github.jonjonesbr.jangada.chat.DiffReviewPrompt
import io.github.jonjonesbr.jangada.linux.Cancellation
import io.github.jonjonesbr.jangada.linux.Discard
import io.github.jonjonesbr.jangada.linux.Fs
import io.github.jonjonesbr.jangada.linux.Git
import io.github.jonjonesbr.jangada.linux.Hosting
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.ProcessEnd
import io.github.jonjonesbr.jangada.linux.Projects
import io.github.jonjonesbr.jangada.linux.ReviewRequests
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.ui.Sheet
import kotlin.concurrent.thread
import java.io.File

/**
 * Mudanças de uma pasta do projeto (git): arquivos alterados, diff de cada um e
 * commit de tudo. Cada chamada ao git roda numa thread; as views mudam só na principal.
 */
class ChangesActivity : JangadaActivity() {

    // O diff aproveita a tela toda.
    override val maxContentWidthDp = 0

    /** O que o git disse numa leitura da pasta. */
    private class State(
        val isRepo: Boolean,
        val branch: String?,
        val hasHead: Boolean,
        val changes: List<Git.Change>,
        /** Commits à frente do upstream; null sem upstream. */
        val ahead: Int?,
        /** A saída do status foi cortada: a lista não está completa. */
        val cut: Boolean = false,
        /** Endereço do origin; null = sem remoto. */
        val remote: String? = null,
        /** A branch tem upstream (só então o git conta os commits à frente). */
        val hasUpstream: Boolean = false,
        /** O git status passou do tempo limite (ver Git.run): é repositório, mas não deu para ler. */
        val timedOut: Boolean = false,
        /** O git status falhou (ex.: índice bloqueado ou corrompido): mensagem de erro real. */
        val errorMessage: String? = null,
    )

    private lateinit var linux: LinuxEnv
    /** Pasta do projeto ("" = a raiz) e o caminho dela dentro do Debian. */
    private var folder = ""
    private var cwd = ""
    private lateinit var subtitle: TextView
    private lateinit var summary: TextView
    /** Linha do repositório remoto, logo abaixo do resumo. */
    private lateinit var remoteRow: TextView
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private lateinit var commitBar: View
    private lateinit var messageField: EditText
    private lateinit var commitButton: Button
    private lateinit var selectAll: CheckBox
    private lateinit var reviewDiffButton: Button
    private lateinit var askAgentButton: Button
    /** Agente da tela de chat que abriu esta tela (null = nenhum: sem o botão de pedir o commit). */
    private var agentId: String? = null
    private val adapter = ChangesAdapter()
    private var changes: List<Git.Change> = emptyList()
    /** Caminhos que o usuário tirou do commit. Guarda os de fora, para um arquivo novo já entrar marcado. */
    private val excluded = HashSet<String>()
    private var isRepo = false
    /** Há pelo menos um commit (sem ele, o diff compara com o indexado). */
    private var hasHead = false
    /** Endereço do origin (null = sem remoto) e se a branch tem upstream. */
    private var remote: String? = null
    private var hasUpstream = false
    private var openReviewOnLoad = false
    /** Uma ação do remoto (vincular, trocar, desvincular) ou um envio está rodando. */
    private var remoteBusy = false
    /** Diálogo de progresso do envio, da criação no host ou da checagem dos hosts; fecha também se a tela for destruída no meio. */
    private var pushDialog: AlertDialog? = null
    /** Os hosts (GitHub, GitLab) estão sendo verificados para o painel de vincular: um toque por vez. */
    private var detecting = false
    /** Uma leitura está rodando; outro pedido nesse meio tempo só marca [reloadWanted]. */
    private var loading = false
    /** Pedido de leitura que chegou durante outra: roda quando ela terminar (uma thread por vez). */
    private var reloadWanted = false
    /** A primeira leitura já foi mostrada: o "Lendo as mudanças…" não volta nas releituras. */
    private var shown = false
    /** Um diff (ou a lista de uma pasta) está sendo lido: um toque por vez. */
    private var reading = false
    /** Um commit está rodando (não deixa mandar dois). */
    private var committing = false

    private val branches by lazy { BranchFlow(this, linux, ::showText, ::load) }

    /** Fundo com o efeito de toque do tema, para as linhas da lista. */
    private val selectableBackground by lazy {
        TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_changes)
        linux = LinuxEnv(this)
        // Pasta pedida; uma que sumiu (ou virou link) volta para a raiz, como no chat.
        folder = Workspace.existing(linux.rootfs, intent.getStringExtra(EXTRA_FOLDER).orEmpty())
        cwd = Workspace.path(folder)
        subtitle = findViewById(R.id.changes_subtitle)
        summary = findViewById(R.id.changes_summary)
        remoteRow = findViewById(R.id.changes_remote)
        list = findViewById(R.id.changes_list)
        empty = findViewById(R.id.changes_empty)
        commitBar = findViewById(R.id.changes_commit_bar)
        messageField = findViewById(R.id.changes_message)
        commitButton = findViewById(R.id.changes_commit)
        selectAll = findViewById(R.id.changes_select_all)
        selectAll.setOnClickListener {
            if (selectAll.isChecked) excluded.clear() else changes.mapTo(excluded) { it.path }
            selectionChanged()
        }
        reviewDiffButton = findViewById(R.id.changes_review_diff)
        askAgentButton = findViewById(R.id.changes_ask_agent)
        agentId = intent.getStringExtra(ChatActivity.EXTRA_AGENT_ID)
        openReviewOnLoad = savedInstanceState == null && intent.getBooleanExtra(EXTRA_OPEN_REVIEW, false)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ -> changes.getOrNull(position)?.let { openChange(it) } }
        findViewById<View>(R.id.changes_back).setOnClickListener { finish() }
        findViewById<View>(R.id.changes_refresh).setOnClickListener { load() }
        remoteRow.setOnClickListener { showRemote() }
        summary.setOnClickListener { if (!warnBusy(remoteBusy || committing)) branches.show(folder, cwd) }
        commitButton.setOnClickListener { commit() }
        findViewById<View>(R.id.changes_projects).setOnClickListener {
            startActivity(Intent(this, ProjectsActivity::class.java))
        }
        reviewDiffButton.setOnClickListener { confirmReviewDiff() }
        askAgentButton.setOnClickListener { askAgentToCommit() }
        messageField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = updateCommit()
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        folder = Workspace.existing(linux.rootfs, intent.getStringExtra(EXTRA_FOLDER).orEmpty())
        cwd = Workspace.path(folder)
        excluded.clear()
        agentId = intent.getStringExtra(ChatActivity.EXTRA_AGENT_ID)
        openReviewOnLoad = intent.getBooleanExtra(EXTRA_OPEN_REVIEW, false)
        load()
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    override fun onDestroy() {
        runCatching { pushDialog?.dismiss() }
        pushDialog = null
        super.onDestroy()
    }

    /**
     * Lê a pasta no git fora da thread principal e mostra o resultado. Só uma leitura roda por
     * vez (onResume, atualizar e o fim do commit podem pedir juntos); um pedido no meio de outra
     * descarta o resultado dela e lê de novo, então a tela nunca desenha uma leitura velha por cima.
     */
    private fun load() {
        if (loading) {
            reloadWanted = true
            return
        }
        // Antes da primeira leitura a tela ficaria sem nada: mostra o aviso de carregando.
        if (!shown) {
            empty.text = getString(R.string.changes_loading)
            empty.visibility = View.VISIBLE
            list.visibility = View.GONE
        }
        findViewById<View>(R.id.changes_progress).visibility = View.VISIBLE
        loading = true
        AppExecutors.io.execute {
            val read = readState()
            runOnUiThread {
                loading = false
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (reloadWanted) {
                    reloadWanted = false
                    load()
                    return@runOnUiThread
                }
                findViewById<View>(R.id.changes_progress).visibility = View.GONE
                show(read)
            }
        }
    }

    /** Lê o estado da pasta (chamar fora da thread principal). */
    private fun readState(): State {
        val hostDir = Workspace.hostPath(linux.rootfs, cwd)
        // Sem .git dentro da pasta, o git subiria para um repositório pai: não é repositório desta pasta.
        if (!Fs.exists(File(hostDir, ".git").toPath())) return State(false, null, false, emptyList(), null)
        val branch = Workspace.gitBranch(linux.rootfs, hostDir)
        val status = Git.status(linux, cwd)
        if (status.code == Git.TIMED_OUT) return State(false, branch, false, emptyList(), null, timedOut = true)
        if (status.code != 0) {
            val detail = status.output.trim().takeIf { it.isNotEmpty() }
            return State(false, branch, false, emptyList(), null, errorMessage = detail ?: getString(R.string.git_failed_title))
        }
        // Saída cortada: a última entrada pode ter vindo pela metade.
        val parsed = Git.parseStatus(status.output).let { if (status.cut) it.dropLast(1) else it }
        val hasHead = Git.run(linux, cwd, "rev-parse", "--verify", "-q", "HEAD").code == 0
        // Sem upstream o git erra: não é um problema a mostrar, só não há contagem.
        val ahead = Git.run(linux, cwd, "rev-list", "--count", "@{u}..HEAD")
            .takeIf { it.code == 0 }?.output?.trim()?.toIntOrNull()
        // Sem origin o git erra (código diferente de 0): então não há remoto.
        val remote = Git.run(linux, cwd, "remote", "get-url", "origin")
            .takeIf { it.code == 0 }?.output?.trim()?.lineSequence()?.firstOrNull()?.takeIf { it.isNotEmpty() }
        return State(
            isRepo = true,
            branch = branch,
            hasHead = hasHead,
            changes = parsed,
            ahead = ahead,
            cut = status.cut,
            remote = remote,
            hasUpstream = ahead != null,
        )
    }

    /** Mostra a leitura: título, resumo, lista ou o aviso de vazio, e o campo de commit. */
    private fun show(read: State) {
        val openReview = openReviewOnLoad
        openReviewOnLoad = false
        shown = true
        val noRepo = !read.isRepo && !read.timedOut && read.errorMessage == null
        findViewById<View>(R.id.changes_projects).visibility = if (noRepo) View.VISIBLE else View.GONE
        isRepo = read.isRepo
        hasHead = read.hasHead
        changes = read.changes
        // Arquivo que saiu da lista (commit, descarte) não volta desmarcado se mudar de novo.
        excluded.retainAll(changes.mapTo(HashSet()) { it.path })
        selectAll.visibility = if (read.isRepo && changes.size > 1) View.VISIBLE else View.GONE
        remote = read.remote
        hasUpstream = read.hasUpstream
        val showAgentActions = if (read.isRepo && changes.isNotEmpty() && agentId != null) View.VISIBLE else View.GONE
        reviewDiffButton.visibility = showAgentActions
        askAgentButton.visibility = showAgentActions
        val label = Workspace.label(folder, getString(R.string.chat_folder_root))
        subtitle.text = read.branch?.let { "$label · $it" } ?: label
        if (!read.isRepo) {
            summary.visibility = View.GONE
            remoteRow.visibility = View.GONE
            list.visibility = View.GONE
            commitBar.visibility = View.GONE
            empty.text = when {
                read.timedOut -> getString(R.string.changes_status_timeout)
                read.errorMessage != null -> read.errorMessage
                else -> getString(R.string.changes_not_repo)
            }
            empty.visibility = View.VISIBLE
            adapter.notifyDataSetChanged()
            updateCommit()
            return
        }
        val parts = mutableListOf(resources.getQuantityString(R.plurals.changes_count, changes.size, changes.size))
        if (read.cut) parts += getString(R.string.changes_list_cut)
        read.ahead?.let { parts += resources.getQuantityString(R.plurals.changes_ahead, it, it) }
        summary.text = parts.joinToString(" · ") + "\n" + getString(R.string.branch_open, read.branch ?: getString(R.string.branch_none))
        summary.visibility = View.VISIBLE
        updateRemoteRow()
        commitBar.visibility = View.VISIBLE
        val any = changes.isNotEmpty()
        list.visibility = if (any) View.VISIBLE else View.GONE
        empty.text = getString(R.string.changes_none)
        empty.visibility = if (any) View.GONE else View.VISIBLE
        adapter.notifyDataSetChanged()
        updateCommit()
        if (openReview && folder == intent.getStringExtra(EXTRA_FOLDER)) {
            showReview(ReviewRequests.repository(remote.orEmpty()))
        }
    }

    /**
     * Abre uma conversa limpa no chat do agente desta tela para revisar apenas o `git diff` atual
     * (ver [DiffReviewPrompt] e [ChatActivity.EXTRA_NEW]). A tela de mudanças fecha em seguida.
     */
    /** A revisão abre uma conversa nova no lugar da aberta: pergunta antes. */
    private fun confirmReviewDiff() {
        if (agentId == null) return
        AlertDialog.Builder(this)
            .setTitle(R.string.changes_review_diff)
            .setMessage(R.string.changes_review_diff_confirm)
            .setPositiveButton(R.string.changes_review_diff_open) { _, _ -> reviewDiffWithAgent() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun reviewDiffWithAgent() {
        val agent = agentId ?: return
        val prompt = DiffReviewPrompt.build(
            changes = changes,
            excluded = excluded,
            hasHead = hasHead,
            basePrompt = getString(R.string.changes_review_diff_prompt),
            filesHeader = getString(R.string.changes_review_diff_files),
            untrackedTag = getString(R.string.changes_untracked_short),
            untrackedNote = getString(R.string.changes_review_diff_untracked_note),
        ) { getString(R.string.chat_handoff_more, it) }
        startActivity(
            Intent(this, ChatActivity::class.java)
                .putExtra(ChatActivity.EXTRA_AGENT_ID, agent)
                .putExtra(ChatActivity.EXTRA_FOLDER, folder)
                .putExtra(ChatActivity.EXTRA_NEW, true)
                .putExtra(ChatActivity.EXTRA_READ_ONLY, true)
                .putExtra(ChatActivity.EXTRA_SEND, prompt)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }

    /**
     * Abre o chat do agente desta tela com o pedido de commit na caixa e o envia (ver ChatActivity.EXTRA_SEND).
     * A tela de mudanças sai: o chat fica no lugar dela.
     */
    private fun askAgentToCommit() {
        val agent = agentId ?: return
        startActivity(
            Intent(this, ChatActivity::class.java)
                .putExtra(ChatActivity.EXTRA_AGENT_ID, agent)
                .putExtra(ChatActivity.EXTRA_FOLDER, folder)
                .putExtra(ChatActivity.EXTRA_SEND, getString(R.string.changes_ask_agent_prompt))
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }

    /** Linha do remoto: "não vinculado", ou o endereço (sem credenciais) e, se for o caso, "ainda não enviado". */
    private fun updateRemoteRow() {
        val current = remote
        remoteRow.text = if (current == null) {
            getString(R.string.remote_none)
        } else {
            buildString {
                append("☁ ").append(Projects.displayUrl(current))
                if (!hasUpstream && hasHead) append(" · ").append(getString(R.string.remote_not_pushed))
            }
        }
        remoteRow.visibility = View.VISIBLE
    }

    /**
     * Painel do remoto. Com origin: enviar, trocar o endereço e desvincular (só tira o vínculo;
     * nada é apagado no site). Sem origin: antes confere os hosts (ver [detectHosts]).
     */
    private fun showRemote() {
        val current = remote
        if (current == null) {
            detectHosts()
            return
        }
        val rows = mutableListOf(
            Sheet.Row(
                title = getString(R.string.remote_push),
                description = getString(if (hasHead) R.string.remote_push_desc else R.string.remote_push_no_commit),
                value = Projects.displayUrl(current),
                icon = "⇡",
            ) {
                if (hasHead) push() else Toast.makeText(this, R.string.remote_push_no_commit, Toast.LENGTH_SHORT).show()
            },
            Sheet.Row(
                title = getString(R.string.remote_pull),
                description = getString(R.string.remote_pull_desc),
                icon = "⇣",
            ) { pull() },
            Sheet.Row(title = getString(R.string.remote_change), icon = "✎") { askRemoteUrl(current) },
            Sheet.Row(
                title = getString(R.string.remote_unlink),
                description = getString(R.string.remote_unlink_desc),
                icon = "✕",
                destructive = true,
            ) { confirmUnlink() },
        )
        ReviewRequests.repository(current)?.let { repo ->
            rows.add(1, Sheet.Row(
                title = getString(reviewTitle(repo.host)),
                description = getString(R.string.review_remote_desc),
                icon = "↗",
            ) { showReview(repo) })
        }
        Sheet(this).title(getString(R.string.remote_title)).rows(rows).show()
    }

    private fun reviewTitle(host: Hosting.Host) = when (host) {
        Hosting.Host.GITHUB -> R.string.review_open_pr
        Hosting.Host.GITLAB -> R.string.review_open_mr
    }

    private fun showReview(repo: ReviewRequests.Repository?) {
        if (warnBusy(remoteBusy || committing)) return
        if (repo == null || !hasHead) {
            val message = if (repo == null) R.string.review_origin else R.string.remote_push_no_commit
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            return
        }
        val preferredBase = intent.getStringExtra(EXTRA_REVIEW_BASE)
        runReviewTask(R.string.review_loading, { ReviewRequests.prepare(linux, cwd, repo, preferredBase, it) }) { result ->
            val draft = result.draft
            if (draft != null) {
                confirmReview(draft)
            } else {
                val hint = getString(R.string.review_prepare_failed, repo.host.tool)
                showText(R.string.review_failed, listOf(hint, result.error).filter { it.isNotBlank() }.joinToString("\n\n"))
            }
        }
    }

    private fun confirmReview(draft: ReviewRequests.Draft) {
        val title = EditText(this).apply {
            hint = getString(R.string.review_title)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
            setText(draft.title)
        }
        val base = EditText(this).apply {
            hint = getString(R.string.review_base)
            setSingleLine(true)
            setText(draft.base)
        }
        val body = EditText(this).apply {
            hint = getString(R.string.review_body)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
            addView(TextView(this@ChangesActivity).apply {
                text = getString(R.string.review_source, draft.branch, "${draft.repository.hostname}/${draft.repository.path}")
            })
            addView(TextView(this@ChangesActivity).apply { setText(R.string.review_title) })
            addView(title)
            addView(TextView(this@ChangesActivity).apply { setText(R.string.review_base) })
            addView(base)
            addView(body)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(reviewTitle(draft.repository.host))
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.review_submit, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val titleText = title.text.toString().trim()
            val baseText = base.text.toString().trim()
            val bodyText = body.text.toString()
            when {
                titleText.isEmpty() -> title.error = getString(R.string.review_title_required)
                baseText.isEmpty() || baseText == draft.branch -> base.error = getString(R.string.review_base_required)
                else -> {
                    dialog.dismiss()
                    submitReview(draft, baseText, titleText, bodyText)
                }
            }
        }
    }

    private fun submitReview(draft: ReviewRequests.Draft, base: String, title: String, body: String) {
        runReviewTask(
            R.string.review_creating,
            { ReviewRequests.create(linux, cwd, draft, base, title, body, it) },
            // Cancelar tarde demais: o PR/MR já existe no site, e a tela precisa dizer isso.
            showAfterCancel = { it.created },
        ) { result ->
            if (result.created) {
                val dialog = AlertDialog.Builder(this)
                    .setTitle(R.string.review_created)
                    .setMessage(result.url ?: getString(R.string.review_created_no_link))
                    .setNegativeButton(android.R.string.ok, null)
                result.url?.let { url ->
                    dialog.setPositiveButton(R.string.review_open_link) { _, _ ->
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                            .onFailure { showText(R.string.review_created, url) }
                    }
                }
                dialog.show()
            } else {
                val hint = when {
                    result.pushed -> getString(R.string.review_pushed_failed)
                    result.error.isBlank() -> getString(R.string.review_check_refs)
                    else -> Projects.authHint(result.error)?.let { getString(it) }
                }
                showText(R.string.review_failed, listOfNotNull(hint, result.error.takeIf { it.isNotBlank() }).joinToString("\n\n"))
            }
            load()
        }
    }

    /**
     * Um passo do PR/MR numa thread. Cancelar encerra o processo em curso; a tela só volta a aceitar
     * outra operação de rede quando a thread termina, para duas não rodarem juntas.
     */
    private fun <T> runReviewTask(
        title: Int,
        action: (Cancellation) -> T,
        showAfterCancel: (T) -> Boolean = { false },
        onDone: (T) -> Unit,
    ) {
        if (warnBusy(remoteBusy || committing)) return
        remoteBusy = true
        val cancellation = Cancellation()
        val progress = busyDialog(getString(title)) {
            pushDialog = null
            // Encerrar o processo pode esperar pela trava: fora da thread principal.
            thread(name = "git-review-cancel") { cancellation.cancel() }
        }
        pushDialog = progress
        thread(name = "git-review") {
            val result = runCatching { action(cancellation) }
            runOnUiThread {
                runCatching { progress.dismiss() }
                if (pushDialog === progress) pushDialog = null
                remoteBusy = false
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (cancellation.cancelled && result.getOrNull()?.let(showAfterCancel) != true) return@runOnUiThread
                result.onSuccess(onDone).onFailure {
                    showText(R.string.review_failed, getString(R.string.review_failed))
                }
            }
        }
    }

    /**
     * Confere GitHub e GitLab numa thread (pode demorar: o gh e o glab consultam o login) e abre o
     * painel de vincular. Um toque por vez.
     */
    private fun detectHosts() {
        if (detecting) return
        detecting = true
        // A checagem leva alguns segundos: o progresso aparece e fecha em todo caminho (também no onDestroy).
        val progress = busyDialog(getString(R.string.host_checking))
        pushDialog = progress
        AppExecutors.network.execute {
            val states = runCatching { Hosting.detect(linux) }
                .getOrElse { emptyMap<Hosting.Host, Hosting.Status>() }
            runOnUiThread {
                runCatching { progress.dismiss() }
                if (pushDialog === progress) pushDialog = null
                detecting = false
                if (isDestroyed || isFinishing) return@runOnUiThread
                // Um vínculo pode ter terminado nesse meio tempo: aí o painel é o do remoto vinculado.
                if (remote != null) showRemote() else showLinkSheet(states)
            }
        }
    }

    /**
     * Painel de vincular. Numa pasta (não na raiz), cada host mostra o próximo passo: criar o
     * repositório (se a ferramenta está pronta), entrar (instalada, sem login) ou instalar a
     * ferramenta. Depois, sempre, vincular um endereço que já existe.
     */
    private fun showLinkSheet(states: Map<Hosting.Host, Hosting.Status>) {
        val rows = mutableListOf<Sheet.Row>()
        // A raiz (folder vazio) e nomes que o gh leria como opção ficam só com o vincular.
        if (Hosting.canCreate(folder)) {
            for (host in Hosting.Host.entries) {
                val label = getString(host.label)
                when (states[host] ?: Hosting.Status.MISSING) {
                    Hosting.Status.READY -> rows += Sheet.Row(
                        title = getString(R.string.host_create, label),
                        description = getString(R.string.host_create_desc),
                        icon = "＋",
                    ) { chooseVisibility(host) }
                    Hosting.Status.LOGGED_OUT -> {
                        val title = getString(R.string.host_login, label)
                        rows += Sheet.Row(
                            title = title,
                            description = getString(R.string.host_login_desc),
                            icon = "🔑",
                        ) { openTerminal(title, Hosting.loginScript(host)) }
                    }
                    Hosting.Status.MISSING -> {
                        val title = getString(R.string.host_install, label)
                        rows += Sheet.Row(
                            title = title,
                            description = getString(R.string.host_install_desc, host.tool),
                            icon = "⇣",
                        ) { openTerminal(title, Hosting.installScript(host)) }
                    }
                }
            }
        }
        rows += Sheet.Row(
            title = getString(R.string.remote_link),
            description = getString(R.string.remote_link_desc),
            icon = "🔗",
        ) { askRemoteUrl(null) }
        Sheet(this).title(getString(R.string.remote_title)).rows(rows).show()
    }

    /** Visibilidade do repositório novo no [host]: privado (o primeiro, marcado) ou público. */
    private fun chooseVisibility(host: Hosting.Host) {
        Sheet(this)
            .title(getString(R.string.host_create, getString(host.label)))
            .rows(
                listOf(
                    Sheet.Row(
                        title = getString(R.string.host_private),
                        description = getString(R.string.host_private_desc),
                        icon = "🔒",
                        checked = true,
                    ) { createOnHost(host, true) },
                    Sheet.Row(
                        title = getString(R.string.host_public),
                        description = getString(R.string.host_public_desc),
                        icon = "🌐",
                    ) { createOnHost(host, false) },
                ),
            )
            .show()
    }

    /**
     * Cria o repositório no [host] para esta pasta, numa thread, com o progresso na tela. O
     * [Hosting.create] vincula o origin e, se já há commit, envia a branch. Erro: a saída do host
     * (com a dica, se reconhecida), ou o aviso de que pode ter sido criado no site sem o vínculo aqui.
     */
    private fun createOnHost(host: Hosting.Host, isPrivate: Boolean) {
        if (warnBusy(remoteBusy) || !Hosting.canCreate(folder)) return
        remoteBusy = true
        val label = getString(host.label)
        val progress = busyDialog(getString(R.string.host_creating, label))
        pushDialog = progress
        // Lidos aqui, na thread principal: a outra thread não toca nestes campos.
        val name = folder
        val withPush = hasHead
        thread(name = "host-create") {
            val out = runCatching { Hosting.create(linux, name, host, isPrivate, withPush) }
                .getOrElse { Git.Result(-1, it.message ?: "") }
            runOnUiThread {
                runCatching { progress.dismiss() }
                if (pushDialog === progress) pushDialog = null
                remoteBusy = false
                if (isDestroyed || isFinishing) return@runOnUiThread
                when (out.code) {
                    0 -> Toast.makeText(this, getString(R.string.host_created, label), Toast.LENGTH_LONG).show()
                    Hosting.NO_REMOTE -> showText(
                        R.string.host_failed,
                        listOfNotNull(getString(R.string.host_no_remote), out.shown.takeIf { it.isNotBlank() })
                            .joinToString("\n\n"),
                    )
                    else -> {
                        val hint = Projects.authHint(out.output)?.let { getString(it) }
                        val body = listOfNotNull(hint, out.shown.takeIf { it.isNotBlank() }).joinToString("\n\n")
                        showText(R.string.host_failed, body.ifBlank { getString(R.string.host_failed) })
                    }
                }
                load()
            }
        }
    }

    /** Diálogo de progresso cancelável: permite encerrar operações presas na rede. */
    private fun busyDialog(title: CharSequence, onCancel: (() -> Unit)? = null): AlertDialog {
        val builder = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(ProgressBar(this).apply {
                isIndeterminate = true
                setPadding(0, dp(16), 0, dp(16))
            })
            .setCancelable(onCancel != null)
        if (onCancel != null) {
            builder.setNegativeButton(android.R.string.cancel) { dialog, _ ->
                dialog.dismiss()
                onCancel()
            }
            builder.setOnCancelListener { onCancel() }
        }
        return builder.show()
    }

    /** Abre o terminal com [script] (instalar ou entrar num host), na pasta desta tela. Ao voltar, a tela relê. */
    private fun openTerminal(title: String, script: String) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_TITLE, title)
                .putExtra(MainActivity.EXTRA_SCRIPT, script)
                .putExtra(MainActivity.EXTRA_FOLDER, folder),
        )
    }

    /**
     * Diálogo com o endereço do remoto: vincular ([current] null, `git remote add`) ou trocar
     * (`git remote set-url`). Endereço inválido mantém o diálogo aberto com o erro no campo.
     */
    private fun askRemoteUrl(current: String?) {
        val explain = TextView(this).apply {
            text = getString(R.string.remote_link_explain)
            textSize = 14f
            setTextColor(getColor(R.color.setup_muted_text))
            setPadding(0, 0, 0, dp(8))
        }
        val field = EditText(this).apply {
            hint = getString(R.string.clone_url_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setText(current ?: "")
        }
        // Digitar de novo tira o erro do campo.
        field.doAfterTextChanged { field.error = null }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(explain)
            addView(field)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (current == null) R.string.remote_link else R.string.remote_change)
            .setView(content)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        // O OK é ligado depois de mostrar o diálogo: com endereço errado, ele fica aberto.
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val url = field.text.toString().trim()
                if (Projects.hasPassword(url)) {
                    field.error = getString(R.string.clone_url_password)
                } else if (!Projects.isCloneUrl(url)) {
                    field.error = getString(R.string.clone_url_invalid)
                } else {
                    dialog.dismiss()
                    runRemote("remote", if (current == null) "add" else "set-url", "origin", url)
                }
            }
        }
        dialog.show()
    }

    /**
     * Um comando do git que mexe no remoto, numa thread. Sucesso: aviso e a tela relê o estado.
     * Erro: a saída do git, e a tela também relê (o comando pode ter mudado algo pela metade).
     */
    private fun runRemote(vararg args: String) {
        if (warnBusy(remoteBusy)) return
        remoteBusy = true
        AppExecutors.io.execute {
            val out = runCatching { Git.run(linux, cwd, *args) }.getOrElse { Git.Result(-1, it.message ?: "") }
            runOnUiThread {
                remoteBusy = false
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (out.code == 0) {
                    Toast.makeText(this, R.string.remote_saved, Toast.LENGTH_SHORT).show()
                } else {
                    showText(R.string.git_failed_title, out.shown.ifBlank { getString(R.string.git_failed_title) })
                }
                load()
            }
        }
    }

    /**
     * `git push -u origin HEAD` numa thread, com um diálogo de progresso que não se fecha sozinho.
     * O diálogo fecha em todo caminho, até com a tela já saindo. Erro: a dica (se conhecida) e a saída.
     */
    private fun push() {
        if (warnBusy(remoteBusy)) return
        remoteBusy = true
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val activeProcess = java.util.concurrent.atomic.AtomicReference<Process?>()
        val progress = busyDialog(getString(R.string.remote_pushing)) {
            cancelled.set(true)
            runCatching { activeProcess.getAndSet(null)?.let(ProcessEnd::force) }
            remoteBusy = false
            pushDialog = null
        }
        pushDialog = progress
        thread(name = "git-push") {
            val out = if (cancelled.get()) Git.Result(-1, "") else runCatching {
                Git.runCancellable(
                    linux,
                    cwd,
                    { proc ->
                        activeProcess.set(proc)
                        if (cancelled.get()) runCatching { activeProcess.getAndSet(null)?.let(ProcessEnd::force) }
                    },
                    *Projects.SAFE_NETWORK,
                    "push",
                    "-u",
                    "origin",
                    "HEAD",
                )
            }.getOrElse { Git.Result(-1, it.message ?: "") }
            activeProcess.set(null)
            runOnUiThread {
                runCatching { progress.dismiss() }
                if (pushDialog === progress) pushDialog = null
                remoteBusy = false
                if (cancelled.get() || isDestroyed || isFinishing) return@runOnUiThread
                if (out.code == 0) {
                    Toast.makeText(this, R.string.remote_pushed, Toast.LENGTH_SHORT).show()
                } else {
                    val hint = Projects.authHint(out.output)?.let { getString(it) }
                    val body = listOfNotNull(hint, out.shown.takeIf { it.isNotBlank() }).joinToString("\n\n")
                    showText(R.string.remote_push_failed, body.ifBlank { getString(R.string.remote_push_failed) })
                }
                load()
            }
        }
    }

    /**
     * `git pull --ff-only` numa thread, como o [push]: só avança a branch, nunca junta sozinho.
     * Se a branch daqui e a do remoto se separaram, a explicação diz para pedir ao agente.
     */
    private fun pull() {
        if (warnBusy(remoteBusy)) return
        remoteBusy = true
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val activeProcess = java.util.concurrent.atomic.AtomicReference<Process?>()
        val progress = busyDialog(getString(R.string.remote_pulling)) {
            cancelled.set(true)
            runCatching { activeProcess.getAndSet(null)?.let(ProcessEnd::force) }
            remoteBusy = false
            pushDialog = null
        }
        pushDialog = progress
        thread(name = "git-pull") {
            val out = if (cancelled.get()) Git.Result(-1, "") else runCatching {
                Git.runCancellable(
                    linux,
                    cwd,
                    { proc ->
                        activeProcess.set(proc)
                        if (cancelled.get()) runCatching { activeProcess.getAndSet(null)?.let(ProcessEnd::force) }
                    },
                    *Projects.SAFE_NETWORK,
                    "pull",
                    "--ff-only",
                )
            }.getOrElse { Git.Result(-1, it.message ?: "") }
            activeProcess.set(null)
            runOnUiThread {
                runCatching { progress.dismiss() }
                if (pushDialog === progress) pushDialog = null
                remoteBusy = false
                if (cancelled.get() || isDestroyed || isFinishing) return@runOnUiThread
                if (out.code == 0) {
                    Toast.makeText(this, R.string.remote_pulled, Toast.LENGTH_SHORT).show()
                } else {
                    val hint = (Projects.authHint(out.output) ?: Projects.pullHint(out.output))?.let { getString(it) }
                    val body = listOfNotNull(hint, out.shown.takeIf { it.isNotBlank() }).joinToString("\n\n")
                    showText(R.string.remote_pull_failed, body.ifBlank { getString(R.string.remote_pull_failed) })
                }
                load()
            }
        }
    }

    /** Confirma antes de tirar o vínculo com o origin. */
    private fun confirmUnlink() {
        AlertDialog.Builder(this)
            .setTitle(R.string.remote_unlink_confirm)
            .setPositiveButton(R.string.remote_unlink) { _, _ -> runRemote("remote", "remove", "origin") }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Commit só com repositório, mudanças e mensagem; e sem outro commit rodando. */
    private fun warnBusy(busy: Boolean): Boolean {
        if (busy) Toast.makeText(this, R.string.changes_busy, Toast.LENGTH_SHORT).show()
        return busy
    }

    private fun updateCommit() {
        val selected = changes.count { it.path !in excluded }
        commitButton.isEnabled = isRepo && !committing && selected > 0 && messageField.text.isNotBlank()
        commitButton.text = if (excluded.isEmpty()) {
            getString(R.string.changes_commit)
        } else {
            getString(R.string.changes_commit_some, selected)
        }
        selectAll.isChecked = excluded.isEmpty()
    }

    /** A escolha dos arquivos mudou: a lista e o botão mostram o que entra no commit. */
    private fun selectionChanged() {
        adapter.notifyDataSetChanged()
        updateCommit()
    }

    /** O commit dos arquivos marcados (ver [Git.commit]), numa thread. Erro: a saída; sucesso: o hash e a lista recarregada. */
    private fun commit() {
        val message = messageField.text.toString().trim()
        // Tudo marcado: null, para entrar também o que não coube numa lista cortada.
        val selected = if (excluded.isEmpty()) null else changes.filter { it.path !in excluded }
        if (committing || message.isEmpty() || changes.isEmpty() || selected?.isEmpty() == true) return
        committing = true
        updateCommit()
        AppExecutors.io.execute {
            val done = Git.commit(linux, cwd, message, selected)
            val hash = if (done.code == 0) Git.run(linux, cwd, "rev-parse", "--short", "HEAD").output.trim() else ""
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                committing = false
                if (done.code == 0) {
                    messageField.setText("")
                    Toast.makeText(this, getString(R.string.changes_committed, hash), Toast.LENGTH_SHORT).show()
                    load()
                } else {
                    val identity = Git.identityMissing(done.output)
                    if (identity) {
                        // Sem nome/e-mail, o commit não tem saída pela tela: pede aqui e repete.
                        showIdentityDialog(done.shown)
                    } else {
                        showText(R.string.git_failed_title, done.shown.ifBlank { getString(R.string.git_failed_title) })
                    }
                    // O add pode ter mudado o índice: a lista mostra o estado de agora.
                    load()
                    updateCommit()
                }
            }
        }
    }

    /**
     * Pede nome e e-mail do git, grava em `--global` e repete o commit que falhou.
     * [details] é a saída do git, mostrada abaixo da explicação.
     */
    private fun showIdentityDialog(details: String) {
        val nameField = EditText(this).apply {
            hint = getString(R.string.changes_identity_name)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine()
        }
        val emailField = EditText(this).apply {
            hint = getString(R.string.changes_identity_email)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setSingleLine()
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(nameField)
            addView(emailField)
        }
        val body = getString(R.string.changes_identity_message) +
            details.takeIf { it.isNotBlank() }?.let { "\n\n$it" }.orEmpty()
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.changes_identity_title)
            .setMessage(body)
            .setView(content)
            .setPositiveButton(R.string.changes_identity_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = nameField.text.toString().trim()
                val email = emailField.text.toString().trim()
                when {
                    name.isEmpty() -> nameField.error = getString(R.string.changes_identity_invalid)
                    !Patterns.EMAIL_ADDRESS.matcher(email).matches() ->
                        emailField.error = getString(R.string.changes_identity_invalid)
                    else -> {
                        dialog.dismiss()
                        saveIdentity(name, email)
                    }
                }
            }
        }
        dialog.show()
        nameField.requestFocus()
    }

    /** Grava nome e e-mail no git global (fora da thread principal) e repete o commit pendente. */
    private fun saveIdentity(name: String, email: String) {
        committing = true
        updateCommit()
        AppExecutors.io.execute {
            val named = Git.run(linux, cwd, "config", "--global", "user.name", name)
            val mailed = if (named.code == 0) {
                Git.run(linux, cwd, "config", "--global", "user.email", email)
            } else {
                named
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                committing = false
                if (mailed.code == 0) {
                    commit()
                } else {
                    showText(R.string.git_failed_title, mailed.shown.ifBlank { getString(R.string.git_failed_title) })
                    updateCommit()
                }
            }
        }
    }

    /** Toque numa linha: pasta não rastreada mostra os arquivos dela; o resto, o diff. */
    private fun openChange(change: Git.Change) {
        if (change.isUntrackedDir) showFolderFiles(change.path) else showDiff(change)
    }

    /**
     * Diff do arquivo, numa thread. Renomeação compara os dois caminhos (-M). Sem commit
     * ainda, compara com o indexado e com o não indexado.
     */
    private fun showDiff(change: Git.Change) {
        if (warnBusy(reading)) return
        reading = true
        val head = hasHead
        val paths = listOfNotNull(change.from, change.path).toTypedArray()
        AppExecutors.io.execute {
            val result = when {
                change.code == "??" -> Git.run(linux, cwd, "diff", "--no-index", "--", "/dev/null", change.path)
                head -> Git.run(linux, cwd, "--literal-pathspecs", "diff", "-M", "HEAD", "--", *paths)
                else -> {
                    val staged = Git.run(linux, cwd, "--literal-pathspecs", "diff", "--cached", "-M", "--", *paths)
                    if (staged.code != 0) {
                        showDiffResult(change, staged, noIndex = false)
                        return@execute
                    }
                    val unstaged = Git.run(linux, cwd, "--literal-pathspecs", "diff", "--", *paths)
                    if (unstaged.code != 0) {
                        showDiffResult(change, unstaged, noIndex = false)
                        return@execute
                    }
                    Git.Result(0, staged.output + unstaged.output, staged.cut || unstaged.cut)
                }
            }
            showDiffResult(change, result, noIndex = change.code == "??")
        }
    }

    /** Mostra o resultado na UI e deixa explícito quando o Git falhou. */
    private fun showDiffResult(change: Git.Change, result: Git.Result, noIndex: Boolean) {
        runOnUiThread {
            reading = false
            if (isDestroyed || isFinishing) return@runOnUiThread
            if (Git.diffFailed(result.code, noIndex, result.output)) {
                showText(R.string.git_failed_title, result.shown.ifBlank { getString(R.string.git_failed_title) })
            } else showDiffDialog(change, result.output, result.cut)
        }
    }

    /**
     * Pasta não rastreada: os arquivos dela (sem os ignorados), até [MAX_FOLDER_FILES]. Tocar
     * num arquivo mostra o conteúdo dele como diff.
     */
    private fun showFolderFiles(dir: String) {
        if (warnBusy(reading)) return
        reading = true
        AppExecutors.io.execute {
            val result = Git.run(linux, cwd, "--literal-pathspecs", "ls-files", "--others", "--exclude-standard", "-z", "--", dir)
            // Saída cortada: a última entrada pode ter vindo pela metade.
            val all = Git.parseNul(result.output).let { if (result.cut) it.dropLast(1) else it }
            runOnUiThread {
                reading = false
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (result.code != 0) {
                    showText(R.string.git_failed_title, result.shown.ifBlank { getString(R.string.git_failed_title) })
                    return@runOnUiThread
                }
                val files = all.take(MAX_FOLDER_FILES)
                val rows = files.map { path ->
                    Sheet.Row(title = path.removePrefix(dir).ifEmpty { path }) { showDiff(Git.Change(path, "??")) }
                }.toMutableList()
                if (result.cut || all.size > files.size) rows += Sheet.Row(title = getString(R.string.changes_diff_cut), enabled = false) {}
                Sheet(this).title(dir).rows(rows).show()
            }
        }
    }

    /** O diff num painel de tela cheia, com copiar e descartar as mudanças do arquivo. */
    private fun showDiffDialog(change: Git.Change, output: String, cut: Boolean) {
        val path = change.path
        val lines = output.lines().dropLastWhile { it.isEmpty() }
        val spanned = SpannableStringBuilder()
        val painter = CodeSpans(this)
        val syntax = CodeHighlight.forFile(path)
        var tokensLeft = CodeSpans.MAX_TOKENS
        for (line in lines.take(MAX_DIFF_LINES)) {
            val start = spanned.length
            spanned.append(line).append('\n')
            val code = isDiffCode(line)
            val background = if (!code) null else when (line[0]) {
                '+' -> R.color.diff_added_bg
                '-' -> R.color.diff_removed_bg
                else -> null
            }
            background?.let {
                spanned.setSpan(BackgroundColorSpan(getColor(it)), start, spanned.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (code && syntax != null && tokensLeft > 0) {
                // O sinal continua com a cor da mudança; o código ganha as cores da linguagem.
                spanned.setSpan(ForegroundColorSpan(getColor(diffColor(line))), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                spanned.setSpan(ForegroundColorSpan(getColor(R.color.setup_text)), start + 1, spanned.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val tokens = CodeHighlight.tokens(line.substring(1), syntax, tokensLeft)
                painter.add(spanned, start + 1, tokens)
                tokensLeft -= tokens.size
            } else {
                spanned.setSpan(ForegroundColorSpan(getColor(diffColor(line))), start, spanned.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        if (lines.size > MAX_DIFF_LINES || cut) spanned.append(getString(R.string.changes_diff_cut)).append('\n')
        if (lines.isEmpty()) spanned.append(getString(R.string.changes_diff_empty))
        val view = TextView(this).apply {
            text = spanned
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(getColor(R.color.setup_muted_text))
            setTextIsSelectable(true)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            // Linhas longas rolam para o lado, sem quebrar o código.
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val density = resources.displayMetrics.density
        fun button(text: Int, color: Int) = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            setText(text)
            isAllCaps = false
            textSize = 14f
            minHeight = (48 * density).toInt()
            setTextColor(getColor(color))
        }
        val copy = button(R.string.changes_diff_copy, R.color.accent_text)
        val discard = button(R.string.changes_discard, R.color.setup_error_text)
        val close = button(android.R.string.ok, R.color.setup_muted_text)
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * density).toInt(), (8 * density).toInt(), (16 * density).toInt(), (8 * density).toInt())
            addView(copy, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(discard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(close, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        val sheet = Sheet(this)
            .title(path)
            .scrollingContent(ScrollView(this).apply {
                addView(HorizontalScrollView(this@ChangesActivity).apply { addView(view) })
            })
            .footer(footer)
            .fillScreen()
            .show()
        copy.setOnClickListener { copyDiff(spanned.toString()) }
        close.setOnClickListener { sheet?.dismiss() }
        discard.setOnClickListener { confirmDiscard(change) { sheet?.dismiss() } }
    }

    private fun copyDiff(text: String) {
        val copied = runCatching {
            getSystemService(android.content.ClipboardManager::class.java)
                ?.setPrimaryClip(android.content.ClipData.newPlainText(getString(R.string.changes_diff_copy), text))
        }.isSuccess
        Toast.makeText(this, if (copied) R.string.chat_copied else R.string.chat_copy_failed, Toast.LENGTH_SHORT).show()
    }

    /** Descartar é destrutivo: confirma antes e só então roda o git fora da thread principal. */
    private fun confirmDiscard(change: Git.Change, close: () -> Unit) {
        val refusal = when (Discard.refusal(change, hasHead)) {
            Discard.Refusal.RENAME -> R.string.changes_discard_rename
            Discard.Refusal.NO_HEAD -> R.string.changes_discard_no_head
            null -> null
        }
        if (refusal != null) {
            Toast.makeText(this, refusal, Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.changes_discard_title, change.path))
            .setMessage(R.string.changes_discard_message)
            .setPositiveButton(R.string.changes_discard) { _, _ -> discard(change, close) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun discard(change: Git.Change, close: () -> Unit) {
        AppExecutors.io.execute {
            val result = Discard.run(linux, cwd, change)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (result.code == 0) {
                    close()
                    Toast.makeText(this, R.string.changes_discarded, Toast.LENGTH_SHORT).show()
                    load()
                } else {
                    showText(R.string.git_failed_title, result.shown.ifBlank { getString(R.string.changes_discard_failed) })
                }
            }
        }
    }

    /** Linha de código do diff (nova, tirada ou igual), e não um cabeçalho dele. */
    private fun isDiffCode(line: String): Boolean =
        line.isNotEmpty() && line[0] in "+- " && !line.startsWith("+++") && !line.startsWith("---")

    /** Cor de uma linha do diff. Os cabeçalhos "+++" e "---" ficam cinza, como o resto. */
    private fun diffColor(line: String): Int = when {
        line.startsWith("+++") || line.startsWith("---") -> R.color.setup_muted_text
        line.startsWith("+") -> R.color.setup_done_text
        line.startsWith("-") -> R.color.setup_error_text
        line.startsWith("@@") -> R.color.accent_text
        else -> R.color.setup_muted_text
    }

    /** Texto longo (saída do git) numa caixa que se pode selecionar e copiar. */
    private fun showText(title: Int, body: String) {
        val view = TextView(this).apply {
            text = body
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(getColor(R.color.setup_text))
            setTextIsSelectable(true)
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /** Rótulo do tipo de mudança, pelo código do git. */
    private fun labelOf(code: String): Int = when {
        code == "??" -> R.string.changes_untracked
        'D' in code -> R.string.changes_deleted
        'A' in code -> R.string.changes_added
        'R' in code -> R.string.changes_renamed
        else -> R.string.changes_modified
    }

    private fun dp(value: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    /** Uma linha por arquivo: entra ou não no commit, rótulo do tipo e caminho; 48dp de altura no mínimo. */
    private class ChangeRowHolder(val check: CheckBox, val badge: TextView, val path: TextView)

    private inner class ChangesAdapter : BaseAdapter() {
        override fun getCount() = changes.size
        override fun getItem(position: Int): Any = changes[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val change = changes[position]
            val view = convertView ?: LinearLayout(this@ChangesActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setPadding(dp(8), 0, dp(16), 0)
                setBackgroundResource(selectableBackground)
                val check = CheckBox(this@ChangesActivity).apply {
                    minWidth = dp(48)
                    minHeight = dp(48)
                    // Sem foco: o toque no resto da linha continua abrindo o diff.
                    isFocusable = false
                }
                val badge = TextView(this@ChangesActivity).apply {
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(getColor(R.color.accent_text))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { marginEnd = dp(12) }
                }
                val path = TextView(this@ChangesActivity).apply {
                    textSize = 14f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                    setTextColor(getColor(R.color.setup_text))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                addView(check)
                addView(badge)
                addView(path)
                tag = ChangeRowHolder(check, badge, path)
            }
            val holder = view.tag as ChangeRowHolder
            holder.badge.text = getString(labelOf(change.code))
            holder.path.text = change.from?.let { "$it → ${change.path}" } ?: change.path
            holder.check.contentDescription = getString(R.string.changes_include, change.path)
            holder.check.isChecked = change.path !in excluded
            holder.check.setOnClickListener {
                if (holder.check.isChecked) excluded -= change.path else excluded += change.path
                selectionChanged()
            }
            return view
        }
    }

    companion object {
        /** Pasta do projeto a mostrar ("" = a raiz dos projetos). */
        const val EXTRA_FOLDER = "folder"
        internal const val EXTRA_OPEN_REVIEW = "open_review"
        internal const val EXTRA_REVIEW_BASE = "review_base"
        /** Acima disso o diff é cortado (a tela não precisa de mais). */
        private const val MAX_DIFF_LINES = 3000
        /** Arquivos mostrados de uma pasta não rastreada. */
        private const val MAX_FOLDER_FILES = 500
    }
}
