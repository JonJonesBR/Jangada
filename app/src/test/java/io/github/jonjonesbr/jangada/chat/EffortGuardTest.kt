package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EffortGuardTest {

    @Test
    fun detectaEsforcoExtremoSemFalsoPositivo() {
        assertTrue(EffortGuard.isExtremeEffort("xhigh"))
        assertTrue(EffortGuard.isExtremeEffort("max"))
        assertTrue(EffortGuard.isExtremeEffort("ultra"))
        assertTrue(EffortGuard.isExtremeEffort("persistent"))
        assertTrue(EffortGuard.isExtremeEffort("XHIGH"))
        assertTrue(EffortGuard.isExtremeEffort("Max"))
        assertTrue(EffortGuard.isExtremeEffort("Ultra"))
        assertTrue(EffortGuard.isExtremeEffort("PERSISTENT"))
        assertFalse(EffortGuard.isExtremeEffort("high"))
        assertFalse(EffortGuard.isExtremeEffort("medium"))
        assertFalse(EffortGuard.isExtremeEffort("low"))
        assertFalse(EffortGuard.isExtremeEffort(""))
    }

    @Test
    fun detectaModeloExtremoSemConfundirMinimax() {
        assertTrue(EffortGuard.isExtremeModel("gemini-4-neon-xhigh", "Neon (XHigh)"))
        assertTrue(EffortGuard.isExtremeModel("claude-opus-max", "Opus (Max)"))
        assertTrue(EffortGuard.isExtremeModel("gpt-6.3-astra-ultra", "Astra (Ultra)"))
        assertTrue(EffortGuard.isExtremeModel("gpt-6.3-astra-persistent", "Astra (Persistent)"))
        assertTrue(EffortGuard.isExtremeModel("model-id", "Model (XHigh)"))
        assertFalse(EffortGuard.isExtremeModel("minimax-m2.5", "MiniMax M2.5"))
        assertFalse(EffortGuard.isExtremeModel("opencode-go/minimax-m2", "MiniMax"))
        assertFalse(EffortGuard.isExtremeModel("gemini-4-neon-high", "Neon (High)"))
    }

    @Test
    fun sufixoNoNomeDoModeloSoContaComVarianteIrmaSegura() {
        val codex = listOf("gpt-5.1-codex" to "GPT-5.1 Codex", "gpt-5.1-codex-max" to "GPT-5.1 Codex Max")
        assertFalse(EffortGuard.isExtremeOption("model", "gpt-5.1-codex-max", "GPT-5.1 Codex Max", codex))
        assertNull(EffortGuard.stepDownOption("model", "gpt-5.1-codex-max", codex))

        val qwen = listOf("qwen3-max" to "Qwen3 Max", "qwen3-coder" to "Qwen3 Coder")
        assertFalse(EffortGuard.isExtremeOption("model", "qwen3-max", "Qwen3 Max", qwen))

        val neon = listOf("gemini-4-neon-high" to "Neon (High)", "gemini-4-neon-xhigh" to "Neon (XHigh)")
        assertTrue(EffortGuard.isExtremeOption("model", "gemini-4-neon-xhigh", "Neon (XHigh)", neon))
        // O nível de raciocínio continua extremo mesmo sem alternativa menor.
        assertTrue(EffortGuard.isExtremeOption("thought_level", "max"))
    }

    @Test
    fun rebaixaEsforcoExtremoParaMedium() {
        assertEquals("medium", EffortGuard.stepDownEffort("xhigh"))
        assertEquals("medium", EffortGuard.stepDownEffort("max"))
        assertEquals("medium", EffortGuard.stepDownEffort("ultra"))
        assertEquals("medium", EffortGuard.stepDownEffort("persistent"))
        assertNull(EffortGuard.stepDownEffort("high"))
        assertNull(EffortGuard.stepDownEffort("medium"))
        assertNull(EffortGuard.stepDownEffort(""))
    }

    @Test
    fun rebaixaOpcaoDeEsforcoOuModeloDaMesmaFamilia() {
        val effortChoices = listOf("low" to "Low", "medium" to "Medium", "high" to "High", "xhigh" to "XHigh", "ultra" to "Ultra", "persistent" to "Persistent")
        assertEquals("high" to "High", EffortGuard.stepDownOption("thought_level", "xhigh", effortChoices))
        assertEquals("high" to "High", EffortGuard.stepDownOption("thought_level", "ultra", effortChoices))
        assertEquals("high" to "High", EffortGuard.stepDownOption("thought_level", "persistent", effortChoices))

        val noHighEffort = listOf("low" to "Low", "medium" to "Medium", "max" to "Max")
        assertEquals("medium" to "Medium", EffortGuard.stepDownOption("thought_level", "max", noHighEffort))

        val modelChoices = listOf(
            "gemini-4-neon-medium" to "Neon (Medium)",
            "gemini-4-neon-high" to "Neon (High)",
            "gemini-4-neon-xhigh" to "Neon (XHigh)",
            "gemini-4-hydrogen-high" to "Hydrogen (High)",
        )
        assertEquals(
            "gemini-4-neon-high" to "Neon (High)",
            EffortGuard.stepDownOption("model", "gemini-4-neon-xhigh", modelChoices),
        )

        val modelOnlyMedium = listOf(
            "gemini-4-neon-medium" to "Neon (Medium)",
            "gemini-4-neon-xhigh" to "Neon (XHigh)",
            "gemini-4-hydrogen-high" to "Hydrogen (High)",
        )
        assertEquals(
            "gemini-4-neon-medium" to "Neon (Medium)",
            EffortGuard.stepDownOption("model", "gemini-4-neon-xhigh", modelOnlyMedium),
        )

        val onlyExtreme = listOf("gemini-4-neon-xhigh" to "Neon (XHigh)")
        assertNull(EffortGuard.stepDownOption("model", "gemini-4-neon-xhigh", onlyExtreme))
    }
}
