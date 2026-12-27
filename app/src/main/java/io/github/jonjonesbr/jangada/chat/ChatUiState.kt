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
): AnnouncementPlan = planAnnouncements(
    lastBusy, busy, primed, resumed, turnSilenced, ChatSummary.of(items), seenPermissions, seenErrors,
)

internal fun planAnnouncements(
    lastBusy: Boolean,
    busy: Boolean,
    primed: Boolean,
    resumed: Boolean,
    turnSilenced: Boolean,
    summary: ChatSummary,
    seenPermissions: MutableSet<ChatItem>,
    seenErrors: MutableSet<ChatItem>,
): AnnouncementPlan {
    val finished = lastBusy && !busy
    val freshPermission = firstFresh(summary.pendingPermissions, seenPermissions)
    val freshError = firstFresh(summary.errors, seenErrors)
    if (!primed || !resumed) {
        return AnnouncementPlan(
            nextBusy = busy,
            nextPrimed = true,
            announceFinished = false,
            error = null,
            permission = null,
        )
    }
    val last = summary.last
    val suppressed = (last is ChatItem.Info && last.isError) || last is ChatItem.Login || turnSilenced
    return AnnouncementPlan(
        nextBusy = busy,
        nextPrimed = true,
        announceFinished = finished && !suppressed,
        error = freshError,
        permission = freshPermission,
    )
}

/** Marca todos como vistos e devolve o primeiro que era novo (os demais não geram anúncio extra). */
private fun <T : ChatItem> firstFresh(all: List<T>, seen: MutableSet<ChatItem>): T? {
    var fresh: T? = null
    for (item in all) if (seen.add(item) && fresh == null) fresh = item
    return fresh
}

/**
 * O que o redesenho do chat precisa da conversa, calculado numa passada só: pedidos de permissão
 * (todos e os sem resposta), ações rodando, erros e o último item. Ver [planAnnouncements] e
 * [AgentStatus.of].
 */
internal class ChatSummary private constructor(
    val last: ChatItem?,
    val permissions: List<ChatItem.Permission>,
    val pendingPermissions: List<ChatItem.Permission>,
    val runningTools: List<ChatItem.Tool>,
    val errors: List<ChatItem.Info>,
) {
    val hasPermission: Boolean get() = permissions.isNotEmpty()

    companion object {
        fun of(items: List<ChatItem>): ChatSummary {
            val permissions = ArrayList<ChatItem.Permission>()
            val pending = ArrayList<ChatItem.Permission>()
            val running = ArrayList<ChatItem.Tool>()
            val errors = ArrayList<ChatItem.Info>()
            for (item in items) {
                when (item) {
                    is ChatItem.Permission -> {
                        permissions += item
                        if (item.chosen == null) pending += item
                    }
                    is ChatItem.Tool -> if (item.state == ToolState.RUNNING) running += item
                    is ChatItem.Info -> if (item.isError) errors += item
                    else -> Unit
                }
            }
            return ChatSummary(items.lastOrNull(), permissions, pending, running, errors)
        }
    }
}

/** Estado de exibição do chip de modelo/esforço na barra rápida. */
data class ModelChipState(
    val visible: Boolean,
    val text: String,
    val modelLabel: String,
    val effortLabel: String?,
    val fastMode: Boolean = false,
)

/** Modo rápido (Fast mode) ativo numa opção ACP (ex.: Codex `speed` = `on`, consome ~2x cota). */
fun isFastModeActive(option: AcpChat.ConfigOption): Boolean =
    option.category == "speed" && option.current.equals("on", ignoreCase = true)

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
    val fastMode = acpConfigOptions.any(::isFastModeActive)
    val base = listOfNotNull(model, thought).joinToString(" · ")
    return ModelChipState(
        visible = true,
        text = if (fastMode) "$base · ⚡" else base,
        modelLabel = model,
        effortLabel = thought,
        fastMode = fastMode,
    )
}
