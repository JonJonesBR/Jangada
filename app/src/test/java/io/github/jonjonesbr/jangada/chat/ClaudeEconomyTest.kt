package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeEconomyTest {
    private val subagents = "export CLAUDE_CODE_SUBAGENT_MODEL=sonnet; "

    private val cwd = "/root/projeto"
    private val connectors = "export ENABLE_CLAUDEAI_MCP_SERVERS=false; "

    private fun prefix(on: Boolean, autoCompact: String, model: String) = ClaudeEconomy.envPrefix(on, autoCompact, model, cwd)

    @Test
    fun desligadaNaoMudaNada() {
        assertEquals("", prefix(false, AutoCompact.DEFAULT, ""))
        assertEquals(AutoCompact.claudeEnvPrefix("150k"), prefix(false, "150k", "opus"))
        assertEquals("", ClaudeEconomy.envSuffix(false, AutoCompact.DEFAULT, "", cwd))
        assertEquals("", ClaudeEconomy.args(false, ""))
        assertEquals(CodeMode.chatArg(true), ClaudeEconomy.args(false, "", codeMode = true))
    }

    @Test
    fun automaticaCompactaEm200MilSemPassarPorCimaDoQueOClaudeJaTem() {
        val auto = prefix(false, AutoCompact.AUTO, "")

        assertTrue(auto.startsWith("grep -qs autoCompactWindow \"\$HOME/.claude/settings.json\" "))
        assertTrue(auto.contains("/root/projeto/.claude/settings.local.json"))
        assertTrue(auto.endsWith("|| export CLAUDE_CODE_AUTO_COMPACT_WINDOW=\${CLAUDE_CODE_AUTO_COMPACT_WINDOW:-200000}; "))
        assertEquals(
            "; unset CLAUDE_CODE_AUTO_COMPACT_WINDOW",
            ClaudeEconomy.envSuffix(false, AutoCompact.AUTO, "", cwd),
        )
    }

    @Test
    fun ligadaCompactaEm200MilEBarateiaSoOsSubagentes() {
        val window = "export CLAUDE_CODE_AUTO_COMPACT_WINDOW=200000; "

        assertEquals(window + subagents + connectors, prefix(true, AutoCompact.DEFAULT, "opus"))
        assertEquals(window + subagents + connectors, prefix(true, AutoCompact.AUTO, "opus"))
        assertEquals(" --settings '{\"syncClaudeAiSkills\":false}'", ClaudeEconomy.args(true, "opus"))
        assertEquals(
            "; unset CLAUDE_CODE_AUTO_COMPACT_WINDOW CLAUDE_CODE_SUBAGENT_MODEL ENABLE_CLAUDEAI_MCP_SERVERS",
            ClaudeEconomy.envSuffix(true, AutoCompact.DEFAULT, "opus", cwd),
        )
    }

    @Test
    fun semModeloEscolhidoPlanejaNoOpusEFazNoSonnet() {
        val script = prefix(true, AutoCompact.AUTO, "")

        assertTrue(script.contains("JANGADA_MODEL=; grep -qsE"))
        assertTrue(script.endsWith("|| [ -n \"\$ANTHROPIC_MODEL\" ] || JANGADA_MODEL=opusplan; "))
        assertTrue(ClaudeEconomy.args(true, "").endsWith(" \${JANGADA_MODEL:+--model \"\$JANGADA_MODEL\"}"))
    }

    @Test
    fun codeModeVaiNoMesmoSettings() {
        val args = ClaudeEconomy.args(true, "opus", codeMode = true)

        assertEquals(1, args.split("--settings").size - 1)
        assertTrue(args.contains("CLAUDE_CODE_EXPERIMENTAL_CODE_MODE"))
        assertTrue(args.contains("syncClaudeAiSkills"))
    }

    @Test
    fun aCompactacaoEscolhidaVence() {
        assertTrue(prefix(true, "150k", "opus").startsWith("export CLAUDE_CODE_AUTO_COMPACT_WINDOW=150000; $subagents"))
        assertTrue(prefix(true, AutoCompact.OFF, "opus").startsWith("export DISABLE_AUTO_COMPACT=1; $subagents"))
        // No Claude, 50% já vale como o padrão do agente.
        assertTrue(prefix(true, "50", "opus").startsWith("export CLAUDE_CODE_AUTO_COMPACT_WINDOW=200000; "))
    }

    @Test
    fun comHaikuOsSubagentesNaoSobemDePreco() {
        assertFalse(prefix(true, AutoCompact.DEFAULT, "haiku").contains("SUBAGENT"))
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
