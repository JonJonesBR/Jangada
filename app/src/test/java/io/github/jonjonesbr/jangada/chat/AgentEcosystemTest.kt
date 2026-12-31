package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentEcosystemTest {

    private fun role(id: String) = AgentRoles.byId(id)!!

    private fun limits(vararg windows: LimitWindow, nowMs: Long = 10_000L) =
        PlanLimits(windows.toList(), updatedAtMs = nowMs)

    @Test
    fun quotaPressureIgnoraJanelaExpiradaETemNeutroQuandoDesconhecida() {
        val now = 1_000_000L
        val unknown = AgentEcosystem.quotaPressure(null, now)
        assertEquals(50, unknown.pressure)
        assertNull(unknown.rawMaxUsed)
        assertFalse(unknown.hasKnownLimits)

        val expired = AgentEcosystem.quotaPressure(
            limits(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 98, resetsAtMs = now - 1_000L)),
            now,
        )
        assertEquals(50, expired.pressure)
        assertNull(expired.rawMaxUsed)
        assertFalse(expired.hasKnownLimits)
    }

    @Test
    fun quotaPressureAlivia5hPertoDeRenovarEPenalizaSemanalAltaLonge() {
        val now = 10_000_000L
        val soon5h = AgentEcosystem.quotaPressure(
            limits(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 60, resetsAtMs = now + 20L * 60_000L)),
            now,
        )
        assertEquals(50, soon5h.pressure)
        assertEquals(60, soon5h.rawMaxUsed)
        assertTrue(soon5h.hasKnownLimits)

        val high5hNoRelief = AgentEcosystem.quotaPressure(
            limits(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 96, resetsAtMs = now + 20L * 60_000L)),
            now,
        )
        assertEquals(96, high5hNoRelief.pressure)

        val farWeekly = AgentEcosystem.quotaPressure(
            limits(LimitWindow(LimitWindow.Kind.WEEKLY, 80, resetsAtMs = now + 5L * 86_400_000L)),
            now,
        )
        assertEquals(88, farWeekly.pressure)
        assertEquals(80, farWeekly.rawMaxUsed)
    }

    @Test
    fun roteadorEscolheAgenteComMaisFolgaERespeitaTeto() {
        val now = 10_000_000L
        val candidates = listOf(
            AgentEcosystem.Candidate(
                agentId = "claude-code",
                installed = true,
                enabled = true,
                quotaCap = 90,
                limits = limits(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 82, now + 3_600_000L)),
            ),
            AgentEcosystem.Candidate(
                agentId = "codex",
                installed = true,
                enabled = true,
                quotaCap = 90,
                limits = limits(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 25, now + 3_600_000L)),
            ),
        )
        val res = AgentEcosystem.CallRouter.pick(
            role = role(AgentRoles.PLANEJADOR),
            callerAgentId = "claude-code",
            candidates = candidates,
            nowMs = now,
        )
        assertEquals("codex", res.decision?.agentId)
        assertEquals(AgentEcosystem.Reason.QUOTA_BALANCE, res.decision?.reason)
        assertEquals(75, res.decision?.freeQuotaPercent)
        assertFalse(res.decision!!.useFreeFallback)
    }

    @Test
    fun revisorPrefereOutroAgenteQuandoCotasEstaoProximas() {
        val now = 10_000_000L
        val candidates = listOf(
            AgentEcosystem.Candidate(
                agentId = "claude-code",
                installed = true,
                enabled = true,
                limits = limits(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 30, now + 7_200_000L)),
            ),
            AgentEcosystem.Candidate(
                agentId = "codex",
                installed = true,
                enabled = true,
                limits = limits(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 40, now + 7_200_000L)),
            ),
        )
        val res = AgentEcosystem.CallRouter.pick(
            role = role(AgentRoles.REVISOR),
            callerAgentId = "claude-code",
            candidates = candidates,
            nowMs = now,
        )
        assertEquals("codex", res.decision?.agentId)
        assertEquals(AgentEcosystem.Reason.CROSS_REVIEW, res.decision?.reason)
    }

    @Test
    fun papelPreferidoVenceMasCaiParaOutroSeAcimaDoTetoOuEmCooldown() {
        val now = 10_000_000L
        val base = listOf(
            AgentEcosystem.Candidate(
                agentId = "claude-code",
                installed = true,
                enabled = true,
                quotaCap = 90,
                limits = limits(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 60, now + 7_200_000L)),
            ),
            AgentEcosystem.Candidate(
                agentId = "codex",
                installed = true,
                enabled = true,
                quotaCap = 90,
                limits = limits(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 10, now + 7_200_000L)),
            ),
        )
        val preferred = AgentEcosystem.CallRouter.pick(
            role = role(AgentRoles.PLANEJADOR),
            callerAgentId = "codex",
            candidates = base,
            preferredAgentId = "claude-code",
            nowMs = now,
        )
        assertEquals("claude-code", preferred.decision?.agentId)
        assertEquals(AgentEcosystem.Reason.PREFERRED_ROLE, preferred.decision?.reason)

        val overCap = listOf(
            base[0].copy(limits = limits(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 92, now + 7_200_000L))),
            base[1],
        )
        val fallback = AgentEcosystem.CallRouter.pick(
            role = role(AgentRoles.PLANEJADOR),
            callerAgentId = "codex",
            candidates = overCap,
            preferredAgentId = "claude-code",
            nowMs = now,
        )
        assertEquals("codex", fallback.decision?.agentId)
        assertEquals(AgentEcosystem.Reason.QUOTA_BALANCE, fallback.decision?.reason)
    }

    @Test
    fun fallbackFreeSoEntraQuandoUsuarioOptouETodosEstaoAcimaDoTeto() {
        val now = 10_000_000L
        val blocked = listOf(
            AgentEcosystem.Candidate(
                agentId = "claude-code",
                installed = true,
                enabled = true,
                quotaCap = 80,
                limits = limits(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 85, now + 7_200_000L)),
            ),
            AgentEcosystem.Candidate(
                agentId = "opencode",
                installed = true,
                enabled = true,
                quotaCap = 80,
                limits = limits(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 88, now + 7_200_000L)),
                freeFallbackAllowed = false,
            ),
        )
        val fail = AgentEcosystem.CallRouter.pick(role(AgentRoles.AUXILIAR), null, blocked, nowMs = now)
        assertNull(fail.decision)
        assertEquals(AgentEcosystem.Failure.ALL_OVER_CAP, fail.failure)

        val allowed = listOf(blocked[0], blocked[1].copy(freeFallbackAllowed = true))
        val ok = AgentEcosystem.CallRouter.pick(role(AgentRoles.AUXILIAR), null, allowed, nowMs = now)
        assertEquals("opencode", ok.decision?.agentId)
        assertEquals(AgentEcosystem.Reason.FREE_FALLBACK, ok.decision?.reason)
        assertTrue(ok.decision!!.useFreeFallback)
    }

    @Test
    fun perfilEconomiaEQualidadeEDistribuicaoPorChamadasRecentes() {
        val now = 10_000_000L
        val sameLimits = limits(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 30, now + 7_200_000L))
        val candidates = listOf(
            AgentEcosystem.Candidate("claude-code", installed = true, enabled = true, limits = sameLimits),
            AgentEcosystem.Candidate("opencode", installed = true, enabled = true, limits = sameLimits),
        )
        val eco = AgentEcosystem.CallRouter.pick(
            role = role(AgentRoles.AUXILIAR),
            callerAgentId = null,
            candidates = candidates,
            profile = AgentEcosystem.PROFILE_ECONOMY,
            nowMs = now,
        )
        assertEquals("opencode", eco.decision?.agentId)

        val qual = AgentEcosystem.CallRouter.pick(
            role = role(AgentRoles.PLANEJADOR),
            callerAgentId = null,
            candidates = candidates,
            profile = AgentEcosystem.PROFILE_QUALITY,
            nowMs = now,
        )
        assertEquals("claude-code", qual.decision?.agentId)

        val balanced = listOf(
            AgentEcosystem.Candidate("claude-code", installed = true, enabled = true, limits = sameLimits, recentCalls = 3, lastCalledAtMs = now - 1_000L),
            AgentEcosystem.Candidate("codex", installed = true, enabled = true, limits = sameLimits, recentCalls = 0, lastCalledAtMs = 0L),
        )
        val spread = AgentEcosystem.CallRouter.pick(
            role = role(AgentRoles.PLANEJADOR),
            callerAgentId = null,
            candidates = balanced,
            profile = AgentEcosystem.PROFILE_BALANCED,
            nowMs = now,
        )
        assertEquals("codex", spread.decision?.agentId)
    }

    @Test
    fun falhasDeFiltroCooldowEPapelFixo() {
        val now = 10_000_000L
        val none = AgentEcosystem.CallRouter.pick(
            role(AgentRoles.REVISOR), null,
            listOf(AgentEcosystem.Candidate("codex", installed = false, enabled = true)),
            nowMs = now,
        )
        assertEquals(AgentEcosystem.Failure.NO_INSTALLED, none.failure)

        val disabled = AgentEcosystem.CallRouter.pick(
            role(AgentRoles.IMPLEMENTADOR), null,
            listOf(
                AgentEcosystem.Candidate("codex", installed = true, enabled = false),
                AgentEcosystem.Candidate("claude-code", installed = true, enabled = true, fixedRole = AgentRoles.REVISOR),
            ),
            nowMs = now,
        )
        assertEquals(AgentEcosystem.Failure.ALL_DISABLED, disabled.failure)

        val cooling = AgentEcosystem.CallRouter.pick(
            role(AgentRoles.REVISOR), null,
            listOf(AgentEcosystem.Candidate("codex", installed = true, enabled = true, cooldownUntilMs = now + 60_000L)),
            nowMs = now,
        )
        assertEquals(AgentEcosystem.Failure.ALL_COOLING_DOWN, cooling.failure)
    }

    @Test
    fun normalizacaoDeteccaoRateLimitECooldownEStats() {
        assertEquals(AgentEcosystem.PROFILE_BALANCED, AgentEcosystem.normalizeProfile("outro"))
        assertEquals(AgentEcosystem.DEFAULT_QUOTA_CAP, AgentEcosystem.normalizeQuotaCap(55))
        assertEquals("haiku", AgentEcosystem.normalizeModelOverride("  haiku "))
        assertEquals("", AgentEcosystem.normalizeModelOverride("bad\nmodel"))
        assertTrue(AgentEcosystem.suggestedModels("opencode", listOf("opencode/beam-free", "paid/x")).contains("opencode/beam-free"))
        assertFalse(AgentEcosystem.suggestedModels("opencode", listOf("opencode/beam-free", "paid/x")).contains("paid/x"))

        assertTrue(AgentEcosystem.isRateLimitFailure("HTTP 429 Too Many Requests"))
        assertTrue(AgentEcosystem.isRateLimitFailure("Quota exceeded for this account"))
        assertTrue(AgentEcosystem.isRateLimitFailure("Individual quota reached"))
        assertTrue(AgentEcosystem.isRateLimitFailure("RESOURCE_EXHAUSTED"))
        assertTrue(AgentEcosystem.isRateLimitFailure("insufficient_quota"))
        assertTrue(AgentEcosystem.isRateLimitFailure("Your credit balance is too low"))
        assertFalse(AgentEcosystem.isRateLimitFailure("Syntax error in line 42"))

        val tracker = CallCooldownTracker()
        tracker.markLimited("codex", nowMs = 1_000L, durationMs = 5_000L)
        assertEquals(6_000L, tracker.untilMs("codex", nowMs = 2_000L))
        assertEquals(0L, tracker.untilMs("codex", nowMs = 6_000L))

        val day1 = CallStats.parse(null, "2026-12-30")
        val after = CallStats.increment(CallStats.increment(day1, "opencode", 100L), "claude-code", 200L)
        val roundTrip = CallStats.parse(CallStats.toJson(after), "2026-12-30")
        assertEquals(1, roundTrip.byAgent["opencode"])
        assertEquals(200L, roundTrip.lastAtMs["claude-code"])
        assertTrue(CallStats.parse(CallStats.toJson(after), "2026-12-31").byAgent.isEmpty())
        assertEquals("Claude Code 1 · OpenCode 1", CallStats.formatSummary(roundTrip, mapOf("claude-code" to "Claude Code", "opencode" to "OpenCode")))

        val status = AgentEcosystem.formatStatus(
            profile = AgentEcosystem.PROFILE_ECONOMY,
            candidates = listOf(
                AgentEcosystem.Candidate("opencode", installed = true, enabled = true, quotaCap = 90, recentCalls = 2, freeFallbackAllowed = true),
                AgentEcosystem.Candidate("codex", installed = false, enabled = true),
            ),
            rolePreferences = mapOf(AgentRoles.AUXILIAR to "opencode", AgentRoles.REVISOR to ""),
            nowMs = 10_000L,
        )
        assertTrue(status.contains("profile=economy"))
        assertTrue(status.contains("role_agents=auxiliar:opencode"))
        assertTrue(status.contains("opencode: status=ready used=unknown cap=90% calls_today=2 free=yes"))
        assertFalse(status.contains("codex"))
    }
}
