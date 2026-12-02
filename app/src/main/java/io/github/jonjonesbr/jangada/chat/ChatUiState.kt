package io.github.jonjonesbr.jangada.chat

/**
 * Funções puras de estado e apresentação da [io.github.jonjonesbr.jangada.ChatActivity],
 * separadas da Android UI para permitir testes unitários diretos em JVM.
 */

/** Envolve [baseScript] com a variável de ambiente do Code Mode quando [withCodeMode] está ligado. */
fun claudeLaunchScript(baseScript: String, withCodeMode: Boolean): String =
    CodeMode.terminalPrefix(withCodeMode) + baseScript + CodeMode.terminalSuffix(withCodeMode)

/** Decide se o Code Mode vale no script do terminal: conversa retomada conhecida vence o ajuste. */
fun resolveClaudeCodeMode(
    withCodeMode: Boolean,
    hasSession: Boolean,
    codeModeKnown: Boolean,
    codeModeActive: Boolean,
    settingCodeMode: Boolean,
): Boolean = when {
    !withCodeMode -> false
    hasSession && codeModeKnown -> codeModeActive
    else -> settingCodeMode
}

/**
 * Marca visual de uma ação: … em andamento, ✕ se falhou, – se cancelada ou recusada,
 * ✓ se terminou.
 */
fun toolMark(
    state: ToolState,
    done: Boolean = state != ToolState.PENDING && state != ToolState.RUNNING,
): String = when {
    state == ToolState.FAILED -> "✕"
    state == ToolState.CANCELLED || state == ToolState.REJECTED -> "–"
    done -> "✓"
    else -> "…"
}

/**
 * Confirmação em dois toques para pedidos de alto risco: devolve true apenas quando este toque
 * confirma o mesmo pedido ([lastId] == [targetId]) dentro da janela ([windowMs]) a partir de [lastAtMs].
 */
fun shouldConfirmHighRisk(
    lastId: String?,
    lastAtMs: Long,
    targetId: String,
    nowMs: Long,
    windowMs: Long,
): Boolean =
    lastId != null &&
        lastId == targetId &&
        lastAtMs >= 0L &&
        windowMs > 0L &&
        nowMs >= lastAtMs &&
        nowMs - lastAtMs < windowMs

/** Resultado puro de [planAnnouncements]: novos estados e o que deve ser falado/vibrado na tela. */
data class AnnouncementPlan(
    val nextBusy: Boolean,
    val nextPrimed: Boolean,
    val announceFinished: Boolean,
    val error: ChatItem.Info?,
    val permission: ChatItem.Permission?,
)

/**
 * Decide o que anunciar na transição de estado da conversa, marcando permissões e erros já vistos
 * mesmo em segundo plano ou antes de a tela estar pronta ([primed]), para não anunciá-los depois.
 */
fun planAnnouncements(
    lastBusy: Boolean,
    busy: Boolean,
    primed: Boolean,
    resumed: Boolean,
    turnSilenced: Boolean,
    items: List<ChatItem>,
    seenPermissions: MutableSet<ChatItem>,
    seenErrors: MutableSet<ChatItem>,
): AnnouncementPlan {
    val finished = lastBusy && !busy
    val freshPermission = items.filterIsInstance<ChatItem.Permission>()
        .filter { it.chosen == null }
        .filter { seenPermissions.add(it) }
        .firstOrNull()
    val freshError = items.filterIsInstance<ChatItem.Info>()
        .filter { it.isError }
        .filter { seenErrors.add(it) }
        .firstOrNull()
    if (!primed || !resumed) {
        return AnnouncementPlan(
            nextBusy = busy,
            nextPrimed = true,
            announceFinished = false,
            error = null,
            permission = null,
        )
    }
    val last = items.lastOrNull()
    val suppressed = (last is ChatItem.Info && last.isError) || last is ChatItem.Login || turnSilenced
    return AnnouncementPlan(
        nextBusy = busy,
        nextPrimed = true,
        announceFinished = finished && !suppressed,
        error = freshError,
        permission = freshPermission,
    )
}

/** Estado de exibição do chip de modelo/esforço na barra rápida. */
data class ModelChipState(
    val visible: Boolean,
    val text: String,
    val modelLabel: String,
    val effortLabel: String?,
)

/**
 * Resolve texto e visibilidade do chip de modelo/esforço:
 * no Claude sempre aparece (esforço só entra se não for padrão); no ACP, só quando há opções.
 */
fun resolveModelChip(
    isClaude: Boolean,
    claudeModel: String?,
    claudeEffortLabel: String?,
    acpModel: String?,
    acpConfigOptions: List<AcpChat.ConfigOption>,
    defaultModelLabel: String,
): ModelChipState {
    if (isClaude) {
        val model = friendlyModel(claudeModel) ?: defaultModelLabel
        val effort = claudeEffortLabel?.takeIf { it.isNotEmpty() }
        return ModelChipState(
            visible = true,
            text = if (effort == null) model else "$model · $effort",
            modelLabel = model,
            effortLabel = effort,
        )
    }
    if (acpConfigOptions.isEmpty()) {
        return ModelChipState(visible = false, text = "", modelLabel = "", effortLabel = null)
    }
    val model = acpModel ?: defaultModelLabel
    val thought = acpConfigOptions.firstOrNull { it.category == "thought_level" }?.currentName
    return ModelChipState(
        visible = true,
        text = listOfNotNull(model, thought).joinToString(" · "),
        modelLabel = model,
        effortLabel = thought,
    )
}
