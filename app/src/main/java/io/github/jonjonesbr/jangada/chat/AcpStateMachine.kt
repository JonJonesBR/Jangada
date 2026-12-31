package io.github.jonjonesbr.jangada.chat

import org.json.JSONArray
import org.json.JSONObject

/**
 * Máquina de estados e protocolo JSON-RPC do cliente ACP, totalmente pura (sem dependências Android).
 * Cada entrada recebe os instantes de relógio por parâmetro e devolve uma lista ordenada de [AcpEffect].
 */
internal class AcpStateMachine(
    internal val cwd: String,
    internal val appVersion: String,
    internal val agentId: String = "",
    val items: MutableList<ChatItem> = mutableListOf(),
    val queue: ArrayDeque<QueuedMessage> = ArrayDeque(),
    internal val strings: AcpStrings = DefaultAcpStrings(),
    internal val sessionTimeoutMs: () -> Long = { SESSION_TIMEOUT_MS },
    internal val autoCompactSetting: () -> String = { AutoCompact.DEFAULT },
    internal val concisionPrefix: () -> String = { "" },
    internal val openCodeEconomyMode: () -> String = { OpenCodeEconomy.OFF },
    internal val agyEconomy: () -> Boolean = { false },
    internal val agyLightModel: () -> Boolean = { false },
    internal val codexEconomy: () -> Boolean = { false },
    internal val codexLightModel: () -> Boolean = { false },
    internal val commandCodeEconomyMode: () -> String = { CommandCodeEconomy.OFF },
    internal val autoApprove: () -> Boolean = { false },
    internal val savedOptionDefault: (agentId: String, category: String) -> String? = { _, _ -> null },
    /** Item novo na conversa (a tela usa para persistir avisos efêmeros; ver [ChatNotices]). */
    internal val onItemAdded: ((ChatItem) -> Unit)? = null,
    /** Adia materialização de texto em streaming até [flushPendingText] (evita O(N²) em rajadas). */
    internal val deferDraftFlush: Boolean = false,
    /** Servidores MCP para as sessões; só a leitura de histórico não os abre. */
    internal val mcpServers: (http: Boolean, sse: Boolean) -> JSONArray = { _, _ -> JSONArray() },
) {
    internal val timers = AcpTimerTracker()
    private var currentEffects: MutableList<AcpEffect>? = null

    val catchUp: AcpCatchUpState = AcpCatchUpState(
        agentId = agentId,
        strings = strings,
        timers = timers,
        emit = ::emit,
    )

    @Volatile var sessionId: String? = null
        internal set
    val canResume: Boolean get() = canLoad && sessionId != null
    @Volatile var configOptions: List<AcpConfigOption> = emptyList()
        internal set
    @Volatile var canDelete: Boolean = false
        internal set
    @Volatile var canFork: Boolean = false
        internal set
    @Volatile var forking: Boolean = false
        internal set
    @Volatile var commands: List<SlashCommand> = emptyList()
        internal set

    @Volatile var ready: Boolean = false
        internal set
    @Volatile var loadingHistory: Boolean = false
        internal set
    @Volatile var running: Boolean = false
        internal set
    @Volatile var busy: Boolean = false
        internal set

    var silentTurn: Boolean = false
        internal set
    var cancelling: Boolean = false
        internal set
    var interrupted: Boolean = false
        internal set
    var contextUsage: ContextUsage? = null
        internal set

    internal var mcpCapabilities: JSONObject? = null
    var canLoad: Boolean = false
        internal set
    var canList: Boolean = false
        internal set
    var imageSupport: Boolean = false
        internal set
    var agentTitle: String? = null
        internal set

    var autoCompactArmed: Boolean = true
        internal set
    var highContextWarned: Boolean = false
        internal set
    var danglingRetries: Int = 0
        internal set

    @Volatile var restoring: Int = 0
        internal set
    var restoringModel: Boolean = false
        internal set
    var loginCard: ChatItem.Login? = null
        internal set
    var skipReplay: Boolean = false
        internal set
    var newConversation: Boolean = false
        internal set

    val watching: Boolean get() = catchUp.watching

    internal var nextId = 1
    internal val pending = HashMap<Int, (JSONObject?, JSONObject?) -> Unit>()
    internal val tools = LinkedHashMap<String, ChatItem.Tool>()
    internal val autoAnswered = HashSet<Any>()
    internal var draft: ChatItem.Assistant? = null
    internal var draftMessageId: String? = null
    internal var userDraft: ChatItem.User? = null
    internal var thoughtDraft: ChatItem.Thinking? = null
    internal var plan: ChatItem.Plan? = null
    internal var authOptions: List<AuthOption> = emptyList()
    internal var resumeAfterLogin: String? = null
    internal var exitShown = false
    internal var turnFrom = 0
    internal var concisionSent = false
    internal val restored = mutableSetOf<String>()
    internal val effortGuarded = mutableSetOf<String>()
    internal var choicesBeforeStop: Map<String, String> = emptyMap()
    internal val circuitBreaker = CircuitBreaker()
    internal var turnHadFailure = false
    internal var callbackElapsedMs = 0L
    internal var callbackEpochMs = 0L
    internal val draftText = StringBuilder()
    internal val thoughtText = StringBuilder()
    internal val userDraftText = StringBuilder()
    internal val pendingChildUpdates = ArrayList<Pair<JSONObject, Long>>()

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
                        parseConfig = { parseConfig(it) },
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

    // ---- Helpers internos ----

    internal fun trimActiveIfNeeded() {
        if (items.size > ChatMemory.TRIM_ABOVE_ACTIVE) {
            val removed = ChatMemory.trim(items, ChatMemory.KEEP_ACTIVE)
            if (removed > 0 && strings.chatTrimmed.isNotEmpty()) {
                items.add(0, ChatItem.Info(strings.chatTrimmed))
            }
        }
    }

    internal fun addItem(item: ChatItem) {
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

    internal fun dropQueue() {
        for (next in queue) {
            next.item.queued = false
            next.item.dropped = true
        }
        queue.clear()
    }

    internal fun setBusyState(value: Boolean) {
        busy = value
        if (value) silentTurn = false
        emit(AcpEffect.SetBusy(value))
    }

    internal fun setInterruptedState(value: Boolean) {
        interrupted = value
        emit(AcpEffect.SetInterrupted(value))
    }

    internal fun usageLimitInfo(limit: AcpParse.UsageLimit, error: JSONObject?): ChatItem.Info = ChatItem.Info(
        text = strings.usageLimitText(limit),
        changeModel = true,
        handoff = true,
        isError = true,
        details = error?.optText("message")?.takeIf { it.isNotBlank() },
        url = if (limit == AcpParse.UsageLimit.FREE) OPENCODE_GO_URL else null,
        urlLabel = if (limit == AcpParse.UsageLimit.FREE) strings.goLinkLabel else null,
    )

    internal fun friendlyError(error: JSONObject?): String {
        if (AcpParse.isAuthError(error)) return strings.loginHint
        return AcpParse.errorDetail(error).ifEmpty { strings.genericErrorWithHint }
    }

    internal fun request(method: String, params: JSONObject, callback: (JSONObject?, JSONObject?) -> Unit) {
        if (!running) {
            callback(null, stoppedError())
            return
        }
        val id = nextId++
        pending[id] = callback
        emit(AcpEffect.SendJson(JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params)))
    }

    internal fun stoppedError(): JSONObject =
        JSONObject().put("message", strings.agentStopped).put(STOPPED, true)

    internal fun isStopped(error: JSONObject?): Boolean = error?.optBoolean(STOPPED) == true

    internal fun notify(method: String, params: JSONObject) =
        emit(AcpEffect.SendJson(JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params)))

    internal fun respond(id: Any, result: JSONObject) =
        emit(AcpEffect.SendJson(JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)))

    internal fun emit(effect: AcpEffect) {
        currentEffects?.add(effect)
    }

    internal fun collectEffects(block: () -> Unit): List<AcpEffect> {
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

    /** Mantém o mapa de ferramentas limitado em sessões longas, descartando chamadas já encerradas mais antigas. */
    internal fun pruneTools() {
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
    }
}

/** Leitura segura em JVM e Android (trata `JSONObject.NULL` como vazio). */
internal fun JSONObject?.optText(key: String): String {
    val value = this?.opt(key) ?: return ""
    return if (value === JSONObject.NULL) "" else value.toString()
}

