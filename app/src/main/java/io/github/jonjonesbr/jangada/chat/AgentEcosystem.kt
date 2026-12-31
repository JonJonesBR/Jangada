package io.github.jonjonesbr.jangada.chat

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Núcleo puro do ecossistema de agentes do Jangada: perfis de equilíbrio, teto de reserva de cota,
 * roteamento automático (`--agent auto`), detecção de erro de cota com cooldown e contagem diária.
 */
object AgentEcosystem {

    const val AUTO_AGENT = "auto"

    const val PROFILE_BALANCED = "balanced"
    const val PROFILE_ECONOMY = "economy"
    const val PROFILE_QUALITY = "quality"

    val PROFILES = listOf(PROFILE_BALANCED, PROFILE_ECONOMY, PROFILE_QUALITY)

    /** Opções de teto de cota por agente; 100 significa sem reserva (aceita até 99%). */
    val QUOTA_CAPS = listOf(70, 80, 90, 100)
    const val DEFAULT_QUOTA_CAP = 90

    /** Tempo em que um agente que devolveu erro de limite/cota fica fora da escolha automática. */
    const val COOLDOWN_MS = 15L * 60_000L

    private const val MAX_MODEL_LEN = 100
    private const val RESET_SOON_MS = 60L * 60_000L
    private const val RESET_FAR_MS = 3L * 24L * 60L * 60_000L
    private const val UNKNOWN_PRESSURE = 50

    /** Agentes com tiers baratos/rápidos mais indicados para tarefas leves e repetitivas. */
    private val ECONOMICAL_AGENTS = setOf("opencode", "command-code", "antigravity")

    /** Agentes com modelos mais fortes priorizados no perfil de qualidade máxima em papéis críticos. */
    private val QUALITY_AGENTS = setOf("claude-code", "codex", "antigravity")

    private val RATE_LIMIT_PATTERNS = listOf(
        "rate limit",
        "rate-limit",
        "rate_limit",
        "too many requests",
        "http 429",
        "status 429",
        "429 ",
        "quota exceeded",
        "quota exhausted",
        "quota reached",
        "insufficient_quota",
        "resource_exhausted",
        "usage limit",
        "free-limit",
        "go-limit",
        "insufficient credits",
        "out of credits",
        "credit limit",
        "credit balance is too low",
        "limit reached",
        "limite atingido",
        "cota esgotada",
    )

    fun normalizeProfile(value: String?): String =
        if (value != null && value in PROFILES) value else PROFILE_BALANCED

    fun normalizeQuotaCap(value: Int): Int =
        if (value in QUOTA_CAPS) value else DEFAULT_QUOTA_CAP

