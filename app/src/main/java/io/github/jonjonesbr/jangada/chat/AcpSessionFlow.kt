package io.github.jonjonesbr.jangada.chat

import org.json.JSONArray
import org.json.JSONObject

private val AUTH_STDERR = Regex("auth|login|sign.?in|credential", RegexOption.IGNORE_CASE)

// ---- Ciclo de vida e handshake ----

/** Prepara o estado para subir um novo processo do agente. */
internal fun AcpStateMachine.prepareStart(resume: String? = null, previousSameSessionItems: List<ChatItem> = emptyList()): List<AcpEffect> = collectEffects {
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
internal fun AcpStateMachine.sendInitialize(
    resume: String? = null,
    historyOnly: ((Boolean) -> Unit)? = null,
): List<AcpEffect> = collectEffects {
    val capabilities = JSONObject()
        .put("fs", JSONObject().put("readTextFile", false).put("writeTextFile", false))
        .put("terminal", false)
        .put("auth", JSONObject().put("terminal", true))
    if (agentId == AcpStateMachine.OPENCODE_ID) capabilities.put("_meta", JSONObject().put(ChildAgents.CAPABILITY, true))
    if (agentId == AcpStateMachine.CODEX_ID) capabilities.put("session", JSONObject().put("notices", JSONObject()))
    val initToken = timers.arm(AcpTimerKind.INIT)
    emit(AcpEffect.ScheduleTimer(initToken, AcpStateMachine.INIT_TIMEOUT_MS))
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
internal fun AcpStateMachine.readSession(id: String, callback: (List<ChatItem>?) -> Unit): List<AcpEffect> = collectEffects {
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
internal fun AcpStateMachine.start(resume: String? = null, previousSameSessionItems: List<ChatItem> = emptyList()): List<AcpEffect> = collectEffects {
    prepareStart(resume, previousSameSessionItems)
    sendInitialize(resume)
}

internal fun AcpStateMachine.sessionServers(): JSONArray =
    mcpServers(mcpCapabilities?.optBoolean("http") == true, mcpCapabilities?.optBoolean("sse") == true)

internal fun AcpStateMachine.openSession(resume: String?) {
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

internal fun AcpStateMachine.newSession(forgot: Boolean = false) {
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

internal fun AcpStateMachine.becomeReady() {
    clearSessionTimeout()
    ready = true
    emit(AcpEffect.NotifyChanged())
    emit(AcpEffect.RefreshLimits())
    sendNext()
}

internal fun AcpStateMachine.armSessionTimeout() {
    clearSessionTimeout()
    val token = timers.arm(AcpTimerKind.SESSION)
    emit(AcpEffect.ScheduleTimer(token, sessionTimeoutMs()))
}

internal fun AcpStateMachine.clearSessionTimeout() {
    timers.cancel(AcpTimerKind.SESSION)
    emit(AcpEffect.CancelTimer(AcpTimerKind.SESSION))
}

internal fun AcpStateMachine.requireLogin(resume: String?) {
    clearSessionTimeout()
    resumeAfterLogin = resume
    if (loginCard?.state == ChatItem.Login.State.WAITING) return
    val options = authOptions.ifEmpty {
        listOf(AuthOption("screen", "", "", AuthOption.Kind.AGENT_SCREEN))
    }
    loginCard = ChatItem.Login(options).also { addItem(it) }
}

/** Login pedido pelo app ao agente (`authenticate`). */
internal fun AcpStateMachine.login(card: ChatItem.Login, option: AuthOption): List<AcpEffect> = collectEffects {
    if (option.kind != AuthOption.Kind.AGENT) return@collectEffects
    card.state = ChatItem.Login.State.WORKING
    card.message = null
    emit(AcpEffect.NotifyChanged())
    timers.cancel(AcpTimerKind.LOGIN)
    emit(AcpEffect.CancelTimer(AcpTimerKind.LOGIN))
    val token = timers.arm(AcpTimerKind.LOGIN)
    emit(AcpEffect.ScheduleTimer(token, AcpStateMachine.LOGIN_TIMEOUT_MS))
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
internal fun AcpStateMachine.cancelLogin(card: ChatItem.Login): List<AcpEffect> = collectEffects {
    if (card.state != ChatItem.Login.State.WORKING) return@collectEffects
    timers.cancel(AcpTimerKind.LOGIN)
    emit(AcpEffect.CancelTimer(AcpTimerKind.LOGIN))
    card.state = ChatItem.Login.State.WAITING
    card.message = null
    emit(AcpEffect.NotifyChanged())
}

/** Encerra pendentes e limpa estado de execução quando o processo para. */
internal fun AcpStateMachine.onStopped(): List<AcpEffect> = collectEffects {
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
internal fun AcpStateMachine.onExited(code: Int, stderr: String, midTurn: Boolean): List<AcpEffect> = collectEffects {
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

/** Lista conversas anteriores suportadas por `session/list`. */
internal fun AcpStateMachine.listSessions(callback: (List<ChatHistory.Conversation>?) -> Unit): List<AcpEffect> = collectEffects {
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
internal fun AcpStateMachine.deleteSession(id: String, callback: (error: String?) -> Unit): List<AcpEffect> = collectEffects {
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
internal fun AcpStateMachine.forkSession(callback: (error: String?) -> Unit = {}): List<AcpEffect> = collectEffects {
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
