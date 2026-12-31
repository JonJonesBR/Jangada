package io.github.jonjonesbr.jangada.chat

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
