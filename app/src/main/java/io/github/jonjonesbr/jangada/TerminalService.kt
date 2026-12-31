package io.github.jonjonesbr.jangada

import android.app.ActivityManager
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.chat.AcpChat
import io.github.jonjonesbr.jangada.chat.AgentChat
import io.github.jonjonesbr.jangada.chat.ChatEngine
import io.github.jonjonesbr.jangada.chat.McpServers
import io.github.jonjonesbr.jangada.chat.ProcessChat
import io.github.jonjonesbr.jangada.chat.ChatHistory
import io.github.jonjonesbr.jangada.chat.ChatNotices
import io.github.jonjonesbr.jangada.chat.CheapLimits
import io.github.jonjonesbr.jangada.chat.Conciseness
import io.github.jonjonesbr.jangada.chat.EffortGuard
import io.github.jonjonesbr.jangada.chat.PlanLimits
import io.github.jonjonesbr.jangada.chat.PlanLimitsParser
import io.github.jonjonesbr.jangada.chat.PlanLimitsStore
import io.github.jonjonesbr.jangada.lan.LanNetwork
import io.github.jonjonesbr.jangada.linux.DataRetention
import io.github.jonjonesbr.jangada.linux.HeadlessAgent
import io.github.jonjonesbr.jangada.linux.LinkWatcher
import io.github.jonjonesbr.jangada.linux.Checkpoints
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.ProcessEnd
import io.github.jonjonesbr.jangada.linux.Projects
import io.github.jonjonesbr.jangada.linux.Setup
import io.github.jonjonesbr.jangada.linux.Workspace
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import io.github.jonjonesbr.jangada.service.AgentCallHost
import io.github.jonjonesbr.jangada.service.LanHost
import io.github.jonjonesbr.jangada.service.ServiceAttentionHost
import io.github.jonjonesbr.jangada.service.ServiceMaintenance
import io.github.jonjonesbr.jangada.service.ScheduleHost
import io.github.jonjonesbr.jangada.service.ServiceNotifications
import kotlin.concurrent.thread

/**
 * Mantém as sessões vivas fora da tela. Enquanto existe uma sessão, o
 * serviço fica em primeiro plano (com notificação fixa) e segura a CPU
 * acordada, então o Android não congela o app: downloads, logins e o
 * trabalho dos agentes continuam com a tela apagada ou em outro app.
 */
class TerminalService : Service() {

    inner class LocalBinder : Binder() {
        val service: TerminalService get() = this@TerminalService
    }

    private val binder = LocalBinder()
    private val serviceNotifications by lazy { ServiceNotifications(this) }
    private val main = Handler(Looper.getMainLooper())
    private val lanHost by lazy {
        LanHost(
            service = this,
            main = main,
            onBeforeStart = { maintenance.cancelRetention() },
            onGoForeground = { goForeground() },
            onLeaveForegroundIfIdle = { leaveForegroundIfIdle() },
            onSessionsChanged = { sessionsChanged() },
            onLocked = { address, retryAfterSec -> attentionHost.notifyLanLockout(address, retryAfterSec) },
        )
    }
    private val agentCallHost by lazy {
        AgentCallHost(
            context = this,
            main = main,
            chatsProvider = { chats },
        )
    }
    private val maintenance by lazy {
        ServiceMaintenance(
            context = this,
            main = main,
            isAgentTaskBusy = { agentTaskBusy() },
            isIdleForFullClean = { liveSessions() == 0 && chats.values.none { it.chat.running } && foregroundHolds == 0 },
            canCleanStoredData = { allowLan -> canCleanStoredData(allowLan) },
            hasActiveCall = { agentCallHost.hasActiveCall },
            onGoForeground = { goForeground() },
            onRunNextQueued = { runNextQueued() },
            onUpdateNotification = { updateNotification() },
            onLeaveForegroundIfIdle = { leaveForegroundIfIdle() },
        )
    }
    private val scheduleHost by lazy { ScheduleHost(this) }
    private val attentionHost by lazy {
        ServiceAttentionHost(
            service = this,
            serviceNotifications = serviceNotifications,
            chatsProvider = { chats },
            visibleChatProvider = { visibleChat },
            onSessionsChanged = { sessionsChanged() },
            onUpdateNotification = { updateNotification() },
            onLeaveForegroundIfIdle = { leaveForegroundIfIdle() },
            onReopenChat = { agentId, folder, resume ->
                openChat(agentId, folder = folder, resume = resume, restart = true)
            },
        )
    }
    private var wakeLock: PowerManager.WakeLock? = null
    /** Reavaliação agendada do bloqueio: um terminal que para de escrever precisa soltá-lo sozinho. */
    private var awakeRecheck: Runnable? = null
    /** Última checagem disparada por saída de terminal (evita um post por trecho). */
    @Volatile private var lastAwakeCheckAt = 0L
    /** Mantém o Wi-Fi ativo com a tela apagada: sem ele, o Android derruba conexões longas (agentes em streaming). */
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    private var foreground = false
    /** Serviço iniciado por startService (fica vivo mesmo sem tela ligada a ele). */
    private var started = false
    private var linkWatcher: LinkWatcher? = null
    /** Ouvinte do ajuste de manter o processador acordado (guardado aqui: o Android guarda só referência fraca). */
    private var cpuAwakeListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    /** Horários (elapsedRealtime) das aberturas diretas de link na janela; só a thread principal mexe. */
    private val directLinkOpens = ArrayDeque<Long>()
    /** Limpeza de restos antigos (onCreate); closeEverything espera por ela antes de apagar o Linux. */
    @Volatile private var legacyCleanup: Thread? = null
    /** Vigia a rede do celular, para regravar o DNS do Debian quando ela muda. */
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    /** Último aviso de progresso da instalação do Linux (no máximo 1 por segundo). */
    private var lastSetupNotify = 0L

    /**
     * O endereço do painel mudou (a tela avisa que o link/QR antigo não vale mais). Só a thread principal.
     */
    var onLanAddressChanged: ((String) -> Unit)?
        get() = lanHost.onAddressChanged
        set(value) { lanHost.onAddressChanged = value }

    data class LanStatus(
        val running: Boolean,
        val url: String?,
        val pin: String?,
        val port: Int,
        val connectedClients: Int = 0,
        /** Endereços bloqueados agora por errarem o PIN (o painel avisa e não mostra o IP). */
        val blockedClients: Int = 0,
        /** Indica se o painel está servindo em HTTPS com certificado autoassinado. */
        val tls: Boolean = false,
        /** Impressão digital SHA-256 do certificado TLS ativo (para conferência TOFU). */
        val certFingerprint: String? = null,
    )

    val isLanRunning: Boolean get() = lanHost.isRunning

    fun lanStatus(): LanStatus = lanHost.status()

    fun startLanServer(): LanStatus = lanHost.start()

    fun stopLanServer() = lanHost.stop()

    /** Liga ou desliga HTTPS (TLS autoassinado) na rede local; se ativo, reinicia o servidor. */
    fun setLanTls(enabled: Boolean): LanStatus = lanHost.setTls(enabled)

    fun regenerateLanPin(): LanStatus = lanHost.regeneratePin()

    /** Último trabalho de chat que esteve na tela (chave de [chatKey]): o toque na notificação volta para ele. */
    private var lastChat: String? = null

    /**
     * Trabalho de chat aberto na tela de chat agora (chave de [chatKey]; null se nenhum).
     * Ao virar uma chave, o aviso desse trabalho some (o usuário já viu) e ele vira o [lastChat]
     * (a notificação é refeita). Só a thread principal mexe.
     */
    var visibleChat: String? = null
        set(value) {
            field = value
            if (value != null) {
                attentionHost.cancelChatNotice(value)
                if (value != lastChat) {
                    lastChat = value
                    updateNotification()
                }
            }
        }

    /** Tela inicial visível agora: ao virar true, o aviso de tarefa some. */
    var homeScreenVisible: Boolean = false
        set(value) {
            field = value
            if (value) attentionHost.cancelTaskNotice()
        }

    /** Acompanha a instalação do Linux (os eventos chegam na thread principal). */
    private val setupListener: (Setup.State) -> Unit = { state ->
        when (state) {
            is Setup.State.Running -> {
                val now = System.currentTimeMillis()
                if (now - lastSetupNotify >= 1_000) {
                    lastSetupNotify = now
                    updateNotification()
                }
            }
            is Setup.State.Done -> {
                attentionHost.finishSetup(state, setupListener)
                AppExecutors.io.execute { agentCallHost.ensureStarted() }
            }
            is Setup.State.Failed -> attentionHost.finishSetup(state, setupListener)
            else -> {}
        }
    }

    val sessions = mutableListOf<TerminalSession>()

    /** Cliente da tela que está aberta agora (null com o app fora da tela). */
    var screenClient: TerminalSessionClient? = null

    /** Abre um link pela tela aberta; devolve false se não há tela visível. */
    var screenLinkOpener: ((String) -> Boolean)? = null

    /** Chamado quando o usuário encerra tudo pela notificação. */
    var onExit: (() -> Unit)? = null

    /** Chamado quando a leitura barata dos limites (ao abrir a Home) gravou algo novo. */
    var onLimitsChanged: (() -> Unit)? = null

    /** Telas avisadas quando a lista de sessões (ou o chat) muda. */
    private val sessionListeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

    fun addSessionsListener(listener: () -> Unit) { sessionListeners += listener }
    fun removeSessionsListener(listener: () -> Unit) { sessionListeners -= listener }

    private val terminalTextListeners = java.util.concurrent.CopyOnWriteArrayList<(String) -> Unit>()
    fun addTerminalTextListener(listener: (String) -> Unit) { terminalTextListeners += listener }
    fun removeTerminalTextListener(listener: (String) -> Unit) { terminalTextListeners -= listener }

    /** Estado comum de um trabalho em segundo plano (instalação, clone ou cópia): processo, log e cancelamento. */
    open class BackgroundJob {
        @Volatile var lastLine = ""
        /** Processo em andamento (para cancelar). */
        @Volatile var process: Process? = null
        /** true quando o usuário cancelou. */
        @Volatile var cancelled = false
        /** Thread que roda o trabalho (o fechamento espera por ela). */
        @Volatile var worker: Thread? = null
        private val log = BackgroundLog()

        fun append(line: String) = log.append(line)

        fun logText(): String = log.text()
    }

    /** Instalação ou atualização de um agente rodando em segundo plano. */
    class AgentTask(val recipe: AgentRecipe, val updating: Boolean, val uninstalling: Boolean = false) : BackgroundJob() {
        enum class State { RUNNING, OK, FAILED }

        @Volatile var state = State.RUNNING
        /** A tela inicial já registrou o resultado desta tarefa. */
        @Volatile var acknowledged = false
    }

    /** Log de uma tarefa em segundo plano: guarda as últimas [MAX_LOG] letras, sem crescer sem limite. */
    private class BackgroundLog {
        private val text = StringBuilder()

