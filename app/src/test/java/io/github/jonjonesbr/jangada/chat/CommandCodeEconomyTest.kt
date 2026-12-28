package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandCodeEconomyTest {

    @Test
    fun normalizaAjusteGeralEDeTrabalho() {
        assertEquals(CommandCodeEconomy.ON, CommandCodeEconomy.DEFAULT)
        for (value in listOf("off", "on", "light", "free")) {
            assertEquals(value, CommandCodeEconomy.normalizeGeneral(value))
            assertEquals(value, CommandCodeEconomy.normalizeJob(value))
        }
        assertEquals(CommandCodeEconomy.OFF, CommandCodeEconomy.normalizeGeneral(null))
        assertEquals(CommandCodeEconomy.OFF, CommandCodeEconomy.normalizeGeneral("outro"))
        assertEquals(CommandCodeEconomy.GLOBAL, CommandCodeEconomy.normalizeJob(null))
        assertEquals(CommandCodeEconomy.GLOBAL, CommandCodeEconomy.normalizeJob("outro"))
        assertEquals(CommandCodeEconomy.GLOBAL, CommandCodeEconomy.normalizeJob("global"))
    }

    @Test
    fun trabalhoSobrepoeOuSegueGeral() {
        assertEquals(CommandCodeEconomy.ON, CommandCodeEconomy.valueFor(CommandCodeEconomy.ON, CommandCodeEconomy.GLOBAL))
        assertEquals(CommandCodeEconomy.FREE, CommandCodeEconomy.valueFor(CommandCodeEconomy.ON, CommandCodeEconomy.FREE))
        assertEquals(CommandCodeEconomy.OFF, CommandCodeEconomy.valueFor(CommandCodeEconomy.LIGHT, CommandCodeEconomy.OFF))

        assertTrue(CommandCodeEconomy.effective(CommandCodeEconomy.ON, CommandCodeEconomy.GLOBAL))
        assertFalse(CommandCodeEconomy.effective(CommandCodeEconomy.ON, CommandCodeEconomy.OFF))
        assertTrue(CommandCodeEconomy.startsLight(CommandCodeEconomy.OFF, CommandCodeEconomy.LIGHT))
        assertFalse(CommandCodeEconomy.startsLight(CommandCodeEconomy.LIGHT, CommandCodeEconomy.FREE))
        assertTrue(CommandCodeEconomy.usesFreeModels(CommandCodeEconomy.FREE, CommandCodeEconomy.GLOBAL))
        assertFalse(CommandCodeEconomy.usesFreeModels(CommandCodeEconomy.FREE, CommandCodeEconomy.ON))
    }

    @Test
    fun identificaModelosFreeValidos() {
        assertTrue(CommandCodeEconomy.isFreeModel("recursive/flint-v1.1:free"))
        assertTrue(CommandCodeEconomy.isFreeModel("stealth/crux-alpha:FREE"))
        assertFalse(CommandCodeEconomy.isFreeModel("deepseek/deepseek-v4.1-flash"))
        assertFalse(CommandCodeEconomy.isFreeModel(null))
        assertFalse(CommandCodeEconomy.isFreeModel(""))
        assertFalse(CommandCodeEconomy.isFreeModel("a/b:free\n"))
        assertFalse(CommandCodeEconomy.isFreeModel("a/\"b:free"))
    }

    @Test
    fun tetoDeCompactacaoRespeitaOffETetoMenorDoUsuario() {
        assertNull(CommandCodeEconomy.compactTokensFor(AutoCompact.OFF))
        assertEquals(256_000L, CommandCodeEconomy.compactTokensFor(AutoCompact.DEFAULT))
        assertEquals(256_000L, CommandCodeEconomy.compactTokensFor("300k"))
        assertEquals(200_000L, CommandCodeEconomy.compactTokensFor("200k"))
        assertEquals(150_000L, CommandCodeEconomy.compactTokensFor("150k"))
        assertEquals(256_000L, CommandCodeEconomy.compactTokensFor("50"))
    }

    @Test
    fun pickModelEPickEffortSeguemModoECatalogoVivo() {
        val mixed = listOf(
            "deepseek/deepseek-v4-pro" to "DeepSeek V4 Pro",
            "z-ai/glm-5.3-flash" to "GLM 5.3 Flash",
            "deepseek/deepseek-v4.1-flash" to "DeepSeek V4.1 Flash",
            "stealth/crux-alpha:free" to "Crux Alpha",
            "recursive/flint-v1.1:free" to "Flint V1.1",
        )
        assertNull(CommandCodeEconomy.pickModel(mixed, CommandCodeEconomy.OFF))
        assertNull(CommandCodeEconomy.pickModel(mixed, CommandCodeEconomy.ON))
        assertEquals("deepseek/deepseek-v4.1-flash", CommandCodeEconomy.pickModel(mixed, CommandCodeEconomy.LIGHT))
        assertEquals("recursive/flint-v1.1:free", CommandCodeEconomy.pickModel(mixed, CommandCodeEconomy.FREE))

        // Sem DeepSeek Flash, cai para GLM Flash; sem nenhum leve, devolve null.
        val onlyGlm = listOf("z-ai/glm-5.3-flash" to "GLM 5.3 Flash")
        assertEquals("z-ai/glm-5.3-flash", CommandCodeEconomy.pickModel(onlyGlm, CommandCodeEconomy.LIGHT))
        assertNull(CommandCodeEconomy.pickModel(listOf("deepseek/deepseek-v4-pro" to "Pro"), CommandCodeEconomy.LIGHT))

        // Rotação no catálogo :free: cai em ordem alfabética para o que sobreviveu.
        val rotatedFree = listOf("novo/zeta:free" to "Zeta", "novo/alfa:free" to "Alfa")
        assertEquals("novo/alfa:free", CommandCodeEconomy.pickModel(rotatedFree, CommandCodeEconomy.FREE))
        assertNull(CommandCodeEconomy.pickModel(listOf("deepseek/deepseek-v4-pro" to "Pro"), CommandCodeEconomy.FREE))

        // Esforço só no modo LIGHT: low preferido, medium alternativo.
        val flashEfforts = listOf("off" to "Off", "low" to "Low", "high" to "High")
        val medEfforts = listOf("medium" to "Medium", "high" to "High")
        val proEfforts = listOf("off" to "Off", "high" to "High", "max" to "Max")
        assertEquals("low", CommandCodeEconomy.pickEffort(flashEfforts, CommandCodeEconomy.LIGHT))
        assertEquals("medium", CommandCodeEconomy.pickEffort(medEfforts, CommandCodeEconomy.LIGHT))
        assertNull(CommandCodeEconomy.pickEffort(proEfforts, CommandCodeEconomy.LIGHT))
        assertNull(CommandCodeEconomy.pickEffort(flashEfforts, CommandCodeEconomy.ON))
        assertNull(CommandCodeEconomy.pickEffort(flashEfforts, CommandCodeEconomy.FREE))
    }

    @Test
    fun creditosEsgotadosESupressaoDeAviso() {
        assertFalse(CommandCodeEconomy.isCreditsExhausted(null))
        val okLimits = PlanLimits(listOf(LimitWindow(LimitWindow.Kind.OTHER, 80, null, "Créditos")), 1L)
        val exhausted = PlanLimits(listOf(LimitWindow(LimitWindow.Kind.OTHER, 100, null, "Créditos")), 1L)
        assertFalse(CommandCodeEconomy.isCreditsExhausted(okLimits))
        assertTrue(CommandCodeEconomy.isCreditsExhausted(exhausted))

        assertTrue(CommandCodeEconomy.shouldDropCreditsWarning("deepseek/deepseek-v4-pro", CommandCodeEconomy.FREE))
        assertTrue(CommandCodeEconomy.shouldDropCreditsWarning("recursive/flint-v1.1:free", CommandCodeEconomy.ON))
        assertFalse(CommandCodeEconomy.shouldDropCreditsWarning("deepseek/deepseek-v4-pro", CommandCodeEconomy.ON))
        assertFalse(CommandCodeEconomy.shouldDropCreditsWarning(null, CommandCodeEconomy.OFF))
    }

    @Test
    fun callModelEHelperModelRespeitamModoECreditos() {
        // OFF nunca sobrescreve, mesmo sem créditos.
        assertNull(CommandCodeEconomy.callModel(CommandCodeEconomy.OFF, AgentRoles.REVISOR, creditsExhausted = true))

        // ON com créditos deixa o modelo do papel; sem créditos cai para :free adequado ao papel.
        assertNull(CommandCodeEconomy.callModel(CommandCodeEconomy.ON, AgentRoles.REVISOR, creditsExhausted = false))
        assertEquals(
            "stealth/crux-alpha:free",
            CommandCodeEconomy.callModel(CommandCodeEconomy.ON, AgentRoles.REVISOR, creditsExhausted = true),
        )
        assertEquals(
            "recursive/flint-v1.1:free",
            CommandCodeEconomy.callModel(CommandCodeEconomy.ON, AgentRoles.IMPLEMENTADOR, creditsExhausted = true),
        )

        // LIGHT usa modelo leve com créditos, e cai para :free sem créditos.
        assertEquals(
            CommandCodeEconomy.DEFAULT_HELPER_MODEL,
            CommandCodeEconomy.callModel(CommandCodeEconomy.LIGHT, AgentRoles.REVISOR, creditsExhausted = false),
        )
        assertEquals(
            "stealth/crux-alpha:free",
            CommandCodeEconomy.callModel(CommandCodeEconomy.LIGHT, AgentRoles.PLANEJADOR, creditsExhausted = true),
        )

        // FREE sempre escolhe :free, respeitando o catálogo vivo e rotação.
        assertEquals(
            "stealth/glyph-cluster:free",
            CommandCodeEconomy.callModel(
                CommandCodeEconomy.FREE,
                AgentRoles.REVISOR,
                creditsExhausted = false,
                availableFreeModels = listOf("stealth/glyph-cluster:free", "recursive/flint-v1.1:free"),
            ),
        )
        assertEquals(
            "novo/beta:free",
            CommandCodeEconomy.callModel(
                CommandCodeEconomy.FREE,
                AgentRoles.IMPLEMENTADOR,
                creditsExhausted = false,
                availableFreeModels = listOf("novo/zeta:free", "novo/beta:free"),
            ),
        )

        // Helper do preset: pago nos modos pagos, :free no modo FREE.
        assertEquals(CommandCodeEconomy.DEFAULT_HELPER_MODEL, CommandCodeEconomy.helperModel(CommandCodeEconomy.ON))
        assertEquals(
            "reflection/beam-contributor:free",
            CommandCodeEconomy.helperModel(CommandCodeEconomy.FREE, listOf("reflection/beam-contributor:free")),
        )
    }
}
