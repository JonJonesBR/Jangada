package io.github.jonjonesbr.jangada

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class IssueReportTest {
    private val sections = listOf("O que aconteceu", "Como reproduzir")

    private fun body(url: String) = URLDecoder.decode(url.substringAfter("?body="), "UTF-8")

    @Test
    fun oRelatoVaiNoEnderecoComAsPerguntas() {
        val (url, complete) = IssueReport.url(sections, "Diagnóstico", "Jangada 1.57.0\nAndroid 14 & mais")
        assertTrue(complete)
        assertTrue(url.startsWith("https://github.com/JonJonesBR/jangada/issues/new?body="))
        assertFalse(url.contains(' '))
        assertEquals(1, url.count { it == '?' })
        assertFalse(url.contains('&'))
        assertTrue(body(url).startsWith("**O que aconteceu**"))
        assertTrue(body(url).contains("```\nJangada 1.57.0\nAndroid 14 & mais\n```"))
    }

    @Test
    fun crasesDoLogNaoFechamOBloco() {
        val (url, _) = IssueReport.url(sections, "Diagnóstico", "antes ```` depois")
        assertTrue(body(url).contains("`````\nantes ```` depois\n`````"))
    }

    @Test
    fun relatoGrandeFicaDeForaDoEndereco() {
        val (url, complete) = IssueReport.url(sections, "Diagnóstico", "ã".repeat(5_000))
        assertFalse(complete)
        assertTrue(url.length < 1_000)
    }
}