        fun append(line: String) = synchronized(text) {
            text.append(line).append('\n')
            if (text.length > MAX_LOG) text.delete(0, text.length - MAX_LOG)
        }

        fun text(): String = synchronized(text) { text.toString() }

        private companion object {
            const val MAX_LOG = 200_000
        }
    }

    /** Pedido de instalar, atualizar ou desinstalar que espera a vez (outra tarefa de agente rodando). */
    class QueuedTask(val recipe: AgentRecipe, val updating: Boolean, val uninstalling: Boolean)

    /**
     * Clone de um repositório para uma pasta nova de ~/projetos, em segundo plano. Com [source], é
     * a cópia de um projeto (Duplicar, ver [runCopy]): mesmo andamento, cancelar e aviso.
     */
    class CloneTask(val agentId: String, val url: String, val folder: String, val source: String? = null) : BackgroundJob() {
        enum class State { RUNNING, OK, EXISTS, FAILED }

        @Volatile var state = State.RUNNING
        /** Uma tela mostra o progresso: ao terminar, ela abre o chat (sem aviso). */
        @Volatile var watched = true
        /** O usuário mandou o clone para segundo plano (botão): a tela não volta a mostrar o progresso. */
        @Volatile var sentToBackground = false
        /** O aviso de fim já saiu ou a tela já tratou o resultado. */
        @Volatile var reported = false
    }

    /** Tarefas por id do agente (a mais recente de cada um). */
    val tasks = ConcurrentHashMap<String, AgentTask>()

    /** Tarefas de agente esperando a vez, na ordem em que foram pedidas. Só mexida na thread principal. */
    private val taskQueue = ArrayDeque<QueuedTask>()

    /** Primeira falha da rodada (até a fila esvaziar): o aviso do fim mostra ela, não o último sucesso. */
    private var batchFailure: AgentTask? = null

    /** Clones por pasta de destino (o último de cada pasta). */
    val clones = ConcurrentHashMap<String, CloneTask>()

    /** Avisa a tela inicial quando alguma tarefa muda. */
    var onTasksChanged: (() -> Unit)? = null

    @Volatile private var lastTaskPost = 0L

    /** Um trabalho de chat aberto: o agente, a pasta (nome dentro de ~/projetos; "" = a raiz) e o chat. */
    class ChatSlot(
        val agentId: String,
        val folder: String,
        val chat: AgentChat,
        val callToken: String = newCallToken(),
        /** O "Aprovar tudo" veio de uma tarefa agendada: vale nesta conversa e não passa à seguinte. */
        val scheduledApproval: Boolean = false,
        /** O aviso de mudança que o serviço pôs no chat; sai junto com o slot. */
        val onChange: (() -> Unit)? = null,
    )

    /** Trabalhos de chat abertos, por [chatKey] (um por par agente + pasta). Só a thread principal mexe. */
    val chats = LinkedHashMap<String, ChatSlot>()
    /** Últimos avisos efêmeros guardados (ver [ChatNotices]); o painel da LAN os reexibe. */
    val chatNotices by lazy { ChatNotices(this) }

    /** Põe para dormir os agentes parados quando a memória aperta, ou quando ficam ociosos ou falta vaga. */
    val memoryWatch = MemoryWatch(this)

    // Os mapas por sessão são usados só na thread principal (sem sincronização).
    /** Agente de cada sessão de terminal (id da receita), para a troca Chat ⇄ Terminal. */
    val sessionAgent = HashMap<String, String>()
    /** Quando cada sessão de terminal começou (para achar a conversa criada nela). */
    val sessionStartedAt = HashMap<String, Long>()
    /** Conversa que a sessão de terminal retomou (claude --resume), se houver. */
    val sessionConversation = HashMap<String, String>()
    /** Pasta de trabalho de cada sessão de terminal (nome dentro de ~/projetos; "" = a raiz). */
    val sessionFolder = HashMap<String, String>()

    /** Chat aberto do par ([agentId], [folder]), se houver. */
    fun chat(agentId: String, folder: String): AgentChat? = chats[chatKey(agentId, folder)]?.chat

    /** Chats com o agente rodando: só eles contam no limite (um trabalho parado não usa memória). */
    fun runningChats(): List<ChatSlot> = chats.values.filter { it.chat.running }

    /** Última leitura barata dos limites (ms; -1 = nunca; só a thread principal mexe). */
    private var cheapLimitsAt = -1L
    /** Leitura barata em andamento: uma por vez. */
    private var cheapLimitsReading = false

    /**
     * Relê os limites que não gastam cota nem abrem outro agente (Codex pelas sessões locais, OpenCode
     * Go pela API) para a Home não mostrar valor velho ao abrir o app. No máximo uma vez a cada
     * [CHEAP_LIMITS_EVERY_MS]; avisa [onLimitsChanged] quando grava algo novo. Thread principal.
     */
    fun refreshCheapLimits() {
        if (cheapLimitsReading) return
        val linux = LinuxEnv(this)
        if (!linux.isReady) return
        val now = System.currentTimeMillis()
        if (cheapLimitsAt >= 0 && now - cheapLimitsAt < CHEAP_LIMITS_EVERY_MS) return
        val installed = AgentPrefs.installedCommands(this).orEmpty()
        val ids = AgentCatalog.load(this)
            .filter { it.command in installed && (it.id == CheapLimits.CODEX_ID || it.id == CheapLimits.OPENCODE_ID) }
            .map { it.id }
            .toSet()
        if (ids.isEmpty()) return
        cheapLimitsAt = now
        cheapLimitsReading = true
        AppExecutors.network.execute {
            val found = HashMap<String, PlanLimits>()
            try {
                if (CheapLimits.CODEX_ID in ids) CheapLimits.codex(linux)?.let { found[CheapLimits.CODEX_ID] = it }
                if (CheapLimits.OPENCODE_ID in ids) CheapLimits.openCodeGo(linux)?.let { found[CheapLimits.OPENCODE_ID] = it }
            } catch (e: Exception) {
                // IOException também cai aqui: fechar a Home no meio da leitura é normal.
                Log.w(TAG, "limites ao abrir a Home", e)
            } finally {
                val result = found
                main.post {
                    cheapLimitsReading = false
                    if (result.isEmpty()) return@post
                    val store = PlanLimitsStore(this)
                    for ((id, limits) in result) {
                        // O consumo local só é lido de vez em quando: sem um novo, vale o último.
                        val old = store.load(id)
                        store.save(id, old?.let { PlanLimitsParser.merge(it, limits) } ?: limits)
                    }
                    onLimitsChanged?.invoke()
                }
            }
        }
    }

    /** Em automático, consulta a pressão atual antes de admitir outro agente. Não encerra trabalhos ativos. */
    fun maxChats(): Int {
        val setting = AppSettings(this).maxAgents
        if (setting in 1..AgentLimit.MAX) return setting
        return runCatching {
            val info = ActivityManager.MemoryInfo()
            getSystemService(ActivityManager::class.java).getMemoryInfo(info)
            AgentLimit.effective(setting, info.totalMem, MemoryPolicy.level(info.availMem, info.threshold, info.lowMemory))
        }.getOrDefault(AgentLimit.auto(0L))
    }

    /**
     * Pode abrir (ou reabrir) o trabalho do par? Sim se o agente dele já roda (é substituído,
     * sem somar) ou se há vaga. Um trabalho parado que volta a rodar também precisa de vaga.
     */
    fun canOpenChat(agentId: String, folder: String): Boolean =
        chat(agentId, folder)?.running == true || runningChats().size < maxChats()

    /**
     * Há vaga para o trabalho do par? Se não, põe para dormir um agente parado que libera uma
     * (ver [MemoryWatch.freeSlotFor]). Quem chama já mostrou a lista de trabalhos quando não há como.
     */
    fun makeRoomFor(agentId: String, folder: String): Boolean =
        canOpenChat(agentId, folder) || memoryWatch.freeSlotFor(chatKey(agentId, folder))

    /** Versão do app, lida uma vez: não muda enquanto o processo roda (instalar outra versão o reinicia). */
    private val appVersion: String by lazy {
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
    }

