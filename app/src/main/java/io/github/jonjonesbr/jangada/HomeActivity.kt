package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.format.Formatter
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import com.termux.terminal.TerminalSession
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.agents.Versions
import io.github.jonjonesbr.jangada.chat.AgentChat
import io.github.jonjonesbr.jangada.chat.ChatState
import io.github.jonjonesbr.jangada.chat.CodeMode
import io.github.jonjonesbr.jangada.chat.chatState
import io.github.jonjonesbr.jangada.linux.JobMemory
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.ui.ServiceBind
import io.github.jonjonesbr.jangada.ui.resumeCloneProgress
import io.github.jonjonesbr.jangada.ui.showCloneFailure
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Tela inicial: o catálogo de agentes e as sessões em andamento.
 * Instalar e atualizar acontecem aqui mesmo, em segundo plano, com
 * progresso no cartão; o terminal só abre quando você toca em Abrir.
 */
class HomeActivity : JangadaActivity() {

    internal lateinit var linux: LinuxEnv
    internal lateinit var recipes: List<AgentRecipe>
    private var uiReady = false

    /** Cartão de boas-vindas; null depois de tirado da tela. */
    private var welcomeCard: View? = null
    private var welcomeStep = 0
    /** Aviso quando as notificações do app estão desligadas no Android. */
    private lateinit var notificationsCard: View
    private lateinit var lanStatusCard: View
    private lateinit var lanStatusText: TextView
    private lateinit var openLanAccess: ImageView

    internal var service: TerminalService? = null

    /** Pasta do clone ou cópia que falhou (extra do aviso), esperando o serviço para mostrar o log. */
    private var pendingCloneFailure: String? = null

    /** Pedido de "Fechar tudo" vindo do aviso, esperando o serviço para perguntar antes de encerrar. */
    private var pendingCloseAll = false

    /** true com o painel de "Fechar tudo" na tela: um segundo toque no aviso não empilha outro. */
    private var closeAllDialogShowing = false

    internal val mainHandler = Handler(Looper.getMainLooper())
    private val prefs by lazy { AgentPrefs.prefs(this) }
    private val sessionsListener: () -> Unit = { jobsController.renderSessions() }
    /** IP novo do painel: só esta tela limpa o aviso se ainda for dona do slot (ver onStop). */
    private val lanAddressListener: (String) -> Unit = { url ->
        io.github.jonjonesbr.jangada.ui.LanAccessSheet.notifyAddressChanged(this, url)
    }

    private val storageFlow = HomeStorageFlow(this)
    private val newJobFlow = NewJobFlow(this)
    private val dataFlow = HomeDataFlow(this, newJobFlow)
    private val updateFlow = HomeUpdateFlow(this) { service?.openWorkCount() ?: 0 }
    private val jobsController = HomeJobsController(
        activity = this,
        newJobFlow = newJobFlow,
        onRenderLanStatus = ::renderLanStatus,
        onMemoryShortChanged = ::setMemoryShort,
    )
    private val agentsController = HomeAgentsController(
        activity = this,
        newJobFlow = newJobFlow,
        onJobsSectionChanged = { jobsController.renderJobsSection() },
    )

    internal var installed: Set<String>?
        get() = agentsController.installed
        set(value) {
            agentsController.installed = value
        }

    internal var installedVersions: Map<String, String>
        get() = agentsController.installedVersions
        set(value) {
            agentsController.installedVersions = value
        }

    internal var paused = true
    /** Views do bloco Sistema (ver renderSystem). */
    private lateinit var systemTitle: TextView
    private lateinit var systemAlert: TextView
    private lateinit var systemBody: View
    /** Alertas do bloco Sistema recolhido: pouca memória (renderFit) e pouco espaço ou sem acesso (renderStorage). */
    private var memoryShort = false
    internal var storageShort = false
    internal var backupDue = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (StartupGuard.isRecovering(this)) {
            startActivity(Intent(this, RecoveryActivity::class.java))
            finish()
            return
        }
        dataFlow.restoreState(savedInstanceState)
        linux = LinuxEnv(this)
        if (linux.isDeviceSupported && !linux.isReady) {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
            return
        }

