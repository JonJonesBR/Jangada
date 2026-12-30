package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRolesTest {

    @Test
    fun idsSaoUnicosEConhecidos() {
        assertEquals(AgentRoles.IDS.size, AgentRoles.IDS.distinct().size)
        assertEquals(5, AgentRoles.IDS.size)
        assertEquals(AgentRoles.AUXILIAR, AgentRoles.byId("auxiliar")?.id)
        assertEquals(AgentRoles.REVISOR, AgentRoles.byId("revisor")?.id)
        assertNull(AgentRoles.byId("outro"))
        assertNull(AgentRoles.byId(""))
    }

    @Test
    fun leituraNaoEscreve() {
        assertEquals(AgentRoles.Scope.READ, AgentRoles.byId(AgentRoles.AUXILIAR)!!.scope)
        assertEquals(AgentRoles.Scope.READ, AgentRoles.byId(AgentRoles.REVISOR)!!.scope)
        assertEquals(AgentRoles.Scope.READ, AgentRoles.byId(AgentRoles.PLANEJADOR)!!.scope)
        assertEquals(AgentRoles.Scope.WRITE, AgentRoles.byId(AgentRoles.IMPLEMENTADOR)!!.scope)
        assertEquals(AgentRoles.Scope.WRITE, AgentRoles.byId(AgentRoles.ORQUESTRADOR)!!.scope)
        assertTrue(AgentRoles.isLight(AgentRoles.AUXILIAR))
        assertTrue(AgentRoles.isLight(AgentRoles.IMPLEMENTADOR))
        assertEquals(AgentRoles.Tier.CRITICAL, AgentRoles.tierOf(AgentRoles.REVISOR))
        assertEquals(AgentRoles.Tier.CRITICAL, AgentRoles.tierOf(AgentRoles.PLANEJADOR))
        assertEquals(AgentRoles.Tier.CRITICAL, AgentRoles.tierOf(AgentRoles.ORQUESTRADOR))
    }

    @Test
    fun cadaAgenteTemModeloQuandoFazSentido() {
        val implementador = AgentRoles.byId(AgentRoles.IMPLEMENTADOR)!!
        assertEquals("sonnet", implementador.model("claude-code"))
        assertEquals("low", implementador.effort("claude-code"))
        assertEquals("gpt-6.2-sol", implementador.model("codex"))
        assertEquals("medium", implementador.effort("codex"))
        assertEquals("opencode-go/deepseek-v4.1-flash", implementador.model("opencode"))
        assertEquals("deepseek/deepseek-v4.1-flash", implementador.model("command-code"))
        assertEquals("low", implementador.effort("command-code"))
        assertEquals("gemini-4-hydrogen-low", implementador.model("antigravity"))
        val revisor = AgentRoles.byId(AgentRoles.REVISOR)!!
        val planejador = AgentRoles.byId(AgentRoles.PLANEJADOR)!!
        for (role in listOf(revisor, planejador)) {
            assertEquals("sonnet", role.model("claude-code"))
            assertEquals("medium", role.effort("claude-code"))
            assertEquals("gpt-6.2-sol", role.model("codex"))
            assertEquals("medium", role.effort("codex"))
            assertEquals("deepseek/deepseek-v4-pro", role.model("command-code"))
            assertNull(role.effort("command-code"))
        }
        assertEquals("opencode-go/deepseek-v4-pro", revisor.model("opencode"))
        assertEquals("gemini-4-neon-high", revisor.model("antigravity"))
        assertEquals("gemini-4-neon-high", AgentRoles.byId(AgentRoles.PLANEJADOR)!!.model("antigravity"))
        assertEquals("gemini-4-neon-medium", AgentRoles.byId(AgentRoles.ORQUESTRADOR)!!.model("antigravity"))
        assertEquals("deepseek/deepseek-v4-pro", AgentRoles.byId(AgentRoles.ORQUESTRADOR)!!.model("command-code"))
        assertNull(AgentRoles.byId(AgentRoles.ORQUESTRADOR)!!.effort("command-code"))
        assertEquals("gpt-6.3-astra", AgentRoles.byId(AgentRoles.ORQUESTRADOR)!!.model("codex"))
        assertEquals("medium", AgentRoles.byId(AgentRoles.ORQUESTRADOR)!!.effort("codex"))
        assertNotEquals(implementador.model("opencode"), revisor.model("opencode"))
        assertNotEquals(implementador.model("command-code"), revisor.model("command-code"))
        assertNotEquals(implementador.model("antigravity"), revisor.model("antigravity"))
        val auxiliar = AgentRoles.byId(AgentRoles.AUXILIAR)!!
        assertEquals("haiku", auxiliar.model("claude-code"))
        assertEquals("low", auxiliar.effort("claude-code"))
        assertEquals("gpt-6-luna", auxiliar.model("codex"))
        assertEquals("opencode-go/deepseek-v4.1-flash", auxiliar.model("opencode"))
        assertEquals("deepseek/deepseek-v4.1-flash", auxiliar.model("command-code"))
        assertEquals("gemini-4-hydrogen-low", auxiliar.model("antigravity"))
    }

    @Test
    fun todoPapelTemInstrucao() {
        for (role in AgentRoles.ALL) {
            assertTrue(role.id.isNotEmpty())
            assertTrue(role.prompt.length > 40)
        }
    }

    @Test
    fun resolveUsaPapelFixoQuandoDefinidoECasoContrarioOPedido() {
        assertEquals(AgentRoles.REVISOR, AgentRoles.resolve(AgentRoles.REVISOR, "")?.id)
        assertEquals(AgentRoles.REVISOR, AgentRoles.resolve(AgentRoles.REVISOR, AgentRoles.IMPLEMENTADOR)?.id)
        assertEquals(AgentRoles.PLANEJADOR, AgentRoles.resolve("", AgentRoles.PLANEJADOR)?.id)
        assertEquals(AgentRoles.REVISOR, AgentRoles.resolve("desconhecido", AgentRoles.REVISOR)?.id)
        assertNull(AgentRoles.resolve("", ""))
        assertNull(AgentRoles.resolve("", "desconhecido"))
    }
}
