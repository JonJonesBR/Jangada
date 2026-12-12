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
}
