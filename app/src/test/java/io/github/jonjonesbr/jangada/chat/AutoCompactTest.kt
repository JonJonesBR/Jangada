package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCompactTest {

    @Test
    fun trabalhoSegueOGeralQuandoNaoTemValorProprio() {
        assertEquals("80", AutoCompact.effectiveAutoCompact("80", null))
        assertEquals("80", AutoCompact.effectiveAutoCompact("80", AutoCompact.GLOBAL))
        assertEquals("default", AutoCompact.effectiveAutoCompact("default", null))
    }

    @Test
    fun valorDoTrabalhoVenceOGeral() {
        assertEquals("70", AutoCompact.effectiveAutoCompact("80", "70"))
        assertEquals("off", AutoCompact.effectiveAutoCompact("default", "off"))
        assertEquals("default", AutoCompact.effectiveAutoCompact("80", "default"))
    }

    @Test
    fun valorDesconhecidoDoTrabalhoVoltaAoGeral() {
        assertEquals("80", AutoCompact.effectiveAutoCompact("80", "55"))
        assertEquals("80", AutoCompact.effectiveAutoCompact("80", "lixo"))
    }

    @Test
    fun geralNuncaEscolhidoOuDesconhecidoViraAutomatica() {
        assertEquals("auto", AutoCompact.normalizeGeneral(null))
        assertEquals("auto", AutoCompact.normalizeGeneral("global"))
        assertEquals("auto", AutoCompact.normalizeGeneral("42"))
        // Quem escolheu o padrão do agente continua nele.
        assertEquals("default", AutoCompact.normalizeGeneral("default"))
        assertEquals("90", AutoCompact.normalizeGeneral("90"))
    }

    @Test
    fun valorDoTrabalhoDesconhecidoViraGlobal() {
        assertEquals("global", AutoCompact.normalizeJob(null))
        assertEquals("global", AutoCompact.normalizeJob("abc"))
        assertEquals("off", AutoCompact.normalizeJob("off"))
    }

    @Test
    fun percentualSoDosValoresEscolhidos() {
        assertEquals(20, AutoCompact.percentOf("20"))
        assertEquals(30, AutoCompact.percentOf("30"))
        assertEquals(40, AutoCompact.percentOf("40"))
        assertEquals(50, AutoCompact.percentOf("50"))
        assertEquals(90, AutoCompact.percentOf("90"))
        assertNull(AutoCompact.percentOf("55"))
        assertNull(AutoCompact.percentOf("100"))
        assertNull(AutoCompact.percentOf("off"))
        assertNull(AutoCompact.percentOf("default"))
        assertNull(AutoCompact.percentOf(""))
    }

    @Test
    fun prefixoDoAgyPorValor() {
        assertEquals("export AGY_CLI_AUTO_COMPACT_OVERRIDE=20%; ", AutoCompact.agyEnvPrefix("20"))
        assertEquals("export AGY_CLI_AUTO_COMPACT_OVERRIDE=80%; ", AutoCompact.agyEnvPrefix("80"))
        assertEquals("export AGY_CLI_AUTO_COMPACT_OVERRIDE=200K; ", AutoCompact.agyEnvPrefix("200k"))
        assertEquals("", AutoCompact.agyEnvPrefix("default"))
        assertEquals("", AutoCompact.agyEnvPrefix("off"))
        assertEquals("", AutoCompact.agyEnvPrefix("global"))
        assertEquals("", AutoCompact.agyEnvPrefix("55"))
    }

    /** A "automática" só muda o Claude: nos agentes ACP e no agy ela não faz nada. */
    @Test
    fun automaticaNaoMudaOsOutrosAgentes() {
        assertNull(AutoCompact.percentOf(AutoCompact.AUTO))
        assertNull(AutoCompact.sizeKOf(AutoCompact.AUTO))
        assertEquals("", AutoCompact.agyEnvPrefix(AutoCompact.AUTO))
        assertFalse(AutoCompact.AUTO in AutoCompact.ACP_JOB)
        assertFalse(AutoCompact.OFF in AutoCompact.ACP_JOB)
    }

    @Test
    fun prefixoDoClaudePorValor() {
        assertEquals("export DISABLE_AUTO_COMPACT=1; ", AutoCompact.claudeEnvPrefix("off"))
        assertEquals("export CLAUDE_CODE_AUTO_COMPACT_WINDOW=150000; ", AutoCompact.claudeEnvPrefix("150k"))
        assertEquals("export CLAUDE_CODE_AUTO_COMPACT_WINDOW=300000; ", AutoCompact.claudeEnvPrefix("300k"))
        assertEquals("", AutoCompact.claudeEnvPrefix("default"))
        assertEquals("", AutoCompact.claudeEnvPrefix("global"))
        assertEquals("", AutoCompact.claudeEnvPrefix("55"))
        assertEquals("", AutoCompact.claudeEnvPrefix("1k; rm -rf /"))
    }

    /** O percentual conta sobre 1M no Claude: de 40% em diante ele compactaria depois do padrão (uns 367 mil tokens). */
    @Test
    fun percentualGuardadoNuncaFazOClaudeCompactarDepoisDoPadrao() {
        assertEquals("export CLAUDE_CODE_AUTO_COMPACT_WINDOW=200000; ", AutoCompact.claudeEnvPrefix("20"))
        assertEquals("export CLAUDE_CODE_AUTO_COMPACT_WINDOW=300000; ", AutoCompact.claudeEnvPrefix("30"))
        for (value in listOf("40", "50", "60", "70", "80", "90")) assertEquals(value, "", AutoCompact.claudeEnvPrefix(value))
    }

    @Test
    fun tamanhoValeNoGeralENoTrabalho() {
        for (value in listOf("150k", "200k", "300k")) {
            assertEquals(value, AutoCompact.normalizeGeneral(value))
            assertEquals(value, AutoCompact.effectiveAutoCompact("80", value))
        }
        assertEquals("auto", AutoCompact.normalizeGeneral("50k"))
    }

    @Test
    fun terminalTiraAsVariaveisQuandoForamPostas() {
        assertEquals("; unset DISABLE_AUTO_COMPACT CLAUDE_CODE_AUTO_COMPACT_WINDOW", AutoCompact.claudeEnvSuffix("off"))
        assertEquals("; unset DISABLE_AUTO_COMPACT CLAUDE_CODE_AUTO_COMPACT_WINDOW", AutoCompact.claudeEnvSuffix("200k"))
        assertEquals("", AutoCompact.claudeEnvSuffix("default"))
        assertEquals("", AutoCompact.claudeEnvSuffix("80"))
    }

    @Test
    fun rearmaSoAbaixoDoPercentualOuSemDado() {
        assertTrue(AutoCompact.rearms(80, 79))
        assertFalse(AutoCompact.rearms(80, 80))
        assertTrue(AutoCompact.rearms(80, null))
        assertTrue(AutoCompact.rearms(null, 95))
    }

    @Test
    fun compactaSoNoPercentualArmadoComComandoELivre() {
        assertTrue(AutoCompact.shouldCompact(80, 80, armed = true, hasCompact = true, queued = false))
        assertTrue(AutoCompact.shouldCompact(80, 95, armed = true, hasCompact = true, queued = false))
        assertFalse(AutoCompact.shouldCompact(80, 79, armed = true, hasCompact = true, queued = false))
        assertFalse(AutoCompact.shouldCompact(80, null, armed = true, hasCompact = true, queued = false))
        assertFalse(AutoCompact.shouldCompact(null, 95, armed = true, hasCompact = true, queued = false))
        assertFalse(AutoCompact.shouldCompact(80, 95, armed = false, hasCompact = true, queued = false))
        assertFalse(AutoCompact.shouldCompact(80, 95, armed = true, hasCompact = false, queued = false))
        assertFalse(AutoCompact.shouldCompact(80, 95, armed = true, hasCompact = true, queued = true))
    }

    @Test
    fun rearmaEAtingeTetoDeTokensMesmoSemPercentual() {
        val limit = 120_000L
        assertTrue(AutoCompact.rearms(null, 10, tokenLimit = limit, usedTokens = 119_999L))
        assertFalse(AutoCompact.rearms(null, 12, tokenLimit = limit, usedTokens = 120_000L))
        assertTrue(
            AutoCompact.shouldCompact(
                percentSetting = null,
                usedPercent = 12,
                armed = true,
                hasCompact = true,
                queued = false,
                tokenLimit = limit,
                usedTokens = 120_000L,
            ),
        )
        assertFalse(
            AutoCompact.shouldCompact(
                percentSetting = null,
                usedPercent = 11,
                armed = true,
                hasCompact = true,
                queued = false,
                tokenLimit = limit,
                usedTokens = 119_999L,
            ),
        )
    }

    /** Sequência de turnos: compacta uma vez, não de novo enquanto o contexto segue alto, e volta quando cai. */
    @Test
    fun naoCompactaDuasVezesSeguidas() {
        var armed = true
        val usage = listOf(85, 85, 40, 85)
        val fired = mutableListOf<Int>()
        for (used in usage) {
            if (AutoCompact.rearms(80, used)) armed = true
            if (AutoCompact.shouldCompact(80, used, armed, hasCompact = true, queued = false)) {
                fired += used
                armed = false
            }
        }
        assertEquals(listOf(85, 85), fired)
    }
}