        // Aviso de clone que falhou: a tela abre com o log (ver showPendingCloneFailure).
        if (savedInstanceState == null) takeCloneFailure(intent)
        // O pedido de fechar tudo vale também na tela restaurada: o extra só é consumido aqui.
        takeCloseAll(intent)
        setContentView(R.layout.activity_home)
        agentsController.bind(
            HomeAgentsController.Views(
                agentsList = findViewById(R.id.agents),
                moreAgentsRow = findViewById(R.id.more_agents),
                updateAllButton = findViewById(R.id.update_all),
            ),
        )
        val newJobButton = findViewById<Button>(R.id.home_new_job)
        jobsController.bind(
            HomeJobsController.Views(
                sessionsList = findViewById(R.id.sessions),
                runningTitle = findViewById(R.id.running_title),
                closeChatsButton = findViewById(R.id.home_close_chats),
                filterRow = findViewById(R.id.job_filter),
                filterChips = findViewById(R.id.job_filter_chips),
                newJobButton = newJobButton,
                projectActionsRow = findViewById(R.id.home_project_actions),
                jobsEmpty = findViewById(R.id.home_jobs_empty),
                memoryBlock = findViewById(R.id.home_memory),
                memoryAgents = findViewById(R.id.home_memory_agents),
                memoryOther = findViewById(R.id.home_memory_other),
                memoryFree = findViewById(R.id.home_memory_free),
                memoryText = findViewById(R.id.home_memory_text),
                memoryFit = findViewById(R.id.home_memory_fit),
                memoryLegend = findViewById(R.id.home_memory_legend),
                legendAgents = findViewById(R.id.home_memory_legend_agents),
                legendOther = findViewById(R.id.home_memory_legend_other),
                legendFree = findViewById(R.id.home_memory_legend_free),
            ),
        )
        uiReady = true

        findViewById<Button>(R.id.home_new_project).setOnClickListener { newJobFlow.createProjectDirect() }
        findViewById<Button>(R.id.home_clone_project).setOnClickListener { newJobFlow.cloneProjectDirect() }
        systemTitle = findViewById(R.id.system_title)
        systemAlert = findViewById(R.id.system_alert)
        systemBody = findViewById(R.id.system_body)
        systemTitle.setOnClickListener { toggleSystem() }
        systemAlert.setOnClickListener { toggleSystem() }
        renderSystem()
        newJobButton.setOnClickListener { newJobFlow.startNewJob() }
        findViewById<Button>(R.id.home_chat_data).setOnClickListener { dataFlow.show() }
        updateFlow.bind(
            HomeUpdateFlow.Views(
                homeButton = findViewById(R.id.home_update_app),
                card = findViewById(R.id.app_update_card),
                title = findViewById(R.id.app_update_title),
                body = findViewById(R.id.app_update_body),
                progress = findViewById(R.id.app_update_progress),
                action = findViewById(R.id.app_update_action),
                secondary = findViewById(R.id.app_update_secondary),
            ),
        )
        if (intent.getBooleanExtra(EXTRA_CHECK_UPDATE, false)) {
            intent.removeExtra(EXTRA_CHECK_UPDATE)
            updateFlow.triggerManualCheck()
        }
        recipes = AgentCatalog.load(this)