    /**
     * Abre (ou devolve) o chat do agente [agentId], na pasta [folder] ("" = a raiz).
     * [continueLast] retoma a conversa mais recente; [resume] uma conversa específica;
     * [restart] força reabrir mesmo com o chat rodando. Só mexe no trabalho desse par:
     * [scheduledApproval] é a escolha de "Aprovar tudo" da tarefa agendada que abre a conversa.
     * Os de outros agentes e pastas seguem rodando. Não recusa nada: quem chama confere [canOpenChat].
     */
    fun openChat(
        agentId: String = CLAUDE,
        folder: String = "",
        continueLast: Boolean = false,
        resume: String? = null,
        restart: Boolean = false,
        scheduledApproval: Boolean? = null,
        effortOverride: String? = null,
        /** Modo de permissão só desta conversa (ex.: "plan" na revisão); não vira o modo salvo. */
        modeOverride: String? = null,
    ): AgentChat {
        val key = chatKey(agentId, folder)
        val slot = chats[key]
        val current = slot?.chat
        if (!restart && current != null && (current.running || resume == null && !continueLast)) return current
        maintenance.cancelRetention()
        // O chat anterior deste par é substituído: ele não pode mais mandar avisos.
        current?.onAttention = null
        current?.onNotice = null
        val linux = LinuxEnv(this)
        // A integração com o Linux é refeita pelo próprio chat, fora da thread principal.
        startLinkWatcher(linux)
        val settings = AppSettings(this)
        AppExecutors.io.execute { agentCallHost.ensureStarted() }
        val callToken = newCallToken()
        val chat: AgentChat = if (agentId == CLAUDE) {
            val isNewConversation = resume == null && !continueLast
            // Retomar a mesma conversa (acordar, trocar a compactação ou o Code Mode) mantém o
            // esforço extremo escolhido nela, que não fica salvo como padrão.
            val carriedEffort = (current as? ChatEngine)
                ?.takeIf { !isNewConversation && effortOverride == null && (resume == null || it.sessionId == resume) }
                ?.effectiveEffort
                ?.takeIf(EffortGuard::isExtremeEffort)
            var claudeEffort = effortOverride ?: carriedEffort ?: settings.chatEffort
            var effortLoweredFrom: String? = null
            if (isNewConversation && effortOverride == null) {
                EffortGuard.stepDownEffort(claudeEffort)?.let { safe ->
                    effortLoweredFrom = claudeEffort
                    claudeEffort = safe
                    settings.chatEffort = safe
                }
            }
            // O Claude lê a compactação ao iniciar: trocar o ajuste reabre a conversa (ver ChatActivity).
            ChatEngine(
                linux, settings.askPermissions, settings.chatModel, claudeEffort, effortLoweredFrom, Workspace.path(folder),
                autoCompact = settings.autoCompactFor(key),
                economy = settings.claudeEconomyFor(key),
                savedMode = modeOverride ?: settings.claudeMode,
                onModeChosen = { settings.claudeMode = it },
                savedWindow = { settings.claudeWindow(it) },
                onWindowLearned = { model, size -> settings.setClaudeWindow(model, size) },
                // O Code Mode (experimental) do trabalho; a conversa retomada decide sozinha (ver ChatEngine).
                codeMode = settings.codeModeFor(key),
                // A concisão do trabalho vai na linha de comando; "segue o geral" manda vazio.
                concisionArg = Conciseness.chatArg(settings.conciseness, settings.concisenessOfJob(key)),
                callerKey = callToken,
                mcpConfig = { linux.writeMcpConfig(McpServers.claudeConfig(settings.mcpServersFor(folder), SecretStore(this)::get)) },
                dropMcpConfig = linux::dropMcpConfig,
            )
        } else {
            // O catálogo já é guardado pelo AgentCatalog (uma leitura por processo).
            val recipe = AgentCatalog.load(this).firstOrNull { it.id == agentId && it.acp != null }
            val acpCommand = recipe?.acp?.command
            if (recipe == null || acpCommand == null) {
                return openChat(CLAUDE, folder, continueLast, resume, restart)
            }
            // Nos agentes ACP, o valor é lido a cada fim de turno (vale na hora).
            AcpChat(
                linux, acpCommand, appVersion,
                cwd = Workspace.path(folder),
                // Pelo protocolo ACP, os args do login no terminal vão depois do comando ACP;
                // só muda quando a receita define loginCommand (ex.: Command Code usa `cmd login`).
                loginCommand = recipe.acp?.loginCommand ?: acpCommand,
                agentId = recipe.id,
                autoCompact = { settings.autoCompactFor(key) },
                // Sem system prompt por sessão no ACP: a instrução é prefixada na primeira mensagem.
                concisionPrefix = { Conciseness.promptPrefix(settings.conciseness, settings.concisenessOfJob(key)) },
                // Preset de economia do OpenCode deste trabalho, lido quando o agente inicia.
                openCodeEconomyMode = { settings.openCodeEconomyModeFor(key) },
                // Preset de economia do agy deste trabalho, lido quando o agente inicia.
                agyEconomy = { settings.agyEconomyFor(key) },
                agyLightModel = { settings.agyLightModelFor(key) },
                // Preset de economia do Codex deste trabalho, lido quando o agente inicia.
                codexEconomy = { settings.codexEconomyFor(key) },
                codexLightModel = { settings.codexLightModelFor(key) },
                // Economia do Command Code deste trabalho (compactação 256K, modelo leve ou :free).
                commandCodeEconomyMode = { settings.commandCodeEconomyModeFor(key) },
                callerKey = callToken,
                mcpServers = { http, sse -> McpServers.acpServers(settings.mcpServersFor(folder), http, sse, SecretStore(this)::get) },
            )
        }
        // O agente que dormiu (ou foi reiniciado) volta num chat novo: Aprovar tudo e, no Claude, o modo
        // de permissão escolhidos nesta pasta não podem se perder nessa troca.
        val inherited = current?.autoApprove == true && slot?.scheduledApproval != true
        if (scheduledApproval ?: (inherited || settings.approveAllFor(agentId))) chat.setAutoApprove(true)
        if (chat is ChatEngine) current?.currentMode?.let { chat.setMode(it) }
        if (folder.isNotEmpty() && chat is ProcessChat) {
            chat.beforeMessage = { message -> if (settings.savePoints) Checkpoints.save(linux, folder, message) }
        }
        // Para o chat anterior deste par (se havia) antes de o novo começar.
        slot?.onChange?.let { current?.removeChangeListener(it) }
        current?.stop()
        // O turno começa e termina sem passar por aqui: o WakeLock é reavaliado a cada mudança.
        val onChange: () -> Unit = { main.post { if (chats[key]?.chat === chat) applyCpuAwake() } }
        chats[key] = ChatSlot(agentId, folder, chat, callToken, scheduledApproval == true, onChange)
        // Só avisa enquanto for o chat deste par (um substituído ou fechado fica calado).
        chat.onAttention = { attention ->
            if (chats[key]?.chat === chat) {
                scheduleHost.onAttention(chat, attention)
                attentionHost.onChatAttention(agentId, folder, attention)
            }
        }
        // Aviso efêmero: guarda para o painel da LAN mesmo que o chat saia da memória depois.
        chat.onNotice = { info -> chatNotices.record(key, agentId, folder, info.text, info.isError) }
        chat.addChangeListener(onChange)
        goForeground()
        when (chat) {
            // O Claude lê o histórico do chat anterior do mesmo par (se houver).
            is ChatEngine -> chat.start(resume = resume, continueLast = continueLast, history = true, previous = current)
            // Os agentes ACP também reaproveitam os itens do chat anterior (o replay do session/load é ignorado).
            is AcpChat -> chat.start(resume = resume, previous = current)
        }
        sessionsChanged()
        return chat
    }

    /**
     * Conversa do Claude Code usada numa sessão de terminal: a criada ou
     * alterada desde que a sessão começou; senão, a que ela retomou; senão,
     * nenhuma (era uma conversa nova, ainda sem mensagens). A pasta do histórico
     * é listada numa thread de fundo; [onResult] roda na thread principal.
     */
    fun claudeConversationOf(handle: String, onResult: (String?) -> Unit) {
        val started = sessionStartedAt[handle] ?: 0L
        val saved = sessionConversation[handle]
        val dir = ChatHistory.dir(LinuxEnv(this), Workspace.path(sessionFolder[handle].orEmpty()))
        AppExecutors.io.execute {
            val files = dir.listFiles()?.map { it.name to it.lastModified() }.orEmpty()
            val result = ChatHistory.pickSessionConversation(files, started, saved)
            main.post { onResult(result) }
        }
    }

    /** Chamado pelo fluxo de restauração depois que a extração do Linux terminou. */
    fun resumeCallServerAfterReset(resetToken: Long) = agentCallHost.resumeAfterReset(resetToken)

    /** Verdadeiro quando há uma chamada entre agentes em execução no momento. */
    fun hasActiveAgentCall(): Boolean = agentCallHost.hasActiveCall

    /** Cancela a chamada entre agentes em execução, se houver. */
    fun cancelActiveAgentCall(): Boolean = agentCallHost.cancelActiveCall()

    /** Pede uma revisão independente (outro agente, papel revisor) para a conversa atual. */
    fun judgeWithAnotherAgent(agentId: String, folder: String, prompt: String): Boolean {
        val key = chatKey(agentId, folder)
        val slot = chats[key] ?: return false
        return agentCallHost.runReviewCall(key, folder, slot.callToken, prompt)
    }

    /** Fecha o trabalho do par ([agentId], [folder]); [then] roda depois que o agente terminou de sair. */
    fun closeChat(agentId: String, folder: String, then: (() -> Unit)? = null) {
        val key = chatKey(agentId, folder)
        val slot = chats.remove(key)
        val current = slot?.chat
        slot?.onChange?.let { current?.removeChangeListener(it) }
        current?.onAttention = null
        current?.onNotice = null
        attentionHost.cancelChatNotice(key)
        sessionsChanged()
        if (current == null) {
            then?.invoke()
            leaveForegroundIfIdle()
            return
        }
        closingChatCount++
        current.stop {
            closingChatCount--
            then?.invoke()
            leaveForegroundIfIdle()
        }
    }

    /**
     * Pastas com uma operação de projeto em andamento (excluir, renomear): nenhum chat nem clone
     * começa nelas até [releaseFolder]. Só a thread principal mexe.
     */
    private val busyFolders = HashSet<String>()

    /** A pasta [folder] está sendo excluída ou renomeada: a tela não abre o chat dela. Thread principal. */
    fun folderBusy(folder: String): Boolean = folder in busyFolders

    /**
     * Prepara [folder] para sair ou mudar de nome: marca a pasta como ocupada, fecha as sessões
     * de terminal e os chats dela (de todos os agentes) e cancela um clone para ela. [then] roda
     * na thread principal depois que os chats saíram e o clone parou (no máximo 5 s para cada
     * espera). Devolve false (e não faz nada) se a pasta já está ocupada. Quem chama libera a
     * pasta com [releaseFolder] ao terminar, com sucesso ou não. Thread principal.
     */
    fun closeFolder(folder: String, then: () -> Unit): Boolean {
        if (folder.isEmpty() || folder in busyFolders) return false
        // A pasta está sendo copiada (Duplicar): espera a cópia terminar ou ser cancelada.
        if (clones.values.any { it.source == folder && it.state == CloneTask.State.RUNNING }) return false
        maintenance.cancelRetention()
        busyFolders += folder
        sessionFolder.filterValues { it == folder }.keys.toList().forEach { closeSession(it) }
        cancelClone(folder)
        val cloneWorker = clones[folder]?.worker
        val slots = chats.values.filter { it.folder == folder }
        val chatsGone = java.util.concurrent.CountDownLatch(slots.size)
        // Os avisos de saída chegam na thread principal; a espera fica numa thread própria.
        slots.forEach { closeChat(it.agentId, it.folder) { chatsGone.countDown() } }
        thread(name = "jangada-fecha-pasta") {
            runCatching { chatsGone.await(5, java.util.concurrent.TimeUnit.SECONDS) }
            cloneWorker?.let { runCatching { it.join(5_000) } }
            main.post { then() }
        }
        return true
    }

    /** Reserva uma pasta para editar seus arquivos sem fechar as sessões existentes. Thread principal. */
    internal fun reserveProjectFiles(folder: String): Boolean {
        if (folderBusy(folder) || clones.values.any {
            it.state == CloneTask.State.RUNNING && (it.folder == folder || it.source == folder)
        }) return false
        return busyFolders.add(folder)
    }

    /** Fim da operação na pasta [folder]: chats e clones podem voltar a abrir nela. Thread principal. */
    fun releaseFolder(folder: String) {
        busyFolders -= folder
    }

