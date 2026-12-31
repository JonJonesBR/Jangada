package io.github.jonjonesbr.jangada.chat

import org.json.JSONObject

private const val TASTE_LEARNING_FAILED_PREFIX = "taste learning failed:"

internal fun AcpStateMachine.handleRequest(id: Any, method: String, params: JSONObject?, nowElapsedMs: Long) {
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

internal fun AcpStateMachine.handleUpdate(params: JSONObject?, nowElapsedMs: Long, nowEpochMs: Long) {
    val update = params?.optJSONObject("update") ?: return
    val kind = update.optText("sessionUpdate")
    if (catchUp.interceptUpdate(kind, update, nowElapsedMs)) return
    if (((loadingHistory && skipReplay) || forking) && kind in AcpStateMachine.REPLAYED) return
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

/** Materializa os buffers acumulados em streaming nos itens visíveis da conversa. */
internal fun AcpStateMachine.flushPendingText() {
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
                        isCommandCodeReplay = loadingHistory && agentId == AcpStateMachine.COMMAND_CODE_ID,
                    )
                }
                items[at] = merged
                userDraft = merged
            }
        }
    }
}

private fun AcpStateMachine.handleAgentMessageChunk(update: JSONObject, nowEpochMs: Long) {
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
private fun AcpStateMachine.isCommandCodeTasteNoise(text: String): Boolean {
    if (agentId != AcpStateMachine.COMMAND_CODE_ID) return false
    val trimmed = text.trim()
    if (!trimmed.startsWith(TASTE_LEARNING_FAILED_PREFIX)) return false
    return (text.startsWith("\n") && text.endsWith("\n")) || !trimmed.contains('\n')
}

private fun AcpStateMachine.handleAgentThoughtChunk(update: JSONObject) {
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

private fun AcpStateMachine.handleUserMessageChunk(update: JSONObject, nowEpochMs: Long) {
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
                isCommandCodeReplay = loadingHistory && agentId == AcpStateMachine.COMMAND_CODE_ID,
            )
        }
        items += merged
        trimActiveIfNeeded()
        userDraft = merged
    }
    emit(AcpEffect.NotifyChanged(throttle = true))
}

private fun AcpStateMachine.handleToolCall(update: JSONObject, nowElapsedMs: Long, nowEpochMs: Long) {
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

private fun AcpStateMachine.handleToolCallUpdate(update: JSONObject, nowElapsedMs: Long) {
    val tool = tools[update.optText("toolCallId")] ?: return
    update.optText("name").takeIf { it.isNotEmpty() }?.let { tool.toolName = it }
    update.optText("title").takeIf { it.isNotEmpty() }?.let { tool.name = it }
    update.optText("kind").takeIf { it.isNotEmpty() }?.let { tool.kind = it }
    AcpParse.toolSummary(update).takeIf { it.isNotEmpty() }?.let { tool.summary = it }
    applyToolEffects(tool, update, nowElapsedMs)
}

private fun AcpStateMachine.applyToolEffects(tool: ChatItem.Tool, update: JSONObject, nowElapsedMs: Long) {
    ToolOutput.fromAcp(update)?.let { tool.output = it }
    applyStatus(tool, update, nowElapsedMs)
    applySubagent(tool, update)
    catchUp.noteSchedule(tool, update, loadingHistory, nowElapsedMs)
    catchUp.noteWaitAsync(tool, update)
    emit(AcpEffect.NotifyChanged())
}

private fun AcpStateMachine.handlePlanUpdate(update: JSONObject) {
    val list = AcpParse.planEntries(update) ?: return
    val current = plan
    if (current != null && items.contains(current)) current.entries = list
    else plan = ChatItem.Plan(list).also { items += it }
    emit(AcpEffect.NotifyChanged())
}

private fun AcpStateMachine.handleUsageUpdate(update: JSONObject) {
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

internal fun AcpStateMachine.handleChildUpdate(params: JSONObject?, nowElapsedMs: Long) {
    params ?: return
    if (loadingHistory && skipReplay) return
    if (catchUp.catchUpActive) {
        if (pendingChildUpdates.size < AcpStateMachine.MAX_TRACKED_TOOLS) pendingChildUpdates += params to nowElapsedMs
        return
    }
    val id = params.optText("childSessionId")
    val card = items.firstOrNull { it is ChatItem.Child && it.sessionId == id } as? ChatItem.Child
    val visible = if (card != null) ChildAgents.apply(card, params, nowElapsedMs) else ChildAgents.addCard(items, params, nowElapsedMs)
    if (visible) emit(AcpEffect.NotifyChanged(throttle = true))
}

private fun AcpStateMachine.applyStatus(tool: ChatItem.Tool, update: JSONObject, nowElapsedMs: Long) {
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

internal fun AcpStateMachine.recordCircuitFailure() {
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

internal fun AcpStateMachine.recordCircuitSuccess() {
    turnHadFailure = false
    circuitBreaker.onSuccess()
}

private fun AcpStateMachine.applySubagent(tool: ChatItem.Tool, update: JSONObject) {
    if (tool.toolName.lowercase() !in AcpStateMachine.SUBAGENT_TOOLS) return
    AcpParse.subagentAgent(update).takeIf { it.isNotEmpty() }?.let { tool.subagent = it }
    AcpParse.subagentSession(update).takeIf { it.isNotEmpty() }?.let { tool.childSessionId = it }
    ChildAgents.refresh(items)
}

private fun AcpStateMachine.finishAssistantDraft(nowEpochMs: Long) {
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

internal fun AcpStateMachine.finishDrafts(nowEpochMs: Long) {
    flushPendingText()
    finishAssistantDraft(nowEpochMs)
    userDraft = null
    userDraftText.setLength(0)
    thoughtDraft = null
    thoughtText.setLength(0)
}

internal fun AcpStateMachine.markRunningToolsCancelled(nowElapsedMs: Long) {
    for (item in items) {
        if (item is ChatItem.Tool && (item.state == ToolState.RUNNING || item.state == ToolState.PENDING)) {
            item.mark(ToolState.CANCELLED, nowElapsedMs)
        }
    }
}