        findViewById<Button>(R.id.open_terminal).setOnClickListener { openTerminal() }
        findViewById<Button>(R.id.storage_allow).setOnClickListener { storageFlow.requestStorage() }
        findViewById<Button>(R.id.storage_details).setOnClickListener { storageFlow.showSpaceDetails() }
        notificationsCard = findViewById(R.id.notifications_card)
        findViewById<Button>(R.id.notifications_open).setOnClickListener { openNotificationSettings() }
        lanStatusCard = findViewById(R.id.lan_status_card)
        lanStatusText = findViewById(R.id.lan_status_text)
        openLanAccess = findViewById(R.id.open_lan_access)
        openLanAccess.setOnClickListener { openLanSheet() }
        lanStatusCard.setOnClickListener { openLanSheet() }
        findViewById<Button>(R.id.lan_status_share).setOnClickListener {
            val status = service?.lanStatus() ?: return@setOnClickListener
            io.github.jonjonesbr.jangada.ui.LanAccessSheet.shareAccess(this, status)
        }
        findViewById<Button>(R.id.lan_status_copy).setOnClickListener {
            val status = service?.lanStatus() ?: return@setOnClickListener
            val link = io.github.jonjonesbr.jangada.ui.LanAccessSheet.directLink(status) ?: return@setOnClickListener
            io.github.jonjonesbr.jangada.ui.LanAccessSheet.copyText(this, "Jangada LAN", link, R.string.lan_copied)
        }
        findViewById<Button>(R.id.lan_status_stop).setOnClickListener {
            service?.stopLanServer()
            renderLanStatus()
        }
        findViewById<Button>(R.id.projects_open).setOnClickListener { startActivity(Intent(this, ProjectsActivity::class.java)) }
        findViewById<Button>(R.id.lan_access_open).setOnClickListener { openLanSheet() }
        findViewById<View>(R.id.open_settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        // Tour de boas-vindas (3 cartões): só depois de instalar o Linux e até o usuário dispensar.
        welcomeCard = findViewById<View>(R.id.welcome_card)
        findViewById<Button>(R.id.welcome_dismiss).setOnClickListener {
            AppSettings(this).welcomeDismissed = true
            removeWelcome()
        }
        findViewById<Button>(R.id.welcome_next).setOnClickListener {
            if (welcomeStep + 1 < WELCOME_STEPS.size) {
                welcomeStep++
                renderWelcome()
            } else {
                AppSettings(this).welcomeDismissed = true
                removeWelcome()
            }
        }
        if (!linux.isReady || AppSettings(this).welcomeDismissed) removeWelcome() else renderWelcome()
        if (!linux.isDeviceSupported) findViewById<View>(R.id.unsupported).visibility = View.VISIBLE
        // Abre com a última detecção gravada: os cartões já mostram instalado, versão e tamanho
        // sem ficar em "Verificando" enquanto o Debian responde.
        agentsController.loadCached()
        agentsController.renderAgents()
        agentsController.fetchLatestVersions()
        showLastCrash()
    }

    /** Mostra o cartão quando as notificações do app estão desligadas no sistema; some assim que ligam. */
    private fun renderNotifications() {
        val enabled = (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).areNotificationsEnabled()
        notificationsCard.visibility = if (enabled) View.GONE else View.VISIBLE
        if (!enabled) askNotificationsOnce()
    }

