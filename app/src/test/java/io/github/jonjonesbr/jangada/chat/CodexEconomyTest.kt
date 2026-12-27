package io.github.jonjonesbr.jangada.chat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodexEconomyTest {

    @Test
    fun normalizaOGeral() {
        assertEquals(CodexEconomy.ON, CodexEconomy.normalizeGeneral("on"))
        assertEquals(CodexEconomy.OFF, CodexEconomy.normalizeGeneral("off"))
        assertEquals(CodexEconomy.LIGHT, CodexEconomy.normalizeGeneral("light"))
        assertEquals(CodexEconomy.OFF, CodexEconomy.normalizeGeneral(null))
        assertEquals(CodexEconomy.OFF, CodexEconomy.normalizeGeneral("global"))
        assertEquals(CodexEconomy.OFF, CodexEconomy.normalizeGeneral("qualquer"))
    }

    @Test
    fun normalizaOTrabalho() {
        assertEquals(CodexEconomy.GLOBAL, CodexEconomy.normalizeJob("global"))
        assertEquals(CodexEconomy.ON, CodexEconomy.normalizeJob("on"))
        assertEquals(CodexEconomy.OFF, CodexEconomy.normalizeJob("off"))
        assertEquals(CodexEconomy.LIGHT, CodexEconomy.normalizeJob("light"))
        assertEquals(CodexEconomy.GLOBAL, CodexEconomy.normalizeJob(null))
        assertEquals(CodexEconomy.GLOBAL, CodexEconomy.normalizeJob("qualquer"))
    }

    @Test
    fun oTrabalhoSegueOuVenceOGeral() {
        assertTrue(CodexEconomy.effective(CodexEconomy.ON, null))
        assertTrue(CodexEconomy.effective(CodexEconomy.ON, CodexEconomy.GLOBAL))
        assertFalse(CodexEconomy.effective(CodexEconomy.OFF, null))
        assertFalse(CodexEconomy.effective(CodexEconomy.OFF, CodexEconomy.GLOBAL))
        assertTrue(CodexEconomy.effective(CodexEconomy.OFF, CodexEconomy.ON))
        assertFalse(CodexEconomy.effective(CodexEconomy.ON, CodexEconomy.OFF))
        assertTrue(CodexEconomy.effective(CodexEconomy.LIGHT, null))
        assertTrue(CodexEconomy.effective(CodexEconomy.OFF, CodexEconomy.LIGHT))
        assertTrue(CodexEconomy.effective("qualquer", CodexEconomy.ON))
        assertFalse(CodexEconomy.effective("qualquer", null))
    }

    @Test
    fun soOModeloLeveComecaNoModeloLeve() {
        assertTrue(CodexEconomy.startsLight(CodexEconomy.LIGHT, null))
        assertTrue(CodexEconomy.startsLight(CodexEconomy.ON, CodexEconomy.LIGHT))
        assertFalse(CodexEconomy.startsLight(CodexEconomy.DEFAULT, null))
        assertFalse(CodexEconomy.startsLight(CodexEconomy.LIGHT, CodexEconomy.ON))
    }

    @Test
    fun configJsonIncluiChavesDeEconomiaERespeitaAutoCompact() {
        val def = JSONObject(CodexEconomy.configJson(AutoCompact.DEFAULT))
        val agents = def.getJSONObject("agents")
        assertEquals(2, agents.getInt("max_concurrent_threads_per_session"))
        assertEquals("gpt-6-luna", agents.getString("default_subagent_model"))
        assertEquals("high", agents.getString("default_subagent_reasoning_effort"))
        assertEquals("gpt-6.2-sol", def.getString("review_model"))
        assertFalse(def.getJSONObject("features").getBoolean("fast_mode"))
        assertEquals(180_000L, def.getLong("model_auto_compact_token_limit"))

        // AutoCompact mais apertado (150k) vence 180k.
        val tight = JSONObject(CodexEconomy.configJson("150k"))
        assertEquals(150_000L, tight.getLong("model_auto_compact_token_limit"))

        // AutoCompact mais largo (300k) continua limitado a 180k pela economia.
        val wide = JSONObject(CodexEconomy.configJson("300k"))
        assertEquals(180_000L, wide.getLong("model_auto_compact_token_limit"))

        // AutoCompact desligado não injeta model_auto_compact_token_limit.
        val off = JSONObject(CodexEconomy.configJson(AutoCompact.OFF))
        assertFalse(off.has("model_auto_compact_token_limit"))
        assertFalse(off.getJSONObject("features").getBoolean("fast_mode"))
    }

    @Test
    fun sessionEnvExportaCodexConfigSoComEconomiaLigada() {
        val on = CodexEconomy.sessionEnv(economyOn = true, autoCompactSetting = AutoCompact.DEFAULT)
        assertTrue(on.startsWith("export CODEX_CONFIG="))
        assertTrue(on.endsWith("; "))
        assertTrue(on.contains("gpt-6-luna"))
        assertTrue(on.contains("fast_mode"))
        assertEquals("", CodexEconomy.sessionEnv(economyOn = false, autoCompactSetting = AutoCompact.DEFAULT))
    }

    @Test
    fun pickModelPrefereSolMaisNovoECaiParaPrefixo() {
        val choices = listOf(
            "gpt-6.3-astra" to "GPT-6.3 Astra",
            "gpt-6.1-sol" to "GPT-6.1 Sol",
            "gpt-6.2-sol" to "GPT-6.2 Sol",
        )
        assertEquals("gpt-6.2-sol", CodexEconomy.pickModel(choices))
        assertEquals("gpt-6.1-sol", CodexEconomy.pickModel(listOf("gpt-6.3-astra" to "Astra", "gpt-6.1-sol" to "Sol")))
        assertEquals("gpt-6.2-sol-preview", CodexEconomy.pickModel(listOf("gpt-6.2-sol-preview" to "Sol Preview")))
        assertNull(CodexEconomy.pickModel(listOf("gpt-6.3-astra" to "Astra")))
        assertNull(CodexEconomy.pickModel(emptyList()))
    }

    @Test
    fun pickEffortPrefereMediumComFallbackParaLow() {
        assertEquals("medium", CodexEconomy.pickEffort(listOf("low" to "Low", "medium" to "Medium", "high" to "High")))
        assertEquals("low", CodexEconomy.pickEffort(listOf("low" to "Low", "high" to "High")))
        assertNull(CodexEconomy.pickEffort(listOf("high" to "High")))
        assertNull(CodexEconomy.pickEffort(emptyList()))
    }
}
