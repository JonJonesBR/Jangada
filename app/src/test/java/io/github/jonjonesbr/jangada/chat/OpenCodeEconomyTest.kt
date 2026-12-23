package io.github.jonjonesbr.jangada.chat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeEconomyTest {

    @Test
    fun normalizaOGeral() {
        assertEquals(OpenCodeEconomy.ON, OpenCodeEconomy.normalizeGeneral("on"))
        assertEquals(OpenCodeEconomy.OFF, OpenCodeEconomy.normalizeGeneral("off"))
        assertEquals(OpenCodeEconomy.OFF, OpenCodeEconomy.normalizeGeneral(null))
        assertEquals(OpenCodeEconomy.OFF, OpenCodeEconomy.normalizeGeneral("global"))
        assertEquals(OpenCodeEconomy.OFF, OpenCodeEconomy.normalizeGeneral("qualquer"))
    }

    @Test
    fun normalizaOTrabalho() {
        assertEquals(OpenCodeEconomy.GLOBAL, OpenCodeEconomy.normalizeJob("global"))
        assertEquals(OpenCodeEconomy.ON, OpenCodeEconomy.normalizeJob("on"))
        assertEquals(OpenCodeEconomy.OFF, OpenCodeEconomy.normalizeJob("off"))
        assertEquals(OpenCodeEconomy.GLOBAL, OpenCodeEconomy.normalizeJob(null))
        assertEquals(OpenCodeEconomy.GLOBAL, OpenCodeEconomy.normalizeJob("qualquer"))
    }

    @Test
    fun oTrabalhoSegueOuVenceOGeral() {
        // Sem escolha própria, vale o geral.
        assertTrue(OpenCodeEconomy.effective(OpenCodeEconomy.ON, null))
        assertTrue(OpenCodeEconomy.effective(OpenCodeEconomy.ON, OpenCodeEconomy.GLOBAL))
        assertFalse(OpenCodeEconomy.effective(OpenCodeEconomy.OFF, null))
        assertFalse(OpenCodeEconomy.effective(OpenCodeEconomy.OFF, OpenCodeEconomy.GLOBAL))
        // A escolha do trabalho vence o geral.
        assertTrue(OpenCodeEconomy.effective(OpenCodeEconomy.OFF, OpenCodeEconomy.ON))
        assertFalse(OpenCodeEconomy.effective(OpenCodeEconomy.ON, OpenCodeEconomy.OFF))
        // Um valor desconhecido no geral conta como desligado.
        assertTrue(OpenCodeEconomy.effective("qualquer", OpenCodeEconomy.ON))
        assertFalse(OpenCodeEconomy.effective("qualquer", null))
    }

    @Test
    fun jsonTemSoOPresetEsperado() {
        val json = JSONObject(OpenCodeEconomy.configJson())
        assertEquals("https://opencode.ai/config.json", json.getString("\$schema"))
        assertEquals(OpenCodeEconomy.MODEL, json.getString("model"))
        val compaction = json.getJSONObject("compaction")
        assertEquals(30000, compaction.getJSONObject("keep").getInt("tokens"))
        assertEquals("70%", compaction.getString("buffer"))
        val agents = json.getJSONObject("agents")
        assertEquals(OpenCodeEconomy.MODEL, agents.getJSONObject("title").getString("model"))
        assertEquals(OpenCodeEconomy.MODEL, agents.getJSONObject("summary").getString("model"))
        assertEquals(OpenCodeEconomy.MODEL, agents.getJSONObject("compaction").getString("model"))
        // Nada de permissões no preset.
        assertFalse(json.has("permissions"))
        assertTrue(OpenCodeEconomy.configJson().endsWith("\n"))
    }

    @Test
    fun caiParaModeloGratisQuandoGoAcabouOuChatEstaNoZenFree() {
        assertTrue(OpenCodeEconomy.isFreeModel("opencode/beam-free"))
        assertTrue(OpenCodeEconomy.isFreeModel("opencode/big-pickle"))
        assertFalse(OpenCodeEconomy.isFreeModel("opencode-go/beam-free"))
        assertFalse(OpenCodeEconomy.isFreeModel("opencode-go/deepseek-v4.1-flash"))

        val okLimits = PlanLimits(listOf(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 40, null)), 0L)
        val exhaustedLimits = PlanLimits(listOf(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 100, null)), 0L)
        assertFalse(OpenCodeEconomy.isGoExhausted(okLimits))
        assertTrue(OpenCodeEconomy.isGoExhausted(exhaustedLimits))

        assertEquals(OpenCodeEconomy.MODEL, OpenCodeEconomy.modelFor(false, null))
        assertEquals(OpenCodeEconomy.MODEL, OpenCodeEconomy.modelFor(false, "opencode-go/deepseek-v4-pro"))
        assertEquals(OpenCodeEconomy.FREE_MODEL, OpenCodeEconomy.modelFor(true, "opencode-go/deepseek-v4-pro"))
        assertEquals(OpenCodeEconomy.FREE_MODEL, OpenCodeEconomy.modelFor(false, "opencode/beam-free"))

        assertEquals(null, OpenCodeEconomy.callModel(false, null))
        assertEquals(null, OpenCodeEconomy.callModel(false, "opencode-go/deepseek-v4-pro"))
        assertEquals(OpenCodeEconomy.FREE_MODEL, OpenCodeEconomy.callModel(true, "opencode-go/deepseek-v4-pro"))
        assertEquals("opencode/beam-free", OpenCodeEconomy.callModel(true, "opencode/beam-free"))
        assertEquals("opencode/big-pickle", OpenCodeEconomy.callModel(false, "opencode/big-pickle"))

        val freeJson = JSONObject(OpenCodeEconomy.configJson(OpenCodeEconomy.FREE_MODEL))
        assertEquals(OpenCodeEconomy.FREE_MODEL, freeJson.getString("model"))
        assertEquals(OpenCodeEconomy.FREE_MODEL, freeJson.getJSONObject("agents").getJSONObject("title").getString("model"))
        // Janela de 200 mil e sem gastar a cota do Go: compactar em 30% só repetiria resumos. Vale o padrão do OpenCode.
        assertFalse(freeJson.has("compaction"))
        // Quem manda é o modelo da conversa, não o dos títulos e resumos.
        assertFalse(JSONObject(OpenCodeEconomy.configJson(OpenCodeEconomy.MODEL, "anthropic/claude-sonnet")).has("compaction"))
        assertTrue(JSONObject(OpenCodeEconomy.configJson(OpenCodeEconomy.MODEL, "opencode-go/outro")).has("compaction"))
    }

    @Test
    fun compactacaoSegueOModeloDaConversa() {
        assertEquals(OpenCodeEconomy.MODEL, OpenCodeEconomy.chatModel(false, null))
        assertEquals("opencode-go/outro", OpenCodeEconomy.chatModel(false, "opencode-go/outro"))
        assertEquals("anthropic/claude-sonnet", OpenCodeEconomy.chatModel(true, "anthropic/claude-sonnet"))
        // Com o Go esgotado, o modelo salvo do Go não responde: a conversa segue no gratuito.
        assertEquals(OpenCodeEconomy.FREE_MODEL, OpenCodeEconomy.chatModel(true, "opencode-go/outro"))
        assertEquals(OpenCodeEconomy.FREE_MODEL, OpenCodeEconomy.chatModel(true, null))
    }
}