    /**
     * Quem instalou o Linux antes do Android 13, ou tocou em "Agora não", nunca recebeu o pedido.
     * Pede uma única vez, em linha; depois disso o cartão continua levando aos ajustes.
     */
    private fun askNotificationsOnce() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        val prefs = getSharedPreferences("notifications", Context.MODE_PRIVATE)
        if (prefs.getBoolean("asked", false)) return
        prefs.edit().putBoolean("asked", true).apply()
        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
    }

    /** Abre os ajustes de notificação do app no Android (com fallback para os detalhes do app). */
    private fun openNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        runCatching { startActivity(intent) }.onFailure { err ->
            android.util.Log.w("HomeActivity", "Falha ao abrir ajustes de notificação", err)
            runCatching {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }.onFailure { fallbackErr ->
                android.util.Log.w("HomeActivity", "Falha ao abrir detalhes do app", fallbackErr)
                Toast.makeText(this, R.string.notifications_off_open, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Tira o cartão de boas-vindas da tela, sem recriar a tela. */
    private fun removeWelcome() {
        val card = welcomeCard ?: return
        (card.parent as? ViewGroup)?.removeView(card)
        welcomeCard = null
    }

    /** Atualiza título, texto, passo (1/3..3/3) e botões do tour de boas-vindas. */
    private fun renderWelcome() {
        if (welcomeCard == null) return
        val idx = welcomeStep.coerceIn(0, WELCOME_STEPS.lastIndex)
        val (titleRes, bodyRes) = WELCOME_STEPS[idx]
        findViewById<TextView>(R.id.welcome_title).setText(titleRes)
        findViewById<TextView>(R.id.welcome_body).setText(bodyRes)
        findViewById<TextView>(R.id.welcome_step).text = getString(R.string.home_welcome_step, idx + 1, WELCOME_STEPS.size)
        val last = idx == WELCOME_STEPS.lastIndex
        findViewById<Button>(R.id.welcome_next).visibility = if (last) View.GONE else View.VISIBLE
    }

    /** Se o app fechou sozinho da última vez, mostra os detalhes para copiar (leitura fora da main). */
    private fun showLastCrash() {
        val file = JangadaApp.crashFile(this)
        AppExecutors.io.execute {
            if (!file.isFile) return@execute
            val details = runCatching { file.readText() }.getOrDefault("")
            runCatching { file.delete() }
            if (details.isBlank()) return@execute
            JangadaApp.lastCrashPreview = details.take(4096)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                AlertDialog.Builder(this)
                    .setTitle(R.string.crash_title)
                    .setMessage(getString(R.string.crash_message) + "\n\n" + details.lineSequence().take(6).joinToString("\n"))
                    .setPositiveButton(R.string.crash_copy) { _, _ ->
                        getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("Jangada crash", details))
                        Toast.makeText(this, R.string.setup_copied, Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!uiReady) return
        connection.bind(Intent(this, TerminalService::class.java))
        agentsController.refreshInstalled()
        storageFlow.renderStorage()
        updateFlow.onAppOpened()
    }

    // ---- Sistema (bloco recolhível no fim da Home) ----

    /** Expandido ou recolhido: o estado fica nas prefs dos agentes (começa recolhido). */
    private fun systemOpen(): Boolean = prefs.getBoolean(SYSTEM_EXPANDED_KEY, false)

    private fun toggleSystem() {
        prefs.edit().putBoolean(SYSTEM_EXPANDED_KEY, !systemOpen()).apply()
        renderSystem()
    }

    /**
     * Cabeçalho ▾/▴ e corpo do bloco Sistema (o corpo só aparece expandido). Recolhido, a linha de alerta
     * mostra pouca memória ([memoryShort]) e armazenamento ([storageShort]); tocar nela expande.
     */
    internal fun renderSystem() {
        val open = systemOpen()
        val title = getString(if (open) R.string.home_system_open else R.string.home_system_closed)
        if (systemTitle.text.toString() != title) systemTitle.text = title
        val description = getString(if (open) R.string.home_system_open_description else R.string.home_system_closed_description)
        if (systemTitle.contentDescription?.toString() != description) systemTitle.contentDescription = description
        systemBody.visibility = if (open) View.VISIBLE else View.GONE
        val alerts = buildList {
            if (memoryShort) add(getString(R.string.home_system_alert_memory))
            if (storageShort) add(getString(R.string.home_system_alert_storage))
            if (backupDue) add(getString(R.string.home_system_alert_backup))
        }
        val alert = if (open) "" else alerts.joinToString("\n")
        if (systemAlert.text.toString() != alert) systemAlert.text = alert
        systemAlert.visibility = if (alert.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun setMemoryShort(short: Boolean) {
        if (short != memoryShort) {
            memoryShort = short
            renderSystem()
        }
    }

    override fun onResume() {
        super.onResume()
        paused = false
        service?.homeScreenVisible = true
        // Relê os limites baratos (Codex/OpenCode) para os cartões não abrirem com valor velho.
        service?.refreshCheapLimits()
        if (!uiReady) return
        // O Android pode matar o processo sem aviso: conta o que estava aberto (só uma vez).
        showKillNotice()
        renderNotifications()
        updateFlow.onResume()
        if (storageFlow.askedStorage) storageFlow.afterStorageRequest() else storageFlow.renderStorage()
        // Sem serviço, não há o que mudar nos cartões: onServiceConnected desenha quando ligar.
        if (service != null) {
            agentsController.renderAgents()
            jobsController.renderSessions()
            jobsController.requestReviews(jobsController.allJobFolders())
            showPendingCloseAll()
        }
    }

    /** Aviso de uma execução interrompida pelo sistema: o marcador diz o que estava aberto. */
    private fun showKillNotice() {
        val summary = WorkMarker.takeNotice(this) ?: return
        AlertDialog.Builder(this)
            .setTitle(R.string.home_kill_title)
            .setMessage(getString(R.string.home_kill_message, summary))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    override fun onPause() {
        paused = true
        service?.homeScreenVisible = false
        agentsController.onPause()
        jobsController.onPause()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeCloneFailure(intent)
        showPendingCloneFailure()
        takeCloseAll(intent)
        showPendingCloseAll()
        if (intent.getBooleanExtra(EXTRA_CHECK_UPDATE, false)) {
            intent.removeExtra(EXTRA_CHECK_UPDATE)
            updateFlow.triggerManualCheck()
        }
    }

    /** Guarda o pedido de fechar tudo e tira o extra do intent (para não repetir ao girar a tela). */
    private fun takeCloseAll(intent: Intent?) {
        val target = intent ?: return
        if (!target.getBooleanExtra(EXTRA_CLOSE_ALL, false)) return
        pendingCloseAll = true
        target.removeExtra(EXTRA_CLOSE_ALL)
    }

    /**
     * Com o serviço ligado, pergunta antes de fechar tudo: a ação do aviso não encerra mais na hora.
     * Sem nenhum trabalho aberto não há o que fechar, então só fica na tela inicial.
     */
    private fun showPendingCloseAll() {
        if (!pendingCloseAll) return
        val svc = service ?: return
        pendingCloseAll = false
        if (closeAllDialogShowing) return
        val count = svc.openWorkCount()
        if (count <= 0) return
        closeAllDialogShowing = true
        AlertDialog.Builder(this)
            .setTitle(R.string.close_all_title)
            .setMessage(resources.getQuantityString(R.plurals.close_all_message, count, count))
            .setPositiveButton(R.string.service_exit) { _, _ -> svc.exitNow() }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { closeAllDialogShowing = false }
            .show()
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

    override fun onStop() {
        agentsController.onStop()
        jobsController.onStop()
        service?.let {
            it.removeSessionsListener(sessionsListener)
            it.onTasksChanged = null
            it.onLimitsChanged = null
            // O slot pode já ser de outra tela (Home → Chat): só limpa se ainda for nosso.
            if (it.onLanAddressChanged === lanAddressListener) it.onLanAddressChanged = null
        }
        service = null
        // Desfaz o bind sempre que foi feito, mesmo se a conexão ainda não chegou.
        connection.unbind()
        super.onStop()
    }

    override fun onDestroy() {
        updateFlow.onDestroy()
        storageFlow.destroy() // o painel de espera fecha sem avisar (Sheet): para o cálculo aqui
        agentsController.onDestroy()
        jobsController.onDestroy()
        super.onDestroy()
    }

    /** Ligação ao serviço (onStart liga, onStop desliga). */
    private val connection = ServiceBind(
        this,
        // A tela já saiu da frente antes da conexão: a ligação é desfeita e nada é registrado.
        wanted = { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
        onConnected = { binder ->
            val svc = (binder as TerminalService.LocalBinder).service
            service = svc
            // Se a tela já estava em primeiro plano quando o serviço chegou, o onResume não pôde avisar.
            if (!paused) svc.homeScreenVisible = true
            svc.addSessionsListener(sessionsListener)
            svc.onTasksChanged = { agentsController.onTasksChanged() }
            svc.onLimitsChanged = { agentsController.renderAgents() }
            // O painel no navegador não descobre o IP novo sozinho: avisa que o link/QR mudou.
            svc.onLanAddressChanged = lanAddressListener
            svc.refreshCheapLimits()
            // Tarefas que terminaram com a tela fora (ex.: a fila do Atualizar todos) também contam.
            if (agentsController.acknowledgeFinished(svc)) agentsController.refreshInstalled(force = true)
            jobsController.renderSessions()
            agentsController.renderAgents()
            showPendingCloneFailure()
            showPendingCloseAll()
            // Clone que seguia com a tela fora: o progresso volta (terminando bem, abre o chat).
            // Clone sem agente (iniciado na tela Projetos) não abre chat.
            resumeCloneProgress(svc, { it.source == null && it.agentId.isNotEmpty() }) { done ->
                if (done.state == TerminalService.CloneTask.State.OK) openChat(done.agentId, done.folder)
                else showCloneFailure(done)
            }
        },
        onDisconnected = {
            service = null
            renderLanStatus()
        },
    )

    internal fun confirmCancel(recipe: AgentRecipe) = agentsController.confirmCancel(recipe)

    /** Terminal reutilizável: mesma identidade e pasta, com o processo ainda ativo. */
    internal fun activeTerminal(agentId: String, folder: String): TerminalSession? = service?.let { svc ->
        svc.sessions.lastOrNull { session ->
            ActiveTerminalMatcher.matches(
                agentId = agentId,
                folder = folder,
                sessionAgent = svc.sessionAgent[session.mHandle],
                sessionFolder = svc.sessionFolder[session.mHandle].orEmpty(),
                isRunning = session.isRunning,
            )
        }
    }

    internal fun dp(value: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    /** Abrir um agente que já tem sessão aberta na pasta atual volta para ela, em vez de abrir outra. */
    internal fun openAgent(recipe: AgentRecipe) {
        // A pasta do chat vale para o terminal; apagada ou trocada por link, volta para a raiz.
        val folder = Workspace.existing(linux.rootfs, AppSettings(this).chatFolder)
        val existing = activeTerminal(recipe.id, folder)
        if (existing != null) showSession(existing.mHandle)
        else openTerminal(recipe.name, agentScript(recipe, folder), agent = recipe.id, folder = folder)
    }

    /**
     * Comando que abre o agente no terminal. Só o Claude recebe o Code Mode do trabalho (a variável vale
     * durante o Claude; o shell segue aberto, então ela sai no fim, ver CodeMode.terminalSuffix).
     */
    private fun agentScript(recipe: AgentRecipe, folder: String): String {
        val script = recipe.launchScript(Workspace.path(folder))
        if (recipe.id != TerminalService.CLAUDE) return script
        val on = AppSettings(this).codeModeFor(TerminalService.chatKey(recipe.id, folder))
        return CodeMode.terminalPrefix(on) + script + CodeMode.terminalSuffix(on)
    }

    /** Abre a tela de chat de um agente; com [folder], a do trabalho dessa pasta (sem ela, a última usada). */
    internal fun openChat(agentId: String, folder: String? = null, fresh: Boolean = false, showHistory: Boolean = false) {
        val intent = Intent(this, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_AGENT_ID, agentId)
        if (folder != null) intent.putExtra(ChatActivity.EXTRA_FOLDER, folder)
        // Nova conversa: o chat abre uma conversa nova em vez de continuar a última (ver ChatActivity.EXTRA_NEW).
        if (fresh) intent.putExtra(ChatActivity.EXTRA_NEW, true)
        if (showHistory) intent.putExtra(ChatActivity.EXTRA_SHOW_HISTORY, true)
        startActivity(intent)
    }

    /**
     * Abre um trabalho na pasta [folder] com o agente escolhido: no chat quando o agente tem chat,
     * no terminal quando só funciona por lá (ex.: Freebuff).
     */
    internal fun openJob(recipe: AgentRecipe, folder: String, fresh: Boolean = false) {
        if (recipe.hasChat) openChat(recipe.id, folder, fresh = fresh) else openTerminalJob(recipe, folder, fresh = fresh)
    }

    /** Abre o agente só-terminal na pasta [folder], voltando para a sessão aberta ali, se já houver (exceto em nova conversa). */
    internal fun openTerminalJob(recipe: AgentRecipe, folder: String, fresh: Boolean = false) {
        // A última pasta usada passa a ser esta, como no chat: o cartão do agente abre o mesmo trabalho.
        AppSettings(this).chatFolder = folder
        val existing = if (fresh) null else activeTerminal(recipe.id, folder)
        if (existing != null) showSession(existing.mHandle)
        else openTerminal(recipe.name, agentScript(recipe, folder), agent = recipe.id, folder = folder)
    }

    internal fun showSession(handle: String) {
        startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SESSION, handle))
    }

    internal fun openTerminal(
        title: String? = null,
        script: String? = null,
        agent: String? = null,
        folder: String = "",
        secrets: Boolean = true,
    ) {
        val intent = Intent(this, MainActivity::class.java)
        if (script != null) {
            intent.putExtra(MainActivity.EXTRA_TITLE, title)
            intent.putExtra(MainActivity.EXTRA_SCRIPT, script)
            intent.putExtra(MainActivity.EXTRA_FOLDER, folder)
            intent.putExtra(MainActivity.EXTRA_SECRETS, secrets)
            if (agent != null) intent.putExtra(MainActivity.EXTRA_AGENT, agent)
        } else {
            intent.putExtra(MainActivity.EXTRA_NEW_SHELL, true)
        }
        startActivity(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        dataFlow.saveState(outState)
    }

    internal fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    private fun openLanSheet() {
        val svc = service ?: return
        io.github.jonjonesbr.jangada.ui.LanAccessSheet.show(this, svc) { renderLanStatus() }
    }

    private fun renderLanStatus() {
        val status = service?.lanStatus()
        val running = status != null && status.running
        openLanAccess.setColorFilter(
            androidx.core.content.ContextCompat.getColor(
                this,
                if (running) R.color.setup_done else R.color.setup_muted_text,
            ),
        )
        if (!running) {
            lanStatusCard.visibility = View.GONE
            return
        }
        val pin = status!!.pin.orEmpty()
        val spacedPin = if (pin.length == 6) "${pin.substring(0, 3)} ${pin.substring(3)}" else pin
        val lines = mutableListOf<String>()
        if (status.url != null) {
            lines += status.url
            lines += "${getString(R.string.lan_pin_label)}: $spacedPin"
        } else {
            lines += getString(R.string.lan_status_no_ip, status.port, spacedPin)
        }
        lines += if (status.connectedClients <= 0) {
            getString(R.string.lan_connected_none)
        } else {
            getString(R.string.lan_connected_count, status.connectedClients)
        }
        lanStatusText.text = lines.joinToString("\n")
        val hasUrl = status.url != null
        findViewById<View>(R.id.lan_status_share).visibility = if (hasUrl) View.VISIBLE else View.GONE
        findViewById<View>(R.id.lan_status_copy).visibility = if (hasUrl) View.VISIBLE else View.GONE
        lanStatusCard.visibility = View.VISIBLE
    }

    companion object {
        /** Extra do aviso: a tela inicial abre com o pedido de fechar tudo (ver showPendingCloseAll). */
        const val EXTRA_CLOSE_ALL = "close_all"
        const val EXTRA_CHECK_UPDATE = "check_update"
        private const val REQUEST_NOTIFICATIONS = 3
        /** Chave em prefs: o bloco Sistema da Home está expandido (começa recolhido). */
        private const val SYSTEM_EXPANDED_KEY = "home_system_expanded"
        /** Os 3 cartões do tour de boas-vindas (título e corpo), exibidos uma vez após o Setup. */
        private val WELCOME_STEPS = listOf(
            R.string.home_welcome_title to R.string.home_welcome_body,
            R.string.home_welcome_title_2 to R.string.home_welcome_body_2,
            R.string.home_welcome_title_3 to R.string.home_welcome_body_3,
        )
    }
}

/** O estado de um trabalho de chat, em texto ("Trabalhando", "Esperando você"...). */
internal fun stateText(context: Context, state: ChatState): String = context.getString(
    when (state) {
        ChatState.WORKING -> R.string.chat_state_working
        ChatState.WAITING -> R.string.chat_state_waiting
        ChatState.READY -> R.string.chat_state_ready
        ChatState.ASLEEP -> R.string.chat_state_asleep
        ChatState.STOPPED -> R.string.chat_state_stopped
    },
)

/**
 * Detalhe de memória de um trabalho, na tela inicial e no painel ⇄: "Dormindo", "≈ 80 MB · 3 processos"
 * ou null quando não há relatório (o chamador põe o texto que quiser no lugar).
 */
internal fun jobMemoryText(context: Context, chat: AgentChat, usage: JobMemory.Usage?): String? = when {
    chatState(chat) == ChatState.ASLEEP -> context.getString(R.string.home_job_asleep_memory)
    usage == null -> null
    // Sem processos contados (só a memória do próprio agente): "0 processo" não diz nada.
    usage.processes == 0 -> context.getString(R.string.home_job_memory_only, Formatter.formatShortFileSize(context, usage.rssKb * 1024L))
    else -> context.resources.getQuantityString(
        R.plurals.home_job_memory,
        usage.processes,
        Formatter.formatShortFileSize(context, usage.rssKb * 1024L),
        usage.processes,
    )
}

/** Linha de um trabalho: agente, pasta (se não for a raiz) e estado. */
internal fun jobTitle(context: Context, agentName: String, folder: String, state: ChatState): String =
    agentName + (if (folder.isEmpty()) "" else " · $folder") + " · " + stateText(context, state)

/**
 * Versões mais novas do npm, guardadas na memória do processo por 1 hora,
 * compartilhadas pela tela inicial e pelo catálogo da interface web.
 */
internal object LatestVersionCache {
    private const val TTL_MS = 60L * 60 * 1000
    private const val RETRY_MS = 60_000L
    val versions = ConcurrentHashMap<String, String>()
    private val checkedAt = mutableMapOf<String, Long>()
    private val callbacks = mutableListOf<() -> Unit>()
    @Volatile var checking = false
        private set

    @Synchronized
    fun refresh(recipes: List<AgentRecipe>, onComplete: (() -> Unit)? = null) {
        val now = SystemClock.elapsedRealtime()
        val pending = recipes.filter { recipe ->
            val expiry = checkedAt[recipe.id]
            recipe.npm != null && (expiry == null || now >= expiry)
        }
        if (pending.isEmpty()) return
        if (onComplete != null) callbacks += onComplete
        if (checking) return
        checking = true
        thread(name = "jangada-latest") {
            for (recipe in pending) {
                val version = Versions.latestOnNpm(requireNotNull(recipe.npm))
                if (version != null) versions[recipe.id] = version else versions.remove(recipe.id)
                synchronized(this) {
                    checkedAt[recipe.id] = SystemClock.elapsedRealtime() + if (version == null) RETRY_MS else TTL_MS
                }
            }
            val complete = synchronized(this) {
                checking = false
                callbacks.toList().also { callbacks.clear() }
            }
            complete.forEach { it() }
        }
    }
}