    /** Limpa um override de modelo: vazio volta ao padrão do Jangada; rejeita caracteres de controle. */
    fun normalizeModelOverride(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_MODEL_LEN) return ""
        if (trimmed.any { it.code < 0x20 || it.code == 0x7f }) return ""
        return trimmed
    }

    /** Sugestões de modelos conhecidas para o seletor por agente (além do padrão e do texto livre). */
    fun suggestedModels(agentId: String, freeModels: Collection<String> = emptyList()): List<String> {
        val base = when (agentId) {
            "claude-code" -> listOf("haiku", "sonnet", "opus", "opusplan")
            "opencode" -> listOf("opencode-go/deepseek-v4.1-flash", "opencode-go/deepseek-v4-pro") +
                freeModels.filter { OpenCodeEconomy.isFreeModel(it) }.sorted()
            "codex" -> listOf("gpt-6-luna", "gpt-6.2-sol", "gpt-6.3-astra")
            "antigravity" -> listOf(AgentRoles.AGY_HYDROGEN, AgentRoles.AGY_NEON, AgentRoles.AGY_NEON_HIGH)
            "command-code" -> listOf("deepseek/deepseek-v4.1-flash", "deepseek/deepseek-v4-pro") +
                freeModels.filter { CommandCodeEconomy.isFreeModel(it) }.sorted()
            else -> emptyList()
        }
        return base.distinct()
    }

    /** Identifica falhas prováveis de cota/rate-limit na saída de um agente headless. */
    fun isRateLimitFailure(text: String): Boolean {
        if (text.isBlank()) return false
        val lower = text.lowercase(Locale.ROOT)
        return RATE_LIMIT_PATTERNS.any { it in lower }
    }

    /** Estado resumido da cota de um agente em [nowMs]. */
    data class QuotaState(
        val pressure: Int,
        val rawMaxUsed: Int?,
        val hasKnownLimits: Boolean,
    )

    /**
     * Calcula a pressão de cota (0..100) de um agente a partir das janelas não expiradas:
     * - janelas que já passaram do `resetsAtMs` são ignoradas (renovaram);
     * - sem janelas conhecidas, devolve pressão neutra ([UNKNOWN_PRESSURE]);
     * - janela de 5 h prestes a renovar (< 60 min) recebe leve alívio para aproveitar cota que vai expirar;
     * - janela semanal/mensal acima de 70% e longe de renovar (> 3 dias) recebe penalidade para preservar folga.
     */
    fun quotaPressure(limits: PlanLimits?, nowMs: Long): QuotaState {
        val active = limits?.windows?.filter { w ->
            w.resetsAtMs == null || w.resetsAtMs > nowMs
        }.orEmpty()
        if (active.isEmpty()) return QuotaState(UNKNOWN_PRESSURE, null, false)
        var maxRaw = 0
        var maxPressure = 0
        for (w in active) {
            val used = w.usedPercent.coerceIn(0, 100)
            if (used > maxRaw) maxRaw = used
            var adjusted = used
            val remainingMs = w.resetsAtMs?.let { it - nowMs }
            if (used < 100 && remainingMs != null) {
                if (w.kind == LimitWindow.Kind.FIVE_HOUR && remainingMs < RESET_SOON_MS && used < 95) {
                    adjusted = (used - 10).coerceAtLeast(0)
                } else if (
                    (w.kind == LimitWindow.Kind.WEEKLY || w.kind == LimitWindow.Kind.MONTHLY) &&
                    remainingMs > RESET_FAR_MS && used > 70
                ) {
                    adjusted = (used + 8).coerceAtMost(99)
                }
            }
            if (adjusted > maxPressure) maxPressure = adjusted
        }
        return QuotaState(maxPressure, maxRaw, true)
    }

    /** Um candidato avaliado pelo [CallRouter]. */
    data class Candidate(
        val agentId: String,
        val installed: Boolean,
        val enabled: Boolean,
        val quotaCap: Int = DEFAULT_QUOTA_CAP,
        val limits: PlanLimits? = null,
        val cooldownUntilMs: Long = 0L,
        val freeFallbackAllowed: Boolean = false,
        val recentCalls: Int = 0,
        val lastCalledAtMs: Long = 0L,
        val fixedRole: String = "",
    )

    enum class Reason {
        PREFERRED_ROLE,
        CROSS_REVIEW,
        QUOTA_BALANCE,
        FREE_FALLBACK,
    }

    enum class Failure {
        NO_INSTALLED,
        ALL_DISABLED,
        ALL_COOLING_DOWN,
        ALL_OVER_CAP,
    }

    data class Decision(
        val agentId: String,
        val reason: Reason,
        val freeQuotaPercent: Int?,
        val useFreeFallback: Boolean,
    )

    data class RouteResult(
        val decision: Decision?,
        val failure: Failure? = null,
    )

    /**
     * Escolhe o melhor agente para um pedido `--agent auto` equilibrando folga de cota,
     * preferência de papel, revisão cruzada e perfil de economia/qualidade.
     */
    object CallRouter {
        fun pick(
            role: AgentRoles.Role,
            callerAgentId: String?,
            candidates: List<Candidate>,
            profile: String = PROFILE_BALANCED,
            preferredAgentId: String = "",
            nowMs: Long = System.currentTimeMillis(),
            excludeAgents: Set<String> = emptySet(),
        ): RouteResult {
            val installed = candidates.filter { it.installed && it.agentId !in excludeAgents }
            if (installed.isEmpty()) return RouteResult(null, Failure.NO_INSTALLED)

            val enabled = installed.filter {
                it.enabled && (it.fixedRole.isEmpty() || it.fixedRole == role.id)
            }
            if (enabled.isEmpty()) return RouteResult(null, Failure.ALL_DISABLED)

            val notCooling = enabled.filter { it.cooldownUntilMs <= nowMs }
            if (notCooling.isEmpty()) return RouteResult(null, Failure.ALL_COOLING_DOWN)

            val evaluated = notCooling.map { c -> c to quotaPressure(c.limits, nowMs) }
            val underCap = evaluated.filter { (c, q) ->
                val cap = normalizeQuotaCap(c.quotaCap)
                val used = q.rawMaxUsed ?: return@filter true
                if (cap >= 100) used < 100 else used < cap
            }

            val useFreeFallback: Boolean
            val pool: List<Pair<Candidate, QuotaState>>
            if (underCap.isNotEmpty()) {
                pool = underCap
                useFreeFallback = false
            } else {
                val freePool = evaluated.filter { (c, _) -> c.freeFallbackAllowed }
                if (freePool.isEmpty()) return RouteResult(null, Failure.ALL_OVER_CAP)
                pool = freePool
                useFreeFallback = true
            }

            val normProfile = normalizeProfile(profile)
            val lightRole = AgentRoles.isLight(role.id)
            val best = pool.maxWithOrNull(
                compareBy<Pair<Candidate, QuotaState>>(
                    { (c, q) ->
                        score(
                            candidate = c,
                            quota = q,
                            role = role,
                            callerAgentId = callerAgentId,
                            profile = normProfile,
                            preferredAgentId = preferredAgentId,
                            lightRole = lightRole,
                            useFreeFallback = useFreeFallback,
                        )
                    },
                    { (c, _) -> -c.lastCalledAtMs },
                    { (c, _) -> -candidates.indexOfFirst { it.agentId == c.agentId } },
                ),
            ) ?: return RouteResult(null, Failure.ALL_OVER_CAP)

            val (chosen, quota) = best
            val freePct = quota.rawMaxUsed?.let { (100 - it).coerceIn(0, 100) }
            val reason = when {
                useFreeFallback -> Reason.FREE_FALLBACK
                preferredAgentId.isNotEmpty() && chosen.agentId == preferredAgentId -> Reason.PREFERRED_ROLE
                role.id == AgentRoles.REVISOR && callerAgentId != null && chosen.agentId != callerAgentId -> Reason.CROSS_REVIEW
                else -> Reason.QUOTA_BALANCE
            }
            return RouteResult(Decision(chosen.agentId, reason, freePct, useFreeFallback))
        }

        private fun score(
            candidate: Candidate,
            quota: QuotaState,
            role: AgentRoles.Role,
            callerAgentId: String?,
            profile: String,
            preferredAgentId: String,
            lightRole: Boolean,
            useFreeFallback: Boolean,
        ): Int {
            var s = if (useFreeFallback) 100 else (100 - quota.pressure) * 2
            if (preferredAgentId.isNotEmpty() && candidate.agentId == preferredAgentId) s += 1000
            if (role.id == AgentRoles.REVISOR && callerAgentId != null && candidate.agentId != callerAgentId) {
                s += 45
            }
            // Distribui chamadas do dia quando as cotas estão próximas.
            s -= minOf(candidate.recentCalls * 8, 40)
            when (profile) {
                PROFILE_ECONOMY -> if (lightRole) {
                    if (candidate.freeFallbackAllowed) s += 50
                    else if (candidate.agentId in ECONOMICAL_AGENTS) s += 35
                }
                PROFILE_BALANCED -> if (lightRole && candidate.agentId in ECONOMICAL_AGENTS) {
                    s += 15
                }
                PROFILE_QUALITY -> if (!lightRole && candidate.agentId in QUALITY_AGENTS) {
                    s += 30
                }
            }
            return s
        }
    }

    /** Formata a saída compacta do endpoint `GET /status` (`jangada-call --status`). */
    fun formatStatus(
        profile: String,
        candidates: List<Candidate>,
        rolePreferences: Map<String, String>,
        nowMs: Long,
    ): String = buildString {
        append("profile=").append(normalizeProfile(profile)).append('\n')
        val prefs = rolePreferences.filterValues { it.isNotEmpty() }
        if (prefs.isNotEmpty()) {
            append("role_agents=")
            append(prefs.entries.joinToString(",") { "${it.key}:${it.value}" })
            append('\n')
        }
        for (c in candidates) {
            if (!c.installed) continue
            val q = quotaPressure(c.limits, nowMs)
            val usedText = q.rawMaxUsed?.let { "$it%" } ?: "unknown"
            val cap = normalizeQuotaCap(c.quotaCap)
            val status = when {
                !c.enabled -> "disabled"
                c.cooldownUntilMs > nowMs -> "cooldown"
                q.rawMaxUsed != null && (if (cap >= 100) q.rawMaxUsed >= 100 else q.rawMaxUsed >= cap) ->
                    if (c.freeFallbackAllowed) "free-fallback" else "over-cap"
                else -> "ready"
            }
            append(c.agentId)
                .append(": status=").append(status)
                .append(" used=").append(usedText)
                .append(" cap=").append(if (cap >= 100) "none" else "$cap%")
                .append(" calls_today=").append(c.recentCalls)
            if (c.fixedRole.isNotEmpty()) append(" fixed_role=").append(c.fixedRole)
            if (c.freeFallbackAllowed) append(" free=yes")
            append('\n')
        }
    }
}