    override fun onCreate() {
        super.onCreate()
        diagnosticChats = java.lang.ref.WeakReference(chats)
        // Limpeza de restos de versões antigas: em segundo plano, sem atrasar o serviço.
        // Dois segundos de folga: há sistemas de arquivo que arredondam a hora para baixo.
        val startedAt = System.currentTimeMillis() - 2_000
        legacyCleanup = thread(name = "jangada-legacy") {
            runCatching {
                val linux = LinuxEnv(this)
                if (linux.isReady) {
                    linux.clearMcpConfigs(olderThanMs = startedAt)
                    // Só há o que devolver se o app fechou no meio de uma reinstalação.
                    linux.restoreKeptProjects()
                    linux.cleanupLegacy()
                }
            }
        }
        maintenance.reattachRunningCleanupIfNeeded()
        watchNetworkDns()
        maintenance.scheduleAutoClean()
        maintenance.scheduleRetention()
        AppExecutors.io.execute { agentCallHost.ensureStarted() }
        // Trocar o ajuste nas configurações acorda ou solta o processador na hora.
        cpuAwakeListener = AppSettings(this).watchCpuAwake { main.post { applyCpuAwake() } }
        attentionHost.registerDismissReceiver()
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // O aviso não manda mais esta ação (abre a tela inicial e pede confirmação); fica aceita
        // para quando um PendingIntent antigo, guardado pelo Android, ainda chegar.
        if (intent?.action == ACTION_EXIT) {
            exit()
            return START_NOT_STICKY
        }
        if (intent != null && intent.action == ACTION_ANSWER_PERMISSION) {
            // Nunca vai ao primeiro plano por aqui (o toque no botão não é trabalho novo). Se o Android
            // recriou o serviço (processo morto), não há chat: só some com o aviso e o serviço se encerra.
            // Com chats, sessões ou tarefas, o serviço segue como estava.
            attentionHost.answerPermission(intent)
            leaveForegroundIfIdle()
            return START_NOT_STICKY
        }
        if (intent != null && intent.action == ACTION_RETRY_CHAT) {
            // A ação usa getForegroundService no Android 8+: entra em primeiro plano antes de sair se ocioso.
            goForeground()
            attentionHost.retryChatFromNotice(intent) { leaveForegroundIfIdle() }
            return START_NOT_STICKY
        }
        if (intent != null && intent.action == ACTION_DISMISS_NOTICE) {
            intent.getStringExtra(EXTRA_CHAT_KEY)?.let { attentionHost.clearPermissionNotice(it) }
            leaveForegroundIfIdle()
            return START_NOT_STICKY
        }
        if (intent != null && intent.action == ACTION_TOGGLE_LAN) {
            // O Tile chama startForegroundService: cumpre o contrato do Android 8+ antes de sair se ficar ocioso.
            goForeground()
            if (isLanRunning) stopLanServer() else startLanServer()
            leaveForegroundIfIdle()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RUN_SCHEDULED) {
            // Primeiro o primeiro plano, que o alarme exige; sem nada para rodar, o serviço se encerra.
            goForeground()
            scheduleHost.runDue()
            leaveForegroundIfIdle()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_SETUP) {
            maintenance.cancelRetention()
            // Instalação do Linux em primeiro plano: a notificação mostra o progresso.
            started = true
            // Primeiro o primeiro plano: addListener já entrega o estado atual, e o fim pode sair dele.
            goForeground()
            Setup.addListener(setupListener)
            return START_NOT_STICKY
        }
        // Iniciado pelas telas: só vai ao primeiro plano se houver trabalho.
        started = true
        maintenance.scheduleAutoClean()
        if (hasWork()) goForeground()
        return START_NOT_STICKY
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        memoryWatch.onTrimMemory(level)
    }

