package io.github.jonjonesbr.jangada

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {

    private val titles = setOf("Modo", "Aparência")

    @Test
    fun dividePeloTituloEIncluiOQueVemAntes() {
        val children = listOf("intro", "Modo", "a", "b", "Aparência", "c")

        val sections = SettingsSearch.sections(children, titles) { it }

        assertEquals(listOf(listOf("intro"), listOf("Modo", "a", "b"), listOf("Aparência", "c")), sections)
    }

    @Test
    fun tituloDesconhecidoNaoAbreSecao() {
        val children = listOf("Modo", "a", "Título novo", "b")

        val sections = SettingsSearch.sections(children, titles) { it }

        assertEquals(listOf(listOf("Modo", "a", "Título novo", "b")), sections)
    }

    @Test
    fun vazioMostraTudoECasaSemDiferenciarMaiusculas() {
        assertTrue(SettingsSearch.matches(listOf(null, ""), ""))
        assertTrue(SettingsSearch.matches(listOf("Aparência do chat"), "aparência"))
        assertFalse(SettingsSearch.matches(listOf("Modo simples", "Tema"), "backup"))
    }

    @Test
    fun modoSimplesEscondeOAvancadoMasABuscaAcha() {
        assertTrue(SettingsSearch.hidesAdvanced(simpleMode = true, showAll = false, needle = ""))
        assertFalse(SettingsSearch.hidesAdvanced(simpleMode = true, showAll = true, needle = ""))
        assertFalse(SettingsSearch.hidesAdvanced(simpleMode = true, showAll = false, needle = "code mode"))
        assertFalse(SettingsSearch.hidesAdvanced(simpleMode = false, showAll = false, needle = ""))
    }

    @Test
    fun economiaDeAgenteAusenteFicaEscondida() {
        val sections = listOf("claude" to "Economia do Claude", "codex" to "Economia do Codex")
        assertEquals(setOf("Economia do Codex"), SettingsSearch.missingAgentSections(setOf("claude"), sections))
        assertEquals(emptySet<String>(), SettingsSearch.missingAgentSections(setOf("claude", "codex"), sections))
        assertEquals(emptySet<String>(), SettingsSearch.missingAgentSections(null, sections))
    }
}
