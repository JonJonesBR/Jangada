package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.termux.terminal.TerminalSession
import io.github.jonjonesbr.jangada.chat.ChatState
import io.github.jonjonesbr.jangada.chat.chatState
import io.github.jonjonesbr.jangada.linux.Git
import io.github.jonjonesbr.jangada.linux.JobMemory
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.linux.WorktreeOverlap
import io.github.jonjonesbr.jangada.ui.HomeMemoryRenderer
import io.github.jonjonesbr.jangada.ui.showBatchSelection
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Controlador da seção "Em andamento" da [HomeActivity]: lista de trabalhos e terminais,
 * filtros de pasta, memória dos agentes e leitura de revisão git (worktrees).
 */
internal class HomeJobsController(
    private val activity: HomeActivity,
    private val newJobFlow: NewJobFlow,
    private val onRenderLanStatus: () -> Unit,
    private val onMemoryShortChanged: (Boolean) -> Unit,
) {
    class Views(
        val sessionsList: LinearLayout,
        val runningTitle: TextView,
        val closeChatsButton: Button,
        /** Fileira de filtros da lista de trabalhos (aparece com 4 ou mais linhas). */
        val filterRow: View,
        val filterChips: LinearLayout,
        /** Botão "＋ Novo trabalho" e a frase de lista vazia, que fica acima dele. */
        val newJobButton: Button,
        val projectActionsRow: View,
        val jobsEmpty: TextView,
        /** Bloco de memória (acima dos filtros): as três partes da barra e o texto. */
        val memoryBlock: View,
        val memoryAgents: View,
        val memoryOther: View,
        val memoryFree: View,
        val memoryText: TextView,
        val memoryFit: TextView,
        val memoryLegend: View,
        val legendAgents: TextView,
        val legendOther: TextView,
        val legendFree: TextView,
    )

    private lateinit var views: Views

    /**
     * Linha de cada trabalho com chat (chave de [TerminalService.chatKey]), da última vez que a lista
     * foi desenhada: o texto de detalhe de memória e a descrição base da linha.
     */
    private class JobDetail(val detail: TextView, val row: View, val baseDescription: String)
    private val jobDetails = HashMap<String, JobDetail>()

    /** Linha "pronto para revisar" de cada trabalho com chat (chave de chatKey), como [jobDetails]. */
    private class ReviewRow(val text: TextView, val button: Button, val folder: String, val state: ChatState) {
        /** Texto "+N commits · M sem commit" enquanto a linha mostra; null quando não mostra. */
        var line: String? = null
    }
    private val reviewRows = HashMap<String, ReviewRow>()
    /** Último instante em que cada pasta foi lida pelo git, e o resultado (null = nada a mostrar). */
    private val reviewRead = HashMap<String, Long>()
    private val reviewResults = HashMap<String, ReviewReady.Review?>()
    /** Pastas pedidas e ainda não lidas; uma leitura roda por vez ([reviewing]). */
    private val reviewPending = HashSet<String>()
    private val reviewing = AtomicBoolean(false)
    /** Muda ao pausar a tela: descarta a leitura que terminar depois. */
    private var reviewGen = 0

    /** Filtro da lista de trabalhos; não é salvo. */
    private var jobFilter: JobFilter = JobFilter.All
    /** Chaves das linhas da lista de trabalhos na ordem (ver [renderSessions]). */
    private var drawnSessionKeys: List<String> = emptyList()
    /** Views das linhas desenhadas, na mesma ordem de [drawnSessionKeys], para reaproveitar. */
    private val sessionRowViews = ArrayList<View>()
    /** Estados dos trabalhos na última vez que a lista foi desenhada. */
    private var drawnJobStates: List<Pair<String, ChatState>> = emptyList()
    /** Muda ao iniciar nova leitura ou pausar a tela: descarta resultado velho de [renderMemory]. */
    private var memoryGen = 0

    /**
     * Confere a lista de trabalhos enquanto há chat aberto (o estado muda sem aviso). Só
     * redesenha se algum estado mudou: refazer as linhas no meio de um toque o perderia.
     */
    private val jobsTicker = Runnable {
        if (jobStates() != drawnJobStates) {
            renderSessions()
        } else {
            renderMemory()
            requestReviews(emptySet())
            scheduleJobsTick()
        }
    }

    private val memoryRenderer by lazy {
        HomeMemoryRenderer(
            context = activity,
            memoryBlock = views.memoryBlock,
            memoryAgents = views.memoryAgents,
            memoryOther = views.memoryOther,
            memoryFree = views.memoryFree,
            memoryLegend = views.memoryLegend,
            legendAgents = views.legendAgents,
            legendOther = views.legendOther,
            legendFree = views.legendFree,
            memoryText = views.memoryText,
            memoryFit = views.memoryFit,
            onHide = ::hideMemory,
            onShortChanged = onMemoryShortChanged,
        )
    }

    fun bind(views: Views) {
        this.views = views
        views.closeChatsButton.setOnClickListener { showCloseChats() }
    }

    fun onPause() {
        memoryGen++
        reviewGen++
        activity.mainHandler.removeCallbacks(jobsTicker)
    }

    fun onStop() {
        activity.mainHandler.removeCallbacks(jobsTicker)
    }

    fun onDestroy() {
        memoryGen++
        reviewGen++
        activity.mainHandler.removeCallbacks(jobsTicker)
    }

    /** Esconde o bloco de memória e tira o alerta de pouca memória do bloco Sistema. */
    private fun hideMemory() {
        views.memoryBlock.visibility = View.GONE
        onMemoryShortChanged(false)
    }

    // ---- Sessões ----

    /**
     * Lista de trabalhos: uma linha por chat aberto (agente, pasta e estado), depois os
     * terminais. Com 4 ou mais linhas, aparece a fileira de filtros acima.
     */
    fun renderSessions() {
        onRenderLanStatus()
        jobDetails.clear()
        reviewRows.clear()
        val jobs = orderedJobs()
        val sessions = activity.service?.sessions.orEmpty()
        val folders = (jobs.map { it.first.folder } + sessions.map { folderOf(it.mHandle) }).distinct()
        // Com 4 ou mais linhas, os filtros aparecem. Sem eles, volta a "Todos" (e a pasta que sumiu também).
        val totalRows = jobs.size + sessions.size
        val filtering = totalRows >= HomeJobsState.FILTER_MIN_ROWS
        jobFilter = HomeJobsState.resolveActiveFilter(jobFilter, totalRows, folders.toSet())
        views.filterRow.visibility = if (filtering) View.VISIBLE else View.GONE
        if (filtering) drawFilters(folders)
        val filter = jobFilter

        val shownJobs = jobs.filter { (slot, state) ->
            HomeJobsState.inFilter(filter, isTerminal = false, waitingPermission = state == ChatState.WAITING, folder = slot.folder)
        }
        val shownSessions = sessions.filter { session ->
            // Terminal nunca entra em "Esperando você".
            HomeJobsState.inFilter(filter, isTerminal = true, waitingPermission = false, folder = folderOf(session.mHandle))
        }
        // Chave de cada linha na ordem da tela: trabalho (chatKey) e depois terminal ("term:handle").
        val keys = shownJobs.map { (slot, _) -> TerminalService.chatKey(slot.agentId, slot.folder) } +
            shownSessions.map { "term:" + it.mHandle }
        // Mesma sequência: reaproveita as linhas e só reaplica os valores (sem recriar views).
        val reuse = keys == drawnSessionKeys && sessionRowViews.size == keys.size
        if (!reuse) {
            views.sessionsList.removeAllViews()
            sessionRowViews.clear()
        }
        val inflater = LayoutInflater.from(activity)
        var index = 0
        for ((slot, state) in shownJobs) {
            val row = if (reuse) sessionRowViews[index] else inflater.inflate(R.layout.item_session, views.sessionsList, false)
            bindJobRow(row, slot, state)
            if (!reuse) {
                sessionRowViews.add(row)
                views.sessionsList.addView(row)
            }
            index++
        }
        for (session in shownSessions) {
            val row = if (reuse) sessionRowViews[index] else inflater.inflate(R.layout.item_session, views.sessionsList, false)
            bindTerminalRow(row, session)
            if (!reuse) {
                sessionRowViews.add(row)
                views.sessionsList.addView(row)
            }
            index++
        }
        drawnSessionKeys = keys
        // Trabalho que mudou de estado desde a última lista é relido no git (ver requestReviews).
        val drawnBefore = drawnJobStates.toMap()
        val changed = jobs.filter { (slot, state) -> drawnBefore[TerminalService.chatKey(slot.agentId, slot.folder)] != state }
            .mapTo(HashSet()) { it.first.folder }
        drawnJobStates = jobs.map { (slot, state) -> TerminalService.chatKey(slot.agentId, slot.folder) to state }
        renderJobsSection()
        scheduleJobsTick()
        renderMemory()
        requestReviews(changed)
    }

    /** Preenche uma linha de trabalho (chat): título, descrição, botões e os mapas usados por [renderMemory]. */
    private fun bindJobRow(row: View, slot: TerminalService.ChatSlot, state: ChatState) {
        val name = activity.recipes.firstOrNull { it.id == slot.agentId }?.name ?: activity.getString(R.string.chat_title)
        row.findViewById<TextView>(R.id.session_title).text = jobLabel(name, slot.folder, state)
        val folderLabel = Workspace.label(slot.folder, activity.getString(R.string.home_filter_root))
        val baseDescription = activity.getString(
            R.string.home_job_description,
            name,
            folderLabel,
            stateText(activity, state),
        )
        row.contentDescription = baseDescription
        // O detalhe nasce escondido: só aparece com relatório de memória (ver renderJobDetails).
        // O texto padrão do layout fica para as linhas de terminal, que não têm memória a mostrar.
        val detail = row.findViewById<TextView>(R.id.session_detail)
        detail.visibility = View.GONE
        detail.text = ""
        jobDetails[TerminalService.chatKey(slot.agentId, slot.folder)] =
            JobDetail(detail, row, baseDescription)
        row.setOnClickListener { activity.openChat(slot.agentId, slot.folder) }
        val reviewKey = TerminalService.chatKey(slot.agentId, slot.folder)
        val changesButton = row.findViewById<Button>(R.id.session_changes)
        changesButton.contentDescription = activity.getString(R.string.home_job_changes_desc, name, folderLabel)
        reviewRows[reviewKey] = ReviewRow(row.findViewById(R.id.session_review), changesButton, slot.folder, state)
        changesButton.setOnClickListener { openChanges(slot.agentId, slot.folder) }
        applyReview(reviewKey)
        val closeButton = row.findViewById<Button>(R.id.session_close)
        closeButton.contentDescription = activity.getString(R.string.home_job_close_desc, name, folderLabel)
        closeButton.setOnClickListener {
            // Trabalho rodando ou esperando você para na hora: pergunta antes. Parado ou pronto fecha direto.
            val now = chatState(slot.chat)
            if (now == ChatState.WORKING || now == ChatState.WAITING) confirmCloseJob(slot.agentId, slot.folder)
            else activity.service?.closeChat(slot.agentId, slot.folder)
        }
    }

    /**
     * Preenche uma linha de terminal. Ela usa o mesmo layout das linhas de trabalho, mas mostra o
     * detalhe padrão e não tem revisão nem Mudanças: tudo isso volta ao estado certo ao reaproveitar.
     */
    private fun bindTerminalRow(row: View, session: TerminalSession) {
        val sessionName = session.mSessionName ?: TerminalService.DEFAULT_TITLE
        val title = sessionName + chatFolderSuffix(folderOf(session.mHandle))
        row.findViewById<TextView>(R.id.session_title).text = title
        row.contentDescription = "$title, ${activity.getString(R.string.session_back)}"
        row.findViewById<TextView>(R.id.session_detail).apply {
            text = activity.getString(R.string.session_back)
            visibility = View.VISIBLE
        }
        row.findViewById<TextView>(R.id.session_review).apply {
            text = ""
            visibility = View.GONE
        }
        row.findViewById<Button>(R.id.session_changes).apply {
            contentDescription = null
            visibility = View.GONE
            setOnClickListener(null)
        }
        row.setOnClickListener { activity.showSession(session.mHandle) }
        row.findViewById<Button>(R.id.session_close).apply {
            contentDescription = activity.getString(
                R.string.home_job_close_desc,
                sessionName,
                Workspace.label(folderOf(session.mHandle), activity.getString(R.string.home_filter_root)),
            )
            setOnClickListener { activity.service?.closeSession(session.mHandle) }
        }
    }

    /**
     * Bloco de memória (acima da lista): quanto os agentes usam, o resto dos apps e o livre, com o
     * que dá para usar antes de o Android fechar apps, e a previsão para mais um agente. Também põe o
     * detalhe de memória em cada linha de trabalho. Some sem agente aberto ou sem o Linux pronto.
     * Chamado a cada atualização da lista e pelo [jobsTicker] (lê os relatórios fora da thread
     * principal via [MemoryWatch.readUsageByKey] e atualiza a tela na volta).
     */
    private fun renderMemory() {
        val svc = activity.service
        if (svc == null || svc.chats.isEmpty() || !activity.linux.isReady) {
            memoryGen++
            hideMemory()
            return
        }
        val gen = ++memoryGen
        svc.memoryWatch.readUsageByKey { usage ->
            if (gen != memoryGen || activity.paused || activity.isDestroyed || activity.isFinishing) return@readUsageByKey
            val current = activity.service ?: return@readUsageByKey
            if (current.chats.isEmpty() || !activity.linux.isReady) {
                hideMemory()
                return@readUsageByKey
            }
            applyMemory(current, usage)
        }
    }

    /** Desenha o bloco de memória e o detalhe das linhas com o mapa já lido fora da thread principal. */
    private fun applyMemory(svc: TerminalService, usage: Map<String, JobMemory.Usage?>) {
        renderJobDetails(svc, usage)
        memoryRenderer.apply(svc, usage, activity.recipes)
    }

    /** Texto de detalhe de cada linha de trabalho e a descrição da linha (só troca o que mudou). */
    private fun renderJobDetails(svc: TerminalService, usage: Map<String, JobMemory.Usage?>) {
        for ((key, job) in jobDetails) {
            val slot = svc.chats[key] ?: continue
            val memory = jobMemoryText(activity, slot.chat, usage[key])
            // Sem relatório de memória a linha fica só com o estado; o convite repetido não diz nada.
            if (memory == null) {
                if (job.detail.visibility != View.GONE) job.detail.visibility = View.GONE
                if (job.detail.text.isNotEmpty()) job.detail.text = ""
                setRowDescription(key, job, null)
                continue
            }
            if (job.detail.visibility != View.VISIBLE) job.detail.visibility = View.VISIBLE
            if (job.detail.text.toString() != memory) job.detail.text = memory
            setRowDescription(key, job, memory)
        }
    }

    /**
     * Trabalhos abertos com o estado, na ordem da lista: Esperando você, Trabalhando, Pronto e
     * Parado (a ordem dos chats se mantém dentro de cada grupo). Só na thread principal.
     */
    private fun orderedJobs(): List<Pair<TerminalService.ChatSlot, ChatState>> =
        HomeJobsState.orderedJobs(
            activity.service?.chats?.values?.toList().orEmpty(),
            stateOf = { chatState(it.chat) },
        )

    /** Linha de um trabalho. "Esperando você" sai com o estado em negrito e na cor de destaque. */
    private fun jobLabel(name: String, folder: String, state: ChatState): CharSequence {
        val text = jobTitle(activity, name, folder, state)
        if (state != ChatState.WAITING) return text
        // jobTitle termina sempre com o texto do estado: ele é o trecho que recebe o destaque.
        val start = text.length - stateText(activity, state).length
        val accent = activity.getColor(R.color.accent_text)
        return SpannableString(text).apply {
            setSpan(ForegroundColorSpan(accent), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(StyleSpan(Typeface.BOLD), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /**
     * Seção "Em andamento": o título, a frase de lista vazia e o botão Novo trabalho. O botão
     * aparece com o Linux pronto e pelo menos um agente instalado (com chat ou só terminal); sem
     * trabalho aberto, a frase fica acima dele (a seção não some).
     */
    fun renderJobsSection() {
        val agents = newJobFlow.jobAgents()
        val ready = activity.linux.isReady
        val canStart = ready && agents.isNotEmpty()
        val svc = activity.service
        val hasJobs = svc != null && (svc.chats.isNotEmpty() || svc.sessions.isNotEmpty())
        views.runningTitle.visibility = if (hasJobs || canStart) View.VISIBLE else View.GONE
        views.closeChatsButton.visibility = if (svc?.chats?.isNotEmpty() == true) View.VISIBLE else View.GONE
        views.newJobButton.visibility = if (canStart) View.VISIBLE else View.GONE
        views.projectActionsRow.visibility = if (canStart) View.VISIBLE else View.GONE
        // Sem o serviço ainda não se sabe se há trabalho: a frase só aparece depois da conexão.
        views.jobsEmpty.visibility = if (canStart && svc != null && !hasJobs) View.VISIBLE else View.GONE
    }

    private fun showCloseChats() {
        val svc = activity.service ?: return
        showBatchSelection(
            activity, R.string.home_close_chats_title, R.string.batch_close_selection, orderedJobs(),
            label = { (slot, state) ->
                val name = activity.recipes.firstOrNull { it.id == slot.agentId }?.name ?: activity.getString(R.string.chat_title)
                jobLabel(name, slot.folder, state)
            },
        ) { selected ->
            AlertDialog.Builder(activity)
                .setTitle(activity.resources.getQuantityString(R.plurals.home_close_chats_selected, selected.size, selected.size))
                .setMessage(R.string.home_close_chats_message)
                .setPositiveButton(R.string.home_close_job_confirm) { _, _ ->
                    if (activity.service !== svc) return@setPositiveButton
                    for ((slot, _) in selected) {
                        if (svc.chat(slot.agentId, slot.folder) === slot.chat) svc.closeChat(slot.agentId, slot.folder)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    /** Fechar um trabalho que está rodando: avisa que o agente para (a conversa fica no histórico). */
    private fun confirmCloseJob(agentId: String, folder: String) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.home_close_job_title)
            .setMessage(R.string.home_close_job_message)
            .setPositiveButton(R.string.home_close_job_confirm) { _, _ -> activity.service?.closeChat(agentId, folder) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Descrição da linha: o nome, a revisão (se mostra) e a memória (se houver). Só troca o que mudou. */
    private fun setRowDescription(key: String, job: JobDetail, memory: String?) {
        val review = reviewRows[key]?.line?.let { "$it, ${activity.getString(R.string.home_review_ready)}" }
        val description = listOfNotNull(job.baseDescription, review, memory).joinToString(" ")
        if (job.row.contentDescription?.toString() != description) job.row.contentDescription = description
    }

    /** Põe ou tira a linha "pronto para revisar" conforme o cache e o estado; só troca o que mudou. */
    private fun applyReview(key: String) {
        val row = reviewRows[key] ?: return
        val job = jobDetails[key] ?: return
        val line = reviewResults[row.folder]?.takeIf { ReviewReady.shows(row.state, it) }?.let { review ->
            listOfNotNull(reviewLine(review), overlapLine(row.folder, review)).joinToString(" · ")
        }
        row.line = line
        val visibility = if (line != null) View.VISIBLE else View.GONE
        if (row.text.visibility != visibility) row.text.visibility = visibility
        if (row.button.visibility != visibility) row.button.visibility = visibility
        if (line != null && row.text.text.toString() != line) row.text.text = line
        val memory = if (job.detail.visibility == View.VISIBLE) job.detail.text.toString() else null
        setRowDescription(key, job, memory)
    }

    /** "+N commits · M sem commit", sem a parte zerada. */
    private fun reviewLine(review: ReviewReady.Review): String = listOfNotNull(
        review.commits.takeIf { it > 0 }?.let { activity.resources.getQuantityString(R.plurals.home_review_commits, it, it) },
        review.uncommitted.takeIf { it > 0 }?.let { activity.resources.getQuantityString(R.plurals.home_review_uncommitted, it, it) },
    ).joinToString(" · ")

    /**
     * "⚠ N em comum com pasta" quando esta cópia tem arquivos alterados também em outra cópia do
     * mesmo base (lidas em reviewResults). Sem sobreposição: null.
     */
    private fun overlapLine(folder: String, review: ReviewReady.Review): String? {
        val base = review.base ?: return null
        if (review.files.isEmpty()) return null
        // Só irmãs ainda na lista: leitura guardada de trabalho já fechado não conta.
        val listed = reviewRows.values.mapTo(HashSet()) { it.folder }
        val siblings = reviewResults.mapNotNull { (other, r) ->
            if (other != folder && other in listed && r != null && r.base == base) other to r.files else null
        }.toMap()
        val overlap = WorktreeOverlap.overlaps(review.files, siblings)
        if (overlap.isEmpty()) return null
        val count = overlap.values.flatten().toSet().size
        return activity.resources.getQuantityString(R.plurals.home_review_overlap, count, count, overlap.keys.joinToString(", "))
    }

    /** Abre as mudanças (git) da pasta do trabalho, como [ChatActivity.openChanges]. */
    private fun openChanges(agentId: String, folder: String) {
        activity.startActivity(
            Intent(activity, ChangesActivity::class.java)
                .putExtra(ChangesActivity.EXTRA_FOLDER, folder)
                .putExtra(ChatActivity.EXTRA_AGENT_ID, agentId),
        )
    }

    /**
     * Pede a leitura do git dos trabalhos parados: as pastas de [forced] (mudaram de estado) e as
     * que estão há mais de 30 s sem leitura. Trabalho rodando ou esperando você não é lido.
     */
    fun requestReviews(forced: Set<String>) {
        if (activity.paused || activity.isDestroyed || activity.isFinishing || !activity.linux.isReady) return
        val now = System.currentTimeMillis()
        for ((slot, state) in orderedJobs()) {
            if (state != ChatState.READY && state != ChatState.ASLEEP && state != ChatState.STOPPED) continue
            if (slot.folder in forced || ReviewReady.isStale(reviewRead[slot.folder], now)) reviewPending.add(slot.folder)
        }
        startReviewRead()
    }

    /** Pastas de todos os trabalhos com chat (o onResume relê todas). */
    fun allJobFolders(): Set<String> = orderedJobs().mapTo(HashSet()) { it.first.folder }

    /** Lê as pastas pedidas fora da thread principal, uma leitura por vez; o pedido durante a leitura roda depois. */
    private fun startReviewRead() {
        if (reviewPending.isEmpty() || !reviewing.compareAndSet(false, true)) return
        val folders = reviewPending.toList()
        reviewPending.clear()
        val gen = reviewGen
        AppExecutors.io.execute {
            val results = folders.associateWith { readReview(it) }
            activity.runOnUiThread {
                reviewing.set(false)
                if (gen == reviewGen && !activity.paused && !activity.isDestroyed && !activity.isFinishing) {
                    val now = System.currentTimeMillis()
                    for ((folder, review) in results) {
                        reviewResults[folder] = review
                        reviewRead[folder] = now
                    }
                    for (key in reviewRows.keys.toList()) applyReview(key)
                }
                startReviewRead()
            }
        }
    }

    /**
     * Lê o git de uma pasta de trabalho (fora da thread principal). Não é worktree, falha ou
     * não tem o que mostrar: null. Mesma base que o encerramento de worktree (WorktreeFlow).
     */
    private fun readReview(folder: String): ReviewReady.Review? = runCatching {
        val linux = activity.linux
        val base = Workspace.worktreeOf(Workspace.hostPath(linux.rootfs, Workspace.path(folder))) ?: return@runCatching null
        val path = Workspace.path(folder)
        val baseHead = Git.run(linux, Workspace.path(base), "rev-parse", "--verify", "-q", "HEAD")
        val sha = baseHead.output.trim().takeIf { baseHead.code == 0 && ReviewReady.isSha(it) } ?: return@runCatching null
        val commits = Git.run(linux, path, "rev-list", "--count", "$sha..HEAD")
        val status = Git.status(linux, path)
        val review = ReviewReady.parse(commits.code, commits.output, status.code, status.output, status.cut) ?: return@runCatching null
        // Arquivos desta cópia desde o base (mesmo SHA de cima), para o aviso de sobreposição; sem leitura, só não avisa.
        review.copy(base = base, files = Git.changedSince(linux, path, sha, status).orEmpty())
    }.getOrNull()

    /** Trabalhos abertos agora (chave e estado, na ordem da lista), para o [jobsTicker] comparar. */
    private fun jobStates(): List<Pair<String, ChatState>> =
        orderedJobs().map { (slot, state) -> TerminalService.chatKey(slot.agentId, slot.folder) to state }

    /** Com chat aberto e a tela na frente, confere a lista de novo daqui a 2 s (ver [jobsTicker]). */
    private fun scheduleJobsTick() {
        activity.mainHandler.removeCallbacks(jobsTicker)
        if (!activity.paused && activity.service?.chats?.isNotEmpty() == true) {
            activity.mainHandler.postDelayed(jobsTicker, JOBS_REFRESH_MS)
        }
    }

    /** Pasta de uma sessão de terminal ("" = a raiz). */
    private fun folderOf(handle: String): String = activity.service?.sessionFolder?.get(handle).orEmpty()

    /** Fileira de filtros: Todos, Esperando você e uma pasta por chip. */
    private fun drawFilters(folders: List<String>) {
        views.filterChips.removeAllViews()
        addFilterChip(activity.getString(R.string.home_filter_all), JobFilter.All)
        addFilterChip(activity.getString(R.string.home_filter_waiting), JobFilter.Waiting)
        for (folder in folders) {
            addFilterChip(if (folder.isEmpty()) activity.getString(R.string.home_filter_root) else folder, JobFilter.Folder(folder))
        }
    }

    /** Um chip do filtro: o escolhido fica em negrito; toque troca o filtro e redesenha. */
    private fun addFilterChip(label: String, value: JobFilter) {
        val active = jobFilter == value
        val chip = TextView(activity).apply {
            text = label
            textSize = activity.resources.getDimension(R.dimen.home_text_body)
            setTextColor(activity.getColor(R.color.accent_text))
            typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            gravity = Gravity.CENTER
            minHeight = activity.dp(48)
            val pad = activity.resources.getDimensionPixelSize(R.dimen.card_padding)
            setPadding(pad, 0, pad, 0)
            setBackgroundResource(R.drawable.card_bg)
            // O leitor de tela precisa saber qual filtro está escolhido (o negrito não conta).
            isSelected = active
            contentDescription = if (active) "$label, ${activity.getString(R.string.sheet_selected)}" else label
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = activity.dp(8) }
            setOnClickListener {
                jobFilter = value
                renderSessions()
            }
        }
        views.filterChips.addView(chip)
    }

    /** " · pasta" depois do nome da sessão; vazio na raiz dos projetos. */
    private fun chatFolderSuffix(folder: String) = if (folder.isEmpty()) "" else " · $folder"

    companion object {
        /** Intervalo em que a lista de trabalhos se redesenha enquanto há chat aberto. */
        private const val JOBS_REFRESH_MS = 2_000L
    }
}
