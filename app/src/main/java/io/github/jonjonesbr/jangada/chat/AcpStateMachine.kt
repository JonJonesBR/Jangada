package io.github.jonjonesbr.jangada.chat

import org.json.JSONArray
import org.json.JSONObject
import java.util.EnumMap

/** Tipos de temporizador gerenciados pela máquina de estados ACP. */
internal enum class AcpTimerKind {
    INIT,
    SESSION,
    LOGIN,
    RESTORE,
    WATCH,
    CATCH_UP_TIMEOUT,
    CATCH_UP_SETTLE,
    CATCH_UP_LIMIT,
}

/** Token monotônico de temporizador: callbacks com geração antiga são descartados. */
internal data class AcpTimerToken(val kind: AcpTimerKind, val generation: Long)

/** Controle puro de gerações por tipo de temporizador. */
internal class AcpTimerTracker {
    private var nextGeneration = 0L
    private val active = EnumMap<AcpTimerKind, Long>(AcpTimerKind::class.java)

    fun arm(kind: AcpTimerKind): AcpTimerToken {
        val gen = ++nextGeneration
        active[kind] = gen
        return AcpTimerToken(kind, gen)
    }

    fun cancel(kind: AcpTimerKind) {
        active.remove(kind)
    }

    fun isActive(kind: AcpTimerKind): Boolean = active.containsKey(kind)

    fun consume(token: AcpTimerToken): Boolean {
        val current = active[token.kind] ?: return false
        if (current != token.generation) return false
        active.remove(token.kind)
        return true
    }

    fun cancelAll() {
        active.clear()
    }
}

/** Representação pura de um ajuste da conversa ACP (modelo, raciocínio, modo). */
internal class AcpConfigOption(
    val id: String,
    val name: String,
    val category: String,
    var current: String,
    val choices: List<Pair<String, String>>,
    val source: Source,
) {
    enum class Source { CONFIG, MODEL, MODE }
    val currentName get() = choices.firstOrNull { it.first == current }?.second ?: current
}

/** Textos visíveis produzidos pela máquina de estados ACP (implementado via Context no Android). */
internal interface AcpStrings {
    val initTimeout: String
    fun initFailed(message: String): String
    val loginTimeout: String
    val sessionTimeout: String
    fun reopenFailed(message: String): String
    val newContext: String
    val forkedConversation: String
    val interrupted: String
    val refused: String
    val danglingRetry: String
    val chatTrimmed: String get() = ""
    fun autoCompacting(usedPercent: Int): String
    val permissionAgentStopped: String
    fun optionFailed(optionName: String, message: String): String
    fun modelFailed(message: String): String
    val agentStopped: String
    fun stuckAuto(what: String): String
    fun stuckWaiting(what: String): String
    val continuePrompt: String
    val defaultActionTitle: String
    fun autoApproved(title: String): String
    fun contextHighTokens(usedK: Int): String
    fun effortLowered(from: String, to: String): String
    fun effortExtremeWarning(current: String): String
    val circuitBreaker: String
    fun usageLimitText(limit: AcpParse.UsageLimit): String
    val goLinkLabel: String
    val loginHint: String
    val genericErrorWithHint: String
    val genericError: String
    val settingModel: String
    val settingMode: String
    fun exitMidTurn(canResume: Boolean): String
    fun exitCode(code: Int, canResume: Boolean): String
}

/** Textos padrão em JVM pura para testes unitários sem Android. */
internal open class DefaultAcpStrings : AcpStrings {
    override val initTimeout = "init_timeout"
    override fun initFailed(message: String) = "init_failed:$message"
    override val loginTimeout = "login_timeout"
    override val sessionTimeout = "session_timeout"
    override fun reopenFailed(message: String) = "reopen_failed:$message"
    override val newContext = "new_context"
    override val forkedConversation = "forked_conversation"
    override val interrupted = "interrupted"
    override val refused = "refused"
    override val danglingRetry = "dangling_retry"
    override fun autoCompacting(usedPercent: Int) = "auto_compacting:$usedPercent"
    override val permissionAgentStopped = "permission_agent_stopped"
    override fun optionFailed(optionName: String, message: String) = "option_failed:$optionName:$message"
    override fun modelFailed(message: String) = "model_failed:$message"
    override val agentStopped = "agent_stopped"
    override fun stuckAuto(what: String) = "stuck_auto:$what"
    override fun stuckWaiting(what: String) = "stuck_waiting:$what"
    override val continuePrompt = "continue_prompt"
    override val defaultActionTitle = "action"
    override fun autoApproved(title: String) = "auto_approved:$title"
    override fun contextHighTokens(usedK: Int) = "context_high:$usedK"
    override fun effortLowered(from: String, to: String) = "effort_lowered:$from:$to"
    override fun effortExtremeWarning(current: String) = "effort_extreme:$current"
    override val circuitBreaker = "circuit_breaker"
    override fun usageLimitText(limit: AcpParse.UsageLimit) = "usage_limit:$limit"
    override val goLinkLabel = "go_link"
    override val loginHint = "login_hint"
    override val genericErrorWithHint = "generic_error_with_hint"
    override val genericError = "generic_error"
    override val settingModel = "Model"
    override val settingMode = "Mode"
    override fun exitMidTurn(canResume: Boolean) = "exit_midturn:$canResume"
    override fun exitCode(code: Int, canResume: Boolean) = "exit_code:$code:$canResume"
}

/** Efeitos explícitos devolvidos pela máquina de estados para o adaptador executar na thread principal. */
internal sealed class AcpEffect {
    data class SendJson(val json: JSONObject) : AcpEffect()
    data class NotifyChanged(val throttle: Boolean = false) : AcpEffect()
    data class Attention(val kind: ChatAttention) : AcpEffect()
    data class ScheduleTimer(val token: AcpTimerToken, val delayMs: Long) : AcpEffect()
    data class CancelTimer(val kind: AcpTimerKind) : AcpEffect()
    data object CancelAllTimers : AcpEffect()
    data class SetBusy(val busy: Boolean) : AcpEffect()
    data class SetSilentTurn(val silent: Boolean) : AcpEffect()
    data class SetCancelling(val cancelling: Boolean) : AcpEffect()
    data object RestartTurnClock : AcpEffect()
    data class SetInterrupted(val interrupted: Boolean) : AcpEffect()
    data class SetContextUsage(val usage: ContextUsage?) : AcpEffect()
    data class SetKeepAwakeUntil(val untilMs: Long) : AcpEffect()
    data object SyncConfigOptions : AcpEffect()
    data object StopAgent : AcpEffect()
    data object PutToSleep : AcpEffect()
    data class RefreshLimits(val delayMs: Long = 0L) : AcpEffect()
    data class SaveOptionDefault(val agentId: String, val category: String, val value: String, val name: String) : AcpEffect()
    data class LogInfo(val message: String) : AcpEffect()
    data class LogWarn(val message: String) : AcpEffect()
}

/**
 * Máquina de estados e protocolo JSON-RPC do cliente ACP, totalmente pura (sem dependências Android).
 * Cada entrada recebe os instantes de relógio por parâmetro e devolve uma lista ordenada de [AcpEffect].
 */