/** Controla cooldown temporário em memória quando um agente devolve erro de limite/cota. */
class CallCooldownTracker {
    private val until = ConcurrentHashMap<String, Long>()

    fun markLimited(agentId: String, nowMs: Long = System.currentTimeMillis(), durationMs: Long = AgentEcosystem.COOLDOWN_MS) {
        until[agentId] = nowMs + durationMs
    }

    fun untilMs(agentId: String, nowMs: Long = System.currentTimeMillis()): Long {
        val value = until[agentId] ?: return 0L
        if (value <= nowMs) {
            until.remove(agentId, value)
            return 0L
        }
        return value
    }

    fun clear(agentId: String) {
        until.remove(agentId)
    }

    fun clearAll() {
        until.clear()
    }
}

/** Lógica pura da contagem diária de chamadas delegadas (usada por [CallStatsStore] e testes). */
object CallStats {
    data class Snapshot(
        val day: String,
        val byAgent: Map<String, Int>,
        val lastAtMs: Map<String, Long>,
    )

    fun parse(json: String?, currentDay: String): Snapshot {
        if (json.isNullOrBlank()) return Snapshot(currentDay, emptyMap(), emptyMap())
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return Snapshot(currentDay, emptyMap(), emptyMap())
        if (obj.optString("day") != currentDay) return Snapshot(currentDay, emptyMap(), emptyMap())
        val counts = HashMap<String, Int>()
        val countsObj = obj.optJSONObject("counts")
        if (countsObj != null) {
            for (k in countsObj.keys()) {
                val n = countsObj.optInt(k, 0)
                if (n > 0) counts[k] = n
            }
        }
        val last = HashMap<String, Long>()
        val lastObj = obj.optJSONObject("last")
        if (lastObj != null) {
            for (k in lastObj.keys()) {
                val t = lastObj.optLong(k, 0L)
                if (t > 0L) last[k] = t
            }
        }
        return Snapshot(currentDay, counts, last)
    }

