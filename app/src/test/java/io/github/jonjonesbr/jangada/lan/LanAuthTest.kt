package io.github.jonjonesbr.jangada.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanAuthTest {

    @Test
    fun pinTemSeisDigitosEAutentica() {
        val auth = LanAuth()
        val pin = auth.currentPin()
        assertEquals(6, pin.length)
        assertTrue(pin.all { it.isDigit() })

        val ok = auth.authenticate(pin)
        assertTrue(ok is LanAuth.AuthResult.Ok)
        val token = (ok as LanAuth.AuthResult.Ok).token
        assertTrue(auth.isValidSession(token))
        assertFalse(auth.isValidSession("token-invalido"))
    }

    @Test
    fun bloqueioEPorEnderecoECresce() {
        var now = 1_000L
        val auth = LanAuth(nowMs = { now })
        var avisos = 0
        auth.onLocked = { _, _ -> avisos++ }

        repeat(4) { assertTrue(auth.authenticate("000000", "10.0.0.5") is LanAuth.AuthResult.Invalid) }
        val primeiro = auth.authenticate("000000", "10.0.0.5") as LanAuth.AuthResult.Locked
        assertEquals(30, primeiro.retryAfterSec)
        assertEquals(1, avisos)
        assertEquals(1, auth.blockedCount())
        // Outro aparelho (e o dono) seguem entrando.
        assertTrue(auth.authenticate(auth.currentPin(), "10.0.0.9") is LanAuth.AuthResult.Ok)

        // Depois do bloqueio, nova rodada de erros dura o dobro.
        now += LanAuth.LOCKOUT_MS + 1L
        repeat(4) { assertTrue(auth.authenticate("000000", "10.0.0.5") is LanAuth.AuthResult.Invalid) }
        val segundo = auth.authenticate("000000", "10.0.0.5") as LanAuth.AuthResult.Locked
        assertEquals(60, segundo.retryAfterSec)
    }

    @Test
    fun bloqueiaAposCincoTentativasELiberaDepoisDoTempo() {
        var now = 1_000L
        val auth = LanAuth(nowMs = { now })

        repeat(4) {
            assertTrue(auth.authenticate("000000") is LanAuth.AuthResult.Invalid)
        }
        val locked = auth.authenticate("000000")
        assertTrue(locked is LanAuth.AuthResult.Locked)
        assertTrue(auth.authenticate(auth.currentPin()) is LanAuth.AuthResult.Locked)

        now += LanAuth.LOCKOUT_MS + 1L
        assertTrue(auth.authenticate(auth.currentPin()) is LanAuth.AuthResult.Ok)
    }

    @Test
    fun regenerarPinRevogaSessoesAnteriores() {
        val auth = LanAuth()
        val firstPin = auth.currentPin()
        val token = (auth.authenticate(firstPin) as LanAuth.AuthResult.Ok).token
        assertTrue(auth.isValidSession(token))

        val nextPin = auth.regeneratePin()
        assertFalse(auth.isValidSession(token))
        assertTrue(auth.authenticate(nextPin) is LanAuth.AuthResult.Ok)
        if (firstPin != nextPin) {
            assertTrue(auth.authenticate(firstPin) is LanAuth.AuthResult.Invalid)
        }
    }

    @Test
    fun sessaoExpiraPorOciosidade() {
        var now = 1_000L
        val auth = LanAuth(nowMs = { now })
        val token = (auth.authenticate(auth.currentPin()) as LanAuth.AuthResult.Ok).token

        now += LanAuth.SESSION_IDLE_MS + 1
        assertFalse("passou da ociosidade e devia pedir o PIN", auth.isValidSession(token))
    }

    @Test
    fun usoRenovaAOciosidadeMasNaoPassaDoTetoAbsoluto() {
        var now = 1_000L
        val auth = LanAuth(nowMs = { now })
        val token = (auth.authenticate(auth.currentPin()) as LanAuth.AuthResult.Ok).token
        val criadaEm = now

        // Em uso contínuo, cada leitura renova a ociosidade.
        while (now - criadaEm + LanAuth.SESSION_IDLE_MS <= LanAuth.SESSION_TTL_MS) {
            now += LanAuth.SESSION_IDLE_MS
            assertTrue("a sessão em uso não devia cair", auth.isValidSession(token))
        }
        // Ainda dentro da ociosidade, mas além do teto absoluto.
        now = criadaEm + LanAuth.SESSION_TTL_MS + 1
        assertFalse("a sessão devia cair no teto absoluto", auth.isValidSession(token))
    }

    @Test
    fun tetoDeSessoesDerrubaAMenosUsada() {
        var now = 1_000L
        val auth = LanAuth(nowMs = { now })
        val tokens = (1..LanAuth.MAX_SESSIONS).map {
            now += 1
            (auth.authenticate(auth.currentPin()) as LanAuth.AuthResult.Ok).token
        }

        // A mais antiga volta a ser usada: quem sai é a menos usada, não a mais velha.
        now += 1
        assertTrue(auth.isValidSession(tokens.first()))
        now += 1
        val nova = (auth.authenticate(auth.currentPin()) as LanAuth.AuthResult.Ok).token
        assertTrue("a sessão usada agora não devia sair", auth.isValidSession(tokens.first()))
        assertFalse("a sessão menos usada devia sair", auth.isValidSession(tokens[1]))
        assertTrue(auth.isValidSession(tokens.last()))
        assertTrue(auth.isValidSession(nova))
    }

    @Test
    fun removerSessaoInvalidaOToken() {
        val auth = LanAuth()
        val token = (auth.authenticate(auth.currentPin()) as LanAuth.AuthResult.Ok).token
        auth.removeSession(token)
        assertFalse(auth.isValidSession(token))
    }

    @Test
    fun extraiCookieEValidaOrigin() {
        val auth = LanAuth()
        assertEquals("abc123", auth.extractSessionCookie("foo=bar; jangada_sid=abc123; x=1"))
        assertNull(auth.extractSessionCookie("foo=bar"))

        assertTrue(auth.isOriginAllowed(null, "192.168.1.10:8765"))
        assertTrue(auth.isOriginAllowed("http://192.168.1.10:8765", "192.168.1.10:8765"))
        assertFalse(auth.isOriginAllowed("http://evil.example", "192.168.1.10:8765"))
        assertFalse(auth.isOriginAllowed("http://evil.example:8765", "evil.example:8765"))
        assertFalse(auth.isHostAllowed("evil.example:8765", "192.168.1.10", 8765))
        assertTrue(auth.isHostAllowed("192.168.1.10:8765", "192.168.1.10", 8765))
        assertTrue(auth.isHostAllowed("127.0.0.1:8765", "192.168.1.10", 8765))
        assertFalse(auth.isHostAllowed("192.168.1.99:8765", "192.168.1.10", 8765))
        assertNotEquals("", auth.currentPin())
    }

    @Test
    fun hostPrecisaDaPortaFixaQuandoServidorTemPorta() {
        val auth = LanAuth()
        // Porta fixa: Host sem porta ou com outra porta é recusado.
        assertTrue(auth.isHostAllowed("192.168.1.10:8765", "192.168.1.10", 8765))
        assertFalse(auth.isHostAllowed("192.168.1.10", "192.168.1.10", 8765))
        assertFalse(auth.isHostAllowed("192.168.1.10:9999", "192.168.1.10", 8765))
        // IPv6 entre colchetes, com e sem porta.
        assertTrue(auth.isHostAllowed("[::1]:8765", "192.168.1.10", 8765))
        assertFalse(auth.isHostAllowed("[::1]", "192.168.1.10", 8765))
        assertFalse(auth.isHostAllowed("[::1]:9999", "192.168.1.10", 8765))
        // Sem porta fixa, Host sem porta continua aceito.
        assertTrue(auth.isHostAllowed("192.168.1.10", "192.168.1.10"))
        assertTrue(auth.isHostAllowed("[::1]", "192.168.1.10"))
        assertTrue(auth.isHostAllowed("192.168.1.10:9999", "192.168.1.10"))
        assertFalse(auth.isHostAllowed("evil.example", "192.168.1.10"))
    }

    @Test
    fun csrfTokenLigadoASessaoEValidadoEmTempoConstante() {
        val auth = LanAuth()
        val ok = auth.authenticate(auth.currentPin()) as LanAuth.AuthResult.Ok
        assertTrue(ok.csrfToken.isNotBlank())
        assertEquals(ok.csrfToken, auth.csrfTokenFor(ok.token))
        assertTrue(auth.isValidCsrf(ok.token, ok.csrfToken))
        assertFalse(auth.isValidCsrf(ok.token, "errado"))
        assertFalse(auth.isValidCsrf(ok.token, null))
        auth.removeSession(ok.token)
        assertNull(auth.csrfTokenFor(ok.token))
        assertFalse(auth.isValidCsrf(ok.token, ok.csrfToken))
    }

    @Test
    fun ipv6ExigeDoisPontosEOriginConfereEsquema() {
        val auth = LanAuth()
        assertFalse(auth.isHostAllowed("deadbeef:8765", "192.168.1.10", 8765))
        assertTrue(auth.isOriginAllowed("https://192.168.1.10:8765", "192.168.1.10:8765", "192.168.1.10", 8765, "https"))
        assertFalse(auth.isOriginAllowed("http://192.168.1.10:8765", "192.168.1.10:8765", "192.168.1.10", 8765, "https"))
    }
}