internal class AcpStateMachine(
    private val cwd: String,
    private val appVersion: String,
    private val agentId: String = "",
    val items: MutableList<ChatItem> = mutableListOf(),
    val queue: ArrayDeque<QueuedMessage> = ArrayDeque(),
    private val strings: AcpStrings = DefaultAcpStrings(),
    private val sessionTimeoutMs: () -> Long = { SESSION_TIMEOUT_MS },
    private val autoCompactSetting: () -> String = { AutoCompact.DEFAULT },
    private val concisionPrefix: () -> String = { "" },
    private val openCodeEconomyMode: () -> String = { OpenCodeEconomy.OFF },
    private val agyEconomy: () -> Boolean = { false },
    private val agyLightModel: () -> Boolean = { false },
    private val codexEconomy: () -> Boolean = { false },
    private val codexLightModel: () -> Boolean = { false },
    private val commandCodeEconomyMode: () -> String = { CommandCodeEconomy.OFF },
    private val autoApprove: () -> Boolean = { false },
    private val savedOptionDefault: (agentId: String, category: String) -> String? = { _, _ -> null },
    /** Item novo na conversa (a tela usa para persistir avisos efêmeros; ver [ChatNotices]). */
    private val onItemAdded: ((ChatItem) -> Unit)? = null,
    /** Adia materialização de texto em streaming até [flushPendingText] (evita O(N²) em rajadas). */
    private val deferDraftFlush: Boolean = false,
    /** Servidores MCP para as sessões; só a leitura de histórico não os abre. */
    private val mcpServers: (http: Boolean, sse: Boolean) -> JSONArray = { _, _ -> JSONArray() },
) {
    private val timers = AcpTimerTracker()
    private var currentEffects: MutableList<AcpEffect>? = null

    val catchUp: AcpCatchUpState = AcpCatchUpState(
        agentId = agentId,
        strings = strings,
        timers = timers,
        emit = ::emit,
    )

    @Volatile var sessionId: String? = null
        private set
    val canResume: Boolean get() = canLoad && sessionId != null
    @Volatile var configOptions: List<AcpConfigOption> = emptyList()
        private set
    @Volatile var canDelete: Boolean = false
        private set
    @Volatile var canFork: Boolean = false
        private set
    @Volatile var forking: Boolean = false
        private set
    @Volatile var commands: List<SlashCommand> = emptyList()
        private set

    @Volatile var ready: Boolean = false
        private set
    @Volatile var loadingHistory: Boolean = false
        private set
    @Volatile var running: Boolean = false
        private set
    @Volatile var busy: Boolean = false
        private set

    var silentTurn: Boolean = false
        private set
    var cancelling: Boolean = false
        private set
    var interrupted: Boolean = false
        private set
    var contextUsage: ContextUsage? = null
        private set

    private var mcpCapabilities: JSONObject? = null
    var canLoad: Boolean = false
        private set
    var canList: Boolean = false
        private set
    var imageSupport: Boolean = false
        private set
    var agentTitle: String? = null
        private set

    var autoCompactArmed: Boolean = true
        private set
    var highContextWarned: Boolean = false
        private set
    var danglingRetries: Int = 0
        private set

    @Volatile var restoring: Int = 0
        private set
    var restoringModel: Boolean = false
        private set
    var loginCard: ChatItem.Login? = null
        private set
    var skipReplay: Boolean = false
        private set
    var newConversation: Boolean = false
        private set

    val watching: Boolean get() = catchUp.watching

    private var nextId = 1
    private val pending = HashMap<Int, (JSONObject?, JSONObject?) -> Unit>()
    private val tools = LinkedHashMap<String, ChatItem.Tool>()
    private val autoAnswered = HashSet<Any>()
    private var draft: ChatItem.Assistant? = null
    private var draftMessageId: String? = null
    private var userDraft: ChatItem.User? = null
    private var thoughtDraft: ChatItem.Thinking? = null
    private var plan: ChatItem.Plan? = null
    private var authOptions: List<AuthOption> = emptyList()
    private var resumeAfterLogin: String? = null
    private var exitShown = false
    private var turnFrom = 0
    private var concisionSent = false
    private val restored = mutableSetOf<String>()
    private val effortGuarded = mutableSetOf<String>()
    private var choicesBeforeStop: Map<String, String> = emptyMap()
    private val circuitBreaker = CircuitBreaker()
    private var turnHadFailure = false

    // ---- Ciclo de vida e handshake ----

    /** Prepara o estado para subir um novo processo do agente. */
    fun prepareStart(resume: String? = null, previousSameSessionItems: List<ChatItem> = emptyList()): List<AcpEffect> = collectEffects {
        contextUsage = null
        emit(AcpEffect.SetContextUsage(null))
        highContextWarned = false
        tools.clear()
        pendingChildUpdates.clear()
        catchUp.resetForStart()
        autoAnswered.clear()
        forking = false
        running = true
        if (resume != null) sessionId = resume
        if (resume != null && items.isEmpty() && previousSameSessionItems.isNotEmpty()) {
            items += previousSameSessionItems
            plan = items.lastOrNull { it is ChatItem.Plan } as? ChatItem.Plan
        }
        skipReplay = resume != null && items.isNotEmpty()
        newConversation = resume == null
        concisionSent = false
        effortGuarded.clear()
        circuitBreaker.reset()
        turnHadFailure = false
    }

    /** Envia o `initialize` e arma o timer [AcpTimerKind.INIT]. */
    fun sendInitialize(
        resume: String? = null,
        historyOnly: ((Boolean) -> Unit)? = null,
    ): List<AcpEffect> = collectEffects {
        val capabilities = JSONObject()
            .put("fs", JSONObject().put("readTextFile", false).put("writeTextFile", false))
            .put("terminal", false)
            .put("auth", JSONObject().put("terminal", true))
        if (agentId == OPENCODE_ID) capabilities.put("_meta", JSONObject().put(ChildAgents.CAPABILITY, true))
        if (agentId == CODEX_ID) capabilities.put("session", JSONObject().put("notices", JSONObject()))
        val initToken = timers.arm(AcpTimerKind.INIT)
        emit(AcpEffect.ScheduleTimer(initToken, INIT_TIMEOUT_MS))
        request(
            "initialize",
            JSONObject()
                .put("protocolVersion", 1)
                .put("clientCapabilities", capabilities)
                .put("clientInfo", JSONObject().put("name", "jangada").put("title", "Jangada").put("version", appVersion)),
        ) { result, error ->
            timers.cancel(AcpTimerKind.INIT)
            emit(AcpEffect.CancelTimer(AcpTimerKind.INIT))
            if (result == null) {
                if (historyOnly != null) {
                    historyOnly(false)
                    return@request
                }
                if (isStopped(error)) return@request
                addItem(ChatItem.Info(strings.initFailed(error.optText("message")), isError = true))
                emit(AcpEffect.StopAgent)
                return@request
            }
            val caps = result.optJSONObject("agentCapabilities") ?: JSONObject()
            canLoad = caps.optBoolean("loadSession")
            mcpCapabilities = caps.optJSONObject("mcpCapabilities")
            imageSupport = caps.optJSONObject("promptCapabilities")?.optBoolean("image") == true
            val sessionCaps = caps.optJSONObject("sessionCapabilities")
            canList = sessionCaps?.has("list") == true && !sessionCaps.isNull("list")
            canDelete = sessionCaps?.has("delete") == true && !sessionCaps.isNull("delete")
            canFork = sessionCaps?.has("fork") == true && !sessionCaps.isNull("fork")
            agentTitle = result.optJSONObject("agentInfo")?.let { info ->
                listOf(info.optText("title").ifEmpty { info.optText("name") }, info.optText("version"))
                    .filter { it.isNotEmpty() }.joinToString(" ")
            }
            authOptions = AcpParse.authMethods(result.optJSONArray("authMethods")).map { m ->
                AuthOption(
                    m.id, m.name, m.description,
                    if (m.terminal) AuthOption.Kind.TERMINAL else AuthOption.Kind.AGENT, m.args, m.env,
                )
            }
            if (historyOnly != null) historyOnly(true) else openSession(resume)
        }
    }

    /** Relê uma conversa em uma conexão de histórico, sem criar uma sessão de substituição. */
    fun readSession(id: String, callback: (List<ChatItem>?) -> Unit): List<AcpEffect> = collectEffects {
        if (!canLoad) {
            callback(null)
            return@collectEffects
        }
        sessionId = id
        loadingHistory = true
        val params = JSONObject().put("cwd", cwd).put("mcpServers", JSONArray()).put("sessionId", id)
        request("session/load", params) { result, _ ->
            loadingHistory = false
            finishDrafts(nowEpochMs = 0L)
            callback(if (result == null) null else items.toList())
        }
    }

    /** Atalho puro para subir e iniciar handshake em uma chamada (usado em testes). */
    fun start(resume: String? = null, previousSameSessionItems: List<ChatItem> = emptyList()): List<AcpEffect> = collectEffects {
        prepareStart(resume, previousSameSessionItems)
        sendInitialize(resume)
    }

    private fun sessionServers(): JSONArray =
        mcpServers(mcpCapabilities?.optBoolean("http") == true, mcpCapabilities?.optBoolean("sse") == true)

    private fun openSession(resume: String?) {
        armSessionTimeout()
        restored.clear()
        restoring = 0
        restoringModel = false
        timers.cancel(AcpTimerKind.RESTORE)
        emit(AcpEffect.CancelTimer(AcpTimerKind.RESTORE))
        choicesBeforeStop = if (resume != null) configOptions.associate { it.category to it.current } else emptyMap()
        val params = JSONObject().put("cwd", cwd).put("mcpServers", sessionServers())
        if (resume != null && canLoad) {
            loadingHistory = true
            sessionId = resume
            emit(AcpEffect.NotifyChanged())
            request("session/load", params.put("sessionId", resume)) { result, error ->
                loadingHistory = false
                result?.let { parseConfig(it) }
                finishDrafts(nowEpochMs = 0L)
                if (error != null) {
                    if (isStopped(error)) return@request
                    if (AcpParse.isAuthError(error)) {
                        requireLogin(resume)
                        return@request
                    }
                    addItem(ChatItem.Info(strings.reopenFailed(error.optText("message")), isError = true))
                    sessionId = null
                    newSession(forgot = true)
                    return@request
                }
                val wasInterrupted = items.hasInterruptedTurn()
                interrupted = wasInterrupted
                emit(AcpEffect.SetInterrupted(wasInterrupted))
                becomeReady()
            }
        } else {
            newSession(forgot = resume != null)
        }
    }

    private fun newSession(forgot: Boolean = false) {
        val params = JSONObject().put("cwd", cwd).put("mcpServers", sessionServers())
        request("session/new", params) { result, error ->
            if (result == null) {
                if (isStopped(error)) return@request
                if (AcpParse.isAuthError(error)) {
                    requireLogin(null)
                } else {
                    addItem(ChatItem.Info(friendlyError(error), isError = true))
                    emit(AcpEffect.StopAgent)
                }
                return@request
            }
            sessionId = result.optText("sessionId")
            parseConfig(result)
            if (forgot) addItem(ChatItem.Info(strings.newContext))
            becomeReady()
        }
    }

    private fun becomeReady() {
        clearSessionTimeout()
        ready = true
        emit(AcpEffect.NotifyChanged())
        emit(AcpEffect.RefreshLimits())
        sendNext()
    }

    private fun armSessionTimeout() {
        clearSessionTimeout()
        val token = timers.arm(AcpTimerKind.SESSION)
        emit(AcpEffect.ScheduleTimer(token, sessionTimeoutMs()))
    }

    private fun clearSessionTimeout() {
        timers.cancel(AcpTimerKind.SESSION)
        emit(AcpEffect.CancelTimer(AcpTimerKind.SESSION))
    }

    private fun requireLogin(resume: String?) {
        clearSessionTimeout()
        resumeAfterLogin = resume
        if (loginCard?.state == ChatItem.Login.State.WAITING) return
        val options = authOptions.ifEmpty {
            listOf(AuthOption("screen", "", "", AuthOption.Kind.AGENT_SCREEN))
        }
        loginCard = ChatItem.Login(options).also { addItem(it) }
    }

    /** Login pedido pelo app ao agente (`authenticate`). */
    fun login(card: ChatItem.Login, option: AuthOption): List<AcpEffect> = collectEffects {
        if (option.kind != AuthOption.Kind.AGENT) return@collectEffects
        card.state = ChatItem.Login.State.WORKING
        card.message = null
        emit(AcpEffect.NotifyChanged())
        timers.cancel(AcpTimerKind.LOGIN)
        emit(AcpEffect.CancelTimer(AcpTimerKind.LOGIN))
        val token = timers.arm(AcpTimerKind.LOGIN)
        emit(AcpEffect.ScheduleTimer(token, LOGIN_TIMEOUT_MS))
        request("authenticate", JSONObject().put("methodId", option.id)) { _, error ->
            timers.cancel(AcpTimerKind.LOGIN)
            emit(AcpEffect.CancelTimer(AcpTimerKind.LOGIN))
            if (card.state != ChatItem.Login.State.WORKING) return@request
            if (error != null) {
                card.state = ChatItem.Login.State.FAILED
                card.message = error.optText("message")
                emit(AcpEffect.NotifyChanged())
                return@request
            }
            card.state = ChatItem.Login.State.DONE
            emit(AcpEffect.NotifyChanged())
            openSession(resumeAfterLogin)
        }
    }

    /** Cancela o login em andamento no cartão. */
    fun cancelLogin(card: ChatItem.Login): List<AcpEffect> = collectEffects {
        if (card.state != ChatItem.Login.State.WORKING) return@collectEffects
        timers.cancel(AcpTimerKind.LOGIN)
        emit(AcpEffect.CancelTimer(AcpTimerKind.LOGIN))
        card.state = ChatItem.Login.State.WAITING
        card.message = null
        emit(AcpEffect.NotifyChanged())
    }

    /** Encerra pendentes e limpa estado de execução quando o processo para. */
    fun onStopped(): List<AcpEffect> = collectEffects {
        val waiting = pending.values.toList()
        pending.clear()
        running = false
        ready = false
        busy = false
        cancelling = false
        silentTurn = true
        dropQueue()
        highContextWarned = false
        turnHadFailure = false
        restoring = 0
        restoringModel = false
        loadingHistory = false
        forking = false
        pendingChildUpdates.clear()
        catchUp.resetForStop()
        flushPendingText()
        draft = null
        userDraft = null
        thoughtDraft = null
        draftText.setLength(0)
        thoughtText.setLength(0)
        userDraftText.setLength(0)
        timers.cancelAll()
        emit(AcpEffect.CancelAllTimers)
        for (callback in waiting) callback(null, stoppedError())
        exitShown = false
        loginCard?.takeIf { it.state == ChatItem.Login.State.WORKING }?.let {
            it.state = ChatItem.Login.State.FAILED
            it.message = strings.agentStopped
        }
    }

    /** Trata a saída inesperada do processo antes de [onStopped]. */
    fun onExited(code: Int, stderr: String, midTurn: Boolean): List<AcpEffect> = collectEffects {
        exitShown = true
        when {
            !ready && !catchUp.catchUpActive && !catchUp.catchUpStale && code != 0 && AUTH_STDERR.containsMatchIn(stderr) ->
                requireLogin(sessionId)
            items.lastOrNull() is ChatItem.Login -> Unit
            code == 0 && midTurn -> addItem(ChatItem.Info(strings.exitMidTurn(canResume)))
            else -> addItem(
                ChatItem.Info(
                    strings.exitCode(code, canResume),
                    isError = code != 0,
                    details = stderr.trim().ifEmpty { null }.takeIf { code != 0 },
                ),
            )
        }
    }

    // ---- Fila, turno e opções ----

    /** Enfileira ou envia a mensagem imediatamente quando o agente está pronto. */
    fun sendMessage(text: String, attachments: List<Attachment> = emptyList(), nowEpochMs: Long = 0L): List<AcpEffect> =
        collectEffects {
            catchUp.disarm()
            danglingRetries = 0
            val item = ChatItem.User(text, attachments.map { it.name }, timestampMs = nowEpochMs)
            item.files = attachments.map { it.withoutImage() }
            addItem(item)
            if (busy || !ready || restoring > 0 || forking) {
                item.queued = true
                queue += QueuedMessage(text, attachments, item)
                setBusyState(true)
                emit(AcpEffect.NotifyChanged())
                return@collectEffects
            }
            setBusyState(true)
            setInterruptedState(false)
            emit(AcpEffect.NotifyChanged())
            prompt(text, attachments)
        }

    private fun sendNext() {
        if ((restoring > 0 || forking) && queue.isNotEmpty()) return
        val next = queue.removeFirstOrNull()
        if (next == null) {
            setBusyState(false)
            emit(AcpEffect.NotifyChanged())
            return
        }
        next.item.queued = false
        setBusyState(true)
        setInterruptedState(false)
        emit(AcpEffect.RestartTurnClock)
        prompt(next.text, next.attachments)
        emit(AcpEffect.NotifyChanged())
    }

    private fun prompt(text: String, attachments: List<Attachment>) {
        val id = sessionId
        if (id == null) {
            addItem(ChatItem.Info(friendlyError(null), isError = true))
            dropQueue()
            setBusyState(false)
            emit(AcpEffect.NotifyChanged())
            return
        }
        val blocks = JSONArray()
        val note = Attachments.filesNote(attachments, includeImages = !imageSupport)
        var outgoing = text
        if (newConversation && !concisionSent) {
            val prefix = concisionPrefix()
            if (prefix.isNotEmpty()) {
                outgoing = prefix + outgoing
                concisionSent = true
            }
        }
        blocks.put(JSONObject().put("type", "text").put("text", (outgoing + note).ifBlank { " " }))
        if (imageSupport) {
            for (image in attachments.filter { it.imageBase64 != null }) {
                blocks.put(JSONObject().put("type", "image").put("mimeType", image.mimeType).put("data", image.imageBase64))
            }
        }
        draft = null
        thoughtDraft = null
        catchUp.turnTools.clear()
        turnHadFailure = false
        turnFrom = items.size
        request("session/prompt", JSONObject().put("sessionId", id).put("prompt", blocks)) { result, error ->
            // Nota: o callback roda em `handle(json)` onde os instantes já foram fornecidos; usa os últimos conhecidos.
            onPromptResult(result, error, callbackElapsedMs, callbackEpochMs)
        }
    }

    private var callbackElapsedMs = 0L
    private var callbackEpochMs = 0L

    private fun onPromptResult(result: JSONObject?, error: JSONObject?, nowElapsedMs: Long, nowEpochMs: Long) {
        val cancelled = cancelling
        cancelling = false
        emit(AcpEffect.SetCancelling(false))
        finishDrafts(nowEpochMs)
        if (isStopped(error)) {
            dropQueue()
            setBusyState(false)
            emit(AcpEffect.NotifyChanged())
            return
        }
        emit(AcpEffect.RefreshLimits(LIMITS_DELAY_MS))
        val promptCancelled = AcpParse.cancelled(result)
        if (promptCancelled && (cancelled || silentTurn)) {
            markRunningToolsCancelled(nowElapsedMs)
            addItem(ChatItem.Info(strings.interrupted))
        }
        val refused = error == null && result?.optText("stopReason") == "refusal"
        val lastUser = items.indexOfLast { it is ChatItem.User && !it.queued }
        val lastReply = items.lastOrNull() as? ChatItem.Assistant
        val quotaInReply = lastReply != null && items.lastIndex > lastUser && AcpParse.isQuotaText(lastReply.text)
        var turnFailed = false
        if (error != null) {
            val limit = AcpParse.usageLimit(error)
            if (limit != null) addItem(usageLimitInfo(limit, error))
            else if (AcpParse.isAuthError(error)) requireLogin(sessionId)
            else if (!cancelled && !(isStopped(error) && exitShown)) {
                addItem(ChatItem.Info(friendlyError(error), isError = true))
                turnFailed = true
            }
        } else if (refused) {
            addItem(ChatItem.Info(strings.refused, isError = true))
            turnFailed = true
        } else if (quotaInReply) {
            addItem(usageLimitInfo(AcpParse.UsageLimit.QUOTA, null))
        }
        if ((error != null || refused) && !cancelled) dropQueue()
        val turnOk = !cancelled && error == null && !refused && !quotaInReply
        if (turnFailed) {
            recordCircuitFailure()
        } else if (turnOk && !promptCancelled && !turnHadFailure) {
            recordCircuitSuccess()
        }
        if (turnOk && !promptCancelled) catchUp.armAfterTurn(canLoad, running, nowElapsedMs)
        if (turnOk && !watching) autoCompactIfDue(nowEpochMs)
        if (turnOk && !promptCancelled) retryDangling(nowEpochMs)
        emit(AcpEffect.NotifyChanged())
        sendNext()
    }

    private fun retryDangling(nowEpochMs: Long) {
        if (agentId != COMMAND_CODE_ID || queue.isNotEmpty()) return
        val reply = items.subList(turnFrom.coerceAtMost(items.size), items.size)
            .filterIsInstance<ChatItem.Assistant>()
            .joinToString("\n\n") { it.text }
        val retry = DanglingIntent.retryPrompt(catchUp.turnTools.isNotEmpty(), danglingRetries, reply) ?: return
        danglingRetries++
        val item = ChatItem.User(retry, timestampMs = nowEpochMs).apply {
            auto = true
            queued = true
        }
        items += item
        queue += QueuedMessage(retry, emptyList(), item)
        addItem(ChatItem.Info(strings.danglingRetry))
    }

    private fun autoCompactIfDue(nowEpochMs: Long) {
        val setting = autoCompactSetting()
        val percentSetting = AutoCompact.percentOf(setting)
        val economyLimit = when {
            agentId == AGY_ID && setting != AutoCompact.OFF && agyEconomy() -> AgyEconomy.COMPACT_TOKENS
            agentId == CODEX_ID && setting != AutoCompact.OFF && codexEconomy() -> CodexEconomy.COMPACT_TOKENS
            agentId == COMMAND_CODE_ID && setting != AutoCompact.OFF && commandCodeEconomyMode() != CommandCodeEconomy.OFF ->
                CommandCodeEconomy.COMPACT_TOKENS
            else -> null
        }
        val userLimit = AutoCompact.sizeKOf(setting)?.let { it * 1000L }
        // Com a economia ligada, vale o menor teto entre o dela e o tamanho escolhido.
        val tokenLimit = when {
            economyLimit != null && userLimit != null -> minOf(economyLimit, userLimit)
            else -> economyLimit ?: userLimit
        }
        val usage = contextUsage
        val used = usage?.percent
        val usedTokens = usage?.used
        if (AutoCompact.rearms(percentSetting, used, tokenLimit, usedTokens)) autoCompactArmed = true
        val hasCompact = commands.any { it.name == COMPACT_NAME }
        if (!AutoCompact.shouldCompact(percentSetting, used, autoCompactArmed, hasCompact, queue.isNotEmpty(), tokenLimit, usedTokens)) {
            return
        }
        autoCompactArmed = false
        addItem(ChatItem.Info(strings.autoCompacting(used ?: 0)))
        val item = ChatItem.User(COMPACT_TEXT, timestampMs = nowEpochMs).apply { queued = true }
        addItem(item)
        queue += QueuedMessage(COMPACT_TEXT, emptyList(), item)
    }

    private fun remembered(option: AcpConfigOption): Boolean =
        agentId.isNotEmpty() && (option.source == AcpConfigOption.Source.MODE || option.category in REMEMBERED)

    private fun presetDefault(category: String): String? {
        if (!newConversation) return null
        val choices = configOptions.firstOrNull { it.category == category }?.choices ?: return null
        return when {
            agentId == OPENCODE_ID && category == "model" -> {
                val mode = openCodeEconomyMode()
                val fullFree = mode == OpenCodeEconomy.FREE
                val goPresent = choices.any { OpenCodeEconomy.isGoModel(it.first) }
                if (fullFree || (mode == OpenCodeEconomy.ON && !goPresent)) {
                    OpenCodeEconomy.pickModel(choices, fullFreeCatalog = fullFree)
                } else {
                    null
                }
            }
            agentId == AGY_ID && agyLightModel() -> when (category) {
                "model" -> AgyEconomy.pickModel(choices)
                "thought_level" -> AgyEconomy.pickEffort(choices)
                else -> null
            }
            agentId == CODEX_ID && codexLightModel() -> when (category) {
                "model" -> CodexEconomy.pickModel(choices)
                "thought_level" -> CodexEconomy.pickEffort(choices)
                else -> null
            }
            agentId == COMMAND_CODE_ID -> when (category) {
                "model" -> CommandCodeEconomy.pickModel(choices, commandCodeEconomyMode())
                "thought_level" -> CommandCodeEconomy.pickEffort(choices, commandCodeEconomyMode())
                else -> null
            }
            else -> null
        }
    }

    private fun restoreChoices() {
        val batch = nextRestores(configOptions, restored, agentId, restoringModel) { category ->
            choicesBeforeStop[category] ?: safeSavedDefault(category) ?: presetDefault(category)
        }
        for ((option, saved) in batch) applyOption(option, saved, remember = false, restoring = true)
        guardExtremeOptions(batch)
    }

    /** Padrão salvo para [category], descartando `xhigh`/`max` ao abrir uma conversa nova e modelos indisponíveis. */
    private fun safeSavedDefault(category: String): String? {
        val saved = savedOptionDefault(agentId, category) ?: return null
        val option = configOptions.firstOrNull { it.category == category }
        // Modelo/opção que não existe mais no catálogo (ex.: modelo grátis que rodou fora ou Go desconectado)
        // cai para presetDefault quando há preset ativo.
        if (option != null && option.choices.none { it.first == saved }) return null
        // No modo catálogo grátis completo do OpenCode, não restaura um modelo salvo do Go.
        if (newConversation && agentId == OPENCODE_ID && category == "model" &&
            openCodeEconomyMode() == OpenCodeEconomy.FREE && OpenCodeEconomy.isGoModel(saved)
        ) {
            return null
        }
        // No modo grátis do Command Code, não restaura um modelo pago salvo em conversa nova.
        if (newConversation && agentId == COMMAND_CODE_ID && category == "model" &&
            commandCodeEconomyMode() == CommandCodeEconomy.FREE && !CommandCodeEconomy.isFreeModel(saved)
        ) {
            return null
        }
        if (!newConversation) return saved
        val name = option?.choices?.firstOrNull { it.first == saved }?.second.orEmpty()
        return saved.takeUnless { EffortGuard.isExtremeOption(category, saved, name, option?.choices.orEmpty()) }
    }

    /**
     * Em conversas novas, evita que `xhigh`/`max` vindos do próprio agente fiquem colados:
     * rebaixa para `high`/`medium` quando há alternativa na mesma família, ou avisa discretamente.
     */
    private fun guardExtremeOptions(applied: List<Pair<AcpConfigOption, String>>) {
        if (!newConversation || loadingHistory || restoringModel) return
        val beingApplied = applied.mapTo(HashSet()) { it.first.category }
        for (option in configOptions) {
            if (option.category != "model" && option.category != "thought_level") continue
            if (option.category in beingApplied || choicesBeforeStop[option.category] != null) continue
            if (!effortGuarded.add(option.category)) continue
            if (!EffortGuard.isExtremeOption(option.category, option.current, option.currentName, option.choices)) continue
            val lower = EffortGuard.stepDownOption(option.category, option.current, option.choices)
            if (lower != null) {
                val previousName = option.currentName
                applyOption(option, lower.first, remember = false, restoring = true)
                addItem(ChatItem.Info(strings.effortLowered(previousName, lower.second), changeModel = true))
                if (option.source == AcpConfigOption.Source.MODEL || option.category == "model") return
            } else {
                addItem(ChatItem.Info(strings.effortExtremeWarning(option.currentName), changeModel = true))
            }
        }
    }

    /** Altera um ajuste da conversa. */
    fun setOption(option: AcpConfigOption, value: String, remember: Boolean = true): List<AcpEffect> = collectEffects {
        applyOption(option, value, remember, restoring = false)
    }

    private fun applyOption(option: AcpConfigOption, value: String, remember: Boolean, restoring: Boolean) {
        val id = sessionId ?: return
        val wasModel = restoring && (option.source == AcpConfigOption.Source.MODEL || option.category == "model")
        if (!restoring) effortGuarded += option.category
        if (restoring) {
            this.restoring++
            if (wasModel) restoringModel = true
            timers.cancel(AcpTimerKind.RESTORE)
            emit(AcpEffect.CancelTimer(AcpTimerKind.RESTORE))
            val token = timers.arm(AcpTimerKind.RESTORE)
            emit(AcpEffect.ScheduleTimer(token, RESTORE_TIMEOUT_MS))
        }
        if (remember && remembered(option)) {
            val name = option.choices.firstOrNull { it.first == value }?.second ?: value
            if (!EffortGuard.isExtremeOption(option.category, value, name, option.choices)) {
                emit(AcpEffect.SaveOptionDefault(agentId, option.category, value, name))
            }
            restored += option.category
        }
        val (method, params) = when (option.source) {
            AcpConfigOption.Source.CONFIG -> "session/set_config_option" to
                JSONObject().put("sessionId", id).put("configId", option.id).put("value", value)
            AcpConfigOption.Source.MODEL -> "session/set_model" to
                JSONObject().put("sessionId", id).put("modelId", value)
            AcpConfigOption.Source.MODE -> "session/set_mode" to
                JSONObject().put("sessionId", id).put("modeId", value)
        }
        request(method, params) { result, error ->
            if (wasModel) restoringModel = false
            if (option.source == AcpConfigOption.Source.CONFIG && result?.optJSONArray("configOptions") != null) {
                parseConfig(result)
            } else {
                if (error == null) {
                    option.current = value
                    emit(AcpEffect.SyncConfigOptions)
                } else if (!isStopped(error) && option.source != AcpConfigOption.Source.MODE) {
                    val msg = error.optText("message")
                    if (restoring) {
                        val what = if (option.source == AcpConfigOption.Source.MODEL) "de modelo ($value)" else "(${option.id}=$value)"
                        emit(AcpEffect.LogWarn("reaplicação $what ignorada: $msg"))
                    } else {
                        val errText = if (option.source == AcpConfigOption.Source.MODEL) strings.modelFailed(msg) else strings.optionFailed(option.name, msg)
                        addItem(ChatItem.Info(errText, isError = true))
                    }
                }
                if (wasModel && !isStopped(error)) restoreChoices()
            }
            emit(AcpEffect.NotifyChanged())
            restoreDone(restoring)
        }
    }

    private fun restoreDone(wasRestoring: Boolean) {
        if (!wasRestoring || restoring == 0) return
        restoring--
        if (restoring == 0) {
            timers.cancel(AcpTimerKind.RESTORE)
            emit(AcpEffect.CancelTimer(AcpTimerKind.RESTORE))
        }
        if (restoring == 0 && ready && !loadingHistory && !catchUp.catchUpActive && queue.isNotEmpty()) sendNext()
    }

    private fun parseConfig(result: JSONObject, restore: Boolean = true) {
        val config = AcpParse.configOptions(result)
        if (config != null) {
            configOptions = config.map {
                AcpConfigOption(it.id, it.name, it.category, it.currentValue, it.choices, AcpConfigOption.Source.CONFIG)
            }
            emit(AcpEffect.SyncConfigOptions)
            emit(AcpEffect.NotifyChanged())
            if (restore) restoreChoices()
            return
        }
        val list = AcpParse.legacyConfigOptions(result).map { read ->
            if (read.source == AcpParse.ConfigRead.Source.MODEL) {
                AcpConfigOption(read.id, strings.settingModel, read.category, read.currentValue, read.choices, AcpConfigOption.Source.MODEL)
            } else {
                AcpConfigOption(read.id, strings.settingMode, read.category, read.currentValue, read.choices, AcpConfigOption.Source.MODE)
            }
        }
        if (list.isNotEmpty()) {
            configOptions = list
            emit(AcpEffect.SyncConfigOptions)
            emit(AcpEffect.NotifyChanged())
            if (restore) restoreChoices()
        }
    }

    private fun parseCommands(update: JSONObject) {
        commands = AcpParse.commands(update) ?: return
        emit(AcpEffect.NotifyChanged())
    }

    /** Lista conversas anteriores suportadas por `session/list`. */
    fun listSessions(callback: (List<ChatHistory.Conversation>?) -> Unit): List<AcpEffect> = collectEffects {
        if (!canList) {
            callback(emptyList())
            return@collectEffects
        }
        val found = linkedMapOf<String, ChatHistory.Conversation>()
        val cursors = mutableSetOf<String>()
        fun page(cursor: String?) {
            val params = JSONObject().put("cwd", cwd)
            if (cursor != null) params.put("cursor", cursor)
            request("session/list", params) { result, _ ->
                if (result == null) return@request callback(null)
                val sessions = result.optJSONArray("sessions") ?: JSONArray()
                for (i in 0 until sessions.length()) {
                    val session = sessions.optJSONObject(i) ?: continue
                    val sessionCwd = session.optText("cwd")
                    if (sessionCwd.isNotBlank() && sessionCwd.trimEnd('/') != cwd.trimEnd('/')) continue
                    val id = session.optText("sessionId").takeIf { it.isNotBlank() } ?: continue
                    val date = session.optText("updatedAt")
                    val updated = runCatching { java.time.Instant.parse(date).toEpochMilli() }.getOrDefault(0L)
                    found[id] = ChatHistory.Conversation(id, session.optText("title").ifEmpty { "—" }, updated)
                }
                val next = result.optText("nextCursor")
                when {
                    next.isEmpty() -> callback(found.values.toList())
                    cursors.add(next) -> page(next)
                    else -> callback(null)
                }
            }
        }
        page(null)
    }

    /** Apaga uma conversa via `session/delete`. */
    fun deleteSession(id: String, callback: (error: String?) -> Unit): List<AcpEffect> = collectEffects {
        if (!canDelete) {
            callback(strings.genericError)
            return@collectEffects
        }
        request("session/delete", JSONObject().put("sessionId", id)) { _, error ->
            if (error == null) callback(null)
            else callback(error.optText("message").ifEmpty { strings.genericError })
        }
    }

    /** Bifurca a conversa atual via `session/fork`, preservando o histórico até o turno atual numa nova sessão. */
    fun forkSession(callback: (error: String?) -> Unit = {}): List<AcpEffect> = collectEffects {
        val currentId = sessionId?.takeIf { it.isNotBlank() }
        if (!canFork || !running || !ready || busy || loadingHistory || restoring > 0 || forking || catchUp.catchUpActive || currentId == null) {
            callback(strings.genericError)
            return@collectEffects
        }
        forking = true
        catchUp.disarm()
        emit(AcpEffect.NotifyChanged())
        val params = JSONObject()
            .put("sessionId", currentId)
            .put("cwd", cwd)
            .put("mcpServers", sessionServers())
        request("session/fork", params) { result, error ->
            forking = false
            if (error != null) {
                if (isStopped(error)) {
                    callback(strings.agentStopped)
                } else {
                    callback(error.optText("message").ifEmpty { strings.genericError })
                    if (queue.isNotEmpty() && ready && !loadingHistory && restoring == 0) sendNext()
                }
                emit(AcpEffect.NotifyChanged())
                return@request
            }
            val resultObj = result
            val newId = resultObj?.optText("sessionId").orEmpty()
            if (resultObj == null || newId.isEmpty()) {
                callback(strings.genericError)
                if (queue.isNotEmpty() && ready && !loadingHistory && restoring == 0) sendNext()
                emit(AcpEffect.NotifyChanged())
                return@request
            }
            sessionId = newId
            newConversation = false
            interrupted = false
            emit(AcpEffect.SetInterrupted(false))
            danglingRetries = 0
            circuitBreaker.reset()
            turnHadFailure = false
            autoCompactArmed = true
            highContextWarned = false
            parseConfig(resultObj, restore = false)
            addItem(ChatItem.Info(strings.forkedConversation))
            emit(AcpEffect.NotifyChanged())
            callback(null)
            if (queue.isNotEmpty() && ready && !loadingHistory && restoring == 0) sendNext()
        }
    }

    // ---- Permissões e interrupção ----

    /** Interrompe o turno atual, cancela permissões pendentes, marca ações rodando e limpa a fila. */
    fun interrupt(nowElapsedMs: Long = 0L): List<AcpEffect> = collectEffects {
        val id = sessionId
        if (id == null || !ready) {
            if (busy) {
                silentTurn = true
                emit(AcpEffect.SetSilentTurn(true))
                dropQueue()
                setBusyState(false)
                emit(AcpEffect.NotifyChanged())
            }
            return@collectEffects
        }
        silentTurn = true
        emit(AcpEffect.SetSilentTurn(true))
        if (busy) {
            cancelling = true
            emit(AcpEffect.SetCancelling(true))
        }
        dropQueue()
        notify("session/cancel", JSONObject().put("sessionId", id))
        for (item in items) {
            if (item is ChatItem.Permission && item.chosen == null) {
                item.chosen = PermissionOption("", "", PermissionOption.Kind.REJECT_ONCE)
                respond(item.requestId, JSONObject().put("outcome", JSONObject().put("outcome", "cancelled")))
            }
        }
        markRunningToolsCancelled(nowElapsedMs)
        emit(AcpEffect.NotifyChanged())
    }

    /** Responde a um pedido de permissão pendente. */
    fun answer(item: ChatItem.Permission, option: PermissionOption): List<AcpEffect> = collectEffects {
        if (item.chosen != null) return@collectEffects
        if (!running) {
            addItem(ChatItem.Info(strings.permissionAgentStopped))
            return@collectEffects
        }
        item.chosen = option
        respond(
            item.requestId,
            JSONObject().put("outcome", JSONObject().put("outcome", "selected").put("optionId", option.id)),
        )
        emit(AcpEffect.NotifyChanged())
    }

    /** Cutuca o agente que ficou esperando aprovação fora de turno (agy). */
    fun continueStuck(nowEpochMs: Long = 0L): List<AcpEffect> = collectEffects {
        if (!running || !ready || busy) return@collectEffects
        sendMessage(strings.continuePrompt, emptyList(), nowEpochMs)
    }

    // ---- Mensagens e timers ----

    /** Processa uma mensagem JSON-RPC recebida do agente. */
    fun handle(json: JSONObject, nowElapsedMs: Long = 0L, nowEpochMs: Long = 0L): List<AcpEffect> = collectEffects {
        callbackElapsedMs = nowElapsedMs
        callbackEpochMs = nowEpochMs
        val method = json.optText("method")
        val hasId = json.has("id") && !json.isNull("id")
        when {
            method.isNotEmpty() && hasId -> handleRequest(json.get("id"), method, json.optJSONObject("params"), nowElapsedMs)
            method.isNotEmpty() -> when (method) {
                "session/update" -> handleUpdate(json.optJSONObject("params"), nowElapsedMs, nowEpochMs)
                ChildAgents.METHOD -> handleChildUpdate(json.optJSONObject("params"), nowElapsedMs)
                else -> Unit
            }
            hasId -> {
                val callback = pending.remove(json.optInt("id")) ?: return@collectEffects
                callback(json.optJSONObject("result") ?: if (json.has("result")) JSONObject() else null, json.optJSONObject("error"))
            }
        }
    }

    /** Responde erro ao agente caso um pedido dele lance exceção durante o processamento e destrava estado. */
    fun onHandleFailure(json: JSONObject): List<AcpEffect> = collectEffects {
        val hasMethod = json.optText("method").isNotEmpty()
        val hasId = json.has("id") && !json.isNull("id")
        if (hasMethod && hasId) {
            emit(
                AcpEffect.SendJson(
                    JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("id", json.get("id"))
                        .put("error", JSONObject().put("code", -32603).put("message", "Internal error")),
                ),
            )
            return@collectEffects
        }
        var unlocked = false
        if (!hasMethod && hasId && loadingHistory) {
            loadingHistory = false
            ready = true
            unlocked = true
        }
        if (busy || cancelling) {
            busy = false
            cancelling = false
            emit(AcpEffect.SetBusy(false))
            emit(AcpEffect.SetCancelling(false))
            finishDrafts(callbackEpochMs)
            markRunningToolsCancelled(callbackElapsedMs)
            unlocked = true
        }
        if (unlocked) {
            emit(AcpEffect.NotifyChanged())
            sendNext()
        }
    }

    /** Executa um temporizador apenas se o token ainda for o atual (não cancelado/substituído). */
    fun onTimer(token: AcpTimerToken, nowElapsedMs: Long = 0L, nowEpochMs: Long = 0L): List<AcpEffect> = collectEffects {
        if (!timers.consume(token)) return@collectEffects
        callbackElapsedMs = nowElapsedMs
        callbackEpochMs = nowEpochMs
        when (token.kind) {
            AcpTimerKind.INIT -> {
                if (ready) return@collectEffects
                addItem(ChatItem.Info(strings.initTimeout, isError = true))
                emit(AcpEffect.StopAgent)
                emit(AcpEffect.Attention(ChatAttention.FAILED))
            }
            AcpTimerKind.SESSION -> {
                if (ready) return@collectEffects
                addItem(ChatItem.Info(strings.sessionTimeout, isError = true))
                emit(AcpEffect.StopAgent)
                emit(AcpEffect.Attention(ChatAttention.FAILED))
            }
            AcpTimerKind.LOGIN -> {
                val card = loginCard ?: return@collectEffects
                if (card.state == ChatItem.Login.State.WORKING) {
                    card.state = ChatItem.Login.State.FAILED
                    card.message = strings.loginTimeout
                    emit(AcpEffect.NotifyChanged())
                }
            }
            AcpTimerKind.RESTORE -> {
                if (restoring == 0) return@collectEffects
                restoring = 0
                restoringModel = false
                if (ready && !loadingHistory && !catchUp.catchUpActive && queue.isNotEmpty()) sendNext()
            }
            AcpTimerKind.WATCH -> catchUp.onWatchTick(
                running = running,
                busy = busy,
                ready = ready,
                loadingHistory = loadingHistory,
                sessionId = sessionId,
                nowElapsedMs = nowElapsedMs,
            ) { id ->
                ready = false
                request("session/load", JSONObject().put("cwd", cwd).put("mcpServers", sessionServers()).put("sessionId", id)) { result, error ->
                    val shouldResume = catchUp.onCatchUpLoaded(
                        result = result,
                        error = error,
                        isStopped = isStopped(error),
                        nowElapsedMs = callbackElapsedMs,
                        parseConfig = ::parseConfig,
                    )
                    if (shouldResume) resumeAfterCatchUp(callbackElapsedMs, callbackEpochMs)
                }
            }
            AcpTimerKind.CATCH_UP_SETTLE -> {
                val replay = catchUp.onSettleTimer() ?: return@collectEffects
                catchUp.applyCatchUp(
                    replay = replay,
                    items = items,
                    tools = tools,
                    queueEmpty = queue.isEmpty(),
                    autoApprove = autoApprove(),
                    nowElapsedMs = nowElapsedMs,
                    finishDrafts = { finishDrafts(nowEpochMs) },
                    applyUpdate = { wrapped -> handleUpdate(wrapped, nowElapsedMs, nowEpochMs) },
                    addItem = ::addItem,
                )
                resumeAfterCatchUp(nowElapsedMs, nowEpochMs)
            }
            AcpTimerKind.CATCH_UP_TIMEOUT -> catchUp.onTimeoutTimer()
            AcpTimerKind.CATCH_UP_LIMIT -> catchUp.onLimitTimer()
        }
    }

    private fun resumeAfterCatchUp(nowElapsedMs: Long, nowEpochMs: Long) {
        ready = true
        if (pendingChildUpdates.isNotEmpty()) {
            val buffered = pendingChildUpdates.toList()
            pendingChildUpdates.clear()
            for ((childParams, atMs) in buffered) handleChildUpdate(childParams, atMs)
        }
        if (!watching && !catchUp.continueAfterCatchUp) autoCompactIfDue(nowEpochMs)
        emit(AcpEffect.NotifyChanged())
        sendNext()
        if (catchUp.continueAfterCatchUp) {
            catchUp.continueAfterCatchUp = false
            continueStuck(nowEpochMs)
        }
        if (catchUp.watchUntilMs != 0L && !timers.isActive(AcpTimerKind.WATCH)) catchUp.scheduleWatch(nowElapsedMs)
    }

    private fun handleRequest(id: Any, method: String, params: JSONObject?, nowElapsedMs: Long) {
        if (method != "session/request_permission" || params == null) {
            emit(
                AcpEffect.SendJson(
                    JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("id", id)
                        .put("error", JSONObject().put("code", -32601).put("message", "Method not found")),
                ),
            )
            return
        }
        val toolCall = params.optJSONObject("toolCall") ?: JSONObject()
        if (AcpParse.repeatedPermission(items, id) || id in autoAnswered) return
        val childId = AcpParse.permissionChildSession(toolCall)
        val childMetaTitle = AcpParse.permissionChildTitle(toolCall)
        val toolCallId = toolCall.optText("toolCallId")
        val known = tools[toolCallId] ?: tools[AcpParse.unprefixedToolId(toolCallId, childId)]
        val rawTitle = AcpParse.withoutChildPrefix(toolCall.optText("title"), childMetaTitle)
        val title = rawTitle.ifEmpty { known?.name ?: strings.defaultActionTitle }
        val summary = AcpParse.permissionSummary(toolCall).ifEmpty { known?.summary.orEmpty() }
        val parsed = AcpParse.permissionOptions(params.optJSONArray("options"))
        val auto = if (autoApprove() && !AutoApprove.isUserDecision(toolCall.optText("name"))) {
            AutoApprove.allowOnce(parsed)
        } else {
            null
        }
        if (auto != null) {
            autoAnswered += id
            respond(id, JSONObject().put("outcome", JSONObject().put("outcome", "selected").put("optionId", auto.id)))
            addItem(
                ChatItem.Info(
                    text = strings.autoApproved(title),
                    details = summary.takeIf { it.isNotEmpty() },
                ),
            )
            return
        }
        addItem(
            ChatItem.Permission(
                id,
                title,
                summary,
                parsed,
                toolName = toolCall.optText("name"),
                diff = DiffText.fromAcpContent(toolCall.optJSONArray("content")),
                workdir = AcpParse.permissionWorkdir(toolCall),
            ).apply {
                requestedAtMs = nowElapsedMs
                childSessionId = childId
                childTitle = childMetaTitle
            },
        )
    }

    private fun handleUpdate(params: JSONObject?, nowElapsedMs: Long, nowEpochMs: Long) {
        val update = params?.optJSONObject("update") ?: return
        val kind = update.optText("sessionUpdate")
        if (catchUp.interceptUpdate(kind, update, nowElapsedMs)) return
        if (((loadingHistory && skipReplay) || forking) && kind in REPLAYED) return
        when (kind) {
            "agent_message_chunk" -> handleAgentMessageChunk(update, nowEpochMs)
            "agent_thought_chunk" -> handleAgentThoughtChunk(update)
            "user_message_chunk" -> handleUserMessageChunk(update, nowEpochMs)
            "tool_call" -> handleToolCall(update, nowElapsedMs, nowEpochMs)
            "tool_call_update" -> handleToolCallUpdate(update, nowElapsedMs)
            "plan" -> handlePlanUpdate(update)
            "session_info_update" -> Unit
            "config_option_update" -> parseConfig(update)
            "usage_update" -> handleUsageUpdate(update)
            "available_commands_update" -> parseCommands(update)
            "current_mode_update" -> {
                val mode = configOptions.firstOrNull { it.source == AcpConfigOption.Source.MODE || it.category == "mode" }
                AcpParse.currentModeId(update)?.let {
                    mode?.current = it
                    emit(AcpEffect.SyncConfigOptions)
                    emit(AcpEffect.NotifyChanged())
                }
            }
            "notice" -> {
                finishAssistantDraft(nowEpochMs)
                thoughtDraft = null
                val text = listOf(update.optText("title"), update.optText("description"))
                    .filter { it.isNotEmpty() }
                    .joinToString(": ")
                if (text.isNotEmpty()) {
                    addItem(ChatItem.Info(text, isError = update.optText("severity") == "error"))
                }
            }
        }
    }

    private val draftText = StringBuilder()
    private val thoughtText = StringBuilder()
    private val userDraftText = StringBuilder()

    /** Materializa os buffers acumulados em streaming nos itens visíveis da conversa. */
    fun flushPendingText() {
        draft?.let { if (draftText.isNotEmpty() && it.text.length != draftText.length) it.text = draftText.toString() }
        thoughtDraft?.let { if (thoughtText.isNotEmpty() && it.text.length != thoughtText.length) it.text = thoughtText.toString() }
        userDraft?.let { current ->
            if (userDraftText.isNotEmpty() && current.text.length != userDraftText.length) {
                val at = items.lastIndexOf(current)
                if (at >= 0) {
                    val accumulated = userDraftText.toString()
                    val merged = ChatItem.User(accumulated, timestampMs = current.timestampMs).also {
                        it.auto = DanglingIntent.isReplayContinuation(
                            accumulated,
                            isCommandCodeReplay = loadingHistory && agentId == COMMAND_CODE_ID,
                        )
                    }
                    items[at] = merged
                    userDraft = merged
                }
            }
        }
    }

    private fun handleAgentMessageChunk(update: JSONObject, nowEpochMs: Long) {
        val text = AcpParse.contentText(update.optJSONObject("content")) ?: return
        if (isCommandCodeTasteNoise(text)) return
        if (userDraft != null || thoughtDraft != null) flushPendingText()
        userDraft = null
        userDraftText.setLength(0)
        thoughtDraft = null
        thoughtText.setLength(0)
        if (!busy && !loadingHistory && catchUp.watchUntilMs != 0L && text.isNotBlank()) catchUp.liveNews = true
        val messageId = update.optText("messageId").ifEmpty { null }
        val current = draft
        val continues = current != null && (items.lastOrNull() === current ||
            (messageId != null && messageId == draftMessageId && items.lastOrNull { it !is ChatItem.Thinking } === current))
        if (current == null || (messageId != null && messageId != draftMessageId) || !continues) {
            finishAssistantDraft(nowEpochMs)
            val ts = if (loadingHistory) 0L else nowEpochMs
            draftText.setLength(0)
            draftText.append(text)
            draft = ChatItem.Assistant(if (deferDraftFlush) "" else text, streaming = busy && !loadingHistory, timestampMs = ts).also {
                items += it
                trimActiveIfNeeded()
            }
            draftMessageId = messageId
        } else {
            draftText.append(text)
            if (!deferDraftFlush) current.text = draftText.toString()
        }
        emit(AcpEffect.NotifyChanged(throttle = true))
    }

    /**
     * O `cmd acp` do Command Code traduz avisos internos (`notice` de nível `warning`) em
     * `agent_message_chunk` com `\n<mensagem>\n`. O aprendizado de preferências em segundo plano
     * (`taste learning`) costuma falhar com `Bad Request` em conversas longas e vaza esse aviso
     * fora do turno como se fosse resposta do agente.
     */
    private fun isCommandCodeTasteNoise(text: String): Boolean {
        if (agentId != COMMAND_CODE_ID) return false
        val trimmed = text.trim()
        if (!trimmed.startsWith(TASTE_LEARNING_FAILED_PREFIX)) return false
        return (text.startsWith("\n") && text.endsWith("\n")) || !trimmed.contains('\n')
    }

    private fun handleAgentThoughtChunk(update: JSONObject) {
        val text = AcpParse.contentText(update.optJSONObject("content")) ?: return
        val current = thoughtDraft
        if (current != null && items.lastOrNull() === current) {
            thoughtText.append(text)
            if (!deferDraftFlush) current.text = thoughtText.toString()
        } else {
            if (current != null) flushPendingText()
            thoughtText.setLength(0)
            thoughtText.append(text)
            thoughtDraft = ChatItem.Thinking(if (deferDraftFlush) "" else text).also {
                items += it
                trimActiveIfNeeded()
            }
        }
        emit(AcpEffect.NotifyChanged(throttle = true))
    }

    private fun handleUserMessageChunk(update: JSONObject, nowEpochMs: Long) {
        finishAssistantDraft(nowEpochMs)
        if (thoughtDraft != null) flushPendingText()
        thoughtDraft = null
        thoughtText.setLength(0)
        val text = AcpParse.contentText(update.optJSONObject("content")) ?: return
        if (!loadingHistory && userDraft == null && items.lastOrNull { it is ChatItem.User }.let { it is ChatItem.User && it.text == text }) {
            return
        }
        val previous = userDraft?.takeIf { items.lastOrNull() === it }
        if (previous != null) {
            userDraftText.append(text)
            if (!deferDraftFlush) flushPendingText()
        } else {
            userDraftText.setLength(0)
            userDraftText.append(text)
            val merged = ChatItem.User(
                text,
                timestampMs = if (loadingHistory) 0L else nowEpochMs,
            ).also {
                it.auto = DanglingIntent.isReplayContinuation(
                    text,
                    isCommandCodeReplay = loadingHistory && agentId == COMMAND_CODE_ID,
                )
            }
            items += merged
            trimActiveIfNeeded()
            userDraft = merged
        }
        emit(AcpEffect.NotifyChanged(throttle = true))
    }

    private fun handleToolCall(update: JSONObject, nowElapsedMs: Long, nowEpochMs: Long) {
        finishAssistantDraft(nowEpochMs)
        userDraft = null
        thoughtDraft = null
        val id = update.optText("toolCallId")
        val title = update.optText("title")
        val tool = tools[id] ?: ChatItem.Tool(id, title, AcpParse.toolSummary(update)).also {
            it.toolName = AcpParse.toolName(update)
            it.kind = update.optText("kind")
            it.mark(ToolState.PENDING, nowElapsedMs)
            tools[id] = it
            pruneTools()
            items += it
            trimActiveIfNeeded()
            catchUp.turnTools += it
        }
        applyToolEffects(tool, update, nowElapsedMs)
    }

    private fun handleToolCallUpdate(update: JSONObject, nowElapsedMs: Long) {
        val tool = tools[update.optText("toolCallId")] ?: return
        update.optText("name").takeIf { it.isNotEmpty() }?.let { tool.toolName = it }
        update.optText("title").takeIf { it.isNotEmpty() }?.let { tool.name = it }
        update.optText("kind").takeIf { it.isNotEmpty() }?.let { tool.kind = it }
        AcpParse.toolSummary(update).takeIf { it.isNotEmpty() }?.let { tool.summary = it }
        applyToolEffects(tool, update, nowElapsedMs)
    }

    private fun applyToolEffects(tool: ChatItem.Tool, update: JSONObject, nowElapsedMs: Long) {
        ToolOutput.fromAcp(update)?.let { tool.output = it }
        applyStatus(tool, update, nowElapsedMs)
        applySubagent(tool, update)
        catchUp.noteSchedule(tool, update, loadingHistory, nowElapsedMs)
        catchUp.noteWaitAsync(tool, update)
        emit(AcpEffect.NotifyChanged())
    }

    private fun handlePlanUpdate(update: JSONObject) {
        val list = AcpParse.planEntries(update) ?: return
        val current = plan
        if (current != null && items.contains(current)) current.entries = list
        else plan = ChatItem.Plan(list).also { items += it }
        emit(AcpEffect.NotifyChanged())
    }

    private fun handleUsageUpdate(update: JSONObject) {
        AcpParse.contextUsage(update)?.let { usage ->
            contextUsage = usage
            emit(AcpEffect.SetContextUsage(usage))
            if (usage.used < ContextUsage.HIGH_TOKENS / 2) {
                highContextWarned = false
            } else if (!highContextWarned && !loadingHistory && !catchUp.catchUpActive && usage.used >= ContextUsage.HIGH_TOKENS) {
                highContextWarned = true
                addItem(ChatItem.Info(strings.contextHighTokens(usage.usedK), freshHandoff = true))
            }
        }
        emit(AcpEffect.NotifyChanged())
    }

    private val pendingChildUpdates = ArrayList<Pair<JSONObject, Long>>()

    private fun handleChildUpdate(params: JSONObject?, nowElapsedMs: Long) {
        params ?: return
        if (loadingHistory && skipReplay) return
        if (catchUp.catchUpActive) {
            if (pendingChildUpdates.size < MAX_TRACKED_TOOLS) pendingChildUpdates += params to nowElapsedMs
            return
        }
        val id = params.optText("childSessionId")
        val card = items.firstOrNull { it is ChatItem.Child && it.sessionId == id } as? ChatItem.Child
        val visible = if (card != null) ChildAgents.apply(card, params, nowElapsedMs) else ChildAgents.addCard(items, params, nowElapsedMs)
        if (visible) emit(AcpEffect.NotifyChanged(throttle = true))
    }

    private fun applyStatus(tool: ChatItem.Tool, update: JSONObject, nowElapsedMs: Long) {
        val wasDone = tool.done
        val next = AcpParse.statusState(update)
        if (next != null) {
            tool.mark(next, nowElapsedMs)
            if (!wasDone && !loadingHistory && !catchUp.catchUpActive) {
                when (next) {
                    // Depois do Parar, a falha das ações interrompidas é da parada, não do agente.
                    ToolState.FAILED -> if (!cancelling) recordCircuitFailure()
                    ToolState.DONE -> recordCircuitSuccess()
                    else -> Unit
                }
            }
        }
        if (loadingHistory && !tool.done) tool.mark(ToolState.DONE, nowElapsedMs)
    }

    private fun recordCircuitFailure() {
        turnHadFailure = true
        if (circuitBreaker.onFailure()) {
            addItem(
                ChatItem.Info(
                    text = strings.circuitBreaker,
                    stopTurn = true,
                    freshHandoff = true,
                    // Falhas seguidas muitas vezes são a cota acabando: outro agente fica a um toque.
                    handoff = true,
                    changeModel = true,
                ),
            )
        }
    }

    private fun recordCircuitSuccess() {
        turnHadFailure = false
        circuitBreaker.onSuccess()
    }

    private fun applySubagent(tool: ChatItem.Tool, update: JSONObject) {
        if (tool.toolName.lowercase() !in SUBAGENT_TOOLS) return
        AcpParse.subagentAgent(update).takeIf { it.isNotEmpty() }?.let { tool.subagent = it }
        AcpParse.subagentSession(update).takeIf { it.isNotEmpty() }?.let { tool.childSessionId = it }
        ChildAgents.refresh(items)
    }

    private fun finishAssistantDraft(nowEpochMs: Long) {
        draft?.let {
            if (draftText.isNotEmpty() && it.text.length != draftText.length) it.text = draftText.toString()
            if (it.streaming) {
                it.streaming = false
                it.timestampMs = nowEpochMs
            }
        }
        draft = null
        draftText.setLength(0)
    }

    private fun finishDrafts(nowEpochMs: Long) {
        flushPendingText()
        finishAssistantDraft(nowEpochMs)
        userDraft = null
        userDraftText.setLength(0)
        thoughtDraft = null
        thoughtText.setLength(0)
    }

    private fun markRunningToolsCancelled(nowElapsedMs: Long) {
        for (item in items) {
            if (item is ChatItem.Tool && (item.state == ToolState.RUNNING || item.state == ToolState.PENDING)) {
                item.mark(ToolState.CANCELLED, nowElapsedMs)
            }
        }
    }

    // ---- Helpers internos ----

    private fun trimActiveIfNeeded() {
        if (items.size > ChatMemory.TRIM_ABOVE_ACTIVE) {
            val removed = ChatMemory.trim(items, ChatMemory.KEEP_ACTIVE)
            if (removed > 0 && strings.chatTrimmed.isNotEmpty()) {
                items.add(0, ChatItem.Info(strings.chatTrimmed))
            }
        }
    }

    private fun addItem(item: ChatItem) {
        items += item
        trimActiveIfNeeded()
        onItemAdded?.invoke(item)
        emit(AcpEffect.NotifyChanged())
        when (item) {
            is ChatItem.Permission -> emit(AcpEffect.Attention(ChatAttention.PERMISSION))
            is ChatItem.Login -> emit(AcpEffect.Attention(ChatAttention.LOGIN))
            else -> Unit
        }
    }

    private fun dropQueue() {
        for (next in queue) {
            next.item.queued = false
            next.item.dropped = true
        }
        queue.clear()
    }

    private fun setBusyState(value: Boolean) {
        busy = value
        if (value) silentTurn = false
        emit(AcpEffect.SetBusy(value))
    }

    private fun setInterruptedState(value: Boolean) {
        interrupted = value
        emit(AcpEffect.SetInterrupted(value))
    }

    private fun usageLimitInfo(limit: AcpParse.UsageLimit, error: JSONObject?): ChatItem.Info = ChatItem.Info(
        text = strings.usageLimitText(limit),
        changeModel = true,
        handoff = true,
        isError = true,
        details = error?.optText("message")?.takeIf { it.isNotBlank() },
        url = if (limit == AcpParse.UsageLimit.FREE) OPENCODE_GO_URL else null,
        urlLabel = if (limit == AcpParse.UsageLimit.FREE) strings.goLinkLabel else null,
    )

    private fun friendlyError(error: JSONObject?): String {
        if (AcpParse.isAuthError(error)) return strings.loginHint
        return AcpParse.errorDetail(error).ifEmpty { strings.genericErrorWithHint }
    }

    private fun request(method: String, params: JSONObject, callback: (JSONObject?, JSONObject?) -> Unit) {
        if (!running) {
            callback(null, stoppedError())
            return
        }
        val id = nextId++
        pending[id] = callback
        emit(AcpEffect.SendJson(JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params)))
    }

    private fun stoppedError(): JSONObject =
        JSONObject().put("message", strings.agentStopped).put(STOPPED, true)

    private fun isStopped(error: JSONObject?): Boolean = error?.optBoolean(STOPPED) == true

    private fun notify(method: String, params: JSONObject) =
        emit(AcpEffect.SendJson(JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params)))

    private fun respond(id: Any, result: JSONObject) =
        emit(AcpEffect.SendJson(JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)))

    private fun emit(effect: AcpEffect) {
        currentEffects?.add(effect)
    }

    private inline fun collectEffects(block: () -> Unit): List<AcpEffect> {
        val outer = currentEffects
        if (outer != null) {
            block()
            return emptyList()
        }
        val list = mutableListOf<AcpEffect>()
        currentEffects = list
        try {
            block()
        } finally {
            currentEffects = null
        }
        return list
    }

    /** Leitura segura em JVM e Android (trata `JSONObject.NULL` como vazio). */
    private fun JSONObject?.optText(key: String): String {
        val value = this?.opt(key) ?: return ""
        return if (value === JSONObject.NULL) "" else value.toString()
    }

    /** Mantém o mapa de ferramentas limitado em sessões longas, descartando chamadas já encerradas mais antigas. */
    private fun pruneTools() {
        if (tools.size <= MAX_TRACKED_TOOLS) return
        val it = tools.entries.iterator()
        while (it.hasNext() && tools.size > MAX_TRACKED_TOOLS) {
            val entry = it.next()
            if (entry.value.state == ToolState.DONE || entry.value.state == ToolState.FAILED) {
                it.remove()
            }
        }
        // Se ainda passar muito do teto (ex.: ferramentas sem fim), poda as mais antigas.
        val fallback = tools.entries.iterator()
        while (fallback.hasNext() && tools.size > MAX_TRACKED_TOOLS * 2) {
            fallback.next()
            fallback.remove()
        }
    }

    internal fun trackedToolCount(): Int = tools.size

    companion object {
        const val MAX_TRACKED_TOOLS = 200
        const val AGY_SKIP_PERMISSIONS = "--dangerously-skip-permissions"

        fun launchCommand(command: String, agentId: String, autoApprove: Boolean): String =
            if (agentId == AGY_ID && autoApprove && AGY_SKIP_PERMISSIONS !in command) "$command $AGY_SKIP_PERMISSIONS" else command

        val REMEMBERED = setOf("model", "thought_level", "mode")

        fun nextRestores(
            options: List<AcpConfigOption>,
            restored: MutableSet<String>,
            agentId: String,
            restoringModel: Boolean,
            savedValue: (category: String) -> String?,
        ): List<Pair<AcpConfigOption, String>> {
            if (agentId.isEmpty() || restoringModel) return emptyList()
            val model = options.firstOrNull { it.source == AcpConfigOption.Source.MODEL || it.category == "model" }
            if (model != null && restored.add(model.category)) {
                val saved = savedValue(model.category)
                if (saved != null && saved != model.current && model.choices.any { it.first == saved }) {
                    return listOf(model to saved)
                }
            }
            val batch = mutableListOf<Pair<AcpConfigOption, String>>()
            for (option in options) {
                if ((option.source != AcpConfigOption.Source.MODE && option.category !in REMEMBERED) || !restored.add(option.category)) continue
                val saved = savedValue(option.category) ?: continue
                if (saved != option.current && option.choices.any { it.first == saved }) batch += option to saved
            }
            return batch
        }

        const val OPENCODE_GO_URL = "https://opencode.ai/go"
        val REPLAYED = setOf(
            "agent_message_chunk", "agent_thought_chunk", "user_message_chunk", "tool_call", "tool_call_update", "plan",
        )
        const val CODEX_ID = "codex"
        const val STUCK_ROUNDS = 2
        const val OPENCODE_ID = "opencode"
        const val AGY_ID = "antigravity"
        const val COMMAND_CODE_ID = "command-code"
        const val WATCH_WINDOW_MS = 60 * 60_000L
        const val WEAK_WINDOW_MS = 2 * 60_000L
        const val WAIT_ASYNC_KEY = "WaitMsBeforeAsync"
        const val WATCH_FAST_MS = 5 * 60_000L
        const val WATCH_FAST_INTERVAL_MS = 15_000L
        const val WATCH_SLOW_INTERVAL_MS = 45_000L
        const val CATCH_UP_TIMEOUT_MS = 60_000L
        const val CATCH_UP_SETTLE_MS = 700L
        const val CATCH_UP_SETTLE_MAX_MS = 5_000L
        const val RESTORE_TIMEOUT_MS = 15_000L
        const val CATCH_UP_LIMIT_MS = 120_000L
        const val QUIET_ROUNDS = 3
        val SUBAGENT_TOOLS = setOf("subagent", "task")
        const val SCHEDULE_MARGIN_MS = 120_000L
        const val COMPACT_NAME = "compact"
        const val COMPACT_TEXT = "/compact"
        const val LIMITS_DELAY_MS = 1_000L
        const val LOGIN_TIMEOUT_MS = 120_000L
        const val INIT_TIMEOUT_MS = 120_000L
        const val SESSION_TIMEOUT_MS = 300_000L
        const val STOPPED = "jangadaStopped"

        private const val TASTE_LEARNING_FAILED_PREFIX = "taste learning failed:"
        private val AUTH_STDERR = Regex("auth|login|sign.?in|credential", RegexOption.IGNORE_CASE)
    }
}
