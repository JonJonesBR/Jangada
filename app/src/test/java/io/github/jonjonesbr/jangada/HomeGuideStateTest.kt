package io.github.jonjonesbr.jangada

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeGuideStateTest {
    private val chat = listOf("claude-code", "codex", "opencode")

    private fun state(chosen: String = "", installed: Set<String> = emptySet(), busy: Set<String> = emptySet()) =
        HomeGuideState.of(chosen, chat, installed, busy)

    @Test
    fun daEscolhaAPrimeiraConversa() {
        assertEquals(HomeGuideState.Choose, state())
        assertEquals(HomeGuideState.Installing("codex"), state(chosen = "codex", busy = setOf("codex")))
        assertEquals(HomeGuideState.Ready("codex"), state(chosen = "codex", installed = setOf("codex")))
        // A instalação falhou ou foi cancelada: volta à escolha.
        assertEquals(HomeGuideState.Choose, state(chosen = "codex"))
    }

    @Test
    fun oEscolhidoVemAntesDosOutros() {
        assertEquals(HomeGuideState.Ready("opencode"), state(chosen = "opencode", installed = setOf("claude-code", "opencode")))
        assertEquals(HomeGuideState.Installing("opencode"), state(chosen = "opencode", installed = setOf("claude-code"), busy = setOf("opencode")))
    }

    @Test
    fun quemInstalouPelaListaTambemSegue() {
        assertEquals(HomeGuideState.Installing("codex"), state(busy = setOf("codex")))
        assertEquals(HomeGuideState.Ready("claude-code"), state(installed = setOf("claude-code")))
        // Agente só de terminal não tem conversa no app.
        assertEquals(HomeGuideState.Choose, state(installed = setOf("freebuff")))
    }
}
