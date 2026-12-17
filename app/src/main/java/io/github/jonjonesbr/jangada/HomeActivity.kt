package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.format.Formatter
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import com.termux.terminal.TerminalSession
import io.github.jonjonesbr.jangada.TerminalService.AgentTask
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.agents.Versions
import io.github.jonjonesbr.jangada.chat.AgentChat
import io.github.jonjonesbr.jangada.chat.CodeMode
import io.github.jonjonesbr.jangada.chat.ChatState
import io.github.jonjonesbr.jangada.chat.PlanLimitsParser
import io.github.jonjonesbr.jangada.chat.PlanLimitsStore
import io.github.jonjonesbr.jangada.chat.chatState
import io.github.jonjonesbr.jangada.chat.limitsSummary
import io.github.jonjonesbr.jangada.linux.Git
import io.github.jonjonesbr.jangada.linux.JobMemory
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.WorktreeOverlap
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.ui.ServiceBind
import io.github.jonjonesbr.jangada.ui.Sheet
import io.github.jonjonesbr.jangada.ui.showBatchSelection
import io.github.jonjonesbr.jangada.ui.showCloneFailure
import io.github.jonjonesbr.jangada.ui.resumeCloneProgress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Tela inicial: o catálogo de agentes e as sessões em andamento.
 * Instalar e atualizar acontecem aqui mesmo, em segundo plano, com
 * progresso no cartão; o terminal só abre quando você toca em Abrir.
 */
class HomeActivity : JangadaActivity() {

    internal lateinit var linux: LinuxEnv
    internal lateinit var recipes: List<AgentRecipe>
    private lateinit var agentsList: LinearLayout
    /** Linha "Mais agentes (N)" no fim da lista: abre o painel com os não instalados que não aparecem nela. */
    private lateinit var moreAgentsRow: TextView
    private lateinit var sessionsList: LinearLayout
    private lateinit var runningTitle: TextView
    private lateinit var closeChatsButton: Button
    /** Fileira de filtros da lista de trabalhos (aparece com 4 ou mais linhas). */
    private lateinit var filterRow: View
    private lateinit var filterChips: LinearLayout
    /** Botão "＋ Novo trabalho" e a frase de lista vazia, que fica acima dele. */
    private lateinit var newJobButton: Button
    private lateinit var projectActionsRow: View
    private lateinit var jobsEmpty: TextView
    /** "Atualizar todos (N)", no título da seção de agentes. */
    private lateinit var updateAllButton: Button
    /** Bloco de memória (acima dos filtros): as três partes da barra e o texto. */
    private lateinit var memoryBlock: View
    private lateinit var memoryAgents: View
    private lateinit var memoryOther: View
    private lateinit var memoryFree: View
    private lateinit var memoryText: TextView
    private lateinit var memoryFit: TextView
    private lateinit var memoryLegend: View
    private lateinit var legendAgents: TextView
    private lateinit var legendOther: TextView
    private lateinit var legendFree: TextView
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
    /** Cartão de boas-vindas; null depois de tirado da tela. */
    private var welcomeCard: View? = null
    private var welcomeStep = 0
    /** Aviso quando as notificações do app estão desligadas no Android. */
    private lateinit var notificationsCard: View
    private lateinit var lanStatusCard: View
    private lateinit var lanStatusText: TextView
    private lateinit var openLanAccess: android.widget.ImageView

    /**
     * Comandos encontrados no Debian. Começa com a última lista gravada (para os cartões abrirem
     * prontos) e é trocado assim que a detecção responde; null só sem detecção nem lista gravada.
     */
    internal var installed: Set<String>? = null
    /** Versão instalada por comando. Trocada inteira na thread principal a cada rodada bem-sucedida. */
    @Volatile
    internal var installedVersions: Map<String, String> = emptyMap()
    /** Espaço ocupado por cada agente instalado, em KB (por comando). Trocado como [installedVersions]. */
    @Volatile
    private var installedSizes: Map<String, Long> = emptyMap()
    /** Versão mais nova publicada, por id do agente (quando há fonte). Fica no cache do processo. */
    private val latestVersions = LatestVersionCache.versions
    internal var service: TerminalService? = null

    /** Pasta do clone ou cópia que falhou (extra do aviso), esperando o serviço para mostrar o log. */
    private var pendingCloneFailure: String? = null

    /** Pedido de "Fechar tudo" vindo do aviso, esperando o serviço para perguntar antes de encerrar. */
    private var pendingCloseAll = false

    /** true com o painel de "Fechar tudo" na tela: um segundo toque no aviso não empilha outro. */
    private var closeAllDialogShowing = false

    /** Cartão de cada agente (id -> view), para mexer só no que mudou. */
    private val cards = HashMap<String, View>()
    /** Ids dos cartões desenhados, na ordem; se a lista não mudar, os cartões são reaproveitados. */
    private var drawnCardIds: List<String> = emptyList()
    /** Chaves das linhas da lista de trabalhos na ordem (ver [renderSessions]). */
    private var drawnSessionKeys: List<String> = emptyList()
    /** Views das linhas desenhadas, na mesma ordem de [drawnSessionKeys], para reaproveitar. */
    private val sessionRowViews = ArrayList<View>()
    /** Estado de cada tarefa na última vez que os cartões foram desenhados. */
    private val drawnTasks = HashMap<String, HomeJobsState.TaskMarkSnapshot>()
    /** Ids na fila de atualização na última vez que os cartões foram desenhados. */
    private var drawnQueue: Set<String> = emptySet()
    internal val mainHandler = Handler(Looper.getMainLooper())
    private var renderScheduled = false
    private val renderLater = Runnable {
        renderScheduled = false
        if (!isDestroyed) renderAgents()
    }
    /** Detecção do Debian em andamento; [detectAgain] pede mais uma rodada quando ela termina. */
    private val detecting = AtomicBoolean(false)
    private val detectAgain = AtomicBoolean(false)
    /** Pede a próxima rodada com versões e tamanhos, mesmo que a anterior tenha sido só a lista. */
    private val probeAgain = AtomicBoolean(false)

