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
        assertEquals(OpenCodeEconomy.FREE, OpenCodeEconomy.normalizeGeneral("free"))
        assertEquals(OpenCodeEconomy.OFF, OpenCodeEconomy.normalizeGeneral("off"))
        assertEquals(OpenCodeEconomy.OFF, OpenCodeEconomy.normalizeGeneral(null))
        assertEquals(OpenCodeEconomy.OFF, OpenCodeEconomy.normalizeGeneral("global"))
        assertEquals(OpenCodeEconomy.OFF, OpenCodeEconomy.normalizeGeneral("qualquer"))
    }

    @Test
    fun normalizaOTrabalho() {
        assertEquals(OpenCodeEconomy.GLOBAL, OpenCodeEconomy.normalizeJob("global"))
        assertEquals(OpenCodeEconomy.ON, OpenCodeEconomy.normalizeJob("on"))
        assertEquals(OpenCodeEconomy.FREE, OpenCodeEconomy.normalizeJob("free"))
        assertEquals(OpenCodeEconomy.OFF, OpenCodeEconomy.normalizeJob("off"))
        assertEquals(OpenCodeEconomy.GLOBAL, OpenCodeEconomy.normalizeJob(null))
        assertEquals(OpenCodeEconomy.GLOBAL, OpenCodeEconomy.normalizeJob("qualquer"))
    }

    @Test
    fun oTrabalhoSegueOuVenceOGeral() {
        // Sem escolha própria, vale o geral.
        assertTrue(OpenCodeEconomy.effective(OpenCodeEconomy.ON, null))
        assertTrue(OpenCodeEconomy.effective(OpenCodeEconomy.ON, OpenCodeEconomy.GLOBAL))
        assertTrue(OpenCodeEconomy.effective(OpenCodeEconomy.FREE, null))
        assertTrue(OpenCodeEconomy.usesFullFreeCatalog(OpenCodeEconomy.FREE, OpenCodeEconomy.GLOBAL))
        assertFalse(OpenCodeEconomy.usesFullFreeCatalog(OpenCodeEconomy.ON, null))
        assertFalse(OpenCodeEconomy.effective(OpenCodeEconomy.OFF, null))
        assertFalse(OpenCodeEconomy.effective(OpenCodeEconomy.OFF, OpenCodeEconomy.GLOBAL))
        // A escolha do trabalho vence o geral.
        assertTrue(OpenCodeEconomy.effective(OpenCodeEconomy.OFF, OpenCodeEconomy.ON))
        assertTrue(OpenCodeEconomy.usesFullFreeCatalog(OpenCodeEconomy.OFF, OpenCodeEconomy.FREE))
        assertFalse(OpenCodeEconomy.usesFullFreeCatalog(OpenCodeEconomy.FREE, OpenCodeEconomy.ON))
        assertFalse(OpenCodeEconomy.effective(OpenCodeEconomy.ON, OpenCodeEconomy.OFF))
        assertFalse(OpenCodeEconomy.effective(OpenCodeEconomy.FREE, OpenCodeEconomy.OFF))
        // Um valor desconhecido no geral conta como desligado.
        assertTrue(OpenCodeEconomy.effective("qualquer", OpenCodeEconomy.ON))
        assertFalse(OpenCodeEconomy.effective("qualquer", null))
        assertEquals(OpenCodeEconomy.FREE, OpenCodeEconomy.valueFor(OpenCodeEconomy.ON, OpenCodeEconomy.FREE))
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
        assertEquals(OpenCodeEconomy.MODEL, agents.getJSONObject("explore").getString("model"))
        // Modo ON não fixa build/plan nem passos rígidos, nem usa small_model obsoleto.
        assertFalse(agents.has("plan"))
        assertFalse(agents.has("build"))
        assertFalse(agents.getJSONObject("explore").has("steps"))
        assertFalse(json.has("small_model"))
        // Nada de permissões no preset.
        assertFalse(json.has("permissions"))
        assertTrue(OpenCodeEconomy.configJson().endsWith("\n"))
    }

    @Test
    fun detectaDisponibilidadeDoGoSemForcarGoParaQuemUsaSoGratis() {
        val goLimits = PlanLimits(listOf(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 40, null)), 0L)
        val localOnlyLimits = PlanLimits(emptyList(), 0L)
        // Sem leitura anterior: só considera Go disponível se houver janelas de Go ou modelo Go salvo.
        assertFalse(OpenCodeEconomy.isGoAvailable(null, null, null))
        assertFalse(OpenCodeEconomy.isGoAvailable(null, localOnlyLimits, null))
        assertTrue(OpenCodeEconomy.isGoAvailable(null, goLimits, null))
        assertTrue(OpenCodeEconomy.isGoAvailable(null, null, "opencode-go/deepseek-v4-pro"))
        // Leitura explícita vence limites antigos em cache.
        assertFalse(OpenCodeEconomy.isGoAvailable(false, goLimits, "opencode-go/deepseek-v4-pro"))
        assertTrue(OpenCodeEconomy.isGoAvailable(true, null, null))

        // Sem conta Go, o modo ON usa o grátis padrão e nunca devolve opencode-go/.
        assertEquals(OpenCodeEconomy.FREE_MODEL, OpenCodeEconomy.modelFor(goExhausted = false, savedModel = null, goAvailable = false))
        assertEquals(
            OpenCodeEconomy.FREE_MODEL,
            OpenCodeEconomy.chatModel(goExhausted = false, savedModel = "opencode-go/deepseek-v4-pro", goAvailable = false),
        )
    }

    @Test
    fun caiParaModeloGratisQuandoGoAcabouOuChatEstaNoZenFree() {
        assertTrue(OpenCodeEconomy.isFreeModel("opencode/beam-free"))
        assertTrue(OpenCodeEconomy.isFreeModel("opencode/big-pickle"))
        assertFalse(OpenCodeEconomy.isFreeModel("opencode/bad\"-free"))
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
        assertEquals(OpenCodeEconomy.FREE_MODEL, OpenCodeEconomy.callModel(false, null, goAvailable = false))
        assertEquals("opencode/beam-free", OpenCodeEconomy.callModel(true, "opencode/beam-free"))
        assertEquals("opencode/big-pickle", OpenCodeEconomy.callModel(false, "opencode/big-pickle"))

        // Modelos grátis compactam em 75% (buffer 25%, keep 12000).
        val freeJson = JSONObject(OpenCodeEconomy.configJson(OpenCodeEconomy.FREE_MODEL))
        assertEquals(OpenCodeEconomy.FREE_MODEL, freeJson.getString("model"))
        assertEquals(OpenCodeEconomy.FREE_MODEL, freeJson.getJSONObject("agents").getJSONObject("title").getString("model"))
        assertEquals(OpenCodeEconomy.FREE_MODEL, freeJson.getJSONObject("agents").getJSONObject("explore").getString("model"))
        val freeCompaction = freeJson.getJSONObject("compaction")
        assertEquals(12000, freeCompaction.getJSONObject("keep").getInt("tokens"))
        assertEquals("25%", freeCompaction.getString("buffer"))

        // AutoCompact.OFF omite a compactação tanto no Go quanto no grátis.
        assertFalse(JSONObject(OpenCodeEconomy.configJson(OpenCodeEconomy.MODEL, OpenCodeEconomy.MODEL, AutoCompact.OFF)).has("compaction"))
        assertFalse(JSONObject(OpenCodeEconomy.configJson(OpenCodeEconomy.FREE_MODEL, OpenCodeEconomy.FREE_MODEL, AutoCompact.OFF)).has("compaction"))

        // Quem manda é o modelo da conversa, não o dos auxiliares: BYOK não recebe compactação.
        assertFalse(JSONObject(OpenCodeEconomy.configJson(OpenCodeEconomy.MODEL, "anthropic/claude-sonnet")).has("compaction"))
        assertTrue(JSONObject(OpenCodeEconomy.configJson(OpenCodeEconomy.MODEL, "opencode-go/outro")).has("compaction"))
    }

    @Test
    fun modoCatalogoGratisCompletoEspecializaPapeisEResisteARotacaoDoCatalogo() {
        val fullCatalog = listOf(
            "opencode/big-pickle",
            "opencode/flint-v1.1-free",
            "opencode/mimo-v2.6-flash-free",
            "opencode/deepseek-v4.1-flash-free",
        )
        assertEquals(
            OpenCodeEconomy.FREE_BUILD_MODEL,
            OpenCodeEconomy.modelFor(false, null, goAvailable = true, mode = OpenCodeEconomy.FREE, availableFreeModels = fullCatalog),
        )
        assertEquals(
            OpenCodeEconomy.FREE_LIGHT_MODEL,
            OpenCodeEconomy.helperModelFor(false, null, goAvailable = true, mode = OpenCodeEconomy.FREE, availableFreeModels = fullCatalog),
        )
        assertEquals(OpenCodeEconomy.FREE_PLAN_MODEL, OpenCodeEconomy.planModelFor(OpenCodeEconomy.FREE, fullCatalog))
        assertEquals(OpenCodeEconomy.FREE_BUILD_MODEL, OpenCodeEconomy.buildModelFor(OpenCodeEconomy.FREE, fullCatalog))
        assertEquals(null, OpenCodeEconomy.planModelFor(OpenCodeEconomy.ON, fullCatalog))
        assertEquals(null, OpenCodeEconomy.buildModelFor(OpenCodeEconomy.ON, fullCatalog))

        val json = JSONObject(
            OpenCodeEconomy.configJson(
                model = OpenCodeEconomy.FREE_BUILD_MODEL,
                chatModel = OpenCodeEconomy.FREE_BUILD_MODEL,
                helperModel = OpenCodeEconomy.FREE_LIGHT_MODEL,
                planModel = OpenCodeEconomy.FREE_PLAN_MODEL,
                buildModel = OpenCodeEconomy.FREE_BUILD_MODEL,
            ),
        )
        val agents = json.getJSONObject("agents")
        assertEquals(OpenCodeEconomy.FREE_PLAN_MODEL, agents.getJSONObject("plan").getString("model"))
        assertEquals(OpenCodeEconomy.FREE_BUILD_MODEL, agents.getJSONObject("build").getString("model"))
        assertEquals(OpenCodeEconomy.FREE_LIGHT_MODEL, agents.getJSONObject("explore").getString("model"))
        assertEquals(OpenCodeEconomy.FREE_LIGHT_MODEL, agents.getJSONObject("compaction").getString("model"))
        assertEquals("25%", json.getJSONObject("compaction").getString("buffer"))

        // Quando os preferidos saem do catálogo, cai para o próximo disponível ou um grátis vivo determinístico.
        val rotated = listOf("opencode/zeta-free", "opencode/alpha-free")
        assertEquals("opencode/alpha-free", OpenCodeEconomy.pickFrom(OpenCodeEconomy.FREE_BUILD_PREFERENCES, rotated))
        assertEquals(
            "opencode/alpha-free",
            OpenCodeEconomy.pickModel(listOf("opencode/zeta-free" to "Zeta", "opencode/alpha-free" to "Alpha"), fullFreeCatalog = true),
        )
        assertEquals(null, OpenCodeEconomy.pickModel(listOf("anthropic/claude" to "Claude"), fullFreeCatalog = true))

        // Modelo grátis salvo que rodou fora do catálogo é trocado pelo preset.
        assertEquals(
            OpenCodeEconomy.FREE_BUILD_MODEL,
            OpenCodeEconomy.chatModel(false, "opencode/antigo-free", goAvailable = false, mode = OpenCodeEconomy.FREE, availableFreeModels = fullCatalog),
        )
        // Modelo Go salvo é ignorado no modo FREE.
        assertEquals(
            OpenCodeEconomy.FREE_BUILD_MODEL,
            OpenCodeEconomy.chatModel(false, "opencode-go/deepseek-v4-pro", goAvailable = true, mode = OpenCodeEconomy.FREE, availableFreeModels = fullCatalog),
        )

        // jangada-call no modo FREE diferencia raciocínio (revisor/planejador) de execução (implementador/orquestrador).
        assertEquals(
            OpenCodeEconomy.FREE_PLAN_MODEL,
            OpenCodeEconomy.callModel(false, null, goAvailable = true, mode = OpenCodeEconomy.FREE, roleId = AgentRoles.REVISOR, availableFreeModels = fullCatalog),
        )
        assertEquals(
            OpenCodeEconomy.FREE_PLAN_MODEL,
            OpenCodeEconomy.callModel(false, null, goAvailable = true, mode = OpenCodeEconomy.FREE, roleId = AgentRoles.PLANEJADOR, availableFreeModels = fullCatalog),
        )
        assertEquals(
            OpenCodeEconomy.FREE_BUILD_MODEL,
            OpenCodeEconomy.callModel(false, null, goAvailable = true, mode = OpenCodeEconomy.FREE, roleId = AgentRoles.IMPLEMENTADOR, availableFreeModels = fullCatalog),
        )
        assertEquals(
            OpenCodeEconomy.FREE_BUILD_MODEL,
            OpenCodeEconomy.callModel(false, null, goAvailable = true, mode = OpenCodeEconomy.FREE, roleId = AgentRoles.ORQUESTRADOR, availableFreeModels = fullCatalog),
        )
        // Se o big-pickle sair do catálogo, o revisor cai para a próxima preferência viva.
        val withoutBigPickle = listOf("opencode/flint-v1.1-free", "opencode/hy4-flash-free")
        assertEquals(
            "opencode/hy4-flash-free",
            OpenCodeEconomy.callModel(false, null, goAvailable = false, mode = OpenCodeEconomy.FREE, roleId = AgentRoles.REVISOR, availableFreeModels = withoutBigPickle),
        )
        // No modo ON, modelo grátis salvo que sumiu do catálogo também cai para o grátis vivo.
        assertEquals(
            "opencode/alpha-free",
            OpenCodeEconomy.callModel(false, "opencode/antigo-free", goAvailable = false, mode = OpenCodeEconomy.ON, availableFreeModels = rotated),
        )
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