    override fun onDestroy() {
        if (diagnosticChats?.get() === chats) diagnosticChats = null
        val oldCallServer = agentCallHost.detach(permanent = true)
        if (oldCallServer != null) thread(name = "jangada-call-stop") { oldCallServer.stop(stopAllAgents = false); oldCallServer.awaitStopped(5_000) }
        HeadlessAgent.stopAll()
        lanHost.stopForShutdown()
        savedWorkMarker = null
        WorkMarker.clear(this)
        memoryWatch.stop()
        maintenance.stopCallbacks()
        main.removeCallbacks(applyDns)
        pendingDns = null
        cancelRunningTasks()
        tearDownSessions().forEach { it.stop() }
        linkWatcher?.stopWatching()
        cpuAwakeListener?.let { AppSettings(this).unwatchCpuAwake(it) }
        cpuAwakeListener = null
        awakeRecheck?.let { main.removeCallbacks(it) }
        awakeRecheck = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wifiLock?.let { if (it.isHeld) it.release() }
        networkCallback?.let { callback ->
            runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback) }
        }
        networkCallback = null
        Setup.removeListener(setupListener)
        attentionHost.unregisterDismissReceiver()
        super.onDestroy()
    }

    /** Últimos servidores DNS vindos da rede, aguardando o debounce antes de regravar o resolv.conf. */
    private var pendingDns: List<java.net.InetAddress>? = null
    private val applyDns = Runnable {
        val servers = pendingDns ?: return@Runnable
        pendingDns = null
        AppExecutors.io.execute {
            runCatching { LinuxEnv(this@TerminalService).takeIf { it.isReady }?.updateDns(servers) }
        }
    }

    /**
     * Quando a rede muda (Wi-Fi, dados, VPN), regrava o DNS do Debian com os
     * servidores da nova rede. Sem isso, apt e agentes não resolvem nomes em
     * redes que bloqueiam o DNS público. Com debounce para agrupar rajadas do Android.
     */
    private fun watchNetworkDns() {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val servers = linkProperties.dnsServers.toList()
                // O IP da LAN pode ter mudado junto com a rede; a Home não pode mostrar o antigo por 5 s.
                LanNetwork.invalidate()
                main.post {
                    pendingDns = servers
                    main.removeCallbacks(applyDns)
                    main.postDelayed(applyDns, DNS_DEBOUNCE_MS)
                    // O IPv4 local pode ter mudado: o painel precisa escutar no endereço novo.
                    lanHost.rebindIfAddressChanged()
                }
            }

            override fun onLost(network: Network) {
                // Sem rede padrão, o endereço do painel deixa de existir: para (e volta se o serviço seguir de pé).
                LanNetwork.invalidate()
                main.post { lanHost.rebindIfAddressChanged() }
            }
        }
        runCatching { manager.registerDefaultNetworkCallback(callback) }
            .onSuccess { networkCallback = callback }
    }

    /**
     * Cria uma sessão: Debian quando instalado, shell do Android como reserva.
     * Com [script], roda o script primeiro (ex.: abrir um agente) e depois
     * deixa um shell aberto na mesma sessão. Com [agentId], ela recebe só as chaves de API desse agente.
     * Devolve null com [MAX_SESSIONS] terminais rodando: nenhum trabalho aberto é fechado para dar lugar.
     */
    fun createSession(
        title: String = DEFAULT_TITLE,
        script: String? = null,
        folder: String = "",
        secrets: Boolean = true,
        agentId: String? = null,
    ): TerminalSession? {
        if (sessions.size >= MAX_SESSIONS) {
            val ended = sessions.firstOrNull { !it.isRunning } ?: return null
            sessions.remove(ended)
            forgetSession(ended.mHandle)
        }
        maintenance.cancelRetention()
        val linux = LinuxEnv(this)
        val session = if (linux.isReady) {
            // A integração (PATH, jangada-open, /tmp) é refeita fora da thread principal. Enquanto o
            // arquivo-sinal dela existir, o shell espera (até 10 s), para não abrir sem o PATH pronto.
            // Sem como criar o sinal, refaz aqui mesmo, como antes.
            val integration = runCatching {
                File(linux.rootfs, "tmp/.jangada-integration-${System.nanoTime()}").takeIf { it.createNewFile() }
            }.getOrNull()
            if (integration == null) {
                // Sem o arquivo-sinal (pasta /tmp indisponível) a sessão não tem como esperar: refaz a
                // integração fora da main, em vez de travar a interface no caminho de reserva.
                thread(name = "jangada-integration") {
                    runCatching { linux.refreshIntegration(trustClaude = false) }.onFailure { Log.w(TAG, "integração", it) }
                }
            } else {
                thread(name = "jangada-integration") {
                    try {
                        runCatching { linux.refreshIntegration(trustClaude = false) }.onFailure { Log.w(TAG, "integração", it) }
                    } finally {
                        integration.delete()
                    }
                }
            }
            // O ~/.claude.json pode ser grande: a confiança na pasta é feita fora da thread principal.
            // Enquanto o arquivo-sinal existir, o script da sessão espera (até 10 s) antes de abrir
            // o agente, para o Claude não ler o JSON antes da confiança e perguntar de novo.
            val pending = if (script == null) null else runCatching {
                File(linux.rootfs, "tmp/.jangada-trust-${System.nanoTime()}").takeIf { it.createNewFile() }
            }.getOrNull()
            thread(name = "jangada-trust") {
                try {
                    runCatching { linux.trustWorkspaceInClaude(Workspace.path(folder)) }.onFailure { Log.w(TAG, "confiança no Claude", it) }
                } finally {
                    pending?.delete()
                }
            }
            startLinkWatcher(linux)
            val waits = integration?.let { waitForFile(it.name) }.orEmpty() +
                pending?.let { waitForFile(it.name) }.orEmpty()
            val inner = when {
                // Depois da espera, relê o PATH do Debian (o login já o leu antes do sinal).
                script != null -> linux.sessionScriptCommand(waits + LinuxEnv.PROFILE_RELOAD + script, secrets = secrets, agentId = agentId)
                waits.isEmpty() -> linux.loginCommand()
                // Login sem script, mas com a integração ainda pendente: espera e depois abre o shell de login.
                else -> linux.sessionScriptCommand(waits)
            }
            val argv = linux.prootArgv(inner)
            TerminalSession(argv[0], filesDir.absolutePath, argv, linux.hostEnv(), TRANSCRIPT_ROWS, proxyClient)
        } else {
            androidSession()
        }
        session.mSessionName = title
        sessionStartedAt[session.mHandle] = System.currentTimeMillis()
        lastOutputAt[session.mHandle] = android.os.SystemClock.elapsedRealtime()
        sessionFolder[session.mHandle] = folder
        sessions += session
        goForeground()
        sessionsChanged()
        return session
    }

    /** Linha de shell que espera (até 3 s) o arquivo-sinal [name] em /tmp do Debian sumir. */
    private fun waitForFile(name: String): String =
        "i=0; while [ -e /tmp/$name ] && [ \$i -lt 30 ]; do sleep 0.1; i=\$((i+1)); done; unset i\n"

    fun session(handle: String): TerminalSession? = sessions.firstOrNull { it.mHandle == handle }

    /** Há uma sessão de terminal do Claude Code rodando agora (na pasta [folder], se dada)? */
    fun hasClaudeTerminal(folder: String? = null): Boolean = sessions.any {
        sessionAgent[it.mHandle] == CLAUDE && it.isRunning && (folder == null || sessionFolder[it.mHandle].orEmpty() == folder)
    }

    /** Troca uma sessão encerrada por uma nova (Enter depois de "exit"). */
    fun replaceSession(old: TerminalSession): TerminalSession? {
        finishTerminal(old)
        sessions.remove(old)
        // A nova é um shell limpo: não herda agente nem conversa da antiga (só o título).
        forgetSession(old.mHandle)
        return createSession(old.mSessionName ?: DEFAULT_TITLE)
    }

    /** Fecha uma sessão; sem nenhuma aberta, o serviço sai do primeiro plano. */
    fun closeSession(handle: String) {
        val session = session(handle) ?: return
        finishTerminal(session)
        sessions.remove(session)
        forgetSession(handle)
        sessionsChanged()
        leaveForegroundIfIdle()
    }

    /**
     * Instala, atualiza ou desinstala um agente sem abrir o terminal. A saída fica
     * guardada na tarefa (para "Ver detalhes") e a tela acompanha pelo
     * [onTasksChanged]. Quem chama deve ter dado startService antes.
     *
     * Fila: com outra tarefa de agente rodando, o pedido espera na [taskQueue] e
     * começa na sua vez (instalações em paralelo disputam o lock do apt). Um pedido
     * novo para o mesmo agente substitui o que esperava. Thread principal.
     */
    fun runAgentTask(recipe: AgentRecipe, updating: Boolean, uninstalling: Boolean = false) {
        if (tasks[recipe.id]?.state == AgentTask.State.RUNNING) return
        // Pedido novo substitui o que esperava na fila para este agente.
        taskQueue.removeAll { it.recipe.id == recipe.id }
        // Com fila, entra no fim mesmo sem nada rodando (a anterior pode estar acabando): não passa na frente.
        if (cleaningCaches() || taskQueue.isNotEmpty() || tasks.values.any { it.state == AgentTask.State.RUNNING }) {
            taskQueue.addLast(QueuedTask(recipe, updating, uninstalling))
            goForeground()
            updateNotification()
            onTasksChanged?.invoke()
            runNextQueued()
            return
        }
        startAgentTask(recipe, updating, uninstalling)
    }

    /** Começa a tarefa do agente agora, sem olhar a fila. Desinstalar fecha antes os chats do agente. */
    private fun startAgentTask(recipe: AgentRecipe, updating: Boolean, uninstalling: Boolean) {
        val task = AgentTask(recipe, updating, uninstalling)
        tasks[recipe.id] = task
        goForeground()
        // Depois de registrar a tarefa: fechar a última sessão do agente não pode tirar o serviço do primeiro plano.
        val chatsGone = if (uninstalling) closeAgent(recipe.id) else null
        updateNotification()
        onTasksChanged?.invoke()
        val worker = thread(start = false, name = "jangada-agent-${recipe.id}") {
            // Desinstalar: espera os chats do agente saírem (no máximo 5 s; a contagem desce na thread principal).
            chatsGone?.let { runCatching { it.await(5, java.util.concurrent.TimeUnit.SECONDS) } }
            val exit = runCatching {
                val script = if (uninstalling) recipe.uninstallScript() else recipe.backgroundScript(updating)
                LinuxEnv(this).runBash(script, onStart = { process ->
                    task.process = process
                    // Cancelado antes de o processo nascer: encerra logo.
                    if (task.cancelled) process.destroy()
                }) { raw ->
                    val line = cleanLine(raw)
                    if (line.isEmpty()) return@runBash
                    task.append(line)
                    if (!line.startsWith("JANGADA_")) task.lastLine = line
                    postTasksChanged(throttle = true)
                }
            }.getOrElse { e ->
                // Ao cancelar, a leitura da saída falha de propósito: não é erro.
                if (!task.cancelled) task.append(getString(R.string.task_error, e.message.orEmpty()))
                -1
            }
            task.process = null
            if (task.cancelled) task.append(getString(R.string.task_cancelled))
            task.state = if (exit == 0 && !task.cancelled) AgentTask.State.OK else AgentTask.State.FAILED
            main.post {
                if (task.state == AgentTask.State.OK) {
                    val current = AgentPrefs.installedCommands(this)?.toMutableSet() ?: HashSet()
                    if (task.uninstalling) current -= task.recipe.command else current += task.recipe.command
                    AgentPrefs.saveInstalledCommands(this, current)
                    AgentPrefs.invalidateInstalledVersion(this, task.recipe.command)
                }
                onTasksChanged?.invoke()
                sessionsChanged()
                updateNotification()
                // Com a tela inicial fechada, avisa que a tarefa terminou (cancelada não avisa).
                // Com a fila andando, um aviso só no fim, mostrando a primeira falha se houve.
                if (task.state == AgentTask.State.FAILED && !task.cancelled && batchFailure == null) batchFailure = task
                if (taskQueue.isEmpty()) {
                    // A falha só vale se ainda for a última tarefa do agente (Tentar de novo pode ter resolvido).
                    val report = batchFailure?.takeIf { tasks[it.recipe.id] === it } ?: task.takeIf { !it.cancelled }
                    batchFailure = null
                    if (!homeScreenVisible && report != null) attentionHost.notifyTaskDone(report)
                }
                // Antes de sair do primeiro plano: a próxima da fila já o mantém.
                runNextQueued()
                leaveForegroundIfIdle()
            }
        }
        task.worker = worker
        worker.start()
    }

    /**
     * Cancela a instalação, atualização ou desinstalação em andamento do agente
     * [agentId]: pede para o processo sair e, se ele não sair em 2 s, força.
     * Sem tarefa rodando, não faz nada.
     */
    fun cancelTask(agentId: String) {
        val task = tasks[agentId]?.takeIf { it.state == AgentTask.State.RUNNING } ?: return
        task.cancelled = true
        stopProcess("jangada-cancel-$agentId") { task.process }
        main.post {
            onTasksChanged?.invoke()
            updateNotification()
        }
    }

    /** Cancela todas as tarefas em andamento (ao sair pela notificação ou fechar tudo). */
    private fun cancelRunningTasks() {
        cancelAgentTasks()
        clones.keys.toList().forEach { cancelClone(it) }
    }

    /**
     * Cancela tudo que é de agente, a fila inteira e as tarefas rodando (Cancelar todos, na
     * tela inicial). Não cancela os clones. Thread principal.
     */
    fun cancelAllTasks() {
        cancelAgentTasks()
        onTasksChanged?.invoke()
        updateNotification()
        leaveForegroundIfIdle()
    }

    /** Esvazia a fila e cancela as tarefas de agente rodando. */
    private fun cancelAgentTasks() {
        // A fila sai antes: o fim de uma tarefa cancelada não pode puxar a próxima.
        taskQueue.clear()
        batchFailure = null
        tasks.keys.toList().forEach { cancelTask(it) }
    }

    /**
     * Põe na fila a atualização dos agentes [recipes] (Atualizar todos): rodam um de cada
     * vez, na ordem da lista. Quem já está atualizando ou na fila fica de fora. Thread
     * principal; quem chama deve ter dado startService antes.
     */
    fun updateAll(recipes: List<AgentRecipe>) {
        var added = false
        for (recipe in recipes) {
            if (tasks[recipe.id]?.state == AgentTask.State.RUNNING || queued(recipe.id) != null) continue
            taskQueue.addLast(QueuedTask(recipe, updating = true, uninstalling = false))
            added = true
        }
        if (!added) return
        goForeground()
        updateNotification()
        onTasksChanged?.invoke()
        runNextQueued()
    }

    /** O pedido que espera a vez para o agente [agentId] (instalar, atualizar ou desinstalar), ou null. */
    fun queued(agentId: String): QueuedTask? = taskQueue.firstOrNull { it.recipe.id == agentId }

    /** true se há tarefas esperando a vez. */
    fun hasQueue(): Boolean = taskQueue.isNotEmpty()

    /** true se uma tarefa de agente (instalar, atualizar, desinstalar) roda ou espera na fila. Só na thread principal. */
    fun agentTaskBusy(): Boolean = hasQueue() || tasks.values.any { it.state == AgentTask.State.RUNNING }

    /**
     * Quantos trabalhos estão abertos agora: chats, terminais com processo vivo e instalações ou
     * cópias em andamento. Serve para a confirmação de "Fechar tudo" dizer o que será perdido.
     * Chamado da thread principal, dona destes mapas.
     */
    fun openWorkCount(): Int =
        liveSessions() + chats.size +
            tasks.values.count { it.state == AgentTask.State.RUNNING } +
            clones.values.count { it.state == CloneTask.State.RUNNING }

    /** Encerra tudo agora, depois da confirmação (ver [exit]). Thread principal. */
    fun exitNow() {
        exit()
    }

    /** true enquanto a limpeza dos caches roda (ou até a marca cair, logo antes do fim chegar à thread principal). */
    fun cleaningCaches(): Boolean = maintenance.isCleaningCaches()

    fun cleanCaches(done: (freedKb: Long) -> Unit): Boolean = maintenance.cleanCaches(done)

    private var closingChatCount = 0
    private val finishingTerminals = mutableSetOf<String>()

    // O servidor LAN mantém o serviço em primeiro plano e precisa ficar ativo para responder à exclusão web.
    private fun canCleanStoredData(allowLan: Boolean = false): Boolean =
        (allowLan || !isLanRunning) && !hasLocalWork() && busyFolders.isEmpty() &&
            !maintenance.hasActiveRetention && closingChatCount == 0 && finishingTerminals.isEmpty() &&
            !agentCallHost.hasActiveCall

    /** Remove só os anexos selecionados e preserva os que estiverem em rascunhos. */
    internal fun deleteAttachments(
        files: List<DataRetention.AttachmentFile>,
        fromLan: Boolean = false,
        done: (Long) -> Unit,
    ): Boolean = maintenance.deleteAttachments(files, fromLan, done)

    /** Pede para aplicar a validade agora (ex.: logo após o usuário encurtar o prazo nas configurações). */
    fun triggerDataExpiration() = maintenance.triggerDataExpiration()

    /** Ids dos agentes na fila; a tela compara com o que desenhou para saber se precisa redesenhar. */
    fun queuedIds(): Set<String> = taskQueue.mapTo(HashSet()) { it.recipe.id }

    /** Tira o pedido de [agentId] da fila. Ainda não começou, então só some. */
    fun unqueue(agentId: String) {
        val index = taskQueue.indexOfFirst { it.recipe.id == agentId }
        if (index < 0) return
        taskQueue.removeAt(index)
        onTasksChanged?.invoke()
        updateNotification()
        leaveForegroundIfIdle()
    }

    /** Começa o próximo da fila, se nenhuma tarefa de agente está rodando. */
    private fun runNextQueued() {
        if (cleaningCaches() || tasks.values.any { it.state == AgentTask.State.RUNNING }) return
        val next = taskQueue.removeFirstOrNull() ?: return
        startAgentTask(next.recipe, next.updating, next.uninstalling)
    }

    /**
     * Clona [url] para a pasta nova [folder] de ~/projetos, em segundo plano, para o agente [agentId].
     * Devolve null (e não clona) se a pasta já está sendo clonada, ou se o endereço ou o nome são
     * inválidos. Quem chama deve ter dado startService antes (goForeground já faz isso).
     */
    fun runClone(agentId: String, url: String, folder: String): CloneTask? {
        if (clones[folder]?.state == CloneTask.State.RUNNING || folder in busyFolders) return null
        if (!Projects.isCloneUrl(url) || !Workspace.isValidName(folder)) return null
        return launchFolderTask(CloneTask(agentId, url, folder), Projects.cloneScript(url, folder))
    }

    /**
     * Duplica o projeto [source] para a pasta nova [folder] de ~/projetos, em segundo plano (cópia
     * inteira, sem seguir links, ver [Projects.copyScript]). Devolve null (e não copia) se uma das
     * pastas está ocupada (sendo clonada, copiada, excluída ou renomeada) ou os nomes não servem.
     * Ao terminar sem tela acompanhando, o aviso abre a tela de Projetos. Thread principal.
     */
    fun runCopy(source: String, folder: String): CloneTask? {
        if (clones[folder]?.state == CloneTask.State.RUNNING || folder in busyFolders || source in busyFolders) return null
        if (!Workspace.isListable(source) || !Workspace.isValidName(folder) || source == folder) return null
        return launchFolderTask(CloneTask("", "", folder, source), Projects.copyScript(source, folder))
    }

    /** Roda o [script] de clone ou cópia de [task] numa thread (ver [runClone]). */
    private fun launchFolderTask(task: CloneTask, script: String): CloneTask {
        maintenance.cancelRetention()
        val folder = task.folder
        clones[folder] = task
        goForeground()
        updateNotification()
        val worker = thread(start = false, name = "jangada-clone-$folder") {
            val exit = runCatching {
                LinuxEnv(this).runBash(script, onStart = { process ->
                    task.process = process
                    // Cancelado antes de o processo nascer: encerra logo.
                    if (task.cancelled) process.destroy()
                }) { raw ->
                    val line = cleanLine(raw)
                    if (line.isEmpty()) return@runBash
                    task.append(line)
                    task.lastLine = line
                }
            }.getOrElse { e ->
                // Ao cancelar, a leitura da saída falha de propósito: não é erro.
                if (!task.cancelled) task.append(getString(R.string.task_error, e.message.orEmpty()))
                -1
            }
            task.process = null
            if (task.cancelled && exit != 0) task.append(getString(R.string.task_cancelled))
            if (!task.cancelled && exit == Projects.COPY_NO_SPACE) {
                task.append(getString(R.string.projects_copy_no_space))
                task.lastLine = getString(R.string.projects_copy_no_space)
            }
            // Sem o clone, a pasta oculta pode ter ficado (o processo foi morto no meio): apaga.
            if (exit != 0) runCatching { LinuxEnv(this).run(Projects.cleanupScript(folder)) { } }
            // A pasta é nova: pontos de um projeto antigo com o mesmo nome não são dela.
            if (exit == 0) Checkpoints.forget(LinuxEnv(this).rootfs, folder)
            task.state = when {
                // Cancelar tarde demais (o script já tinha renomeado a pasta): o clone vale.
                exit == 0 -> CloneTask.State.OK
                task.cancelled -> CloneTask.State.FAILED
                exit == Projects.CLONE_EXISTS -> CloneTask.State.EXISTS
                else -> CloneTask.State.FAILED
            }
            main.post {
                updateNotification()
                if (!task.watched) reportClone(task)
                leaveForegroundIfIdle()
            }
        }
        task.worker = worker
        worker.start()
        return task
    }

    /**
     * Cancela o clone da pasta [folder]: pede para o git sair e, se ele não sair em 2 s, força.
     * Sem clone rodando nessa pasta, não faz nada.
     */
    fun cancelClone(folder: String) {
        val task = clones[folder]?.takeIf { it.state == CloneTask.State.RUNNING } ?: return
        task.cancelled = true
        stopProcess("jangada-cancel-clone-$folder") { task.process }
        main.post { updateNotification() }
    }

    /**
     * Pede para o processo de [current] sair e, se ele ainda estiver vivo 2 s depois, força.
     * O ciclo é o mesmo para instalar/atualizar/desinstalar e para clones: só muda o nome da thread.
     * [current] é lido de novo ao fim da espera (o processo pode ter nascido depois do pedido).
     */
    private fun stopProcess(threadName: String, current: () -> Process?) {
        current()?.destroy()
        thread(name = threadName) {
            runCatching { Thread.sleep(2_000) }
            current()?.let(ProcessEnd::force)
        }
    }

    /**
     * A tela deixou de acompanhar o clone (Em segundo plano, ou a tela fechou): o aviso sai quando
     * ele terminar. Se já terminou, o aviso sai agora. Thread principal.
     */
    fun unwatchClone(task: CloneTask) {
        task.watched = false
        if (task.state != CloneTask.State.RUNNING) reportClone(task)
    }

    /**
     * A tela voltou e quer acompanhar de novo um clone que ela deixou de ver só porque saiu da frente
     * (não pelo botão Em segundo plano). Verdadeiro se o clone ainda roda e passou a ser acompanhado:
     * o aviso de fim não sai, a tela trata o resultado. Thread principal (a mesma do fim do clone).
     */
    fun rewatchClone(task: CloneTask): Boolean {
        if (task.state != CloneTask.State.RUNNING || task.watched || task.sentToBackground || task.reported) return false
        task.watched = true
        return true
    }

    /**
     * Aviso do fim de um clone que nenhuma tela está acompanhando. Clone OK abre o chat na pasta
     * nova; pasta que já existia ou falha abrem a tela inicial. Cancelado (sem clone) não avisa.
     */
    private fun reportClone(task: CloneTask) {
        if (task.reported) return
        task.reported = true
        if (task.cancelled && task.state != CloneTask.State.OK) return
        // Um código por pasta: com o mesmo, o PendingIntent de um aviso trocaria o extra do outro.
        val requestCode = REQUEST_CLONE + task.folder.hashCode() * 31
        if (task.source != null) {
            // Cópia: o aviso abre a tela de Projetos (ela não é de nenhum agente).
            val open = Intent(this, ProjectsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val ok = task.state == CloneTask.State.OK
            // Falha: a tela abre o log da cópia (o PendingIntent troca o extra pelo do último aviso).
            if (!ok) open.putExtra(EXTRA_CLONE_FAILED, task.folder)
            val text = when (task.state) {
                CloneTask.State.OK -> getString(R.string.projects_copy_notify_done_text, task.source)
                CloneTask.State.EXISTS -> getString(R.string.project_exists)
                else -> task.lastLine
            }
            attentionNotification(
                requestCode, NOTIFICATION_CLONE,
                getString(if (ok) R.string.projects_copy_notify_done else R.string.projects_copy_notify_failed, task.folder),
                text, open, tag = task.folder,
            )
            return
        }
        if (task.state == CloneTask.State.OK && task.agentId.isNotEmpty()) {
            val open = Intent(this, ChatActivity::class.java)
                .putExtra(ChatActivity.EXTRA_AGENT_ID, task.agentId)
                .putExtra(ChatActivity.EXTRA_FOLDER, task.folder)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            attentionNotification(
                requestCode, NOTIFICATION_CLONE,
                getString(R.string.clone_notify_done, task.folder),
                getString(R.string.clone_notify_done_text),
                open, tag = task.folder,
            )
        } else if (task.state == CloneTask.State.OK) {
            // Clone sem agente (tela Projetos): não há chat a abrir, então o aviso leva à lista.
            val open = Intent(this, ProjectsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            attentionNotification(
                requestCode, NOTIFICATION_CLONE,
                getString(R.string.clone_notify_done, task.folder),
                getString(R.string.clone_notify_done_text),
                open, tag = task.folder,
            )
        } else {
            // Falha: com agente, a Home mostra o log; sem agente (tela Projetos), a própria lista faz isso.
            val open = Intent(
                this,
                if (task.agentId.isEmpty()) ProjectsActivity::class.java else HomeActivity::class.java,
            ).putExtra(EXTRA_CLONE_FAILED, task.folder)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val text = if (task.state == CloneTask.State.EXISTS) getString(R.string.project_exists) else task.lastLine
            attentionNotification(
                requestCode, NOTIFICATION_CLONE,
                getString(R.string.clone_notify_failed, task.folder), text,
                open, tag = task.folder,
            )
        }
    }

    /**
     * Fecha os chats (em todas as pastas) e as sessões de terminal de um agente (antes de
     * desinstalar). O latch devolvido libera quando todos esses chats terminaram de sair.
     */
    private fun closeAgent(agentId: String): java.util.concurrent.CountDownLatch {
        val slots = chats.values.filter { it.agentId == agentId }
        val gone = java.util.concurrent.CountDownLatch(slots.size)
        slots.forEach { closeChat(agentId, it.folder) { gone.countDown() } }
        sessionAgent.filterValues { it == agentId }.keys.toList().forEach { closeSession(it) }
        return gone
    }

    private fun postTasksChanged(throttle: Boolean) {
        val now = System.currentTimeMillis()
        if (throttle && now - lastTaskPost < 250) return
        lastTaskPost = now
        main.post { onTasksChanged?.invoke() }
    }

    /** Tira cores e barras de progresso (\r) da saída dos instaladores. */
    private fun cleanLine(raw: String): String =
        raw.substringAfterLast('\r').replace(ANSI, "").trim()

    private fun hasRunningTasks() =
        tasks.values.any { it.state == AgentTask.State.RUNNING } || clones.values.any { it.state == CloneTask.State.RUNNING }

    /** Última saída de cada terminal: um prompt parado não segura CPU/rádio para sempre. */
    private val lastOutputAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Abas de terminal com o processo vivo. Uma aba encerrada (exit) continua na tela até ser fechada,
     * mas não segura o primeiro plano, o WakeLock nem a limpeza automática.
     */
    private fun liveSessions() = sessions.count { it.isRunning }

    /** Sessão que ainda pode estar trabalhando: viva e com saída recente (agente entre saídas não congela). */
    private fun activeSessions(): Int {
        val now = android.os.SystemClock.elapsedRealtime()
        return sessions.count { it.isRunning && now - (lastOutputAt[it.mHandle] ?: 0L) < TERMINAL_ACTIVE_MS }
    }

    /**
     * Pastas em que algo pode estar trabalhando agora: chat no meio de um turno ou com tarefa em segundo plano,
     * terminal aberto na pasta e clone. "" é a pasta geral, de onde se mexe em qualquer projeto. Thread principal.
     */
    fun workingFolders(): Set<String> = buildSet {
        chats.values.filter { it.chat.needsCpu }.forEach { add(it.folder) }
        val now = android.os.SystemClock.elapsedRealtime()
        for (session in sessions) {
            val folder = sessionFolder[session.mHandle].orEmpty()
            // Um terminal parado na pasta geral não prende os projetos todos; escrevendo, sim.
            val writing = now - (lastOutputAt[session.mHandle] ?: 0L) < TERMINAL_ACTIVE_MS
            if (session.isRunning && (folder.isNotEmpty() || writing)) add(folder)
        }
        clones.values.filter { it.state == CloneTask.State.RUNNING }.forEach { clone ->
            add(clone.folder)
            clone.source?.let { add(it) }
        }
        if (agentCallHost.hasActiveCall) add("")
    }

    /** A sessão [handle] escreveu na tela agora há pouco: um agente trabalhando anima a tela sem parar. */
    fun isWriting(handle: String): Boolean =
        android.os.SystemClock.elapsedRealtime() - (lastOutputAt[handle] ?: 0L) < TERMINAL_WRITING_MS

    private fun hasWork() = isLanRunning || hasLocalWork()

    private fun hasLocalWork() =
        liveSessions() > 0 || chats.isNotEmpty() || hasRunningTasks() || taskQueue.isNotEmpty() ||
            cleaningCaches() || Setup.state is Setup.State.Running || foregroundHolds > 0 ||
            agentCallHost.hasActiveCall

    /**
     * Há trabalho de verdade para segurar o processador e o Wi-Fi: turno de agente, tarefa em
     * segundo plano, sessão viva, limpeza ou LAN. Um chat só aberto (ou dormindo), esperando o
     * usuário, não conta.
     */
    private fun hasAwakeWork() =
        lanHost.connectedClients > 0 || hasNetworkWork() || cleaningCaches() || foregroundHolds > 0

    /**
     * Trabalho que pode estar baixando ou conversando com um servidor: agente num turno, terminal com saída
     * recente, clone, instalação de agente ou do Linux. A limpeza e o backup só mexem no disco.
     */
    private fun hasNetworkWork() =
        activeSessions() > 0 || chats.values.any { it.chat.needsCpu } ||
            hasRunningTasks() || taskQueue.isNotEmpty() ||
            Setup.state is Setup.State.Running || agentCallHost.hasActiveCall

    /** Tarefas das telas que pediram o primeiro plano (backup, restauração). Só a thread principal mexe. */
    private var foregroundHolds = 0

    /**
     * Segura o serviço em primeiro plano enquanto uma tela faz algo longo fora dele (exportar ou restaurar
     * backup): sem isso, ao sair do app, o Android pode matar o processo no meio do tar. Cada chamada que
     * devolve true pede um [releaseForeground]. Só na thread principal.
     */
    fun holdForeground(): Boolean {
        maintenance.cancelRetention()
        try {
            goForeground()
        } catch (e: RuntimeException) {
            return false
        }
        foregroundHolds++
        updateNotification()
        return true
    }

    /** Fim de uma tarefa de [holdForeground]: o serviço sai do primeiro plano se não sobrou nada. */
    fun releaseForeground() {
        if (foregroundHolds > 0) foregroundHolds--
        updateNotification()
        leaveForegroundIfIdle()
    }

    private fun leaveForegroundIfIdle() {
        if (!hasWork()) {
            maintenance.maybeExpireData()
            if (!hasWork()) leaveForeground()
        }
    }

    /** Estado dos trabalhos mudou: atualiza o aviso e as telas. Também acorda o vigia de memória, se há chat rodando. */
    internal fun sessionsChanged() {
        val wasLanActive = lanActive
        lanActive = isLanRunning
        if (wasLanActive != lanActive) {
            runCatching {
                android.service.quicksettings.TileService.requestListeningState(
                    this,
                    android.content.ComponentName(this, LanTileService::class.java),
                )
            }
        }
        attentionHost.dropStalePermissionNotices()
        updateNotification()
        // Sessão/tarefa começou ou terminou: o WakeLock acompanha o trabalho real.
        applyCpuAwake()
        memoryWatch.ensureRunning()
        updateWorkMarker()
        val count = liveSessions() + chats.size
        val summary = if (count == 0) {
            getString(R.string.widget_jobs_idle)
        } else {
            resources.getQuantityString(R.plurals.service_sessions, count, count)
        }
        runCatching { JobsWidgetProvider.updateSummary(this, summary) }
        sessionListeners.forEach { it() }
    }

    /** Último resumo gravado no marcador de trabalho (evita regravar o mesmo a cada mudança). */
    private var savedWorkMarker: String? = null

    /**
     * Grava o que está aberto para a próxima abertura avisar, caso o Android mate o processo sem
     * `onDestroy`. Quando não sobra trabalho (a LAN pode seguir), apaga: o fim foi limpo.
     */
    private fun updateWorkMarker() {
        val terminals = liveSessions()
        val conversations = chats.size
        val summary = if (terminals == 0 && conversations == 0) null else listOfNotNull(
            if (terminals > 0) resources.getQuantityString(R.plurals.work_marker_terminals, terminals, terminals) else null,
            if (conversations > 0) resources.getQuantityString(R.plurals.work_marker_chats, conversations, conversations) else null,
        ).joinToString(" · ")
        if (summary == savedWorkMarker) return
        savedWorkMarker = summary
        // Sem terminais nem conversas o trabalho acabou do jeito certo (a LAN pode continuar): apaga.
        if (summary == null) WorkMarker.clear(this) else WorkMarker.save(this, summary)
    }

    private fun leaveForeground() {
        foreground = false
        started = false
        stopForeground(true)
        // Trabalho terminou do jeito certo: não há o que avisar na próxima abertura.
        savedWorkMarker = null
        WorkMarker.clear(this)
        wakeLock?.let { if (it.isHeld) it.release() }
        wifiLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock = null
        stopSelf()
    }

    private fun androidSession(): TerminalSession {
        val home = File(filesDir, "home").apply { mkdirs() }
        val env = arrayOf(
            "TERM=xterm-256color", "COLORTERM=truecolor",
            "HOME=${home.absolutePath}", "TMPDIR=${cacheDir.absolutePath}",
            "PATH=/system/bin:/system/xbin", "LANG=en_US.UTF-8",
            "ANDROID_DATA=/data", "ANDROID_ROOT=/system",
        )
        return TerminalSession("/system/bin/sh", home.absolutePath, arrayOf("-sh"), env, TRANSCRIPT_ROWS, proxyClient)
    }

    private fun startLinkWatcher(linux: LinuxEnv) {
        if (linkWatcher != null) return
        val dir = linux.linkInbox.apply { mkdirs() }
        linkWatcher = LinkWatcher(dir) { url -> main.post { openLink(url) } }.also { it.startWatching() }
    }

    /**
     * Com o app na tela, abre direto (no máximo [MAX_DIRECT_LINKS] a cada
     * [DIRECT_LINK_WINDOW_MS], para um agente em loop não abrir navegador sem parar);
     * o resto, e tudo com o app fora da tela, avisa por notificação. Thread principal.
     */
    private fun openLink(url: String) {
        val now = SystemClock.elapsedRealtime()
        while (directLinkOpens.isNotEmpty() && now - directLinkOpens.first() >= DIRECT_LINK_WINDOW_MS) {
            directLinkOpens.removeFirst()
        }
        if (directLinkOpens.size < MAX_DIRECT_LINKS && screenLinkOpener?.invoke(url) == true) {
            directLinkOpens.addLast(now)
            return
        }
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pending = PendingIntent.getActivity(
            this, url.hashCode(), view, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(this, CHANNEL_LINKS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.link_notification_title))
            .setContentText(url)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        notifications().notify(url, NOTIFICATION_LINK, notification)
    }

    /** Tira os mapas por sessão de uma sessão que saiu. */
    private fun forgetSession(handle: String) {
        sessionAgent.remove(handle)
        sessionStartedAt.remove(handle)
        lastOutputAt.remove(handle)
        sessionConversation.remove(handle)
        sessionFolder.remove(handle)
    }

    /**
     * Encerra todas as sessões de terminal, limpa os mapas por sessão e solta os
     * chats (e seus avisos). Devolve os chats soltos para quem chama parar: cada
     * saída espera de um jeito diferente. Não cancela tarefas nem avisa as telas;
     * isso fica com quem chama, na ordem que cada um precisa.
     */
    private fun finishTerminal(session: TerminalSession) {
        if (session.isRunning) {
            finishingTerminals += session.mHandle
            ProcessEnd.inside(session.pid)
        }
        session.finishIfRunning()
    }

    private fun tearDownSessions(): List<AgentChat> {
        sessions.forEach(::finishTerminal)
        sessions.clear()
        sessionAgent.clear()
        sessionStartedAt.clear()
        lastOutputAt.clear()
        sessionConversation.clear()
        sessionFolder.clear()
        chats.values.forEach { slot -> slot.onChange?.let { slot.chat.removeChangeListener(it) } }
        val gone = chats.values.map { it.chat }
        gone.forEach { it.onAttention = null }
        chats.keys.forEach { attentionHost.cancelChatNotice(it) }
        chats.clear()
        return gone
    }

    private fun exit() {
        maintenance.cancelRetention()
        val oldCallServer = agentCallHost.detach(permanent = true)
        if (oldCallServer != null) thread(name = "jangada-call-stop") { oldCallServer.stop(stopAllAgents = false); oldCallServer.awaitStopped(5_000) }
        HeadlessAgent.stopAll()
        lanHost.stopForShutdown()
        tearDownSessions().forEach { it.stop() }
        cancelRunningTasks()
        sessionListeners.forEach { it() }
        onExit?.invoke()
        leaveForeground()
    }

    /**
     * Encerra tudo (sessões, chats, instalações em andamento) antes de reinstalar
     * ou restaurar o Linux. [then] roda na thread principal, depois que todos os
     * chats saíram e as instalações terminaram (no máximo 5 s para cada espera).
     * A espera fica numa thread própria: a saída dos chats é contada na principal.
     * Com [keepLanServer] o servidor LAN continua no ar (restauração feita pelo
     * navegador) e o serviço segue em primeiro plano para o trabalho terminar.
     */
    fun closeEverything(keepLanServer: Boolean = false, then: (Long) -> Unit) {
        maintenance.cancelRetention()
        val (resetToken, activeCall) = agentCallHost.invalidateForReset()
        HeadlessAgent.stopAll()
        if (!keepLanServer) {
            lanHost.stopForShutdown()
        }
        val gone = tearDownSessions()
        // Sem terminais nem conversas o marcador não pode ficar apontando trabalho que já acabou.
        updateWorkMarker()
        // O vigia de links fica numa pasta do Linux que vai sumir: para e solta. startLinkWatcher o
        // recria na próxima sessão ou chat, que só existem depois que o Linux volta.
        linkWatcher?.stopWatching()
        linkWatcher = null
        cancelRunningTasks()
        sessionListeners.forEach { it() }
        // Espera a saída de todos os chats soltos (sem nenhum, o latch já está liberado).
        val chatsGone = java.util.concurrent.CountDownLatch(gone.size)
        gone.forEach { it.stop { chatsGone.countDown() } }
        val workers = tasks.values.mapNotNull { it.worker } + clones.values.mapNotNull { it.worker }
        thread(name = "jangada-close") {
            agentCallHost.awaitStart()
            activeCall?.stop(stopAllAgents = false)
            runCatching { chatsGone.await(5, java.util.concurrent.TimeUnit.SECONDS) }
            runCatching { activeCall?.awaitStopped(5_000) }
            workers.forEach { runCatching { it.join(5_000) } }
            // Apagar o Linux enquanto a limpeza apaga parte dele faria as duas falharem.
            legacyCleanup?.let { runCatching { it.join(60_000) } }
            maintenance.joinCacheCleaner(60_000)
            main.post {
                onExit?.invoke()
                if (keepLanServer) goForeground() else leaveForegroundIfIdle()
                then(resetToken)
            }
        }
    }

    private fun goForeground() {
        createChannels()
        startForeground(NOTIFICATION_SESSIONS, buildNotification())
        foreground = true
        // Sem startService, o serviço morre quando a última tela se desliga dele (só bind).
        if (!started) {
            started = true
            runCatching { startService(Intent(this, TerminalService::class.java)) }
        }
        applyCpuAwake()
    }

    /**
     * Segura o processador acordado só enquanto o ajuste está ligado e há trabalho de verdade
     * (ver [hasAwakeWork]). Chamado ao mudar o estado dos trabalhos, ao entrar no primeiro plano
     * e quando o ajuste muda. Thread principal.
     */
    private fun applyCpuAwake() {
        val wanted = foreground && AppSettings(this).keepCpuAwake && hasAwakeWork()
        val wifiWanted = wanted && (lanHost.isRunning || hasNetworkWork())
        val held = wakeLock
        if (wanted) {
            if (held == null) {
                val power = getSystemService(PowerManager::class.java)
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jangada:sessions").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
            if (wifiWanted && wifiLock == null) {
                // Falha ao criar o bloqueio do Wi-Fi não pode derrubar o serviço.
                runCatching {
                    val wifi = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
                    // O modo de baixa latência só vale com a tela acesa, e aqui importa ela apagada.
                    @Suppress("DEPRECATION")
                    val mode = android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    wifiLock = wifi?.createWifiLock(mode, "jangada:wifi")?.apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                }
            } else if (!wifiWanted && wifiLock != null) {
                wifiLock?.let { if (it.isHeld) it.release() }
                wifiLock = null
            }
            // Sem saída por um tempo, o bloqueio é solto mesmo sem outro evento do serviço.
            scheduleAwakeRecheck()
        } else if (held != null) {
            if (held.isHeld) held.release()
            wakeLock = null
            wifiLock?.let { if (it.isHeld) it.release() }
            wifiLock = null
            awakeRecheck?.let { main.removeCallbacks(it) }
            awakeRecheck = null
        }
    }

    private fun scheduleAwakeRecheck() {
        awakeRecheck?.let { main.removeCallbacks(it) }
        val check = Runnable {
            awakeRecheck = null
            applyCpuAwake()
        }
        awakeRecheck = check
        main.postDelayed(check, TERMINAL_ACTIVE_MS + 1_000L)
    }

    private fun updateNotification() {
        if (foreground) notifications().notify(NOTIFICATION_SESSIONS, buildNotification())
    }

    private fun buildNotification(): Notification = serviceNotifications.buildForeground(
        slot = lastChat?.let { chats[it] } ?: chats.values.lastOrNull(),
        count = liveSessions() + chats.size,
        runningTask = tasks.values.firstOrNull { it.state == AgentTask.State.RUNNING },
        cloning = clones.values.firstOrNull { it.state == CloneTask.State.RUNNING },
        cleaningCaches = cleaningCaches(),
        foregroundHolds = foregroundHolds,
        isLanRunning = isLanRunning,
    )

    private fun createChannels() = serviceNotifications.createChannels()

    internal fun notifyLowMemory(heaviest: Pair<String, Long>?) = attentionHost.notifyLowMemory(heaviest)

    /** Some com o aviso de pouca memória (a memória voltou ao normal). */
    internal fun cancelLowMemory() = attentionHost.cancelLowMemory()

    /**
     * Mostra um aviso no canal de atenção; ao toque, abre [target] e o aviso some. [tag] separa avisos de mesmo [id].
     * [big] é o texto expandido ([Notification.BigTextStyle]); [actions] são os botões do aviso.
     */
    private fun attentionNotification(
        requestCode: Int,
        id: Int,
        title: String,
        text: String,
        target: Intent,
        tag: String? = null,
        big: String? = null,
        actions: List<Notification.Action> = emptyList(),
    ) = serviceNotifications.notifyAttention(requestCode, id, title, text, target, tag, big, actions)

    private fun notifications() = serviceNotifications.manager()

    /**
     * Repassa os eventos das sessões para a tela, quando ela está aberta.
     * Sem tela, só o essencial acontece (as sessões seguem rodando).
     */
    private val proxyClient = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            val now = android.os.SystemClock.elapsedRealtime()
            lastOutputAt[changedSession.mHandle] = now
            // No máximo uma reavaliação por segundo: a saída pode chegar depois de o bloqueio ter
            // sido solto por ociosidade, e um build cospe muitos trechos por segundo.
            if (now - lastAwakeCheckAt >= 1_000L) {
                lastAwakeCheckAt = now
                main.post { applyCpuAwake() }
            }
            screenClient?.onTextChanged(changedSession)
            terminalTextListeners.forEach { it(changedSession.mHandle) }
        }
        override fun onTitleChanged(changedSession: TerminalSession) {
            screenClient?.onTitleChanged(changedSession)
        }
        override fun onSessionFinished(finishedSession: TerminalSession) {
            finishingTerminals.remove(finishedSession.mHandle)
            screenClient?.onSessionFinished(finishedSession)
            // A aba fica, mas o processo acabou: o aviso conta de novo e o serviço pode sair do primeiro plano.
            main.post {
                sessionsChanged()
                leaveForegroundIfIdle()
            }
        }
        override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
            screenClient?.onCopyTextToClipboard(session, text)
        }
        override fun onPasteTextFromClipboard(session: TerminalSession?) {
            screenClient?.onPasteTextFromClipboard(session)
        }
        override fun onBell(session: TerminalSession) {
            screenClient?.onBell(session)
        }
        override fun onColorsChanged(session: TerminalSession) {
            screenClient?.onColorsChanged(session)
        }
        override fun onTerminalCursorStateChange(state: Boolean) {
            screenClient?.onTerminalCursorStateChange(state)
        }
        override fun setTerminalShellPid(session: TerminalSession, pid: Int) {}
        override fun getTerminalCursorStyle(): Int? = TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE
        override fun logError(tag: String?, message: String?) { Log.e(tag, message.orEmpty()) }
        override fun logWarn(tag: String?, message: String?) { Log.w(tag, message.orEmpty()) }
        override fun logInfo(tag: String?, message: String?) { Log.i(tag, message.orEmpty()) }
        override fun logDebug(tag: String?, message: String?) { Log.d(tag, message.orEmpty()) }
        override fun logVerbose(tag: String?, message: String?) { Log.v(tag, message.orEmpty()) }
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
            Log.e(tag, message.orEmpty(), e)
        }
        override fun logStackTrace(tag: String?, e: Exception?) { Log.e(tag, "", e) }
    }

    companion object {
        private const val TAG = "Jangada"

        // Só na thread principal. Consultar o diagnóstico não deve iniciar um serviço parado.
        private var diagnosticChats: java.lang.ref.WeakReference<LinkedHashMap<String, ChatSlot>>? = null
        internal fun diagnosticJobs(): List<ChatSlot> = diagnosticChats?.get()?.values?.toList().orEmpty()

        /** Sem saída por este tempo, o terminal parado não segura mais CPU/rádio (agente entre saídas tem folga). */
        private const val TERMINAL_ACTIVE_MS = 60_000L
        private const val TERMINAL_WRITING_MS = 3_000L
        /** Intervalo mínimo entre as leituras baratas dos limites ao abrir a Home. */
        private const val CHEAP_LIMITS_EVERY_MS = 2 * 60_000L
        const val ACTION_EXIT = "io.github.jonjonesbr.jangada.EXIT"
        /** Instalação do Linux em primeiro plano (startService antes do Setup.start). */
        const val ACTION_SETUP = "io.github.jonjonesbr.jangada.SETUP"
        /** Extra do aviso de clone ou cópia que falhou: a pasta, para a tela abrir o log dela. */
        const val EXTRA_CLONE_FAILED = "clone_failed"
        /** Permitir ou recusar um pedido pelo aviso (extras: chave do trabalho, id do pedido e se permite). */
        /** Alterna o servidor LAN a partir do tile das Configurações rápidas. */
        const val ACTION_RUN_SCHEDULED = "io.github.jonjonesbr.jangada.RUN_SCHEDULED"
        const val ACTION_TOGGLE_LAN = "io.github.jonjonesbr.jangada.TOGGLE_LAN"
        @Volatile
        var lanActive: Boolean = false
            internal set
        internal const val ACTION_ANSWER_PERMISSION = "io.github.jonjonesbr.jangada.ANSWER_PERMISSION"
        internal const val ACTION_RETRY_CHAT = "io.github.jonjonesbr.jangada.RETRY_CHAT"
        internal const val ACTION_DISMISS_NOTICE = "io.github.jonjonesbr.jangada.DISMISS_NOTICE"
        internal const val EXTRA_CHAT_KEY = "io.github.jonjonesbr.jangada.CHAT_KEY"
        internal const val EXTRA_REQUEST = "io.github.jonjonesbr.jangada.REQUEST"
        internal const val EXTRA_ALLOW = "io.github.jonjonesbr.jangada.ALLOW"
        internal const val CHANNEL_SESSIONS = "sessions"
        internal const val CHANNEL_LINKS = "links"
        internal const val CHANNEL_ATTENTION = "attention"
        private const val NOTIFICATION_SESSIONS = 1
        private const val NOTIFICATION_LINK = 2
        /** Aviso de clone terminado (ou falhou): um por pasta, com o nome da pasta como tag. */
        private const val NOTIFICATION_CLONE = 5
        /** Base do código do PendingIntent de cada aviso de clone (soma o hash da pasta). */
        private const val REQUEST_CLONE = 12
        /** Terminais abertos ao mesmo tempo. */
        const val MAX_SESSIONS = 12
        private const val TRANSCRIPT_ROWS = 2000
        /** Limite de links abertos direto na tela: [MAX_DIRECT_LINKS] a cada [DIRECT_LINK_WINDOW_MS]. */
        private const val MAX_DIRECT_LINKS = 3
        private const val DIRECT_LINK_WINDOW_MS = 30_000L
        /** Espera curta antes de regravar o DNS do Debian (agrupa rajadas de onLinkPropertiesChanged). */
        private const val DNS_DEBOUNCE_MS = 1_500L
        const val DEFAULT_TITLE = "Terminal"
        const val CLAUDE = "claude-code"

        /** Chave do trabalho do par (agente, pasta): um chat por par. */
        fun chatKey(agentId: String, folder: String) = "$agentId|$folder"

        /** Token aleatório por sessão de chat para autenticar o chamador em `jangada-call`. */
        internal fun newCallToken(): String {
            val bytes = ByteArray(16)
            java.security.SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(Locale.US, it) }
        }

        private val ANSI = Regex("""\u001B(\[[0-9;?]*[ -/]*[@-~]|\][^\u0007]*\u0007|[()][A-Z0-9])""")
    }
}
