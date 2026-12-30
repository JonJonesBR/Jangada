package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.jonjonesbr.jangada.TerminalService.AgentTask
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.chat.PlanLimitsParser
import io.github.jonjonesbr.jangada.chat.PlanLimitsStore
import io.github.jonjonesbr.jangada.chat.limitsSummary
import io.github.jonjonesbr.jangada.ui.Sheet
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Controlador do catálogo de agentes da [HomeActivity]: detecção no Debian, versões mais novas,
 * cartões de instalação/atualização, menu ⋯ e logs de tarefa.
 */
internal class HomeAgentsController(
    private val activity: HomeActivity,
    private val newJobFlow: NewJobFlow,
    private val onJobsSectionChanged: () -> Unit,
) {
    class Views(
        val agentsList: LinearLayout,
        /** Linha "Mais agentes (N)" no fim da lista: abre o painel com os não instalados que não aparecem nela. */
        val moreAgentsRow: TextView,
        /** "Atualizar todos (N)", no título da seção de agentes. */
        val updateAllButton: Button,
    )

    private lateinit var views: Views

    /**
     * Comandos encontrados no Debian. Começa com a última lista gravada (para os cartões abrirem
     * prontos) e é trocado assim que a detecção responde; null só sem detecção nem lista gravada.
     */
    var installed: Set<String>? = null
    /** Versão instalada por comando. Trocada inteira na thread principal a cada rodada bem-sucedida. */
    @Volatile
    var installedVersions: Map<String, String> = emptyMap()
    /** Espaço ocupado por cada agente instalado, em KB (por comando). Trocado como [installedVersions]. */
    @Volatile
    private var installedSizes: Map<String, Long> = emptyMap()
    /** Versão mais nova publicada, por id do agente (quando há fonte). Fica no cache do processo. */
    private val latestVersions = LatestVersionCache.versions

    /** Cartão de cada agente (id -> view), para mexer só no que mudou. */
    private val cards = HashMap<String, View>()
    /** Ids dos cartões desenhados, na ordem; se a lista não mudar, os cartões são reaproveitados. */
    private var drawnCardIds: List<String> = emptyList()
    /** Estado de cada tarefa na última vez que os cartões foram desenhados. */
    private val drawnTasks = HashMap<String, HomeJobsState.TaskMarkSnapshot>()
    /** Ids na fila de atualização na última vez que os cartões foram desenhados. */
    private var drawnQueue: Set<String> = emptySet()

    private var renderScheduled = false
    private val renderLater = Runnable {
        renderScheduled = false
        if (!activity.isDestroyed && ::views.isInitialized) renderAgents()
    }
    /** Detecção do Debian em andamento; [detectAgain] pede mais uma rodada quando ela termina. */
    private val detecting = AtomicBoolean(false)
    private val detectAgain = AtomicBoolean(false)
    /** Pede a próxima rodada com versões e tamanhos, mesmo que a anterior tenha sido só a lista. */
    private val probeAgain = AtomicBoolean(false)

    private val prefs by lazy { AgentPrefs.prefs(activity) }
    /** Limites do plano que cada agente informou (ver PlanLimitsStore). */
    private val limitsStore by lazy { PlanLimitsStore(activity) }
    private val simpleMode get() = AppSettings(activity).simpleMode

    fun bind(views: Views) {
        this.views = views
    }

    /** Abre com a última detecção gravada para os cartões já mostrarem instalado, versão e tamanho. */
    fun loadCached() {
        installed = AgentPrefs.installedCommands(activity)
        installedVersions = AgentPrefs.installedVersions(activity)
        installedSizes = AgentPrefs.installedSizes(activity)
    }

    fun onPause() {
        activity.mainHandler.removeCallbacks(renderLater)
        renderScheduled = false
    }

    fun onStop() {
        activity.mainHandler.removeCallbacks(renderLater)
        renderScheduled = false
    }

    fun onDestroy() {
        activity.mainHandler.removeCallbacks(renderLater)
        renderScheduled = false
    }

    // ---- O que está instalado e em que versão ----

    /**
     * Pergunta ao Debian quais agentes existem e em que versão (em segundo plano).
     * Só uma detecção roda por vez; se pedirem outra durante a atual, ela roda de novo ao terminar.
     *
     * A lista de instalados é rápida; versões e tamanhos não (a de `cmd` passa de 20 s), então
     * só são relidas de vez em quando ([PROBE_TTL_MS]) ou com [force] (acabou uma instalação).
     */
    fun refreshInstalled(force: Boolean = false) {
        if (!activity.linux.isReady) return
        if (force) probeAgain.set(true)
        val probedAt = AgentPrefs.probedAt(activity)
        val slow = probedAt == 0L || System.currentTimeMillis() - probedAt >= PROBE_TTL_MS
        // Os mapas de versão e tamanho são lidos a cada volta do laço (não aqui), para a rodada
        // seguinte pegar o que a anterior, ou acknowledgeFinished, acabou de trocar.
        val known = installed
        // O pedido é anotado antes de checar, para não se perder se a rodada atual acabar agora.
        detectAgain.set(true)
        if (detecting.getAndSet(true)) return
        thread(name = "jangada-detect") {
            while (true) {
                detectAgain.set(false)
                val roundSlow = slow || probeAgain.getAndSet(false)
                try {
                    // Valor atual a cada volta: a versão nova gravada depois do início da rodada vale.
                    detectOnce(roundSlow, installedVersions, installedSizes, known)
                } finally {
                    detecting.set(false)
                }
                // Pediram outra enquanto esta terminava: assume a vez e roda mais uma.
                if (!detectAgain.get() || !detecting.compareAndSet(false, true)) break
            }
        }
    }

    /**
     * A detecção falhou: mantém o que já está na tela. Se ainda não havia nada (primeira rodada),
     * usa a última lista gravada, para os cartões não ficarem em "Verificando" para sempre.
     */
    private fun keepLastKnown() {
        activity.runOnUiThread {
            if (activity.isDestroyed || installed != null) return@runOnUiThread
            installed = AgentPrefs.installedCommands(activity) ?: emptySet()
            renderAgents()
        }
    }

    /**
     * Uma rodada da detecção: manda o script ao Debian e publica a lista de instalados assim que
     * ela chega (antes das versões e tamanhos), para os cartões saírem de "Verificando" logo.
     * Com [slow] false, o script nem consulta versões e tamanhos: vale o que já estava guardado
     * ([cachedVersions] e [cachedSizes]). Se o proot falhar, mantém a rodada anterior.
     */
    private fun detectOnce(
        slow: Boolean,
        cachedVersions: Map<String, String>,
        cachedSizes: Map<String, Long>,
        known: Set<String>?,
    ) {
        val lines = ArrayList<String>()
        var published = false

        fun publishFound(found: Set<String>) {
            if (published) return
            published = true
            // Guarda os comandos instalados: a ShareActivity filtra os agentes por eles, sem o Debian.
            AgentPrefs.saveInstalledCommands(activity, found)
            val snapshot = HashSet(found)
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                installed = snapshot
                renderAgents()
            }
        }

        val code = runCatching {
            activity.linux.runBash(AgentCatalog.detectScript(activity.recipes, slow)) { line ->
                lines += line
                if (line == HomeCatalogState.FOUND_END) {
                    publishFound(HomeCatalogState.parseDetectionOutput(lines).found)
                }
            }
        }.getOrElse { error ->
            Log.w(TAG, "detecção dos agentes falhou", error)
            keepLastKnown()
            return
        }
        if (code != 0) {
            Log.w(TAG, "detecção dos agentes terminou com código $code")
            keepLastKnown()
            return
        }
        val parsed = HomeCatalogState.parseDetectionOutput(lines)
        // Script sem a marca (ou encerrado antes dela): publica o que veio.
        publishFound(parsed.found)
        // Só ficam as entradas dos que continuam instalados; o que a rodada não respondeu
        // (versão lenta demais, por exemplo) continua com o valor guardado.
        val merged = HomeCatalogState.mergeDetection(slow, parsed, cachedVersions, cachedSizes)
        if (slow) {
            AgentPrefs.saveProbe(activity, merged.versions, merged.sizes, System.currentTimeMillis())
        }
        // A rodada rápida achou agente novo ou a menos desde a última vez: relê versões e tamanhos.
        if (HomeCatalogState.shouldReprobe(slow, parsed.found, known)) {
            probeAgain.set(true)
            detectAgain.set(true)
        }
        activity.runOnUiThread {
            if (activity.isDestroyed) return@runOnUiThread
            installed = merged.installed
            installedVersions = merged.versions
            installedSizes = merged.sizes
            renderAgents()
            // Primeira detecção da sessão: agora dá para reler os limites de quem está instalado.
            activity.service?.refreshCheapLimits()
        }
    }

    /**
     * Busca no npm a versão mais nova de cada agente que tem essa fonte.
     * Só consulta se o cache expirou; se nenhuma consulta der certo (sem rede), não marca o cache,
     * para tentar de novo na próxima vez.
     */
    fun fetchLatestVersions() {
        LatestVersionCache.refresh(activity.recipes) {
            activity.runOnUiThread {
                if (!activity.isDestroyed && !activity.isFinishing) scheduleRender()
            }
        }
    }

    fun onTasksChanged() {
        val svc = activity.service ?: return
        // Tarefas que acabaram de dar certo: anota a data e confere de novo o que está instalado.
        if (acknowledgeFinished(svc)) refreshInstalled(force = true)
        // Mudou o estado de alguma tarefa: refaz os cartões. Senão, só a linha da saída.
        if (taskStatesChanged(svc)) renderAgents() else updateRunningLines(svc)
    }

    /** Anota a data das tarefas que deram certo e ainda não foram registradas. true se havia alguma. */
    fun acknowledgeFinished(svc: TerminalService): Boolean {
        var finished = false
        for ((id, task) in svc.tasks) {
            if (task.state == AgentTask.State.OK && !task.acknowledged) {
                task.acknowledged = true
                prefs.edit().putLong(updatedKey(id), System.currentTimeMillis()).apply()
                // A versão guardada é da instalação anterior: sai do mapa para não voltar
                // ao cartão (o botão "Atualizar" voltaria) se a nova leitura não trouxer a versão.
                val cmd = task.recipe.command
                installedVersions = installedVersions - cmd
                finished = true
            }
        }
        return finished
    }

    /** true se alguma tarefa começou, terminou ou foi cancelada desde o último desenho. */
    private fun taskStatesChanged(svc: TerminalService): Boolean {
        val currentTasks = svc.tasks.mapValues { (_, task) -> task.toMarkSnapshot() }
        return HomeJobsState.taskStatesChanged(
            currentTasks = currentTasks,
            drawnTasks = drawnTasks,
            currentQueue = svc.queuedIds(),
            drawnQueue = drawnQueue,
        )
    }

    /** Atualiza só a última linha da saída nos cartões com instalação em andamento. */
    private fun updateRunningLines(svc: TerminalService) {
        for ((id, task) in svc.tasks) {
            if (task.state != AgentTask.State.RUNNING) continue
            cards[id]?.findViewById<TextView>(R.id.task_line)?.text = task.lastLine
        }
    }

    /** Agenda um redesenho dos cartões; chamadas seguidas dentro de 300 ms viram uma só. */
    private fun scheduleRender() {
        if (renderScheduled) return
        renderScheduled = true
        activity.mainHandler.postDelayed(renderLater, RENDER_GAP_MS)
    }

    // ---- Cartões ----

    fun renderAgents() {
        // O estado é anotado antes de desenhar: se mudar no meio, a próxima chamada corrige.
        drawnTasks.clear()
        for ((id, task) in activity.service?.tasks.orEmpty()) {
            drawnTasks[id] = task.toMarkSnapshot()
        }
        drawnQueue = activity.service?.queuedIds().orEmpty()
        val inflater = LayoutInflater.from(activity)
        val ordered = listedAgents()
        val ids = ordered.map { it.id }
        if (ids == drawnCardIds && ids.all { cards.containsKey(it) }) {
            // Mesma sequência: reaproveita os cartões e só reaplica os valores (sem recriar views).
            for (recipe in ordered) bindCard(cards.getValue(recipe.id), recipe)
        } else {
            views.agentsList.removeAllViews()
            cards.clear()
            for (recipe in ordered) {
                val card = buildCard(inflater, recipe)
                cards[recipe.id] = card
                views.agentsList.addView(card)
            }
            drawnCardIds = ids
        }
        renderMoreAgents(activity.recipes.size - ordered.size)
        renderUpdateAll()
        // O botão Novo trabalho depende do que está instalado, que muda junto com os cartões.
        onJobsSectionChanged()
    }

    /**
     * Agentes da lista principal: os instalados e os que têm tarefa ativa ou recente. Sem detecção
     * (nem lista gravada) ou com nenhum instalado, mostra todos (a boas-vindas manda instalar "abaixo").
     */
    private fun listedAgents(): List<AgentRecipe> {
        val known = installed ?: AgentPrefs.installedCommands(activity)
        val installedIds = known?.let { cmds -> activity.recipes.filter { it.command in cmds }.mapTo(HashSet()) { it.id } }
        val tasks = activity.service?.tasks?.mapValues { (_, task) -> task.toSnapshot() }.orEmpty()
        val queuedIds = activity.service?.queuedIds().orEmpty()
        val byId = activity.recipes.associateBy { it.id }
        return HomeCatalogState.listedAgentIds(
            catalogIds = activity.recipes.map { it.id },
            installed = installedIds,
            tasks = tasks,
            queuedIds = queuedIds,
        ).mapNotNull { byId[it] }
    }

    /**
     * Linha "＋ Mais agentes (N)" no fim da lista. Some com N == 0 (o que não está na lista).
     */
    private fun renderMoreAgents(count: Int) {
        if (count <= 0) {
            views.moreAgentsRow.visibility = View.GONE
            return
        }
        views.moreAgentsRow.text = activity.getString(R.string.home_more_agents, count)
        views.moreAgentsRow.contentDescription = activity.getString(R.string.home_more_agents_description, count)
        views.moreAgentsRow.setOnClickListener { showMoreAgents() }
        views.moreAgentsRow.visibility = View.VISIBLE
    }

    /**
     * Painel "Mais agentes": uma linha por agente fora da lista, com a descrição curta. Tocar instala
     * (sem confirmação) e o agente passa para a lista, porque a tarefa vira ativa. Sem Linux suportado
     * as linhas ficam desligadas e o painel explica por quê.
     */
    private fun showMoreAgents() {
        val listed = listedAgents().toSet()
        val hidden = activity.recipes.filter { it !in listed }
        if (hidden.isEmpty()) return
        // Mesma regra do botão Instalar do cartão: precisa da detecção pronta e de aparelho suportado.
        if (activity.linux.isDeviceSupported && installed == null) {
            Toast.makeText(activity, R.string.home_agents_checking, Toast.LENGTH_SHORT).show()
            return
        }
        val enabled = activity.linux.isDeviceSupported
        val painel = Sheet(activity).title(activity.getString(R.string.home_more_agents_title))
        if (!activity.linux.isDeviceSupported) painel.message(activity.getString(R.string.setup_unsupported))
        painel.rows(hidden.map { recipe ->
            Sheet.Row(title = recipe.name, description = listOfNotNull(recipe.description(), recipe.account()).joinToString("\n"), enabled = enabled) {
                startTask(recipe, updating = false)
            }
        }).show()
    }

    /** "Atualizar todos (N)": aparece com 2 ou mais agentes que pedem atualização e ainda não estão na fila. */
    private fun renderUpdateAll() {
        val pending = updatable(excludeQueued = true)
        if (pending.size < 2) {
            views.updateAllButton.visibility = View.GONE
            return
        }
        views.updateAllButton.text = activity.getString(R.string.agent_update_all, pending.size)
        views.updateAllButton.setOnClickListener {
            val svc = activity.service ?: return@setOnClickListener
            activity.startService(Intent(activity, TerminalService::class.java))
            svc.updateAll(pending)
        }
        views.updateAllButton.visibility = View.VISIBLE
    }

    /**
     * Agentes cujo cartão mostra o botão Atualizar, na ordem do catálogo: instalados, sem tarefa
     * rodando e com [updateLabel] (versão nova, ou sem fonte e não atualizados há uma semana).
     */
    private fun updatable(excludeQueued: Boolean = false): List<AgentRecipe> {
        val known = installed ?: return emptyList()
        val installedIds = activity.recipes.filter { it.command in known }.mapTo(HashSet()) { it.id }
        val tasks = activity.service?.tasks?.mapValues { (_, task) -> task.toSnapshot() }.orEmpty()
        val queuedIds = activity.service?.queuedIds().orEmpty()
        val installedVersionsById = activity.recipes.mapNotNull { r ->
            installedVersions[r.command]?.let { r.id to it }
        }.toMap()
        val updatedAtById = activity.recipes.associate { it.id to prefs.getLong(updatedKey(it.id), 0L) }
        val ids = HomeCatalogState.updatableAgentIds(
            catalog = activity.recipes.map { HomeCatalogState.AgentEntry(it.id, it.command, it.npm != null) },
            installedIds = installedIds,
            deviceSupported = activity.linux.isDeviceSupported,
            tasks = tasks,
            queuedIds = queuedIds,
            installedVersionsById = installedVersionsById,
            latestVersionsById = latestVersions,
            updatedAtById = updatedAtById,
            nowMs = System.currentTimeMillis(),
            excludeQueued = excludeQueued,
        )
        val byId = activity.recipes.associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    private fun buildCard(inflater: LayoutInflater, recipe: AgentRecipe): View {
        val card = inflater.inflate(R.layout.item_agent, views.agentsList, false)
        bindCard(card, recipe)
        return card
    }

    /**
     * Preenche o cartão de um agente. Todo estado é reaplicado a cada chamada: o cartão pode ser
     * reaproveitado de um desenho anterior (tarefa rodando ou na fila, erro, botão Atualizar).
     */
    private fun bindCard(card: View, recipe: AgentRecipe) {
        card.findViewById<TextView>(R.id.name).text = recipe.name

        val status = card.findViewById<TextView>(R.id.status)
        val primary = card.findViewById<Button>(R.id.primary)
        val update = card.findViewById<Button>(R.id.update)
        val progress = card.findViewById<ProgressBar>(R.id.task_progress)
        val taskLine = card.findViewById<TextView>(R.id.task_line)
        val taskError = card.findViewById<TextView>(R.id.task_error)
        val taskActions = card.findViewById<View>(R.id.task_actions)
        val taskCancel = card.findViewById<Button>(R.id.task_cancel)
        val agentLimits = card.findViewById<TextView>(R.id.agent_limits)
        val taskRetry = card.findViewById<Button>(R.id.task_retry)
        val taskTerminal = card.findViewById<Button>(R.id.task_terminal)
        val taskDetails = card.findViewById<Button>(R.id.task_details)

        // Tudo o que é condicional volta ao estado escondido antes de reaplicar: o cartão pode vir
        // de um estado diferente (tarefa rodando, na fila, erro ou com Atualizar visível).
        agentLimits.visibility = View.GONE
        progress.visibility = View.GONE
        taskLine.visibility = View.GONE
        taskCancel.visibility = View.GONE
        taskCancel.setOnClickListener(null)
        taskError.visibility = View.GONE
        taskActions.visibility = View.GONE
        taskRetry.setOnClickListener(null)
        taskTerminal.setOnClickListener(null)
        taskDetails.setOnClickListener(null)
        update.visibility = View.GONE
        update.setOnClickListener(null)
        primary.setOnClickListener(null)
        card.setOnClickListener(null)
        card.contentDescription = null

        val known = installed
        val isInstalled = known?.contains(recipe.command) == true
        card.findViewById<TextView>(R.id.agent_account).apply {
            text = recipe.account()
            visibility = if (known != null && !isInstalled && recipe.account() != null) View.VISIBLE else View.GONE
        }
        // Limites do plano (agentes que os informam, já instalados): linha pequena, em destaque a partir de 80%.
        if (isInstalled) {
            val limits = limitsStore.load(recipe.id)?.let { PlanLimitsParser.current(it, System.currentTimeMillis()) }
            limitsSummary(activity, limits)?.let { summary ->
                agentLimits.apply {
                    text = summary.text
                    setTextColor(activity.getColor(if (summary.high) R.color.setup_error_text else R.color.setup_muted_text))
                    contentDescription = activity.getString(
                        if (summary.usage) R.string.agent_usage_description else R.string.agent_limits_description,
                        summary.names,
                    )
                    visibility = View.VISIBLE
                }
            }
        }
        val version = installedVersions[recipe.command]
        val latest = latestVersions[recipe.id]
        val task = activity.service?.tasks?.get(recipe.id)
        val enabled = known != null && activity.linux.isDeviceSupported
        // Esperando a vez (outra tarefa rodando, ou Atualizar todos): a etiqueta diz o que é.
        val queuedTask = if (task?.state != AgentTask.State.RUNNING) activity.service?.queued(recipe.id) else null
        val queued = queuedTask != null

        // Situação mostrada na etiqueta do cartão.
        when {
            task?.state == AgentTask.State.RUNNING ->
                status.setText(
                    when {
                        task.uninstalling -> R.string.agent_uninstalling
                        task.updating -> R.string.agent_updating
                        else -> R.string.agent_installing
                    },
                )
            queuedTask != null -> status.setText(
                when {
                    queuedTask.uninstalling -> R.string.agent_queued_uninstall
                    queuedTask.updating -> R.string.agent_queued
                    else -> R.string.agent_queued_install
                },
            )
            known == null -> status.setText(R.string.agent_checking)
            !isInstalled -> status.setText(R.string.agent_not_installed)
            version != null -> status.text = activity.getString(R.string.agent_version, version)
            else -> status.setText(R.string.agent_installed)
        }
        // Espaço ocupado, ao lado da versão (ajuda a decidir o que desinstalar).
        installedSizes[recipe.command]?.takeIf { isInstalled && task?.state != AgentTask.State.RUNNING && !queued }?.let { kb ->
            status.text = "${status.text} · ${HomeCatalogState.formatSize(kb)}"
        }
        status.setTextColor(activity.getColor(if (isInstalled) R.color.setup_done_text else R.color.setup_muted_text))

        // Tarefa em andamento: barra de progresso e a última linha da saída.
        if (task?.state == AgentTask.State.RUNNING) {
            progress.visibility = View.VISIBLE
            taskLine.visibility = View.VISIBLE
            taskLine.text = task.lastLine
            primary.visibility = View.GONE
            update.visibility = View.GONE
            taskCancel.visibility = View.VISIBLE
            taskCancel.setOnClickListener { confirmCancel(recipe) }
        } else if (queued) {
            // Na fila: só dá para tirar da fila (sem confirmação, nada começou).
            primary.visibility = View.GONE
            update.visibility = View.GONE
            taskCancel.visibility = View.VISIBLE
            taskCancel.setOnClickListener { activity.service?.unqueue(recipe.id) }
        } else {
            // Agentes com chat: no Modo Simples o botão principal é "Conversar" (chat)
            // e o terminal fica no ⋯ como alternativa; no Modo Pro, o contrário.
            primary.visibility = View.VISIBLE
            val chatFirst = recipe.hasChat && simpleMode
            primary.setText(
                when {
                    !isInstalled -> R.string.agent_install
                    chatFirst -> R.string.agent_talk
                    else -> R.string.agent_open
                },
            )
            primary.isEnabled = enabled
            primary.alpha = if (enabled) 1f else 0.5f
            val primaryAction: () -> Unit = {
                when {
                    !isInstalled -> startTask(recipe, updating = false)
                    chatFirst -> activity.talk(recipe.id)
                    else -> activity.openAgent(recipe)
                }
            }
            primary.setOnClickListener { primaryAction() }
            if (enabled) {
                card.setOnClickListener { primaryAction() }
                card.contentDescription = listOfNotNull(
                    recipe.name,
                    status.text,
                    agentLimits.takeIf { it.visibility == View.VISIBLE }?.text,
                ).joinToString(", ")
            }
            val updateLabel = updateLabel(recipe, isInstalled, version, latest)
            if (updateLabel != null && enabled) {
                update.visibility = View.VISIBLE
                update.text = updateLabel
                update.setOnClickListener { startTask(recipe, updating = true) }
            }
        }

        // Tarefa que falhou: explica e oferece as saídas. Cancelada pelo usuário não mostra erro.
        if (task != null && HomeCatalogState.showsTaskError(task.toSnapshot(), isInstalled, queued)) {
            taskError.visibility = View.VISIBLE
            taskError.setText(
                when {
                    task.uninstalling -> R.string.task_uninstall_failed
                    task.updating -> R.string.task_update_failed
                    else -> R.string.task_install_failed
                },
            )
            taskActions.visibility = View.VISIBLE
            taskRetry.setOnClickListener {
                if (task.uninstalling) startUninstall(recipe) else startTask(recipe, task.updating)
            }
            taskTerminal.setOnClickListener {
                activity.openTerminal(
                    recipe.name,
                    if (task.uninstalling) recipe.uninstallScript() else recipe.installScript(activity, task.updating),
                    secrets = false,
                )
            }
            taskDetails.setOnClickListener { showLog(recipe, task) }
        }

        // ⋯ : fornecedor, descrição, nota, site, Nova conversa, o chat ou terminal alternativo, reinstalar e desinstalar.
        // A situação é lida no toque, para o menu refletir a tarefa atual.
        card.findViewById<TextView>(R.id.more).setOnClickListener {
            val busy = activity.service?.tasks?.get(recipe.id)?.state == AgentTask.State.RUNNING
            showAgentMenu(recipe, installed = isInstalled && !queued, chatReady = isInstalled && !queued && !busy)
        }
    }

    /**
     * Quando mostrar "Atualizar":
     * - com fonte de versão (npm): só se existir uma versão mais nova;
     * - sem fonte: só se não foi atualizado pelo app na última semana.
     */
    private fun updateLabel(recipe: AgentRecipe, isInstalled: Boolean, version: String?, latest: String?): String? {
        val updatedAt = prefs.getLong(updatedKey(recipe.id), 0L)
        val needs = HomeCatalogState.needsUpdate(
            isInstalled = isInstalled,
            hasNpm = recipe.npm != null,
            installedVersion = version,
            latestVersion = latest,
            updatedAtMs = updatedAt,
            nowMs = System.currentTimeMillis(),
        )
        if (!needs) return null
        return if (recipe.npm != null) {
            latest?.let { activity.getString(R.string.agent_update_to, it) }
        } else {
            activity.getString(R.string.agent_update)
        }
    }

    /**
     * Menu ⋯ do cartão, sempre aberto: fornecedor, descrição e nota no topo, depois as ações raras.
     * [chatReady] (instalado, sem fila e sem tarefa rodando) libera Nova conversa e o chat ou terminal
     * alternativo; [installed] libera reinstalar e desinstalar.
     */
    private fun showAgentMenu(recipe: AgentRecipe, installed: Boolean, chatReady: Boolean) {
        val rows = mutableListOf<Sheet.Row>()
        if (chatReady && recipe.hasChat) {
            rows += Sheet.Row(title = activity.getString(R.string.chat_new)) { newJobFlow.chooseJobFolder(recipe, fresh = true) }
            // No Modo Simples o principal é Conversar, e o alternativo é o terminal; no Modo Pro, o contrário.
            val chatFirst = simpleMode
            rows += Sheet.Row(title = activity.getString(if (chatFirst) R.string.agent_terminal else R.string.agent_chat)) {
                if (chatFirst) activity.openAgent(recipe) else activity.talk(recipe.id)
            }
        }
        recipe.homepage?.let { url -> rows += Sheet.Row(title = activity.getString(R.string.agent_site)) { activity.openUrl(url) } }
        if (installed) {
            rows += Sheet.Row(title = activity.getString(R.string.agent_reinstall)) { startTask(recipe, updating = false) }
            rows += Sheet.Row(title = activity.getString(R.string.agent_uninstall), destructive = true) { confirmUninstall(recipe) }
        }
        val details = listOfNotNull(recipe.vendor, recipe.description(), recipe.account(), recipe.note()).filter { it.isNotBlank() }
        Sheet(activity).title(recipe.name).apply {
            if (details.isNotEmpty()) message(details.joinToString("\n\n"))
        }.rows(rows).show()
    }

    private fun confirmUninstall(recipe: AgentRecipe) {
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.uninstall_title, recipe.name))
            .setMessage(R.string.uninstall_message)
            .setPositiveButton(R.string.agent_uninstall) { _, _ -> startUninstall(recipe) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun confirmCancel(recipe: AgentRecipe) {
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.task_cancel_title, recipe.name))
            .setPositiveButton(R.string.task_cancel_confirm) { _, _ -> activity.service?.cancelTask(recipe.id) }
            // "Continuar" no lugar de "Cancelar": com Cancelar todos, seriam três botões "Cancelar".
            .setNegativeButton(R.string.task_cancel_keep, null)
            .apply {
                // Com fila, o botão do meio cancela a instalação em andamento e tudo que espera.
                if (activity.service?.hasQueue() == true) {
                    setNeutralButton(R.string.task_cancel_all) { _, _ -> activity.service?.cancelAllTasks() }
                }
            }
            .show()
    }

    private fun startUninstall(recipe: AgentRecipe) {
        val svc = activity.service ?: return
        activity.startService(Intent(activity, TerminalService::class.java))
        svc.runAgentTask(recipe, updating = false, uninstalling = true)
    }

    fun startTask(recipe: AgentRecipe, updating: Boolean) {
        val svc = activity.service ?: return
        activity.startService(Intent(activity, TerminalService::class.java))
        svc.runAgentTask(recipe, updating)
    }

    private fun showLog(recipe: AgentRecipe, task: AgentTask) {
        val text = TextView(activity).apply {
            this.text = task.logText().ifEmpty { "—" }
            typeface = Typeface.MONOSPACE
            textSize = activity.resources.getDimension(R.dimen.home_text_body)
            setTextIsSelectable(true)
            val pad = activity.resources.getDimensionPixelSize(R.dimen.card_padding)
            setPadding(pad, pad, pad, pad)
        }
        AlertDialog.Builder(activity)
            .setTitle(recipe.name)
            .setView(ScrollView(activity).apply { addView(text) })
            .setPositiveButton(R.string.setup_copy_log) { _, _ ->
                activity.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(recipe.name, task.logText()))
                Toast.makeText(activity, R.string.setup_copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun updatedKey(id: String) = "updated_$id"

    private fun AgentTask.toSnapshot(): HomeCatalogState.TaskSnapshot =
        HomeCatalogState.TaskSnapshot(
            status = state.toCatalogStatus(),
            cancelled = cancelled,
            updating = updating,
            uninstalling = uninstalling,
        )

    private fun AgentTask.toMarkSnapshot(): HomeJobsState.TaskMarkSnapshot =
        HomeJobsState.TaskMarkSnapshot(
            token = this,
            status = state.toCatalogStatus(),
            cancelled = cancelled,
        )

    private fun AgentTask.State.toCatalogStatus(): HomeCatalogState.TaskStatus = when (this) {
        AgentTask.State.RUNNING -> HomeCatalogState.TaskStatus.RUNNING
        AgentTask.State.OK -> HomeCatalogState.TaskStatus.OK
        AgentTask.State.FAILED -> HomeCatalogState.TaskStatus.FAILED
    }

    companion object {
        private const val TAG = "Jangada"
        /** Tempo em que versões e tamanhos guardados valem, sem consultar o Debian de novo. */
        private const val PROBE_TTL_MS = 60L * 60 * 1000
        private const val RENDER_GAP_MS = 300L
    }
}
