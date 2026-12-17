package io.github.jonjonesbr.jangada

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.Icon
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
import android.text.format.Formatter
import android.util.Log
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.chat.AcpChat
import io.github.jonjonesbr.jangada.chat.AgentChat
import io.github.jonjonesbr.jangada.chat.AgentRoles
import io.github.jonjonesbr.jangada.chat.AgyEconomy
import io.github.jonjonesbr.jangada.chat.ChatAttention
import io.github.jonjonesbr.jangada.chat.ChatDrafts
import io.github.jonjonesbr.jangada.chat.ChatEngine
import io.github.jonjonesbr.jangada.chat.ChatHistory
import io.github.jonjonesbr.jangada.chat.ChatItem
import io.github.jonjonesbr.jangada.chat.ChatNotices
import io.github.jonjonesbr.jangada.chat.CheapLimits
import io.github.jonjonesbr.jangada.chat.ChildAgents
import io.github.jonjonesbr.jangada.chat.Conciseness
import io.github.jonjonesbr.jangada.chat.LimitWindow
import io.github.jonjonesbr.jangada.chat.LocalMessageEdits
import io.github.jonjonesbr.jangada.chat.OpenCodeEconomy
import io.github.jonjonesbr.jangada.chat.formatLimitReset
import io.github.jonjonesbr.jangada.chat.limitKindName
import io.github.jonjonesbr.jangada.chat.PermissionOption
import io.github.jonjonesbr.jangada.chat.PermissionRisk
import io.github.jonjonesbr.jangada.chat.PlanLimits
import io.github.jonjonesbr.jangada.chat.PlanLimitsParser
import io.github.jonjonesbr.jangada.chat.PlanLimitsStore
import io.github.jonjonesbr.jangada.lan.LanAuth
import io.github.jonjonesbr.jangada.lan.LanNetwork
import io.github.jonjonesbr.jangada.lan.LanServer
import io.github.jonjonesbr.jangada.lan.TerminalLanBridge
import android.os.StatFs
import io.github.jonjonesbr.jangada.linux.CACHE_CLEAN_SCRIPT
import io.github.jonjonesbr.jangada.linux.SAFE_CACHE_CLEAN_SCRIPT
import io.github.jonjonesbr.jangada.linux.CACHE_FREED_PREFIX
import io.github.jonjonesbr.jangada.linux.CallServer
import io.github.jonjonesbr.jangada.linux.DataRetention
import io.github.jonjonesbr.jangada.linux.HeadlessAgent
import io.github.jonjonesbr.jangada.linux.LinkWatcher
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Projects
import io.github.jonjonesbr.jangada.linux.Setup
import io.github.jonjonesbr.jangada.linux.Workspace
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
    private val main = Handler(Looper.getMainLooper())
    /** Quanto da resposta de um agente chamado cabe no aviso do chat (o texto completo vai ao chamador). */
    private val cardText = 600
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
    /** Trabalhos (chaves de [chatKey]) cujo aviso atual é de pedido de permissão com botões. Só a thread principal mexe. */
    private val permissionNotices = HashSet<String>()
    /** Memória total do aparelho em bytes; -1 = ainda não lida (ver totalMem). */
    private var totalMemBytes = -1L
    private var lanServer: LanServer? = null
    /** Endereço em que o painel escuta (o IPv4 local); null quando o servidor está parado. */
    private var lanIp: String? = null
    /** O painel estava no ar: se a rede local mudar, ele volta sozinho (ver rebindLanIfAddressChanged). */
    private var lanWanted = false
    /** Endereço já mostrado ao usuário; se o rebind mudar, a tela avisa que há um link novo. */
    private var announcedLanIp: String? = null
    /**
     * O endereço do painel mudou (a tela avisa que o link/QR antigo não vale mais). O navegador não
     * consegue descobrir o IP novo sozinho: mDNS/DNS-SD não existe no JS do navegador, então o
     * caminho é o usuário reabrir o link novo. Só a thread principal.
     */
    var onLanAddressChanged: ((String) -> Unit)? = null
    /** O PIN sobrevive a um rebind (o servidor novo não sorteia outro; as sessões caem com o servidor). */
    private val lanAuth = LanAuth()

    data class LanStatus(
        val running: Boolean,
        val url: String?,
        val pin: String?,
        val port: Int,
        val connectedClients: Int = 0,
        /** Endereços bloqueados agora por errarem o PIN (o painel avisa e não mostra o IP). */
        val blockedClients: Int = 0,
    )

    val isLanRunning: Boolean get() = lanServer?.isRunning == true

    fun lanStatus(): LanStatus {
        val srv = lanServer
        if (srv == null || !srv.isRunning) {
            return LanStatus(running = false, url = null, pin = null, port = 0, connectedClients = 0)
        }
        // O painel escuta num endereço só: o link mostra esse, não o que a varredura achar agora.
        val ip = lanIp ?: LanNetwork.findLocalIpv4(this)
        val url = ip?.let { "http://$it:${srv.port}" }
        return LanStatus(
            running = true,
            url = url,
            pin = srv.auth.currentPin(),
            port = srv.port,
            connectedClients = srv.connectedClients,
            blockedClients = srv.auth.blockedCount(),
        )
    }

    fun startLanServer(): LanStatus {
        val current = lanServer
        if (current != null && current.isRunning) return lanStatus()
        // Escutar no endereço curinga aceitaria dados móveis e túneis VPN; o painel é da rede local.
        val ip = LanNetwork.findLinkIpv4(this) ?: return lanStatus()
        retentionCancellation?.set(true)
        val address = runCatching { InetAddress.getByName(ip) }.getOrNull() ?: return lanStatus()
        val srv = LanServer(
            bridge = TerminalLanBridge(this),
            auth = lanAuth,
            bindAddress = address,
            onClientsChanged = { main.post { sessionsChanged() } },
        )
        try {
            srv.start()
        } catch (e: IOException) {
            Log.w(TAG, "não foi possível iniciar o servidor LAN", e)
            return lanStatus()
        }
        lanServer = srv
        lanIp = ip
        // Só um painel que subiu de verdade volta sozinho quando a rede muda.
        lanWanted = true
        val previousIp = announcedLanIp
        announcedLanIp = ip
        if (LanNetwork.shouldAnnounceAddressChange(previousIp, ip)) {
            val url = lanStatus().url
            if (url != null) main.post { onLanAddressChanged?.invoke(url) }
        }
        goForeground()
        sessionsChanged()
        return lanStatus()
    }

    fun stopLanServer() {
        lanWanted = false
        // O usuário desligou de propósito: o próximo link é um começo, não uma troca de endereço.
        announcedLanIp = null
        val had = lanServer != null
        stopLanServerInternal()
        if (had) leaveForegroundIfIdle()
    }

    /** Para o servidor sem mexer no pedido do usuário (o rebind sobe outro em seguida). */
    private fun stopLanServerInternal() {
        val srv = lanServer ?: return
        lanServer = null
        lanIp = null
        srv.stop()
        sessionsChanged()
    }

    /** A rede mudou: o servidor escutava no IP antigo e sobe de novo no novo (ou para sem rede local). */
    private fun rebindLanIfAddressChanged() {
        if (!lanWanted) return
        val srv = lanServer
        if (srv == null || !srv.isRunning) {
            // A rede caiu antes: com endereço local de novo, o painel volta.
            startLanServer()
            return
        }
        val ip = LanNetwork.findLinkIpv4(this)
        if (ip == lanIp) return
        // Troca de endereço: para e sobe no novo, sem sair do primeiro plano no meio.
        stopLanServerInternal()
        if (ip != null) startLanServer()
        // Sem IP novo (ou bind recusado), não há por que segurar o serviço em primeiro plano.
        if (!isLanRunning) leaveForegroundIfIdle()
    }

    fun regenerateLanPin(): LanStatus {
        val srv = lanServer ?: return lanStatus()
        srv.regeneratePin()
        sessionsChanged()
        return lanStatus()
    }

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
                notifications().cancel(value, NOTIFICATION_CHAT)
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
            if (value) notifications().cancel(NOTIFICATION_TASK)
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
                finishSetup(state)
                thread(name = "jangada-calls") { ensureCallServer() }
            }
            is Setup.State.Failed -> finishSetup(state)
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
    class ChatSlot(val agentId: String, val folder: String, val chat: AgentChat)

    /** Trabalhos de chat abertos, por [chatKey] (um por par agente + pasta). Só a thread principal mexe. */
    val chats = LinkedHashMap<String, ChatSlot>()
    /** Últimos avisos efêmeros guardados (ver [ChatNotices]); o painel da LAN os reexibe. */
    val chatNotices by lazy { ChatNotices(this) }
    /** Ponte para um agente chamar outro (`jangada-call`); sobe quando o Debian está pronto. */
    @Volatile private var callServer: CallServer? = null
    private val callServerLifecycle = CallServerLifecycle()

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
        thread(name = "jangada-limites-home") {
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

    /** Agentes de chat rodando ao mesmo tempo: a escolha dos ajustes, ou o automático pela RAM (ver AgentLimit). */
    fun maxChats(): Int = AgentLimit.effective(AppSettings(this).maxAgents, totalMem())

    /** Memória total do aparelho em bytes (0 se o Android não informar). Lida uma vez e guardada. */
    private fun totalMem(): Long {
        if (totalMemBytes < 0L) {
            totalMemBytes = runCatching {
                val info = ActivityManager.MemoryInfo()
                getSystemService(ActivityManager::class.java).getMemoryInfo(info)
                info.totalMem
            }.getOrDefault(0L)
        }
        return totalMemBytes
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
     * os de outros agentes e pastas seguem rodando. Não recusa nada: quem chama confere [canOpenChat].
     */
    fun openChat(
        agentId: String = CLAUDE,
        folder: String = "",
        continueLast: Boolean = false,
        resume: String? = null,
        restart: Boolean = false,
    ): AgentChat {
        val key = chatKey(agentId, folder)
        val current = chats[key]?.chat
        if (!restart && current != null && (current.running || resume == null && !continueLast)) return current
        retentionCancellation?.set(true)
        // O chat anterior deste par é substituído: ele não pode mais mandar avisos.
        current?.onAttention = null
        current?.onNotice = null
        val linux = LinuxEnv(this)
        // A integração com o Linux é refeita pelo próprio chat, fora da thread principal.
        startLinkWatcher(linux)
        val settings = AppSettings(this)
        thread(name = "jangada-calls") { ensureCallServer() }
        val chat: AgentChat = if (agentId == CLAUDE) {
            // O Claude lê a compactação ao iniciar: trocar o ajuste reabre a conversa (ver ChatActivity).
            ChatEngine(
                linux, settings.askPermissions, settings.chatModel, settings.chatEffort, Workspace.path(folder),
                autoCompact = settings.autoCompactFor(key),
                savedMode = settings.claudeMode,
                onModeChosen = { settings.claudeMode = it },
                savedWindow = { settings.claudeWindow(it) },
                onWindowLearned = { model, size -> settings.setClaudeWindow(model, size) },
                // O Code Mode (experimental) do trabalho; a conversa retomada decide sozinha (ver ChatEngine).
                codeMode = settings.codeModeFor(key),
                // A concisão do trabalho vai na linha de comando; "segue o geral" manda vazio.
                concisionArg = Conciseness.chatArg(settings.conciseness, settings.concisenessOfJob(key)),
                callerKey = key,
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
                economy = { settings.openCodeEconomyFor(key) },
                // Preset de economia do agy deste trabalho, lido quando o agente inicia.
                agyEconomy = { settings.agyEconomyFor(key) },
                callerKey = key,
            )
        }
        // O agente que dormiu (ou foi reiniciado) volta num chat novo: Aprovar tudo e, no Claude, o modo
        // de permissão escolhidos nesta pasta não podem se perder nessa troca.
        if (current?.autoApprove == true || settings.approveAllFor(agentId)) chat.setAutoApprove(true)
        if (chat is ChatEngine) current?.currentMode?.let { chat.setMode(it) }
        // Para o chat anterior deste par (se havia) antes de o novo começar.
        current?.stop()
        chats[key] = ChatSlot(agentId, folder, chat)
        // Só avisa enquanto for o chat deste par (um substituído ou fechado fica calado).
        chat.onAttention = { attention -> if (chats[key]?.chat === chat) onChatAttention(agentId, folder, attention) }
        // Aviso efêmero: guarda para o painel da LAN mesmo que o chat saia da memória depois.
        chat.onNotice = { info -> chatNotices.record(key, agentId, folder, info.text, info.isError) }
        // O turno começa e termina sem passar por aqui: o WakeLock é reavaliado a cada mudança.
        chat.addChangeListener { main.post { if (chats[key]?.chat === chat) applyCpuAwake() } }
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
        thread(name = "jangada-conversa") {
            val files = dir.listFiles()?.map { it.name to it.lastModified() }.orEmpty()
            val result = ChatHistory.pickSessionConversation(files, started, saved)
            main.post { onResult(result) }
        }
    }

    /** Sobe a ponte do `jangada-call` se o Debian está pronto e ela ainda não está no ar. */
    private fun ensureCallServer() {
        if (callServer?.isRunning == true) return
        val token = callServerLifecycle.begin() ?: return
        var server: CallServer? = null
        var published = false
        try {
            // Another starter may have published after the optimistic check above and before begin().
            if (callServer?.isRunning == true) return
            val linux = LinuxEnv(this)
            if (!linux.isReady) return
            server = CallServer { call -> handleAgentCall(call) }
            if (!server.start(linux) { callServerLifecycle.isCurrent(token) }) Log.w(TAG, "ponte de chamadas não subiu")
            else published = callServerLifecycle.publish(token) { callServer = server }
        } finally {
            try {
                if (!published) server?.let {
                    runCatching { it.stop(stopAllAgents = false) }
                    runCatching { it.awaitStopped(5_000) }
                }
            } finally {
                callServerLifecycle.finishStart()
            }
        }
    }

    /** Invalida startups pendentes antes de retirar a ponte publicada. */
    private fun detachCallServer(permanent: Boolean = false): CallServer? {
        callServerLifecycle.invalidate(permanent)
        return callServer.also { callServer = null }
    }

    /** Chamado pelo fluxo de restauração depois que a extração do Linux terminou. */
    fun resumeCallServerAfterReset(resetToken: Long) {
        if (callServerLifecycle.resume(resetToken)) {
            thread(name = "jangada-calls") { ensureCallServer() }
        }
    }

    /**
     * Atende um `jangada-call`: valida agente, papel, pasta e permissão de escrita, roda o agente
     * num turno só e devolve o texto. Papel que escreve depende do Aprovar tudo do chat chamador.
     */
    private fun handleAgentCall(call: CallServer.Call): CallServer.Reply {
        val settings = AppSettings(this)
        if (!settings.agentCalls) return CallServer.Reply(403, "chamadas entre agentes estão desligadas nos Ajustes")
        if (call.agent !in HeadlessAgent.AGENTS) return CallServer.Reply(400, "agente sem chamada: ${call.agent}")
        // O papel fixo dos Ajustes vence o que o chamador pediu; sem ele, vale o pedido.
        val fixed = settings.callRole(call.agent)
        val role = AgentRoles.resolve(fixed, call.role)
            ?: return CallServer.Reply(
                400,
                if (call.role.isEmpty()) "informe --role (ou fixe um papel nos Ajustes)" else "papel desconhecido: ${call.role}",
            )
        val linux = LinuxEnv(this)
        if (!linux.isReady) return CallServer.Reply(503, "o Linux ainda não está pronto")
        val cwd = call.cwd.ifBlank { Workspace.ROOT }
        val inside = cwd == Workspace.ROOT || cwd.startsWith(Workspace.ROOT + "/")
        // Por componente e sem link em nenhum trecho: um link no meio escaparia de ~/projetos.
        if (!inside || !Workspace.hostDirNoLinks(linux.rootfs, cwd)) {
            return CallServer.Reply(400, "pasta inválida: $cwd")
        }
        // A lista de chats é da thread principal: lê o chamador lá e espera a resposta.
        var found: AgentChat? = null
        val ready = CountDownLatch(1)
        main.post {
            found = chats[call.chat]?.chat
            ready.countDown()
        }
        ready.await(5, TimeUnit.SECONDS)
        val caller = found
        if (role.scope == AgentRoles.Scope.WRITE && caller?.autoApprove != true) {
            return CallServer.Reply(403, "para escrever, chame pelo chat com o Aprovar tudo ligado")
        }
        val who = "${call.agent} (${role.id})"
        fun tell(text: String, isError: Boolean) {
            if (caller == null) return
            main.post { if (chats[call.chat]?.chat === caller) caller.addInfo(text, isError) }
        }
        tell(getString(R.string.call_started, who), false)
        // Economia do agy no turno chamado: o ajuste do trabalho chamador ou, vindo do terminal, o geral.
        val agyEconomy = if (call.chat.isEmpty()) settings.agyEconomy == AgyEconomy.ON
        else settings.agyEconomyFor(call.chat)
        val openCodeModel = if (call.agent == AcpChat.OPENCODE_ID) {
            OpenCodeEconomy.callModel(
                OpenCodeEconomy.isGoExhausted(PlanLimitsStore(this).load(AcpChat.OPENCODE_ID)),
                settings.acpDefault(AcpChat.OPENCODE_ID, "model")?.first,
            )
        } else {
            null
        }
        val result = HeadlessAgent.run(
            linux, call.agent, role, cwd, call.prompt,
            onStart = { call.registerProcess(it) },
            agyEconomy = agyEconomy,
            openCodeModel = openCodeModel,
        )
        val text = if (result.text.length > cardText) result.text.take(cardText) + "…" else result.text
        tell(if (result.ok) getString(R.string.call_done, who, text) else getString(R.string.call_failed, who, text), !result.ok)
        return if (result.ok) CallServer.Reply(200, result.text) else CallServer.Reply(500, result.text)
    }

    /** Fecha o trabalho do par ([agentId], [folder]); [then] roda depois que o agente terminou de sair. */
    fun closeChat(agentId: String, folder: String, then: (() -> Unit)? = null) {
        val key = chatKey(agentId, folder)
        val current = chats.remove(key)?.chat
        current?.onAttention = null
        current?.onNotice = null
        notifications().cancel(key, NOTIFICATION_CHAT)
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
        retentionCancellation?.set(true)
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
        legacyCleanup = thread(name = "jangada-legacy") {
            runCatching {
                val linux = LinuxEnv(this)
                if (linux.isReady) linux.cleanupLegacy()
            }
        }
        // Serviço recriado com o processo vivo: a limpeza que a instância anterior começou continua.
        // Esta instância entra em primeiro plano e só tira a fila quando ela acabar.
        val leftover = cacheCleaner
        if (cleaningCaches() && leftover != null) {
            goForeground()
            thread(name = "jangada-limpeza-espera") {
                runCatching { leftover.join() }
                main.post {
                    runNextQueued()
                    // O aviso deixa de dizer que limpa (se o serviço continua em primeiro plano).
                    updateNotification()
                    leaveForegroundIfIdle()
                }
            }
        }
        watchNetworkDns()
        // Um aparelho da rede errando o PIN: bloqueia só ele e avisa o dono no canal de atenção.
        lanAuth.onLocked = { address, retryAfterSec ->
            main.post { notifyLanLockout(address, retryAfterSec) }
        }
        scheduleAutoClean()
        main.postDelayed(retentionCheck, AUTO_CLEAN_DELAY_MS)
        thread(name = "jangada-calls") { ensureCallServer() }
        // Trocar o ajuste nas configurações acorda ou solta o processador na hora.
        cpuAwakeListener = AppSettings(this).watchCpuAwake { main.post { applyCpuAwake() } }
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
            answerPermission(intent)
            leaveForegroundIfIdle()
            return START_NOT_STICKY
        }
        if (intent != null && intent.action == ACTION_RETRY_CHAT) {
            retryChatFromNotice(intent)
            leaveForegroundIfIdle()
            return START_NOT_STICKY
        }
        if (intent != null && intent.action == ACTION_DISMISS_NOTICE) {
            intent.getStringExtra(EXTRA_CHAT_KEY)?.let { permissionNotices -= it }
            leaveForegroundIfIdle()
            return START_NOT_STICKY
        }
        if (intent != null && intent.action == ACTION_TOGGLE_LAN) {
            if (isLanRunning) stopLanServer() else startLanServer()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_SETUP) {
            retentionCancellation?.set(true)
            // Instalação do Linux em primeiro plano: a notificação mostra o progresso.
            started = true
            // Primeiro o primeiro plano: addListener já entrega o estado atual, e o fim pode sair dele.
            goForeground()
            Setup.addListener(setupListener)
            return START_NOT_STICKY
        }
        // Iniciado pelas telas: só vai ao primeiro plano se houver trabalho.
        started = true
        scheduleAutoClean()
        if (hasWork()) goForeground()
        return START_NOT_STICKY
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        memoryWatch.onTrimMemory(level)
    }

    override fun onDestroy() {
        if (diagnosticChats?.get() === chats) diagnosticChats = null
        val oldCallServer = detachCallServer(permanent = true)
        if (oldCallServer != null) thread(name = "jangada-call-stop") { oldCallServer.stop(stopAllAgents = false); oldCallServer.awaitStopped(5_000) }
        HeadlessAgent.stopAll()
        lanServer?.stop()
        lanServer = null
        lanIp = null
        lanWanted = false
        announcedLanIp = null
        savedWorkMarker = null
        WorkMarker.clear(this)
        memoryWatch.stop()
        retentionCancellation?.set(true)
        main.removeCallbacks(autoCleanCheck)
        main.removeCallbacks(retentionCheck)
        main.removeCallbacks(applyDns)
        pendingDns = null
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
        super.onDestroy()
    }

    /** Últimos servidores DNS vindos da rede, aguardando o debounce antes de regravar o resolv.conf. */
    private var pendingDns: List<java.net.InetAddress>? = null
    private val applyDns = Runnable {
        val servers = pendingDns ?: return@Runnable
        pendingDns = null
        thread(name = "jangada-dns") {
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
                    rebindLanIfAddressChanged()
                }
            }

            override fun onLost(network: Network) {
                // Sem rede padrão, o endereço do painel deixa de existir: para (e volta se o serviço seguir de pé).
                LanNetwork.invalidate()
                main.post { rebindLanIfAddressChanged() }
            }
        }
        runCatching { manager.registerDefaultNetworkCallback(callback) }
            .onSuccess { networkCallback = callback }
    }

    /**
     * Cria uma sessão: Debian quando instalado, shell do Android como reserva.
     * Com [script], roda o script primeiro (ex.: abrir um agente) e depois
     * deixa um shell aberto na mesma sessão.
     */
    fun createSession(
        title: String = DEFAULT_TITLE,
        script: String? = null,
        folder: String = "",
        secrets: Boolean = true,
    ): TerminalSession {
        retentionCancellation?.set(true)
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
                script != null -> linux.sessionScriptCommand(waits + LinuxEnv.PROFILE_RELOAD + script, secrets = secrets)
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
        while (sessions.size >= MAX_SESSIONS) {
            val victim = sessions.firstOrNull { !it.isRunning } ?: sessions.firstOrNull() ?: break
            sessions.remove(victim)
            forgetSession(victim.mHandle)
            victim.finishIfRunning()
        }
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
    fun replaceSession(old: TerminalSession): TerminalSession {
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
                    if (!homeScreenVisible && report != null) notifyTaskDone(report)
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
    fun cleaningCaches(): Boolean = cacheCleanerRunning

    /**
     * Limpeza segura do Linux ([CACHE_CLEAN_SCRIPT]) numa thread: caches de download, temporários de
     * navegador, versões antigas do Claude Code e do Codex, itens parados de /tmp (pastas de agente e .so do Bun). Não começa (devolve false) com outra limpeza ou uma
     * tarefa de agente rodando ou na fila. [done] roda na thread principal e recebe quantos kB o script
     * disse ter liberado (linha JANGADA_FREED_KB; 0 se não veio).
     * Entra em primeiro plano como as tarefas de agente, para o Android não matar a limpeza ao sair da tela.
     * Só na thread principal.
     */
    fun cleanCaches(done: (freedKb: Long) -> Unit): Boolean =
        cleanCachesScript(CACHE_CLEAN_SCRIPT, done)

    /** Limpeza reduzida, segura mesmo com chat ou terminal aberto (não mexe em caches de download). */
    private fun cleanSafeCaches(done: (freedKb: Long) -> Unit): Boolean =
        cleanCachesScript(SAFE_CACHE_CLEAN_SCRIPT, done)

    private fun cleanCachesScript(script: String, done: (freedKb: Long) -> Unit): Boolean = runCleanup(
        work = { linux ->
            var freedKb = 0L
            // Refaz o PATH sem mexer no ~/.claude.json de um chat que pode estar aberto.
            linux.refreshIntegration(trustClaude = false)
            linux.runBash(script) { line ->
                if (line.startsWith(CACHE_FREED_PREFIX)) {
                    freedKb = line.removePrefix(CACHE_FREED_PREFIX).trim().toLongOrNull() ?: 0L
                }
            }
            freedKb
        },
        done = done,
    )

    /** As duas limpezas compartilham a fila, a notificação e a espera antes de restaurar o Linux. */
    private fun runCleanup(work: (LinuxEnv) -> Long, done: (Long) -> Unit): Boolean {
        if (cleaningCaches() || agentTaskBusy()) return false
        cacheCleanerRunning = true
        // Pedido em segundo plano (limpeza automática), o Android pode recusar o primeiro plano: sem a marca presa.
        try {
            goForeground()
        } catch (e: RuntimeException) {
            cacheCleanerRunning = false
            return false
        }
        val worker = thread(start = false, name = "jangada-limpeza") {
            val freed = runCatching { work(LinuxEnv(this)) }.getOrElse {
                Log.w(TAG, "limpeza", it)
                0L
            }
            // A marca cai antes do post: a fila da thread principal já pode andar.
            cacheCleanerRunning = false
            main.post {
                // Tarefas de agente pedidas durante a limpeza esperaram na fila (ver runAgentTask).
                runNextQueued()
                done(freed)
                updateNotification()
                leaveForegroundIfIdle()
            }
        }
        cacheCleaner = worker
        worker.start()
        return true
    }

    /** Checagem da limpeza automática (ver [maybeAutoClean]). Só a thread principal mexe. */
    private val autoCleanCheck = Runnable { maybeAutoClean() }

    /** Agenda a checagem da limpeza automática daqui a pouco (sem competir com a abertura do app). */
    private fun scheduleAutoClean() {
        main.removeCallbacks(autoCleanCheck)
        main.postDelayed(autoCleanCheck, AUTO_CLEAN_DELAY_MS)
    }

    /**
     * Limpeza automática: no máximo uma vez a cada [AUTO_CLEAN_INTERVAL_MS] (ou [LOW_SPACE_CLEAN_INTERVAL_MS]
     * com pouco espaço livre), com o Linux instalado e sem instalação/limpeza/tarefa de agente em curso.
     * Sem terminal nem chat rodando, roda a limpeza completa ([cleanCaches]); com algo aberto, roda só
     * o subconjunto seguro ([cleanSafeCaches]) para não atrapalhar downloads/builds em andamento.
     * Só na thread principal.
     */
    private fun maybeAutoClean() {
        val settings = AppSettings(this)
        if (!settings.autoClean) return
        val linux = LinuxEnv(this)
        if (!runCatching { linux.isReady }.getOrDefault(false)) return
        if (Setup.state is Setup.State.Running || cleaningCaches() || agentTaskBusy()) return
        val lowSpace = runCatching {
            HomeJobsState.isLowSpace(StatFs(linux.rootfs.path).availableBytes)
        }.getOrDefault(false)
        val interval = if (lowSpace) LOW_SPACE_CLEAN_INTERVAL_MS else AUTO_CLEAN_INTERVAL_MS
        val now = System.currentTimeMillis()
        val last = settings.lastAutoCleanAt
        // Relógio que voltou (last no futuro) também conta como vencido, em vez de travar a limpeza.
        if (last in 1..now && now - last < interval) return
        // Grava antes de começar: se a limpeza falhar, não tenta de novo em loop.
        settings.lastAutoCleanAt = now
        val idle = liveSessions() == 0 && chats.values.none { it.chat.running } && foregroundHolds == 0
        if (idle) cleanCaches { } else cleanSafeCaches { }
    }

    // A preferência pode mudar com o serviço já aberto. Tenta novamente quando um trabalho fecha.
    private val retentionCheck = object : Runnable {
        override fun run() {
            maybeExpireData()
            main.postDelayed(this, AUTO_CLEAN_DELAY_MS)
        }
    }
    private var retentionCancellation: AtomicBoolean? = null
    private var lastRetentionAttemptAt = 0L
    private var closingChatCount = 0
    private val finishingTerminals = mutableSetOf<String>()

    // O servidor LAN mantém o serviço em primeiro plano e precisa ficar ativo para responder à exclusão web.
    private fun canCleanStoredData(allowLan: Boolean = false) =
        (allowLan || !isLanRunning) && !hasLocalWork() && busyFolders.isEmpty() &&
            retentionCancellation == null && closingChatCount == 0 && finishingTerminals.isEmpty() &&
            callServer?.hasActiveCall != true

    /** Remove só os anexos selecionados e preserva os que estiverem em rascunhos. */
    internal fun deleteAttachments(
        files: List<DataRetention.AttachmentFile>,
        fromLan: Boolean = false,
        done: (Long) -> Unit,
    ): Boolean {
        if (!canCleanStoredData(allowLan = fromLan)) return false
        val cancelled = AtomicBoolean(false)
        val started = runCleanup(
            work = { linux ->
                val protected = ChatDrafts(this).pendingAttachmentPaths()
                DataRetention.deleteAttachments(linux.rootfs, files, protected) {
                    cancelled.get() || callServer?.hasActiveCall == true
                }
            },
            done = { deleted ->
                retentionCancellation = null
                done(deleted)
            },
        )
        if (started) retentionCancellation = cancelled
        return started
    }

    /** Pede para aplicar a validade agora (ex.: logo após o usuário encurtar o prazo nas configurações). */
    fun triggerDataExpiration() {
        lastRetentionAttemptAt = 0L
        maybeExpireData()
    }

    /** Validade de dados, independente da limpeza de caches. Nunca começa com um trabalho aberto. */
    private fun maybeExpireData() {
        val settings = AppSettings(this)
        val attachmentDays = settings.attachmentRetentionDays
        val claudeDays = settings.claudeRetentionDays
        if (attachmentDays == 0 && claudeDays == 0) return
        val now = System.currentTimeMillis()
        val last = settings.lastAutoRetentionAt
        if (last in 1..now && now - last < AUTO_CLEAN_INTERVAL_MS) return
        if (lastRetentionAttemptAt in 1..now && now - lastRetentionAttemptAt < RETENTION_RETRY_COOLDOWN_MS) return
        if (!canCleanStoredData()) return
        if (!runCatching { LinuxEnv(this).isReady }.getOrDefault(false)) return

        lastRetentionAttemptAt = now
        val cancelled = AtomicBoolean(false)
        val canExpire = {
            !cancelled.get() && callServer?.hasActiveCall != true &&
                attachmentDays == settings.attachmentRetentionDays &&
                claudeDays == settings.claudeRetentionDays
        }
        val started = runCleanup(
            work = { linux ->
                val protected = if (attachmentDays > 0) ChatDrafts(this).pendingAttachmentPaths() else emptySet()
                val edits = LocalMessageEdits(this)
                DataRetention.clean(
                    linux.rootfs, now, attachmentDays, claudeDays, protected,
                    onClaudeDeleted = { edits.removeConversations(CLAUDE, listOf(it)) },
                ) { !canExpire() }
                0L
            },
            done = {
                retentionCancellation = null
                if (canExpire()) settings.lastAutoRetentionAt = now
            },
        )
        if (started) retentionCancellation = cancelled
    }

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
        retentionCancellation?.set(true)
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
            current()?.takeIf { it.isAlive }?.destroyForcibly()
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

    private fun hasWork() = isLanRunning || hasLocalWork()

    private fun hasLocalWork() =
        liveSessions() > 0 || chats.isNotEmpty() || hasRunningTasks() || taskQueue.isNotEmpty() ||
            cleaningCaches() || Setup.state is Setup.State.Running || foregroundHolds > 0

    /**
     * Há trabalho de verdade para segurar o processador e o Wi-Fi: turno de agente, tarefa em
     * segundo plano, sessão viva, limpeza ou LAN. Um chat só aberto (ou dormindo), esperando o
     * usuário, não conta.
     */
    private fun hasAwakeWork() =
        (lanServer?.connectedClients ?: 0) > 0 || activeSessions() > 0 ||
            chats.values.any { it.chat.needsCpu } ||
            hasRunningTasks() || taskQueue.isNotEmpty() || cleaningCaches() ||
            Setup.state is Setup.State.Running || foregroundHolds > 0

    /** Tarefas das telas que pediram o primeiro plano (backup, restauração). Só a thread principal mexe. */
    private var foregroundHolds = 0

    /**
     * Segura o serviço em primeiro plano enquanto uma tela faz algo longo fora dele (exportar ou restaurar
     * backup): sem isso, ao sair do app, o Android pode matar o processo no meio do tar. Cada chamada que
     * devolve true pede um [releaseForeground]. Só na thread principal.
     */
    fun holdForeground(): Boolean {
        retentionCancellation?.set(true)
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
            maybeExpireData()
            if (!hasWork()) leaveForeground()
        }
    }

    /** Estado dos trabalhos mudou: atualiza o aviso e as telas. Também acorda o vigia de memória, se há chat rodando. */
    internal fun sessionsChanged() {
        lanActive = isLanRunning
        dropStalePermissionNotices()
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
        if (session.isRunning) finishingTerminals += session.mHandle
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
        val gone = chats.values.map { it.chat }
        gone.forEach { it.onAttention = null }
        chats.keys.forEach { notifications().cancel(it, NOTIFICATION_CHAT) }
        chats.clear()
        return gone
    }

    private fun exit() {
        retentionCancellation?.set(true)
        val oldCallServer = detachCallServer(permanent = true)
        if (oldCallServer != null) thread(name = "jangada-call-stop") { oldCallServer.stop(stopAllAgents = false); oldCallServer.awaitStopped(5_000) }
        HeadlessAgent.stopAll()
        lanServer?.stop()
        lanServer = null
        lanIp = null
        lanWanted = false
        announcedLanIp = null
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
        retentionCancellation?.set(true)
        val resetToken = callServerLifecycle.invalidate()
        val activeCall = callServer.also { callServer = null }
        HeadlessAgent.stopAll()
        if (!keepLanServer) {
            lanServer?.stop()
            lanServer = null
            lanIp = null
            lanWanted = false
            announcedLanIp = null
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
            callServerLifecycle.awaitStart()
            activeCall?.stop(stopAllAgents = false)
            runCatching { chatsGone.await(5, java.util.concurrent.TimeUnit.SECONDS) }
            runCatching { activeCall?.awaitStopped(5_000) }
            workers.forEach { runCatching { it.join(5_000) } }
            // Apagar o Linux enquanto a limpeza apaga parte dele faria as duas falharem.
            legacyCleanup?.let { runCatching { it.join(60_000) } }
            cacheCleaner?.let { runCatching { it.join(60_000) } }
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
        val wifiWanted = wanted && (lanServer?.isRunning == true || chats.values.any { it.chat.needsCpu })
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
                    @Suppress("DEPRECATION")
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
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

    private fun buildNotification(): Notification {
        // O toque volta para a tela em que o usuário estava (ver ReturnActivity): o último chat, senão o mais recente.
        val slot = lastChat?.let { chats[it] } ?: chats.values.lastOrNull()
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, ReturnActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (slot != null) {
                    putExtra(ChatActivity.EXTRA_AGENT_ID, slot.agentId)
                    putExtra(ChatActivity.EXTRA_FOLDER, slot.folder)
                }
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // A ação só abre a tela inicial com o pedido de fechar tudo: quem encerra é a confirmação
        // dela (um toque errado no aviso não pode matar agentes e instalações).
        val exit = PendingIntent.getActivity(
            this, 1,
            Intent(this, HomeActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(HomeActivity.EXTRA_CLOSE_ALL, true)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val count = liveSessions() + chats.size
        val running = tasks.values.firstOrNull { it.state == AgentTask.State.RUNNING }
        val cloning = clones.values.firstOrNull { it.state == CloneTask.State.RUNNING }
        val setup = Setup.state as? Setup.State.Running
        val text = when {
            setup != null -> {
                val progress = setup.progress
                if (progress != null) getString(R.string.service_setup_progress, (progress * 100).toInt())
                else getString(R.string.service_setup)
            }
            cloning != null -> getString(if (cloning.source != null) R.string.projects_copy_running else R.string.clone_running, cloning.folder)
            running != null -> getString(
                when {
                    running.uninstalling -> R.string.task_uninstalling
                    running.updating -> R.string.task_updating
                    else -> R.string.task_installing
                },
                running.recipe.name,
            )
            cleaningCaches() -> getString(R.string.storage_cleaning)
            foregroundHolds > 0 && count == 0 -> getString(R.string.service_backup)
            isLanRunning && count == 0 -> getString(R.string.service_lan_active)
            isLanRunning -> getString(
                R.string.service_sessions_with_lan,
                resources.getQuantityString(R.plurals.service_sessions, count, count),
            )
            else -> resources.getQuantityString(R.plurals.service_sessions, count, count)
        }
        val builder = Notification.Builder(this, CHANNEL_SESSIONS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.service_title))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_notification),
                    getString(R.string.service_exit),
                    exit,
                ).build(),
            )
        when {
            setup != null -> {
                val p = setup.progress
                if (p != null) builder.setProgress(100, (p * 100).toInt().coerceIn(0, 100), false)
                else builder.setProgress(0, 0, true)
            }
            running != null || cloning != null || cleaningCaches() || foregroundHolds > 0 -> {
                builder.setProgress(0, 0, true)
            }
        }
        return builder.build()
    }

    private fun createChannels() {
        val manager = notifications()
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SESSIONS, getString(R.string.channel_sessions), NotificationManager.IMPORTANCE_LOW,
            ).apply { setShowBadge(false) },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_LINKS, getString(R.string.channel_links), NotificationManager.IMPORTANCE_HIGH,
            ),
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ATTENTION, getString(R.string.channel_attention), NotificationManager.IMPORTANCE_HIGH,
            ),
        )
    }

    /**
     * Aviso de um trabalho de chat (agente + pasta): o agente precisa de você ou terminou.
     * Com a tela desse trabalho aberta, não avisa. Cada trabalho tem a sua notificação.
     */
    private fun onChatAttention(agentId: String, folder: String, attention: ChatAttention) {
        val key = chatKey(agentId, folder)
        if (visibleChat == key) return
        val name = chatName(agentId, folder)
        val (title, text) = when (attention) {
            ChatAttention.PERMISSION -> R.string.notify_permission_title to R.string.notify_permission_text
            ChatAttention.LOGIN -> R.string.notify_login_title to R.string.notify_login_text
            ChatAttention.FINISHED -> R.string.notify_finished_title to R.string.notify_finished_text
            ChatAttention.FAILED -> R.string.notify_failed_title to R.string.notify_failed_text
            ChatAttention.LIMIT -> R.string.notify_limit_title to R.string.notify_limit_text
        }
        val open = Intent(this, ChatActivity::class.java)
            .putExtra(ChatActivity.EXTRA_AGENT_ID, agentId)
            .putExtra(ChatActivity.EXTRA_FOLDER, folder)
            // Com uma tela de chat no topo, ela recebe o pedido (onNewIntent) em vez de empilhar outra.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // Request code próprio do trabalho: com o mesmo, o PendingIntent de um aviso trocaria os extras do outro.
        val requestCode = key.hashCode()
        if (attention == ChatAttention.LIMIT) {
            // Aviso próprio, um por agente (o limite é da conta): não apaga o pedido de permissão do trabalho
            // nem some quando o aviso de fim de resposta chega logo depois.
            val limit = chats[key]?.chat?.limitCrossed ?: return
            attentionNotification(
                requestCode, NOTIFICATION_LIMIT, getString(title), limitText(chatName(agentId, ""), limit), open,
                tag = agentId,
            )
            return
        }
        val slot = chats[key]
        val pending = if (attention == ChatAttention.PERMISSION) slot?.let { pendingPermission(it.chat) } else null
        if (pending != null) {
            // Pedido de permissão: mostra o que o agente quer e deixa responder daqui.
            val asked = if (pending.summary.isEmpty()) {
                pending.title
            } else {
                getString(R.string.notify_permission_wants, pending.title, pending.summary)
            }
            // Pedido de um subagente: o nome dele entra no texto (o resto do formato fica igual).
            val wants = pending.childSessionId?.let { childId ->
                val label = ChildAgents.label(childId, slot?.chat?.items?.toList().orEmpty(), pending.childTitle)
                getString(R.string.notify_permission_child, label.ifEmpty { getString(R.string.chat_child_title) }, asked)
            } ?: asked
            val full = if (pending.detail.isEmpty()) wants else wants + "\n" + pending.detail
            attentionNotification(
                requestCode, NOTIFICATION_CHAT, getString(title, name), clip(wants, NOTIFY_TEXT_MAX), open,
                tag = key, big = clip(full, NOTIFY_BIG_MAX),
                actions = permissionActions(key, pending, slot?.chat?.cwd),
            )
            permissionNotices += key
        } else {
            val actions = when (attention) {
                ChatAttention.FINISHED -> listOf(viewChangesAction(folder, key.hashCode() * 31 + 3))
                ChatAttention.FAILED -> listOf(retryChatAction(key, key.hashCode() * 31 + 4))
                else -> emptyList()
            }
            attentionNotification(
                requestCode, NOTIFICATION_CHAT, getString(title, name), getString(text), open,
                tag = key, actions = actions,
            )
            permissionNotices -= key
        }
        // A lista da tela inicial mostra o estado de cada trabalho: redesenha.
        sessionsChanged()
    }

    /** Texto do aviso de limite: o agente, a janela, o percentual e, se houver, quando renova. */
    private fun limitText(name: String, limit: LimitWindow): String {
        val what = limitKindName(this, limit)
        val reset = limit.resetsAtMs ?: return getString(R.string.notify_limit_text_noreset, name, what, limit.usedPercent)
        return getString(R.string.notify_limit_text, name, what, limit.usedPercent, formatLimitReset(this, reset))
    }

    /** Nome de um trabalho nos avisos: o agente e, se não for a raiz, a pasta. */
    private fun chatName(agentId: String, folder: String): String {
        val agent = AgentCatalog.load(this).firstOrNull { it.id == agentId }?.name ?: "Claude Code"
        return if (folder.isEmpty()) agent else "$agent · $folder"
    }

    /**
     * Aviso de pouca memória com agente rodando (ver [MemoryWatch]). [heaviest] é o trabalho que mais usa
     * (chave e bytes), se há relatório. Ao toque, abre esse chat; sem ele, a tela inicial.
     */
    internal fun notifyLowMemory(heaviest: Pair<String, Long>?) {
        val slot = heaviest?.let { chats[it.first] }
        val text = if (heaviest != null && slot != null) {
            getString(
                R.string.notify_memory_text,
                chatName(slot.agentId, slot.folder),
                Formatter.formatShortFileSize(this, heaviest.second),
            )
        } else {
            getString(R.string.notify_memory_text_generic)
        }
        val open = if (slot != null) {
            Intent(this, ChatActivity::class.java)
                .putExtra(ChatActivity.EXTRA_AGENT_ID, slot.agentId)
                .putExtra(ChatActivity.EXTRA_FOLDER, slot.folder)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        } else {
            Intent(this, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        attentionNotification(REQUEST_MEMORY, NOTIFICATION_MEMORY, getString(R.string.notify_memory_title), text, open)
    }

    /**
     * Aviso de PIN errado no painel LAN: um endereço passou do limite e ficou bloqueado por um tempo
     * (ver [LanAuth]). O IP aparece só para o dono saber de onde veio; o painel não o mostra.
     */
    private fun notifyLanLockout(address: String?, retryAfterSec: Int) {
        val duration = if (retryAfterSec >= 60) {
            getString(R.string.lan_lockout_minutes, retryAfterSec / 60)
        } else {
            getString(R.string.lan_lockout_seconds, retryAfterSec)
        }
        val text = if (address.isNullOrEmpty()) {
            getString(R.string.lan_lockout_text, duration)
        } else {
            getString(R.string.lan_lockout_text_address, address, duration)
        }
        val open = Intent(this, HomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        attentionNotification(REQUEST_LAN, NOTIFICATION_LAN, getString(R.string.lan_lockout_title), text, open)
    }

    /** Some com o aviso de pouca memória (a memória voltou ao normal). */
    internal fun cancelLowMemory() = notifications().cancel(NOTIFICATION_MEMORY)

    /**
     * Some com o aviso de permissão cujo trabalho não tem mais pedido pendente (o CLI cancelou, o agente
     * parou ou foi respondido sem a tela do chat aberta). Não há evento para isso: roda a cada
     * [sessionsChanged], que já acontece a cada aviso, abertura ou fechamento de trabalho. Sem esse gancho,
     * o aviso velho sai no próximo aviso do trabalho (a mesma tag o substitui) ou ao abrir o chat.
     */
    private fun dropStalePermissionNotices() {
        if (permissionNotices.isEmpty()) return
        for (key in permissionNotices.toList()) {
            val chat = chats[key]?.chat
            if (chat == null || pendingPermission(chat) == null) {
                notifications().cancel(key, NOTIFICATION_CHAT)
                permissionNotices -= key
            }
        }
    }

    /**
     * Pedido de permissão mais antigo ainda sem resposta do trabalho (cópia da lista: a conversa muda).
     * O primeiro é o que o cartão deixa responder; a faixa e o aviso falam dele.
     */
    private fun pendingPermission(chat: AgentChat): ChatItem.Permission? =
        chat.items.toList().filterIsInstance<ChatItem.Permission>().firstOrNull { it.chosen == null }

    /**
     * Botões Permitir e Recusar do aviso: só "uma vez" (nunca "sempre"). Cada botão aparece
     * só se o pedido tem a opção correspondente. Em alto risco o Permitir não aparece aqui:
     * o aviso não consegue pedir o segundo toque que o cartão exige.
     */
    private fun permissionActions(key: String, pending: ChatItem.Permission, project: String?): List<Notification.Action> {
        // Pergunta e plano: o aviso só abre o chat (a resposta é nos campos do cartão; o plano se lê antes de aprovar).
        if (pending.questions.isNotEmpty() || pending.toolName == ChatEngine.PLAN_TOOL) return emptyList()
        val command = pending.summary.ifBlank { pending.title }
        // Edição/escrita não traz cwd: o próprio comando é o caminho do arquivo (vale para "fora do projeto").
        val risk = PermissionRisk.analyze(
            command,
            PermissionRisk.workPath(pending.workdir, pending.toolName, command),
            project,
        )
        val actions = mutableListOf<Notification.Action>()
        val requestId = pending.requestId.toString()
        if (!risk.high && pending.options.any { it.kind == PermissionOption.Kind.ALLOW_ONCE }) {
            actions += answerAction(key, requestId, allow = true, requestCode = key.hashCode() * 31 + 1)
        }
        if (pending.options.any { it.kind == PermissionOption.Kind.REJECT_ONCE }) {
            actions += answerAction(key, requestId, allow = false, requestCode = key.hashCode() * 31 + 2)
        }
        return actions
    }

    /** Botão do aviso que responde ao pedido [requestId] do trabalho [key] (ver [answerPermission]). */
    private fun answerAction(key: String, requestId: String, allow: Boolean, requestCode: Int): Notification.Action {
        val intent = Intent(this, TerminalService::class.java)
            .setAction(ACTION_ANSWER_PERMISSION)
            .putExtra(EXTRA_CHAT_KEY, key)
            .putExtra(EXTRA_REQUEST, requestId)
            .putExtra(EXTRA_ALLOW, allow)
        val pending = PendingIntent.getService(
            this, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_notification),
            getString(if (allow) R.string.notify_action_allow else R.string.notify_action_deny),
            pending,
        )
        // Permitir pela tela bloqueada exige desbloquear o aparelho antes.
        if (allow && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setAuthenticationRequired(true)
        return builder.build()
    }

    /**
     * Responde ao pedido de permissão tocado no aviso. Sem o pedido (já respondido na tela,
     * ou o chat fechou), só some com o aviso. Se ainda sobrar pedido no trabalho, avisa de novo.
     */
    private fun answerPermission(intent: Intent) {
        val key = intent.getStringExtra(EXTRA_CHAT_KEY) ?: return
        val requestId = intent.getStringExtra(EXTRA_REQUEST)
        val allow = intent.getBooleanExtra(EXTRA_ALLOW, false)
        val slot = chats[key]
        val pending = slot?.chat?.let { chat ->
            chat.items.toList().filterIsInstance<ChatItem.Permission>()
                .firstOrNull { it.chosen == null && it.requestId.toString() == requestId }
        }
        if (slot != null && pending != null && slot.chat.running) {
            val kind = if (allow) PermissionOption.Kind.ALLOW_ONCE else PermissionOption.Kind.REJECT_ONCE
            pending.options.firstOrNull { it.kind == kind }?.let { slot.chat.answer(pending, it) }
        }
        if (slot != null && pendingPermission(slot.chat) != null) {
            // Sobrou outro pedido: o novo aviso substitui este (mesma tag).
            onChatAttention(slot.agentId, slot.folder, ChatAttention.PERMISSION)
        } else {
            notifications().cancel(key, NOTIFICATION_CHAT)
            permissionNotices -= key
            sessionsChanged()
        }
    }

    /** Botão "Ver mudanças" no aviso de fim de resposta: abre a tela de mudanças da pasta. */
    private fun viewChangesAction(folder: String, requestCode: Int): Notification.Action {
        val intent = Intent(this, ChangesActivity::class.java)
            .putExtra(ChangesActivity.EXTRA_FOLDER, folder)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            this, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_notification),
            getString(R.string.notify_action_changes),
            pending,
        ).build()
    }

    /** Botão "Tentar de novo" no aviso de falha: reenvia a última mensagem do usuário ou reabre o chat. */
    private fun retryChatAction(key: String, requestCode: Int): Notification.Action {
        val intent = Intent(this, TerminalService::class.java)
            .setAction(ACTION_RETRY_CHAT)
            .putExtra(EXTRA_CHAT_KEY, key)
        val pending = PendingIntent.getService(
            this, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_notification),
            getString(R.string.notify_action_retry),
            pending,
        ).build()
    }

    /** Executa o botão "Tentar de novo" do aviso de falha. */
    private fun retryChatFromNotice(intent: Intent) {
        val key = intent.getStringExtra(EXTRA_CHAT_KEY) ?: return
        notifications().cancel(key, NOTIFICATION_CHAT)
        val slot = chats[key] ?: return
        val lastUser = slot.chat.items.toList().lastOrNull { it is ChatItem.User } as? ChatItem.User
        if (lastUser != null && !slot.chat.busy) {
            if (!slot.chat.running) {
                openChat(slot.agentId, folder = slot.folder, resume = slot.chat.sessionId, restart = true)
            }
            chats[key]?.chat?.sendMessage(lastUser.text)
        }
    }

    /** Texto cortado em [max] caracteres (com reticências), para caber no aviso. */
    private fun clip(text: String, max: Int) = if (text.length > max) text.take(max).trimEnd() + "…" else text

    /** Aviso do fim de uma instalação, atualização ou desinstalação de agente. Ao toque, abre a tela inicial. */
    private fun notifyTaskDone(task: AgentTask) {
        val name = task.recipe.name
        val title = when {
            task.state == AgentTask.State.FAILED -> getString(R.string.task_notify_failed, name)
            task.uninstalling -> getString(R.string.task_notify_uninstalled, name)
            task.updating -> getString(R.string.task_notify_updated, name)
            else -> getString(R.string.task_notify_installed, name)
        }
        val open = Intent(this, HomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        attentionNotification(REQUEST_HOME, NOTIFICATION_TASK, title, getString(R.string.task_notify_text), open)
    }

    /** Fim da instalação do Linux: avisa (se a tela não estiver aberta), para de acompanhar e recalcula o primeiro plano. */
    private fun finishSetup(state: Setup.State) {
        Setup.removeListener(setupListener)
        if (!SetupActivity.visible) {
            val title = getString(
                if (state is Setup.State.Failed) R.string.setup_notify_failed else R.string.setup_notify_done,
            )
            val open = Intent(this, SetupActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            attentionNotification(REQUEST_SETUP, NOTIFICATION_TASK, title, getString(R.string.task_notify_text), open)
        }
        updateNotification()
        leaveForegroundIfIdle()
    }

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
    ) {
        val pending = PendingIntent.getActivity(
            this, requestCode, target, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, CHANNEL_ATTENTION)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pending)
            .setAutoCancel(true)
        if (tag != null) {
            val dismiss = Intent(this, TerminalService::class.java)
                .setAction(ACTION_DISMISS_NOTICE)
                .putExtra(EXTRA_CHAT_KEY, tag)
            val deletePending = PendingIntent.getService(
                this, requestCode * 31 + 7, dismiss, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.setDeleteIntent(deletePending)
        }
        big?.let { builder.setStyle(Notification.BigTextStyle().bigText(it)) }
        actions.forEach { builder.addAction(it) }
        notifications().notify(tag, id, builder.build())
    }

    private fun notifications() = getSystemService(NotificationManager::class.java)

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
        /** Intervalo mínimo entre as leituras baratas dos limites ao abrir a Home. */
        private const val CHEAP_LIMITS_EVERY_MS = 2 * 60_000L
        const val ACTION_EXIT = "io.github.jonjonesbr.jangada.EXIT"
        /** Instalação do Linux em primeiro plano (startService antes do Setup.start). */
        const val ACTION_SETUP = "io.github.jonjonesbr.jangada.SETUP"
        /** Extra do aviso de clone ou cópia que falhou: a pasta, para a tela abrir o log dela. */
        const val EXTRA_CLONE_FAILED = "clone_failed"
        /** Permitir ou recusar um pedido pelo aviso (extras: chave do trabalho, id do pedido e se permite). */
        /** Alterna o servidor LAN a partir do tile das Configurações rápidas. */
        const val ACTION_TOGGLE_LAN = "io.github.jonjonesbr.jangada.TOGGLE_LAN"
        @Volatile
        var lanActive: Boolean = false
            internal set
        private const val ACTION_ANSWER_PERMISSION = "io.github.jonjonesbr.jangada.ANSWER_PERMISSION"
        private const val ACTION_RETRY_CHAT = "io.github.jonjonesbr.jangada.RETRY_CHAT"
        private const val ACTION_DISMISS_NOTICE = "io.github.jonjonesbr.jangada.DISMISS_NOTICE"
        private const val EXTRA_CHAT_KEY = "io.github.jonjonesbr.jangada.CHAT_KEY"
        private const val EXTRA_REQUEST = "io.github.jonjonesbr.jangada.REQUEST"
        private const val EXTRA_ALLOW = "io.github.jonjonesbr.jangada.ALLOW"
        private const val CHANNEL_SESSIONS = "sessions"
        private const val CHANNEL_LINKS = "links"
        private const val CHANNEL_ATTENTION = "attention"
        private const val NOTIFICATION_SESSIONS = 1
        private const val NOTIFICATION_LINK = 2
        /** Avisos de chat (permissão, login, resposta pronta ou erro): um por trabalho, com a chave como tag. */
        private const val NOTIFICATION_CHAT = 3
        /** Aviso de tarefa de agente ou da instalação do Linux terminada. */
        private const val NOTIFICATION_TASK = 4
        /** Aviso de clone terminado (ou falhou): um por pasta, com o nome da pasta como tag. */
        private const val NOTIFICATION_CLONE = 5
        /** Aviso de pouca memória com agente rodando (ver MemoryWatch): um só, sem tag. */
        private const val NOTIFICATION_MEMORY = 6
        /** Aviso de limite do plano acima de 90%: um por agente, com o id do agente como tag. */
        private const val NOTIFICATION_LIMIT = 7
        /** Aviso de PIN errado no painel LAN: um só, substituído a cada novo bloqueio. */
        private const val NOTIFICATION_LAN = 8
        private const val REQUEST_HOME = 10
        private const val REQUEST_SETUP = 11
        /** Toque no aviso de pouca memória (o trabalho que mais usa muda: o PendingIntent é atualizado). */
        private const val REQUEST_MEMORY = 13
        /** Toque no aviso de PIN errado no painel LAN. */
        private const val REQUEST_LAN = 14
        /** Base do código do PendingIntent de cada aviso de clone (soma o hash da pasta). */
        private const val REQUEST_CLONE = 12
        /** Limites do texto do aviso de permissão (linha de baixo e texto expandido). */
        private const val NOTIFY_TEXT_MAX = 200
        private const val NOTIFY_BIG_MAX = 1000
        private const val TRANSCRIPT_ROWS = 2000
        private const val MAX_SESSIONS = 12
        /** Limite de links abertos direto na tela: [MAX_DIRECT_LINKS] a cada [DIRECT_LINK_WINDOW_MS]. */
        private const val MAX_DIRECT_LINKS = 3
        private const val DIRECT_LINK_WINDOW_MS = 30_000L
        /** Limpeza automática: no máximo uma por dia, checada 2 min depois de o serviço ser pedido. */
        private const val AUTO_CLEAN_INTERVAL_MS = 24L * 60 * 60 * 1000
        private const val LOW_SPACE_CLEAN_INTERVAL_MS = 60L * 60 * 1000
        private const val AUTO_CLEAN_DELAY_MS = 2L * 60 * 1000
        private const val RETENTION_RETRY_COOLDOWN_MS = 30L * 1000
        /** Espera curta antes de regravar o DNS do Debian (agrupa rajadas de onLinkPropertiesChanged). */
        private const val DNS_DEBOUNCE_MS = 1_500L
        const val DEFAULT_TITLE = "Terminal"
        const val CLAUDE = "claude-code"

        /**
         * Limpeza dos caches (cleanCaches). Fica no companion, e não na instância, para a instância nova
         * (serviço recriado com o processo vivo) saber que a antiga ainda limpa. closeEverything espera a thread.
         */
        @Volatile private var cacheCleaner: Thread? = null
        /** true da largada da limpeza até a thread cair; a marca cai antes do post para a thread principal. */
        @Volatile private var cacheCleanerRunning = false

        /** Chave do trabalho do par (agente, pasta): um chat por par. */
        fun chatKey(agentId: String, folder: String) = "$agentId|$folder"

        private val ANSI = Regex("""\u001B(\[[0-9;?]*[ -/]*[@-~]|\][^\u0007]*\u0007|[()][A-Z0-9])""")
    }
}