    fun increment(snapshot: Snapshot, agentId: String, nowMs: Long): Snapshot {
        val counts = snapshot.byAgent.toMutableMap()
        counts[agentId] = (counts[agentId] ?: 0) + 1
        val last = snapshot.lastAtMs.toMutableMap()
        last[agentId] = nowMs
        return Snapshot(snapshot.day, counts, last)
    }

    fun toJson(snapshot: Snapshot): String {
        val counts = JSONObject()
        for ((k, v) in snapshot.byAgent) counts.put(k, v)
        val last = JSONObject()
        for ((k, v) in snapshot.lastAtMs) last.put(k, v)
        return JSONObject()
            .put("day", snapshot.day)
            .put("counts", counts)
            .put("last", last)
            .toString()
    }

    /** Resumo compacto para UI (ex.: "OpenCode 3 · Claude Code 1"), ordenado do maior para o menor. */
    fun formatSummary(snapshot: Snapshot, names: Map<String, String>): String =
        snapshot.byAgent.entries
            .filter { it.value > 0 }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .joinToString(" · ") { (id, count) -> "${names[id] ?: id} $count" }
}

/** Armazena a contagem local diária de chamadas delegadas (fora do backup). */
class CallStatsStore(context: Context) {
    private val prefs = runCatching {
        (context.applicationContext ?: context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }.getOrNull()

    @Synchronized
    fun snapshot(day: String = today()): CallStats.Snapshot =
        CallStats.parse(prefs?.getString(KEY_DATA, null), day)

    @Synchronized
    fun record(agentId: String, nowMs: Long = System.currentTimeMillis(), day: String = today()) {
        val next = CallStats.increment(snapshot(day), agentId, nowMs)
        prefs?.edit()?.putString(KEY_DATA, CallStats.toJson(next))?.apply()
    }

    private companion object {
        const val PREFS = "call_stats"
        const val KEY_DATA = "today"
        fun today(): String = LocalDate.now().toString()
    }
}
