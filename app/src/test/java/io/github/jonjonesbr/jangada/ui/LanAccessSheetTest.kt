package io.github.jonjonesbr.jangada.ui

import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.lan.LanAuth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

/** Link do "Acesso pelo computador" (PIN + conversa), o mesmo para copiar, abrir e compartilhar. */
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

    /** O painel recusa qualquer nome que não seja o endereço dele: o link copiado ou enviado precisa passar nessa conferência. */
    @Test
    fun linkEAceitoPeloPainel() {
        for (url in listOf("http://192.168.0.103:8765", "https://192.168.0.103:8765")) {
            val link = URI(LanAccessSheet.directLink(status(url = url), chatKey = "claude-code|demo")!!)
            assertTrue("o painel recusa $link", LanAuth().isHostAllowed(link.authority, "192.168.0.103", 8765))
        }
    }
}
