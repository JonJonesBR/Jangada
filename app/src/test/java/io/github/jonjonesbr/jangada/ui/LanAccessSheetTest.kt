package io.github.jonjonesbr.jangada.ui

import io.github.jonjonesbr.jangada.TerminalService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Links do "Acesso pelo computador": o link direto (PIN + conversa) e o link compartilhável, que
 * troca o IP local por `sslip.io` para o WhatsApp reconhecer como link clicável inteiro.
 */
class LanAccessSheetTest {

    private fun status(url: String? = "http://192.168.0.103:8765", pin: String? = "123456") =
        TerminalService.LanStatus(running = true, url = url, pin = pin, port = 8765)

    @Test
    fun linkDiretoLevaOPinNoFragmento() {
        assertEquals("http://192.168.0.103:8765/#pin=123456", LanAccessSheet.directLink(status()))
        // Sem conversa escolhida, o link abre a lista de trabalhos.
        assertEquals("http://192.168.0.103:8765/#pin=123456", LanAccessSheet.directLink(status(), chatKey = null))
        assertEquals("http://192.168.0.103:8765/#pin=123456", LanAccessSheet.directLink(status(), chatKey = ""))
    }

    @Test
    fun linkDiretoAbreAConversaPedida() {
        // A chave é "agente|pasta"; o "|" e o espaço precisam ir codificados na URL.
        assertEquals(
            "http://192.168.0.103:8765/?chat=claude-code%7Cdemo#pin=123456",
            LanAccessSheet.directLink(status(), chatKey = "claude-code|demo"),
        )
        assertEquals(
            "http://192.168.0.103:8765/?chat=claude-code%7Cmeu+app#pin=123456",
            LanAccessSheet.directLink(status(), chatKey = "claude-code|meu app"),
        )
    }

    @Test
    fun linkDiretoSemEnderecoOuPinViraNull() {
        assertNull(LanAccessSheet.directLink(status(url = null)))
        assertNull(LanAccessSheet.directLink(status(pin = null)))
        assertNull(LanAccessSheet.directLink(TerminalService.LanStatus(running = false, url = null, pin = null, port = 0)))
    }

    @Test
    fun linkCompartilhavelTrocaOIpPorSslipIo() {
        assertEquals(
            "http://192-168-0-103.sslip.io:8765/#pin=123456",
            LanAccessSheet.shareLink(status()),
        )
        // O endereço em si (para copiar e abrir no computador) continua com o IP.
        assertEquals(
            "http://192.168.0.103:8765/?chat=claude-code%7Cdemo#pin=123456",
            LanAccessSheet.directLink(status(), chatKey = "claude-code|demo"),
        )
    }

    @Test
    fun linkCompartilhavelAbreAConversaPedida() {
        assertEquals(
            "http://192-168-0-103.sslip.io:8765/?chat=claude-code%7Cmeu+app#pin=123456",
            LanAccessSheet.shareLink(status(), chatKey = "claude-code|meu app"),
        )
    }

    @Test
    fun linkCompartilhavelSemEnderecoOuPinViraNull() {
        assertNull(LanAccessSheet.shareLink(status(url = null)))
        assertNull(LanAccessSheet.shareLink(status(pin = null)))
    }

    @Test
    fun enderecoComIpViraSslipIoMantendoEsquemaEPorta() {
        assertEquals(
            "http://192-168-0-103.sslip.io:8765",
            LanAccessSheet.toShareableUrl("http://192.168.0.103:8765"),
        )
        // Sem porta: sem dois-pontos sobrando.
        assertEquals(
            "https://10-0-0-5.sslip.io",
            LanAccessSheet.toShareableUrl("https://10.0.0.5"),
        )
        // Caminho e consulta são descartados: o link é só esquema + host + porta.
        assertEquals(
            "http://192-168-0-103.sslip.io:8765",
            LanAccessSheet.toShareableUrl("http://192.168.0.103:8765/algum/caminho?x=1"),
        )
    }

    @Test
    fun enderecoSemIpContinuaIgual() {
        // Nome de domínio (não é IPv4): o link fica como veio.
        assertEquals("http://exemplo.com:8080", LanAccessSheet.toShareableUrl("http://exemplo.com:8080"))
        // Texto que não é URL, e URL relativa: devolvidas sem mexer.
        assertEquals("nao-e-url", LanAccessSheet.toShareableUrl("nao-e-url"))
        assertEquals("/caminho/solto", LanAccessSheet.toShareableUrl("/caminho/solto"))
    }
}
