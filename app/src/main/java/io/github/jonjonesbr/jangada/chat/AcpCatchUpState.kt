package io.github.jonjonesbr.jangada.chat

import org.json.JSONObject

/**
 * Estado e transições da vigia e do alcance (catch-up) do agy depois do turno, sem Android.
 * Controla janela de vigia, buffer de replay, assentamento, tempo limite, ações presas e
 * preservação de [scheduleKeepUntilMs].
 */
internal class AcpCatchUpState(
    private val agentId: String,
    private val strings: AcpStrings,
    private val timers: AcpTimerTracker,
    private val emit: (AcpEffect) -> Unit,
) {
    /** Até quando (elapsedRealtime) a vigia segue armada; 0 = desarmada. */
    @Volatile var watchUntilMs: Long = 0L
        private set

    /** Hora em que a vigia foi armada (os primeiros minutos têm intervalo menor). */
    var watchArmedAtMs: Long = 0L
        private set

    /** Nível atual da vigia (quando armada). */
    @Volatile var watchLevel: AcpCatchUp.Level = AcpCatchUp.Level.NONE
        private set

    /** Alcances seguidos sem novidade. */
    var quietRounds: Int = 0
        private set

    /** Alcance em andamento: o load foi pedido e o replay é guardado, sem ir para a tela. */
    @Volatile var catchUpActive: Boolean = false
        private set

    /** O load do alcance já respondeu e o resto do replay ainda pode chegar. */
    var catchUpSettling: Boolean = false
        private set

    /** O load do alcance passou do tempo limite e ainda não respondeu. */
    @Volatile var catchUpStale: Boolean = false
        private set

    /** Até quando o assentamento espera o replay terminar. */
    var catchUpSettleLimitMs: Long = 0L
        private set

    /** Updates do replay do alcance em andamento. */
    val catchUpBuffer: MutableList<JSONObject> = mutableListOf()

    /** Mensagem do agente que chegou ao vivo, fora de turno e fora do alcance, com a vigia armada. */
    var liveNews: Boolean = false

    /** Prazo do sono por agendamento do agente (schedule); a vigia não mexe nele ao desarmar. */
    var scheduleKeepUntilMs: Long = 0L
        private set

    /** Prazo combinado mantido em ProcessChat.keepAwakeUntilMs. */
    var keepAwakeUntilMs: Long = 0L
        private set

    /** Ações criadas no turno atual; no fim do turno decidem se a vigia arma. */
    val turnTools: MutableList<ChatItem.Tool> = mutableListOf()

    /** Ids das ações cujo rawInput trouxe WaitMsBeforeAsync. */
    val waitAsyncIds: HashSet<String> = HashSet()

    /** Quantos alcances seguidos cada ação ficou pendente. */
    val pendingRounds: HashMap<String, Int> = HashMap()

    /** Ações que já geraram o aviso de espera de aprovação. */
    val stuckNoticed: HashSet<String> = HashSet()

    /** Pedido de Continuar feito durante o alcance, para sair quando o chat ficar pronto. */
    var continueAfterCatchUp: Boolean = false

    /** Vigia forte armada: a faixa de status mostra que o agente segue com algo em segundo plano. */
    val watching: Boolean get() = watchUntilMs != 0L && watchLevel == AcpCatchUp.Level.STRONG

    fun resetForStart() {
        pendingRounds.clear()
        stuckNoticed.clear()
        continueAfterCatchUp = false
        waitAsyncIds.clear()
        turnTools.clear()
        liveNews = false
        scheduleKeepUntilMs = 0L
        updateKeepAwake(0L)
    }

    fun resetForStop() {
        disarm()
        scheduleKeepUntilMs = 0L
        updateKeepAwake(0L)
        catchUpActive = false
        catchUpSettling = false
        catchUpStale = false
        catchUpBuffer.clear()
        timers.cancel(AcpTimerKind.CATCH_UP_TIMEOUT)
        timers.cancel(AcpTimerKind.CATCH_UP_SETTLE)
        timers.cancel(AcpTimerKind.CATCH_UP_LIMIT)
        emit(AcpEffect.CancelTimer(AcpTimerKind.CATCH_UP_TIMEOUT))
        emit(AcpEffect.CancelTimer(AcpTimerKind.CATCH_UP_SETTLE))
        emit(AcpEffect.CancelTimer(AcpTimerKind.CATCH_UP_LIMIT))
    }

    /** Nível de uma ação do turno. */
    fun levelOf(tool: ChatItem.Tool): AcpCatchUp.Level = AcpCatchUp.levelOf(tool, tool.id in waitAsyncIds)

    /** Guarda os ids das ações que o agy mandou em segundo plano (WaitMsBeforeAsync). */
    fun noteWaitAsync(tool: ChatItem.Tool, update: JSONObject) {
        if (update.optJSONObject("rawInput")?.has(AcpStateMachine.WAIT_ASYNC_KEY) == true) {
            waitAsyncIds += tool.id
        }
    }

    /** `schedule` do agy: impede que o chat durma antes de o agente se acordar. */
    fun noteSchedule(tool: ChatItem.Tool, update: JSONObject, loadingHistory: Boolean, nowElapsedMs: Long) {
        if (loadingHistory || tool.toolName.lowercase() != "schedule") return
        val seconds = AcpParse.scheduleSeconds(update)
        if (seconds <= 0) return
        val until = nowElapsedMs + seconds * 1000L + AcpStateMachine.SCHEDULE_MARGIN_MS
        if (until > scheduleKeepUntilMs) scheduleKeepUntilMs = until
        if (until > keepAwakeUntilMs) updateKeepAwake(until)
    }

    /** Fim de turno bem-sucedido: arma a vigia quando alguma ação do agy pode seguir depois. */
    fun armAfterTurn(canLoad: Boolean, running: Boolean, nowElapsedMs: Long) {
        if (agentId != AcpStateMachine.AGY_ID || !canLoad || !running) return
        val level = AcpCatchUp.turnLevel(turnTools.map { levelOf(it) })
        if (level == AcpCatchUp.Level.NONE) return
        val who = turnTools.firstOrNull { levelOf(it) == level }
        emit(AcpEffect.LogInfo("Alcance armado: nível=$level, ação=${who?.toolName}"))
        armWatch(nowElapsedMs, level)
    }

    /** Arma ou estende a vigia no [level]. Nível forte sobrepõe o fraco. */
    fun armWatch(nowElapsedMs: Long, level: AcpCatchUp.Level) {
        val before = watching
        if (watchUntilMs == 0L) {
            watchArmedAtMs = nowElapsedMs
            quietRounds = 0
            watchLevel = level
        } else if (level == AcpCatchUp.Level.STRONG && watchLevel != AcpCatchUp.Level.STRONG) {
            watchLevel = AcpCatchUp.Level.STRONG
            watchArmedAtMs = nowElapsedMs
        }
        extendWatch(
            nowElapsedMs,
            if (watchLevel == AcpCatchUp.Level.STRONG) AcpStateMachine.WATCH_WINDOW_MS else AcpStateMachine.WEAK_WINDOW_MS,
        )
        if (!timers.isActive(AcpTimerKind.WATCH)) scheduleWatch(nowElapsedMs)
        if (watching != before) emit(AcpEffect.NotifyChanged())
    }

    private fun extendWatch(nowElapsedMs: Long, windowMs: Long) {
        watchUntilMs = nowElapsedMs + windowMs
        if (watchUntilMs > keepAwakeUntilMs) updateKeepAwake(watchUntilMs)
    }

    fun scheduleWatch(nowElapsedMs: Long) {
        timers.cancel(AcpTimerKind.WATCH)
        emit(AcpEffect.CancelTimer(AcpTimerKind.WATCH))
        val delay = when {
            watchLevel == AcpCatchUp.Level.WEAK -> AcpStateMachine.WATCH_FAST_INTERVAL_MS
            nowElapsedMs - watchArmedAtMs < AcpStateMachine.WATCH_FAST_MS -> AcpStateMachine.WATCH_FAST_INTERVAL_MS
            else -> AcpStateMachine.WATCH_SLOW_INTERVAL_MS
        }
        val token = timers.arm(AcpTimerKind.WATCH)
        emit(AcpEffect.ScheduleTimer(token, delay))
    }

    /** Desarma a vigia preservando [scheduleKeepUntilMs]. */
    fun disarm() {
        val was = watching
        watchUntilMs = 0L
        watchLevel = AcpCatchUp.Level.NONE
        liveNews = false
        timers.cancel(AcpTimerKind.WATCH)
        emit(AcpEffect.CancelTimer(AcpTimerKind.WATCH))
        if (keepAwakeUntilMs != scheduleKeepUntilMs) updateKeepAwake(scheduleKeepUntilMs)
        if (was) emit(AcpEffect.NotifyChanged())
    }

    /** Vigia forte cai para fraca (janela curta, sem faixa de status). */
    fun weaken(nowElapsedMs: Long) {
        val was = watching
        watchLevel = AcpCatchUp.Level.WEAK
        watchArmedAtMs = nowElapsedMs
        quietRounds = 0
        watchUntilMs = nowElapsedMs + AcpStateMachine.WEAK_WINDOW_MS
        updateKeepAwake(maxOf(scheduleKeepUntilMs, watchUntilMs))
        if (was) emit(AcpEffect.NotifyChanged())
    }

    /**
     * Disparo da vigia: encerra se parou/expirou; reprograma se ocupado/não pronto; senão inicia o alcance.
     */
    fun onWatchTick(
        running: Boolean,
        busy: Boolean,
        ready: Boolean,
        loadingHistory: Boolean,
        sessionId: String?,
        nowElapsedMs: Long,
        startLoad: (String) -> Unit,
    ) {
        if (watchUntilMs == 0L) return
        if (!running || nowElapsedMs >= watchUntilMs) {
            disarm()
            return
        }
        if (busy || !ready || loadingHistory || catchUpActive || catchUpStale || sessionId == null) {
            scheduleWatch(nowElapsedMs)
            return
        }
        catchUpActive = true
        catchUpSettling = false
        catchUpBuffer.clear()
        val token = timers.arm(AcpTimerKind.CATCH_UP_TIMEOUT)
        emit(AcpEffect.ScheduleTimer(token, AcpStateMachine.CATCH_UP_TIMEOUT_MS))
        startLoad(sessionId)
    }

    /** Trata update durante o alcance; devolve true se consumido (buffered ou descartado por stale). */
    fun interceptUpdate(kind: String, update: JSONObject, nowElapsedMs: Long): Boolean {
        if (catchUpActive && kind in AcpStateMachine.REPLAYED) {
            catchUpBuffer.add(update)
            if (catchUpSettling) settleCatchUp(nowElapsedMs)
            return true
        }
        if (catchUpStale && kind in AcpStateMachine.REPLAYED) return true
        return false
    }

    /** (Re)programa o assentamento do replay do alcance. */
    fun settleCatchUp(nowElapsedMs: Long) {
        timers.cancel(AcpTimerKind.CATCH_UP_SETTLE)
        emit(AcpEffect.CancelTimer(AcpTimerKind.CATCH_UP_SETTLE))
        val left = catchUpSettleLimitMs - nowElapsedMs
        val token = timers.arm(AcpTimerKind.CATCH_UP_SETTLE)
        emit(AcpEffect.ScheduleTimer(token, minOf(AcpStateMachine.CATCH_UP_SETTLE_MS, left).coerceAtLeast(0L)))
    }

    /**
     * Resposta do `session/load` do alcance. Devolve true se o fluxo deve chamar `resumeAfterCatchUp`
     * imediatamente (erro ou resposta atrasada de alcance stale).
     */
    fun onCatchUpLoaded(
        result: JSONObject?,
        error: JSONObject?,
        isStopped: Boolean,
        nowElapsedMs: Long,
        parseConfig: (JSONObject) -> Unit,
    ): Boolean {
        if (!catchUpActive) {
            if (catchUpStale) {
                catchUpStale = false
                timers.cancel(AcpTimerKind.CATCH_UP_LIMIT)
                emit(AcpEffect.CancelTimer(AcpTimerKind.CATCH_UP_LIMIT))
                if (error == null) result?.let(parseConfig)
                return true
            }
            return false
        }
        timers.cancel(AcpTimerKind.CATCH_UP_TIMEOUT)
        emit(AcpEffect.CancelTimer(AcpTimerKind.CATCH_UP_TIMEOUT))
        if (error != null) {
            catchUpActive = false
            catchUpBuffer.clear()
            if (isStopped) return false
            disarm()
            return true
        }
        result?.let(parseConfig)
        catchUpSettling = true
        catchUpSettleLimitMs = nowElapsedMs + AcpStateMachine.CATCH_UP_SETTLE_MAX_MS
        settleCatchUp(nowElapsedMs)
        return false
    }

    /** Assentamento terminou: retorna os updates acumulados para aplicação, ou null se não estava assentando. */
    fun onSettleTimer(): List<JSONObject>? {
        if (!catchUpActive || !catchUpSettling) return null
        catchUpActive = false
        catchUpSettling = false
        val replay = catchUpBuffer.toList()
        catchUpBuffer.clear()
        return replay
    }

    /** Tempo limite inicial do load do alcance: entra em estado stale e agenda o limite final. */
    fun onTimeoutTimer() {
        if (!catchUpActive) return
        catchUpActive = false
        catchUpBuffer.clear()
        catchUpStale = true
        val token = timers.arm(AcpTimerKind.CATCH_UP_LIMIT)
        emit(AcpEffect.ScheduleTimer(token, AcpStateMachine.CATCH_UP_LIMIT_MS - AcpStateMachine.CATCH_UP_TIMEOUT_MS))
    }

    /** Limite final do load atrasado: coloca o agente para dormir em silêncio. */
    fun onLimitTimer() {
        if (!catchUpStale) return
        catchUpStale = false
        emit(AcpEffect.PutToSleep)
    }

    /** Aplica os updates novos do alcance e atualiza a vigia. */
    fun applyCatchUp(
        replay: List<JSONObject>,
        items: MutableList<ChatItem>,
        tools: HashMap<String, ChatItem.Tool>,
        queueEmpty: Boolean,
        autoApprove: Boolean,
        nowElapsedMs: Long,
        finishDrafts: () -> Unit,
        applyUpdate: (JSONObject) -> Unit,
        addItem: (ChatItem) -> Unit,
    ) {
        for (tool in items.filterIsInstance<ChatItem.Tool>()) tools.putIfAbsent(tool.id, tool)
        val known = tools.keys.toSet()
        val texts = items.filterIsInstance<ChatItem.Assistant>().map { it.text }
        val plan = AcpCatchUp.plan(replay, known, texts)
        val live = liveNews
        finishDrafts()
        for (update in plan.toApply) applyUpdate(JSONObject().put("update", update))
        liveNews = false
        finishDrafts()
        noteStuckTools(items, autoApprove, addItem)
        val newMessages = plan.newMessages || live
        val hasNew = plan.hasNew || live
        quietRounds = if (hasNew) 0 else quietRounds + 1
        val newLevel = AcpCatchUp.turnLevel(turnTools.filter { it.id in plan.newToolIds }.map { levelOf(it) })
        if (newLevel != AcpCatchUp.Level.NONE && watchUntilMs != 0L) armWatch(nowElapsedMs, newLevel)
        val strongOpen = turnTools.any { levelOf(it) == AcpCatchUp.Level.STRONG && !it.done }
        val anyOpen = turnTools.any { levelOf(it) != AcpCatchUp.Level.NONE && !it.done }
        when (AcpCatchUp.afterCatchUp(watchLevel, newMessages, strongOpen, newLevel, quietRounds, anyOpen, AcpStateMachine.QUIET_ROUNDS)) {
            AcpCatchUp.Next.KEEP -> Unit
            AcpCatchUp.Next.WEAKEN -> weaken(nowElapsedMs)
            AcpCatchUp.Next.DISARM -> disarm()
        }
        if (hasNew && queueEmpty) emit(AcpEffect.Attention(ChatAttention.FINISHED))
    }

    /** Detecta ações pendentes presas sem cartão de permissão após [AcpStateMachine.STUCK_ROUNDS]. */
    fun noteStuckTools(items: List<ChatItem>, autoApprove: Boolean, addItem: (ChatItem) -> Unit) {
        val awaiting = items.filterIsInstance<ChatItem.Tool>().filter { it.state == ToolState.PENDING }
        pendingRounds.keys.retainAll(awaiting.map { it.id }.toSet())
        val permissionOpen = items.any { it is ChatItem.Permission && it.chosen == null }
        for (tool in awaiting) {
            val rounds = (pendingRounds[tool.id] ?: 0) + 1
            pendingRounds[tool.id] = rounds
            if (rounds < AcpStateMachine.STUCK_ROUNDS || permissionOpen || !stuckNoticed.add(tool.id)) continue
            val what = tool.summary.ifBlank { tool.name }.take(120)
            if (autoApprove) {
                addItem(ChatItem.Info(strings.stuckAuto(what)))
                continueAfterCatchUp = true
            } else {
                addItem(ChatItem.Info(strings.stuckWaiting(what), continueAgent = true))
                emit(AcpEffect.Attention(ChatAttention.PERMISSION))
            }
            return
        }
    }

    private fun updateKeepAwake(untilMs: Long) {
        keepAwakeUntilMs = untilMs
        emit(AcpEffect.SetKeepAwakeUntil(untilMs))
    }
}
