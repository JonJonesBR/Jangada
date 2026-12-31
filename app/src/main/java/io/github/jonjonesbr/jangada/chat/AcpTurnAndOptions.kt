package io.github.jonjonesbr.jangada.chat

import org.json.JSONArray
import org.json.JSONObject

// ---- Fila, turno e opções ----

/** Enfileira ou envia a mensagem imediatamente quando o agente está pronto. */
internal fun AcpStateMachine.sendMessage(text: String, attachments: List<Attachment> = emptyList(), nowEpochMs: Long = 0L): List<AcpEffect> =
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

internal fun AcpStateMachine.sendNext() {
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

private fun AcpStateMachine.prompt(text: String, attachments: List<Attachment>) {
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


private fun AcpStateMachine.onPromptResult(result: JSONObject?, error: JSONObject?, nowElapsedMs: Long, nowEpochMs: Long) {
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
    emit(AcpEffect.RefreshLimits(AcpStateMachine.LIMITS_DELAY_MS))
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

private fun AcpStateMachine.retryDangling(nowEpochMs: Long) {
    if (agentId != AcpStateMachine.COMMAND_CODE_ID || queue.isNotEmpty()) return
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

internal fun AcpStateMachine.autoCompactIfDue(nowEpochMs: Long) {
    val setting = autoCompactSetting()
    val percentSetting = AutoCompact.percentOf(setting)
    val economyLimit = when {
        agentId == AcpStateMachine.AGY_ID && setting != AutoCompact.OFF && agyEconomy() -> AgyEconomy.COMPACT_TOKENS
        agentId == AcpStateMachine.CODEX_ID && setting != AutoCompact.OFF && codexEconomy() -> CodexEconomy.COMPACT_TOKENS
        agentId == AcpStateMachine.COMMAND_CODE_ID && setting != AutoCompact.OFF && commandCodeEconomyMode() != CommandCodeEconomy.OFF ->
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
    val hasCompact = commands.any { it.name == AcpStateMachine.COMPACT_NAME }
    if (!AutoCompact.shouldCompact(percentSetting, used, autoCompactArmed, hasCompact, queue.isNotEmpty(), tokenLimit, usedTokens)) {
        return
    }
    autoCompactArmed = false
    addItem(ChatItem.Info(strings.autoCompacting(used ?: 0)))
    val item = ChatItem.User(AcpStateMachine.COMPACT_TEXT, timestampMs = nowEpochMs).apply { queued = true }
    addItem(item)
    queue += QueuedMessage(AcpStateMachine.COMPACT_TEXT, emptyList(), item)
}

private fun AcpStateMachine.remembered(option: AcpConfigOption): Boolean =
    agentId.isNotEmpty() && (option.source == AcpConfigOption.Source.MODE || option.category in AcpStateMachine.REMEMBERED)

private fun AcpStateMachine.presetDefault(category: String): String? {
    if (!newConversation) return null
    val choices = configOptions.firstOrNull { it.category == category }?.choices ?: return null
    return when {
        agentId == AcpStateMachine.OPENCODE_ID && category == "model" -> {
            val mode = openCodeEconomyMode()
            val fullFree = mode == OpenCodeEconomy.FREE
            val goPresent = choices.any { OpenCodeEconomy.isGoModel(it.first) }
            if (fullFree || (mode == OpenCodeEconomy.ON && !goPresent)) {
                OpenCodeEconomy.pickModel(choices, fullFreeCatalog = fullFree)
            } else {
                null
            }
        }
        agentId == AcpStateMachine.AGY_ID && agyLightModel() -> when (category) {
            "model" -> AgyEconomy.pickModel(choices)
            "thought_level" -> AgyEconomy.pickEffort(choices)
            else -> null
        }
        agentId == AcpStateMachine.CODEX_ID && codexLightModel() -> when (category) {
            "model" -> CodexEconomy.pickModel(choices)
            "thought_level" -> CodexEconomy.pickEffort(choices)
            else -> null
        }
        agentId == AcpStateMachine.COMMAND_CODE_ID -> when (category) {
            "model" -> CommandCodeEconomy.pickModel(choices, commandCodeEconomyMode())
            "thought_level" -> CommandCodeEconomy.pickEffort(choices, commandCodeEconomyMode())
            else -> null
        }
        else -> null
    }
}

private fun AcpStateMachine.restoreChoices() {
    val batch = AcpStateMachine.nextRestores(configOptions, restored, agentId, restoringModel) { category ->
        choicesBeforeStop[category] ?: safeSavedDefault(category) ?: presetDefault(category)
    }
    for ((option, saved) in batch) applyOption(option, saved, remember = false, restoring = true)
    guardExtremeOptions(batch)
}

/** Padrão salvo para [category], descartando `xhigh`/`max` ao abrir uma conversa nova e modelos indisponíveis. */
private fun AcpStateMachine.safeSavedDefault(category: String): String? {
    val saved = savedOptionDefault(agentId, category) ?: return null
    val option = configOptions.firstOrNull { it.category == category }
    // Modelo/opção que não existe mais no catálogo (ex.: modelo grátis que rodou fora ou Go desconectado)
    // cai para presetDefault quando há preset ativo.
    if (option != null && option.choices.none { it.first == saved }) return null
    // No modo catálogo grátis completo do OpenCode, não restaura um modelo salvo do Go.
    if (newConversation && agentId == AcpStateMachine.OPENCODE_ID && category == "model" &&
        openCodeEconomyMode() == OpenCodeEconomy.FREE && OpenCodeEconomy.isGoModel(saved)
    ) {
        return null
    }
    // No modo grátis do Command Code, não restaura um modelo pago salvo em conversa nova.
    if (newConversation && agentId == AcpStateMachine.COMMAND_CODE_ID && category == "model" &&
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
private fun AcpStateMachine.guardExtremeOptions(applied: List<Pair<AcpConfigOption, String>>) {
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
internal fun AcpStateMachine.setOption(option: AcpConfigOption, value: String, remember: Boolean = true): List<AcpEffect> = collectEffects {
    applyOption(option, value, remember, restoring = false)
}

private fun AcpStateMachine.applyOption(option: AcpConfigOption, value: String, remember: Boolean, restoring: Boolean) {
    val id = sessionId ?: return
    val wasModel = restoring && (option.source == AcpConfigOption.Source.MODEL || option.category == "model")
    if (!restoring) effortGuarded += option.category
    if (restoring) {
        this.restoring++
        if (wasModel) restoringModel = true
        timers.cancel(AcpTimerKind.RESTORE)
        emit(AcpEffect.CancelTimer(AcpTimerKind.RESTORE))
        val token = timers.arm(AcpTimerKind.RESTORE)
        emit(AcpEffect.ScheduleTimer(token, AcpStateMachine.RESTORE_TIMEOUT_MS))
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

private fun AcpStateMachine.restoreDone(wasRestoring: Boolean) {
    if (!wasRestoring || restoring == 0) return
    restoring--
    if (restoring == 0) {
        timers.cancel(AcpTimerKind.RESTORE)
        emit(AcpEffect.CancelTimer(AcpTimerKind.RESTORE))
    }
    if (restoring == 0 && ready && !loadingHistory && !catchUp.catchUpActive && queue.isNotEmpty()) sendNext()
}

internal fun AcpStateMachine.parseConfig(result: JSONObject, restore: Boolean = true) {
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

internal fun AcpStateMachine.parseCommands(update: JSONObject) {
    commands = AcpParse.commands(update) ?: return
    emit(AcpEffect.NotifyChanged())
}