    private val prefs by lazy { AgentPrefs.prefs(this) }
    /** Limites do plano que cada agente informou (ver PlanLimitsStore). */
    private val limitsStore by lazy { PlanLimitsStore(this) }
    private val sessionsListener: () -> Unit = { renderSessions() }
    /** IP novo do painel: só esta tela limpa o aviso se ainda for dona do slot (ver onStop). */
    private val lanAddressListener: (String) -> Unit = { url ->
        io.github.jonjonesbr.jangada.ui.LanAccessSheet.notifyAddressChanged(this, url)
    }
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
    /** Estados dos trabalhos na última vez que a lista foi desenhada. */
    private var drawnJobStates: List<Pair<String, ChatState>> = emptyList()
    /** Muda ao iniciar nova leitura ou pausar a tela: descarta resultado velho de [renderMemory]. */
    private var memoryGen = 0
    private val simpleMode get() = AppSettings(this).simpleMode
    private val storageFlow = HomeStorageFlow(this)
    private val newJobFlow = NewJobFlow(this)
    private val dataFlow = HomeDataFlow(this, newJobFlow)
    internal var paused = true
    /** Views do bloco Sistema (ver renderSystem). */
    private lateinit var systemTitle: TextView
    private lateinit var systemAlert: TextView
    private lateinit var systemBody: View
    /** Alertas do bloco Sistema recolhido: pouca memória (renderFit) e pouco espaço ou sem acesso (renderStorage). */
    private var memoryShort = false
    internal var storageShort = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        agentsList = findViewById(R.id.agents)
        moreAgentsRow = findViewById(R.id.more_agents)
        sessionsList = findViewById(R.id.sessions)
        runningTitle = findViewById(R.id.running_title)
        closeChatsButton = findViewById<Button>(R.id.home_close_chats).apply {
            setOnClickListener { showCloseChats() }
        }
        filterRow = findViewById(R.id.job_filter)
        filterChips = findViewById(R.id.job_filter_chips)
        newJobButton = findViewById(R.id.home_new_job)
        projectActionsRow = findViewById(R.id.home_project_actions)
        findViewById<Button>(R.id.home_new_project).setOnClickListener { newJobFlow.createProjectDirect() }
        findViewById<Button>(R.id.home_clone_project).setOnClickListener { newJobFlow.cloneProjectDirect() }
        jobsEmpty = findViewById(R.id.home_jobs_empty)
        updateAllButton = findViewById(R.id.update_all)
        memoryBlock = findViewById(R.id.home_memory)
        memoryAgents = findViewById(R.id.home_memory_agents)
        memoryOther = findViewById(R.id.home_memory_other)
        memoryFree = findViewById(R.id.home_memory_free)
        memoryText = findViewById(R.id.home_memory_text)
        memoryFit = findViewById(R.id.home_memory_fit)
        memoryLegend = findViewById(R.id.home_memory_legend)
        legendAgents = findViewById(R.id.home_memory_legend_agents)
        legendOther = findViewById(R.id.home_memory_legend_other)
        legendFree = findViewById(R.id.home_memory_legend_free)
        systemTitle = findViewById(R.id.system_title)
        systemAlert = findViewById(R.id.system_alert)
        systemBody = findViewById(R.id.system_body)
        systemTitle.setOnClickListener { toggleSystem() }
        systemAlert.setOnClickListener { toggleSystem() }
        renderSystem()
        newJobButton.setOnClickListener { newJobFlow.startNewJob() }
        findViewById<Button>(R.id.home_chat_data).setOnClickListener { dataFlow.show() }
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
        installed = AgentPrefs.installedCommands(this)
        installedVersions = AgentPrefs.installedVersions(this)
        installedSizes = AgentPrefs.installedSizes(this)
        renderAgents()
        fetchLatestVersions()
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
        val prefs = getSharedPreferences("notifications", android.content.Context.MODE_PRIVATE)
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
        if (!::agentsList.isInitialized) return
        connection.bind(Intent(this, TerminalService::class.java))
        refreshInstalled()
        storageFlow.renderStorage()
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
        }
        val alert = if (open) "" else alerts.joinToString("\n")
        if (systemAlert.text.toString() != alert) systemAlert.text = alert
        systemAlert.visibility = if (alert.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Esconde o bloco de memória e tira o alerta de pouca memória do bloco Sistema. */
    private fun hideMemory() {
        memoryBlock.visibility = View.GONE
        memoryShort = false
        renderSystem()
    }

    override fun onResume() {
        super.onResume()
        paused = false
        service?.homeScreenVisible = true
        // Relê os limites baratos (Codex/OpenCode) para os cartões não abrirem com valor velho.
        service?.refreshCheapLimits()
        if (!::agentsList.isInitialized) return
        // O Android pode matar o processo sem aviso: conta o que estava aberto (só uma vez).
        showKillNotice()
        renderNotifications()
        if (storageFlow.askedStorage) storageFlow.afterStorageRequest() else storageFlow.renderStorage()
        // Sem serviço, não há o que mudar nos cartões: onServiceConnected desenha quando ligar.
        if (service != null) {
            renderAgents()
            renderSessions()
            requestReviews(allJobFolders())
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
        memoryGen++
        reviewGen++
        service?.homeScreenVisible = false
        mainHandler.removeCallbacks(jobsTicker)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeCloneFailure(intent)
        showPendingCloneFailure()
        takeCloseAll(intent)
        showPendingCloseAll()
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
        storageFlow.destroy() // o painel de espera fecha sem avisar (Sheet): para o cálculo aqui
        mainHandler.removeCallbacks(renderLater)
        mainHandler.removeCallbacks(jobsTicker)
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
            svc.onTasksChanged = { onTasksChanged() }
            svc.onLimitsChanged = { renderAgents() }
            // O painel no navegador não descobre o IP novo sozinho: avisa que o link/QR mudou.
            svc.onLanAddressChanged = lanAddressListener
            svc.refreshCheapLimits()
            // Tarefas que terminaram com a tela fora (ex.: a fila do Atualizar todos) também contam.
            if (acknowledgeFinished(svc)) refreshInstalled(force = true)
            renderSessions()
            renderAgents()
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

    // ---- O que está instalado e em que versão ----

    /**
     * Pergunta ao Debian quais agentes existem e em que versão (em segundo plano).
     * Só uma detecção roda por vez; se pedirem outra durante a atual, ela roda de novo ao terminar.
     *
     * A lista de instalados é rápida; versões e tamanhos não (a de `cmd` passa de 20 s), então
     * só são relidas de vez em quando ([PROBE_TTL_MS]) ou com [force] (acabou uma instalação).
     */
    private fun refreshInstalled(force: Boolean = false) {
        if (!linux.isReady) return
        if (force) probeAgain.set(true)
        val probedAt = AgentPrefs.probedAt(this)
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
        runOnUiThread {
            if (isDestroyed || installed != null) return@runOnUiThread
            installed = AgentPrefs.installedCommands(this) ?: emptySet()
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
            AgentPrefs.saveInstalledCommands(this, found)
            val snapshot = HashSet(found)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                installed = snapshot
                renderAgents()
            }
        }

        val code = runCatching {
            linux.runBash(AgentCatalog.detectScript(recipes, slow)) { line ->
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
            AgentPrefs.saveProbe(this, merged.versions, merged.sizes, System.currentTimeMillis())
        }
        // A rodada rápida achou agente novo ou a menos desde a última vez: relê versões e tamanhos.
        if (HomeCatalogState.shouldReprobe(slow, parsed.found, known)) {
            probeAgain.set(true)
            detectAgain.set(true)
        }
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            installed = merged.installed
            installedVersions = merged.versions
            installedSizes = merged.sizes
            renderAgents()
            // Primeira detecção da sessão: agora dá para reler os limites de quem está instalado.
            service?.refreshCheapLimits()
        }
    }

    /**
     * Busca no npm a versão mais nova de cada agente que tem essa fonte.
     * Só consulta se o cache expirou; se nenhuma consulta der certo (sem rede), não marca o cache,
     * para tentar de novo na próxima vez.
     */
    private fun fetchLatestVersions() {
        LatestVersionCache.refresh(recipes) {
            runOnUiThread {
                if (!isDestroyed && !isFinishing) scheduleRender()
            }
        }
    }

    private fun onTasksChanged() {
        val svc = service ?: return
        // Tarefas que acabaram de dar certo: anota a data e confere de novo o que está instalado.
        if (acknowledgeFinished(svc)) refreshInstalled(force = true)
        // Mudou o estado de alguma tarefa: refaz os cartões. Senão, só a linha da saída.
        if (taskStatesChanged(svc)) renderAgents() else updateRunningLines(svc)
    }

    /** Anota a data das tarefas que deram certo e ainda não foram registradas. true se havia alguma. */
    private fun acknowledgeFinished(svc: TerminalService): Boolean {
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
        mainHandler.postDelayed(renderLater, RENDER_GAP_MS)
    }

    // ---- Cartões ----

    private fun renderAgents() {
        // O estado é anotado antes de desenhar: se mudar no meio, a próxima chamada corrige.
        drawnTasks.clear()
        for ((id, task) in service?.tasks.orEmpty()) {
            drawnTasks[id] = task.toMarkSnapshot()
        }
        drawnQueue = service?.queuedIds().orEmpty()
        val inflater = LayoutInflater.from(this)
        val ordered = listedAgents()
        val ids = ordered.map { it.id }
        if (ids == drawnCardIds && ids.all { cards.containsKey(it) }) {
            // Mesma sequência: reaproveita os cartões e só reaplica os valores (sem recriar views).
            for (recipe in ordered) bindCard(cards.getValue(recipe.id), recipe)
        } else {
            agentsList.removeAllViews()
            cards.clear()
            for (recipe in ordered) {
                val card = buildCard(inflater, recipe)
                cards[recipe.id] = card
                agentsList.addView(card)
            }
            drawnCardIds = ids
        }
        renderMoreAgents(recipes.size - ordered.size)
        renderUpdateAll()
        // O botão Novo trabalho depende do que está instalado, que muda junto com os cartões.
        renderJobsSection()
    }

    /**
     * Agentes da lista principal: os instalados e os que têm tarefa ativa ou recente. Sem detecção
     * (nem lista gravada) ou com nenhum instalado, mostra todos (a boas-vindas manda instalar "abaixo").
     */
    private fun listedAgents(): List<AgentRecipe> {
        val known = installed ?: AgentPrefs.installedCommands(this)
        val installedIds = known?.let { cmds -> recipes.filter { it.command in cmds }.mapTo(HashSet()) { it.id } }
        val tasks = service?.tasks?.mapValues { (_, task) -> task.toSnapshot() }.orEmpty()
        val queuedIds = service?.queuedIds().orEmpty()
        val byId = recipes.associateBy { it.id }
        return HomeCatalogState.listedAgentIds(
            catalogIds = recipes.map { it.id },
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
            moreAgentsRow.visibility = View.GONE
            return
        }
        moreAgentsRow.text = getString(R.string.home_more_agents, count)
        moreAgentsRow.contentDescription = getString(R.string.home_more_agents_description, count)
        moreAgentsRow.setOnClickListener { showMoreAgents() }
        moreAgentsRow.visibility = View.VISIBLE
    }

    /**
     * Painel "Mais agentes": uma linha por agente fora da lista, com a descrição curta. Tocar instala
     * (sem confirmação) e o agente passa para a lista, porque a tarefa vira ativa. Sem Linux suportado
     * as linhas ficam desligadas e o painel explica por quê.
     */
    private fun showMoreAgents() {
        val listed = listedAgents().toSet()
        val hidden = recipes.filter { it !in listed }
        if (hidden.isEmpty()) return
        // Mesma regra do botão Instalar do cartão: precisa da detecção pronta e de aparelho suportado.
        if (linux.isDeviceSupported && installed == null) {
            Toast.makeText(this, R.string.home_agents_checking, Toast.LENGTH_SHORT).show()
            return
        }
        val enabled = linux.isDeviceSupported
        val painel = Sheet(this).title(getString(R.string.home_more_agents_title))
        if (!linux.isDeviceSupported) painel.message(getString(R.string.setup_unsupported))
        painel.rows(hidden.map { recipe ->
            Sheet.Row(title = recipe.name, description = recipe.description(), enabled = enabled) {
                startTask(recipe, updating = false)
            }
        }).show()
    }

    /** "Atualizar todos (N)": aparece com 2 ou mais agentes que pedem atualização e ainda não estão na fila. */
    private fun renderUpdateAll() {
        val pending = updatable(excludeQueued = true)
        if (pending.size < 2) {
            updateAllButton.visibility = View.GONE
            return
        }
        updateAllButton.text = getString(R.string.agent_update_all, pending.size)
        updateAllButton.setOnClickListener {
            val svc = service ?: return@setOnClickListener
            startService(Intent(this, TerminalService::class.java))
            svc.updateAll(pending)
        }
        updateAllButton.visibility = View.VISIBLE
    }

    /**
     * Agentes cujo cartão mostra o botão Atualizar, na ordem do catálogo: instalados, sem tarefa
     * rodando e com [updateLabel] (versão nova, ou sem fonte e não atualizados há uma semana).
     */
    private fun updatable(excludeQueued: Boolean = false): List<AgentRecipe> {
        val known = installed ?: return emptyList()
        val installedIds = recipes.filter { it.command in known }.mapTo(HashSet()) { it.id }
        val tasks = service?.tasks?.mapValues { (_, task) -> task.toSnapshot() }.orEmpty()
        val queuedIds = service?.queuedIds().orEmpty()
        val installedVersionsById = recipes.mapNotNull { r ->
            installedVersions[r.command]?.let { r.id to it }
        }.toMap()
        val updatedAtById = recipes.associate { it.id to prefs.getLong(updatedKey(it.id), 0L) }
        val ids = HomeCatalogState.updatableAgentIds(
            catalog = recipes.map { HomeCatalogState.AgentEntry(it.id, it.command, it.npm != null) },
            installedIds = installedIds,
            deviceSupported = linux.isDeviceSupported,
            tasks = tasks,
            queuedIds = queuedIds,
            installedVersionsById = installedVersionsById,
            latestVersionsById = latestVersions,
            updatedAtById = updatedAtById,
            nowMs = System.currentTimeMillis(),
            excludeQueued = excludeQueued,
        )
        val byId = recipes.associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    private fun buildCard(inflater: LayoutInflater, recipe: AgentRecipe): View {
        val card = inflater.inflate(R.layout.item_agent, agentsList, false)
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

        val known = installed
        val isInstalled = known?.contains(recipe.command) == true
        // Limites do plano (agentes que os informam, já instalados): linha pequena, em destaque a partir de 80%.
        if (isInstalled) {
            val limits = limitsStore.load(recipe.id)?.let { PlanLimitsParser.current(it, System.currentTimeMillis()) }
            limitsSummary(this, limits)?.let { summary ->
                agentLimits.apply {
                    text = summary.text
                    setTextColor(getColor(if (summary.high) R.color.setup_error_text else R.color.setup_muted_text))
                    contentDescription = getString(
                        if (summary.usage) R.string.agent_usage_description else R.string.agent_limits_description,
                        summary.names,
                    )
                    visibility = View.VISIBLE
                }
            }
        }
        val version = installedVersions[recipe.command]
        val latest = latestVersions[recipe.id]
        val task = service?.tasks?.get(recipe.id)
        val enabled = known != null && linux.isDeviceSupported
        // Esperando a vez (outra tarefa rodando, ou Atualizar todos): a etiqueta diz o que é.
        val queuedTask = if (task?.state != AgentTask.State.RUNNING) service?.queued(recipe.id) else null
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
            version != null -> status.text = getString(R.string.agent_version, version)
            else -> status.setText(R.string.agent_installed)
        }
        // Espaço ocupado, ao lado da versão (ajuda a decidir o que desinstalar).
        installedSizes[recipe.command]?.takeIf { isInstalled && task?.state != AgentTask.State.RUNNING && !queued }?.let { kb ->
            status.text = "${status.text} · ${HomeCatalogState.formatSize(kb)}"
        }
        status.setTextColor(getColor(if (isInstalled) R.color.setup_done_text else R.color.setup_muted_text))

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
            taskCancel.setOnClickListener { service?.unqueue(recipe.id) }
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
            primary.setOnClickListener {
                when {
                    !isInstalled -> startTask(recipe, updating = false)
                    chatFirst -> openChat(recipe.id)
                    else -> openAgent(recipe)
                }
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
                openTerminal(
                    recipe.name,
                    if (task.uninstalling) recipe.uninstallScript() else recipe.installScript(this, task.updating),
                    secrets = false,
                )
            }
            taskDetails.setOnClickListener { showLog(recipe, task) }
        }

        // ⋯ : fornecedor, descrição, nota, site, Nova conversa, o chat ou terminal alternativo, reinstalar e desinstalar.
        // A situação é lida no toque, para o menu refletir a tarefa atual.
        card.findViewById<TextView>(R.id.more).setOnClickListener {
            val busy = service?.tasks?.get(recipe.id)?.state == AgentTask.State.RUNNING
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
            latest?.let { getString(R.string.agent_update_to, it) }
        } else {
            getString(R.string.agent_update)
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
            rows += Sheet.Row(title = getString(R.string.chat_new)) { newJobFlow.chooseJobFolder(recipe, fresh = true) }
            // No Modo Simples o principal é Conversar, e o alternativo é o terminal; no Modo Pro, o contrário.
            val chatFirst = simpleMode
            rows += Sheet.Row(title = getString(if (chatFirst) R.string.agent_terminal else R.string.agent_chat)) {
                if (chatFirst) openAgent(recipe) else openChat(recipe.id)
            }
        }
        recipe.homepage?.let { url -> rows += Sheet.Row(title = getString(R.string.agent_site)) { openUrl(url) } }
        if (installed) {
            rows += Sheet.Row(title = getString(R.string.agent_reinstall)) { startTask(recipe, updating = false) }
            rows += Sheet.Row(title = getString(R.string.agent_uninstall), destructive = true) { confirmUninstall(recipe) }
        }
        val details = listOfNotNull(recipe.vendor, recipe.description(), recipe.note()).filter { it.isNotBlank() }
        Sheet(this).title(recipe.name).apply {
            if (details.isNotEmpty()) message(details.joinToString("\n\n"))
        }.rows(rows).show()
    }

    private fun confirmUninstall(recipe: AgentRecipe) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.uninstall_title, recipe.name))
            .setMessage(R.string.uninstall_message)
            .setPositiveButton(R.string.agent_uninstall) { _, _ -> startUninstall(recipe) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    internal fun confirmCancel(recipe: AgentRecipe) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.task_cancel_title, recipe.name))
            .setPositiveButton(R.string.task_cancel_confirm) { _, _ -> service?.cancelTask(recipe.id) }
            // "Continuar" no lugar de "Cancelar": com Cancelar todos, seriam três botões "Cancelar".
            .setNegativeButton(R.string.task_cancel_keep, null)
            .apply {
                // Com fila, o botão do meio cancela a instalação em andamento e tudo que espera.
                if (service?.hasQueue() == true) {
                    setNeutralButton(R.string.task_cancel_all) { _, _ -> service?.cancelAllTasks() }
                }
            }
            .show()
    }

    private fun startUninstall(recipe: AgentRecipe) {
        val svc = service ?: return
        startService(Intent(this, TerminalService::class.java))
        svc.runAgentTask(recipe, updating = false, uninstalling = true)
    }

    private fun startTask(recipe: AgentRecipe, updating: Boolean) {
        val svc = service ?: return
        startService(Intent(this, TerminalService::class.java))
        svc.runAgentTask(recipe, updating)
    }

    private fun showLog(recipe: AgentRecipe, task: AgentTask) {
        val text = TextView(this).apply {
            this.text = task.logText().ifEmpty { "—" }
            typeface = Typeface.MONOSPACE
            textSize = 14f
            setTextIsSelectable(true)
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        AlertDialog.Builder(this)
            .setTitle(recipe.name)
            .setView(ScrollView(this).apply { addView(text) })
            .setPositiveButton(R.string.setup_copy_log) { _, _ ->
                getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(recipe.name, task.logText()))
                Toast.makeText(this, R.string.setup_copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---- Sessões ----

    /**
     * Lista de trabalhos: uma linha por chat aberto (agente, pasta e estado), depois os
     * terminais. Com 4 ou mais linhas, aparece a fileira de filtros acima.
     */
    private fun renderSessions() {
        renderLanStatus()
        jobDetails.clear()
        reviewRows.clear()
        val jobs = orderedJobs()
        val sessions = service?.sessions.orEmpty()
        val folders = (jobs.map { it.first.folder } + sessions.map { folderOf(it.mHandle) }).distinct()
        // Com 4 ou mais linhas, os filtros aparecem. Sem eles, volta a "Todos" (e a pasta que sumiu também).
        val totalRows = jobs.size + sessions.size
        val filtering = totalRows >= HomeJobsState.FILTER_MIN_ROWS
        jobFilter = HomeJobsState.resolveActiveFilter(jobFilter, totalRows, folders.toSet())
        filterRow.visibility = if (filtering) View.VISIBLE else View.GONE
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
            sessionsList.removeAllViews()
            sessionRowViews.clear()
        }
        val inflater = LayoutInflater.from(this)
        var index = 0
        for ((slot, state) in shownJobs) {
            val row = if (reuse) sessionRowViews[index] else inflater.inflate(R.layout.item_session, sessionsList, false)
            bindJobRow(row, slot, state)
            if (!reuse) {
                sessionRowViews.add(row)
                sessionsList.addView(row)
            }
            index++
        }
        for (session in shownSessions) {
            val row = if (reuse) sessionRowViews[index] else inflater.inflate(R.layout.item_session, sessionsList, false)
            bindTerminalRow(row, session)
            if (!reuse) {
                sessionRowViews.add(row)
                sessionsList.addView(row)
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
        val name = recipes.firstOrNull { it.id == slot.agentId }?.name ?: getString(R.string.chat_title)
        row.findViewById<TextView>(R.id.session_title).text = jobLabel(name, slot.folder, state)
        val folderLabel = Workspace.label(slot.folder, getString(R.string.home_filter_root))
        val baseDescription = getString(
            R.string.home_job_description,
            name,
            folderLabel,
            stateText(this, state),
        )
        row.contentDescription = baseDescription
        // O detalhe nasce escondido: só aparece com relatório de memória (ver renderJobDetails).
        // O texto padrão do layout fica para as linhas de terminal, que não têm memória a mostrar.
        val detail = row.findViewById<TextView>(R.id.session_detail)
        detail.visibility = View.GONE
        detail.text = ""
        jobDetails[TerminalService.chatKey(slot.agentId, slot.folder)] =
            JobDetail(detail, row, baseDescription)
        row.setOnClickListener { openChat(slot.agentId, slot.folder) }
        val reviewKey = TerminalService.chatKey(slot.agentId, slot.folder)
        val changesButton = row.findViewById<Button>(R.id.session_changes)
        changesButton.contentDescription = getString(R.string.home_job_changes_desc, name, folderLabel)
        reviewRows[reviewKey] = ReviewRow(row.findViewById(R.id.session_review), changesButton, slot.folder, state)
        changesButton.setOnClickListener { openChanges(slot.agentId, slot.folder) }
        applyReview(reviewKey)
        val closeButton = row.findViewById<Button>(R.id.session_close)
        closeButton.contentDescription = getString(R.string.home_job_close_desc, name, folderLabel)
        closeButton.setOnClickListener {
            // Trabalho rodando ou esperando você para na hora: pergunta antes. Parado ou pronto fecha direto.
            val now = chatState(slot.chat)
            if (now == ChatState.WORKING || now == ChatState.WAITING) confirmCloseJob(slot.agentId, slot.folder)
            else service?.closeChat(slot.agentId, slot.folder)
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
        row.contentDescription = "$title, ${getString(R.string.session_back)}"
        row.findViewById<TextView>(R.id.session_detail).apply {
            text = getString(R.string.session_back)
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
        row.setOnClickListener { showSession(session.mHandle) }
        row.findViewById<Button>(R.id.session_close).apply {
            contentDescription = getString(
                R.string.home_job_close_desc,
                sessionName,
                Workspace.label(folderOf(session.mHandle), getString(R.string.home_filter_root)),
            )
            setOnClickListener { service?.closeSession(session.mHandle) }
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
        val svc = service
        if (svc == null || svc.chats.isEmpty() || !linux.isReady) {
            memoryGen++
            hideMemory()
            return
        }
        val gen = ++memoryGen
        svc.memoryWatch.readUsageByKey { usage ->
            if (gen != memoryGen || paused || isDestroyed || isFinishing) return@readUsageByKey
            val current = service ?: return@readUsageByKey
            if (current.chats.isEmpty() || !linux.isReady) {
                hideMemory()
                return@readUsageByKey
            }
            applyMemory(current, usage)
        }
    }

    /** Desenha o bloco de memória e o detalhe das linhas com o mapa já lido fora da thread principal. */
    private fun applyMemory(svc: TerminalService, usage: Map<String, JobMemory.Usage?>) {
        val info = svc.memoryWatch.memoryInfo()
        renderJobDetails(svc, usage)
        val ov = MemoryReport.overview(info.totalMem, info.availMem, info.threshold, usage.values)
        if (ov.agentsBytes + ov.otherBytes + ov.availBytes <= 0L) {
            hideMemory()
            return
        }
        setBarWeight(memoryAgents, ov.agentsBytes)
        setBarWeight(memoryOther, ov.otherBytes)
        setBarWeight(memoryFree, ov.availBytes)
        val size = { bytes: Long -> Formatter.formatShortFileSize(this, bytes) }
        val agents = "≈ " + size(ov.agentsBytes)
        val other = size(ov.otherBytes)
        val free = size(ov.availBytes)
        val total = size(ov.totalBytes)
        renderLegend(agents, other, free)
        val legendDescription = getString(R.string.home_memory_legend_description, agents, other, free, total)
        if (memoryLegend.contentDescription?.toString() != legendDescription) memoryLegend.contentDescription = legendDescription
        val usableText = getString(R.string.home_memory_usable, size(ov.usableBytes))
        if (memoryText.text.toString() != usableText) memoryText.text = usableText
        renderFit(fitMessage(svc, ov.usableBytes, usage))
        memoryBlock.visibility = View.VISIBLE
    }

    /**
     * Legenda da barra: "● Agentes" com o valor embaixo, cada ● na cor da parte. Só troca o texto
     * quando muda (o SpannableString não compara igual).
     */
    private fun renderLegend(agents: String, other: String, free: String) {
        setLegend(legendAgents, getString(R.string.home_memory_legend_agents), agents, R.color.accent_text)
        setLegend(legendOther, getString(R.string.home_memory_legend_other), other, R.color.setup_muted)
        setLegend(legendFree, getString(R.string.home_memory_legend_free), free, R.color.setup_done)
    }

    private fun setLegend(view: TextView, label: String, value: String, dotColor: Int) {
        val plain = "● $label\n$value"
        if (view.text.toString() == plain) return
        val text = SpannableString(plain)
        text.setSpan(ForegroundColorSpan(getColor(dotColor)), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        view.text = text
    }

    /**
     * Previsão de [fitMessage] na própria linha ([memoryFit]); some sem previsão. Em vermelho
     * (setup_error_text) só quando não cabe. Só troca texto, cor e visibilidade quando mudam.
     */
    private fun renderFit(fit: Pair<String, Boolean>?) {
        // O aviso em vermelho (não cabe) também aparece no alerta do bloco Sistema recolhido.
        val short = fit?.second == true
        if (short != memoryShort) {
            memoryShort = short
            renderSystem()
        }
        if (fit == null) {
            if (memoryFit.visibility != View.GONE) memoryFit.visibility = View.GONE
            return
        }
        if (memoryFit.visibility != View.VISIBLE) memoryFit.visibility = View.VISIBLE
        if (memoryFit.text.toString() != fit.first) memoryFit.text = fit.first
        val color = getColor(if (fit.second) R.color.setup_error_text else R.color.setup_muted_text)
        if (memoryFit.currentTextColor != color) memoryFit.setTextColor(color)
    }

    /**
     * Previsão "cabe mais um?" para o agente do último trabalho aberto: o texto e se não cabe (true =
     * em vermelho). Null sem histórico de pico desse agente ou sem nome dele.
     */
    private fun fitMessage(svc: TerminalService, usableBytes: Long, usage: Map<String, JobMemory.Usage?>): Pair<String, Boolean>? {
        val agentId = svc.chats.values.lastOrNull()?.agentId ?: return null
        val name = recipes.firstOrNull { it.id == agentId }?.name ?: return null
        val peak = svc.memoryWatch.peaks.typicalBytes(agentId) ?: return null
        val running = svc.chats.values.count { it.chat.running && chatState(it.chat) != ChatState.ASLEEP }
        val fit = MemoryReport.fit(
            usableBytes,
            peak,
            svc.memoryWatch.idleUsageBytes(null, usage),
            running,
            svc.maxChats(),
        )
        val size = { bytes: Long -> Formatter.formatShortFileSize(this, bytes) }
        return when (fit) {
            is MemoryReport.Fit.Fits -> getString(R.string.home_fit_yes, name, size(fit.peakBytes)) to false
            is MemoryReport.Fit.AfterSleep -> resources.getQuantityString(
                R.plurals.home_fit_after_sleep,
                fit.count,
                name,
                size(peak),
                fit.count,
                size(fit.freedBytes),
            ) to false
            is MemoryReport.Fit.NoRoom -> getString(R.string.home_fit_no, name, size(peak)) to true
            is MemoryReport.Fit.SlotsFull -> resources.getQuantityString(R.plurals.home_fit_slots, fit.max, fit.max) to false
        }
    }

    /** Peso de uma parte da barra, em MiB; só troca (e pede layout) quando muda. */
    private fun setBarWeight(part: View, bytes: Long) {
        val params = part.layoutParams as LinearLayout.LayoutParams
        val weight = (bytes / (1024L * 1024L)).toFloat()
        if (params.weight == weight) return
        params.weight = weight
        part.layoutParams = params
    }

    /** Texto de detalhe de cada linha de trabalho e a descrição da linha (só troca o que mudou). */
    private fun renderJobDetails(svc: TerminalService, usage: Map<String, JobMemory.Usage?>) {
        for ((key, job) in jobDetails) {
            val slot = svc.chats[key] ?: continue
            val memory = jobMemoryText(this, slot.chat, usage[key])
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
            service?.chats?.values?.toList().orEmpty(),
            stateOf = { chatState(it.chat) },
        )

    /** Linha de um trabalho. "Esperando você" sai com o estado em negrito e na cor de destaque. */
    private fun jobLabel(name: String, folder: String, state: ChatState): CharSequence {
        val text = jobTitle(this, name, folder, state)
        if (state != ChatState.WAITING) return text
        // jobTitle termina sempre com o texto do estado: ele é o trecho que recebe o destaque.
        val start = text.length - stateText(this, state).length
        val accent = getColor(R.color.accent_text)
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
    private fun renderJobsSection() {
        val agents = newJobFlow.jobAgents()
        val ready = linux.isReady
        val canStart = ready && agents.isNotEmpty()
        val svc = service
        val hasJobs = svc != null && (svc.chats.isNotEmpty() || svc.sessions.isNotEmpty())
        runningTitle.visibility = if (hasJobs || canStart) View.VISIBLE else View.GONE
        closeChatsButton.visibility = if (svc?.chats?.isNotEmpty() == true) View.VISIBLE else View.GONE
        newJobButton.visibility = if (canStart) View.VISIBLE else View.GONE
        projectActionsRow.visibility = if (canStart) View.VISIBLE else View.GONE
        // Sem o serviço ainda não se sabe se há trabalho: a frase só aparece depois da conexão.
        jobsEmpty.visibility = if (canStart && svc != null && !hasJobs) View.VISIBLE else View.GONE
    }

    private fun showCloseChats() {
        val svc = service ?: return
        showBatchSelection(
            this, R.string.home_close_chats_title, R.string.batch_close_selection, orderedJobs(),
            label = { (slot, state) ->
                val name = recipes.firstOrNull { it.id == slot.agentId }?.name ?: getString(R.string.chat_title)
                jobLabel(name, slot.folder, state)
            },
        ) { selected ->
            AlertDialog.Builder(this)
                .setTitle(resources.getQuantityString(R.plurals.home_close_chats_selected, selected.size, selected.size))
                .setMessage(R.string.home_close_chats_message)
                .setPositiveButton(R.string.home_close_job_confirm) { _, _ ->
                    if (service !== svc) return@setPositiveButton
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
        AlertDialog.Builder(this)
            .setTitle(R.string.home_close_job_title)
            .setMessage(R.string.home_close_job_message)
            .setPositiveButton(R.string.home_close_job_confirm) { _, _ -> service?.closeChat(agentId, folder) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Descrição da linha: o nome, a revisão (se mostra) e a memória (se houver). Só troca o que mudou. */
    private fun setRowDescription(key: String, job: JobDetail, memory: String?) {
        val review = reviewRows[key]?.line?.let { "$it, ${getString(R.string.home_review_ready)}" }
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
        review.commits.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.home_review_commits, it, it) },
        review.uncommitted.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.home_review_uncommitted, it, it) },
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
        return resources.getQuantityString(R.plurals.home_review_overlap, count, count, overlap.keys.joinToString(", "))
    }

    /** Abre as mudanças (git) da pasta do trabalho, como [ChatActivity.openChanges]. */
    private fun openChanges(agentId: String, folder: String) {
        startActivity(
            Intent(this, ChangesActivity::class.java)
                .putExtra(ChangesActivity.EXTRA_FOLDER, folder)
                .putExtra(ChatActivity.EXTRA_AGENT_ID, agentId),
        )
    }

    /**
     * Pede a leitura do git dos trabalhos parados: as pastas de [forced] (mudaram de estado) e as
     * que estão há mais de 30 s sem leitura. Trabalho rodando ou esperando você não é lido.
     */
    private fun requestReviews(forced: Set<String>) {
        if (paused || isDestroyed || isFinishing || !linux.isReady) return
        val now = System.currentTimeMillis()
        for ((slot, state) in orderedJobs()) {
            if (state != ChatState.READY && state != ChatState.ASLEEP && state != ChatState.STOPPED) continue
            if (slot.folder in forced || ReviewReady.isStale(reviewRead[slot.folder], now)) reviewPending.add(slot.folder)
        }
        startReviewRead()
    }

    /** Pastas de todos os trabalhos com chat (o onResume relê todas). */
    private fun allJobFolders(): Set<String> = orderedJobs().mapTo(HashSet()) { it.first.folder }

    /** Lê as pastas pedidas fora da thread principal, uma leitura por vez; o pedido durante a leitura roda depois. */
    private fun startReviewRead() {
        if (reviewPending.isEmpty() || !reviewing.compareAndSet(false, true)) return
        val folders = reviewPending.toList()
        reviewPending.clear()
        val gen = reviewGen
        thread(name = "jangada-review") {
            val results = folders.associateWith { readReview(it) }
            runOnUiThread {
                reviewing.set(false)
                if (gen == reviewGen && !paused && !isDestroyed && !isFinishing) {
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
        mainHandler.removeCallbacks(jobsTicker)
        if (!paused && service?.chats?.isNotEmpty() == true) mainHandler.postDelayed(jobsTicker, JOBS_REFRESH_MS)
    }

    /** Pasta de uma sessão de terminal ("" = a raiz). */
    private fun folderOf(handle: String): String = service?.sessionFolder?.get(handle).orEmpty()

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

    /** Fileira de filtros: Todos, Esperando você e uma pasta por chip. */
    private fun drawFilters(folders: List<String>) {
        filterChips.removeAllViews()
        addFilterChip(getString(R.string.home_filter_all), JobFilter.All)
        addFilterChip(getString(R.string.home_filter_waiting), JobFilter.Waiting)
        for (folder in folders) {
            addFilterChip(if (folder.isEmpty()) getString(R.string.home_filter_root) else folder, JobFilter.Folder(folder))
        }
    }

    /** Um chip do filtro: o escolhido fica em negrito; toque troca o filtro e redesenha. */
    private fun addFilterChip(label: String, value: JobFilter) {
        val active = jobFilter == value
        val chip = TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(getColor(R.color.accent_text))
            typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(16), 0, dp(16), 0)
            setBackgroundResource(R.drawable.card_bg)
            // O leitor de tela precisa saber qual filtro está escolhido (o negrito não conta).
            isSelected = active
            contentDescription = if (active) "$label, ${getString(R.string.sheet_selected)}" else label
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = dp(8) }
            setOnClickListener {
                jobFilter = value
                renderSessions()
            }
        }
        filterChips.addView(chip)
    }

    internal fun dp(value: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    /** " · pasta" depois do nome da sessão; vazio na raiz dos projetos. */
    private fun chatFolderSuffix(folder: String) = if (folder.isEmpty()) "" else " · $folder"

    /** Abrir um agente que já tem sessão aberta na pasta atual volta para ela, em vez de abrir outra. */
    private fun openAgent(recipe: AgentRecipe) {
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

    private fun showSession(handle: String) {
        startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SESSION, handle))
    }

    private fun openTerminal(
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

    private fun openUrl(url: String) {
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
        /** Extra do aviso: a tela inicial abre com o pedido de fechar tudo (ver showPendingCloseAll). */
        const val EXTRA_CLOSE_ALL = "close_all"
        private const val TAG = "Jangada"
        private const val REQUEST_NOTIFICATIONS = 3
        /** Tempo em que versões e tamanhos guardados valem, sem consultar o Debian de novo. */
        private const val PROBE_TTL_MS = 60L * 60 * 1000
        private const val RENDER_GAP_MS = 300L
        /** Chave em prefs: o bloco Sistema da Home está expandido (começa recolhido). */
        private const val SYSTEM_EXPANDED_KEY = "home_system_expanded"
        /** Intervalo em que a lista de trabalhos se redesenha enquanto há chat aberto. */
        private const val JOBS_REFRESH_MS = 2_000L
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
