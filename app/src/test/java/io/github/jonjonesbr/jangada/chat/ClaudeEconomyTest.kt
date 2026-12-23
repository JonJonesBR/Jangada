package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeEconomyTest {
    private val subagents = "export CLAUDE_CODE_SUBAGENT_MODEL=sonnet; "

    @Test
    fun desligadaNaoMudaNada() {
        assertEquals("", ClaudeEconomy.envPrefix(false, AutoCompact.DEFAULT, ""))
        assertEquals(AutoCompact.claudeEnvPrefix("150k"), ClaudeEconomy.envPrefix(false, "150k", "opus"))
        assertEquals("", ClaudeEconomy.envSuffix(false, AutoCompact.DEFAULT, ""))
    }

    @Test
    fun ligadaCompactaEm200MilEBarateiaSoOsSubagentes() {
        val prefix = ClaudeEconomy.envPrefix(true, AutoCompact.DEFAULT, "opus")

        assertEquals("export CLAUDE_CODE_AUTO_COMPACT_WINDOW=200000; $subagents", prefix)
        assertFalse(prefix.contains("--model"))
        assertEquals(
            "; unset CLAUDE_CODE_AUTO_COMPACT_WINDOW CLAUDE_CODE_SUBAGENT_MODEL",
            ClaudeEconomy.envSuffix(true, AutoCompact.DEFAULT, "opus"),
        )
    }

    @Test
    fun aCompactacaoEscolhidaVence() {
        assertEquals("export CLAUDE_CODE_AUTO_COMPACT_WINDOW=150000; $subagents", ClaudeEconomy.envPrefix(true, "150k", ""))
        assertEquals("export DISABLE_AUTO_COMPACT=1; $subagents", ClaudeEconomy.envPrefix(true, AutoCompact.OFF, ""))
        // No Claude, 50% já vale como o padrão do agente.
        assertEquals("export CLAUDE_CODE_AUTO_COMPACT_WINDOW=200000; $subagents", ClaudeEconomy.envPrefix(true, "50", ""))
    }

    @Test
    fun comHaikuOsSubagentesNaoSobemDePreco() {
        assertFalse(ClaudeEconomy.envPrefix(true, AutoCompact.DEFAULT, "haiku").contains("SUBAGENT"))
    }

    @Test
    fun trabalhoVenceOGeral() {
        assertFalse(ClaudeEconomy.effective("off", null))
        assertTrue(ClaudeEconomy.effective("on", ClaudeEconomy.GLOBAL))
        assertFalse(ClaudeEconomy.effective("on", "off"))
        assertTrue(ClaudeEconomy.effective("off", "on"))
        assertFalse(ClaudeEconomy.effective("estranho", "estranho"))
    }
}
