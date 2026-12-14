package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatNoticesTest {

    private fun notice(at: Long, key: String = "claude-code|demo", text: String = "falhou", isError: Boolean = true) =
        ChatNotices.Notice(at, key, "claude-code", "demo", text, isError)

    @Test
    fun avisosIdaEVoltaSemPerder() {
        val lista = listOf(notice(1_000), notice(2_000, text = "dormiu", isError = false))
        assertEquals(lista, decodeNotices(encodeNotices(lista)))
    }

    @Test
    fun semAvisosOuComDadoInvalidoViraListaVazia() {
        assertTrue(decodeNotices(null).isEmpty())
        assertTrue(decodeNotices("isto não é JSON").isEmpty())
        assertTrue(decodeNotices("[{\"at\":1}]").isEmpty())
    }

    @Test
    fun recentesRespeitamPrazoOrdemELimite() {
        val now = 1_000_000L
        val lista = listOf(
            notice(now - 120_000, text = "antigo demais"),
            notice(now - 1_000, text = "recente"),
            notice(now - 5_000, text = "meio"),
            notice(now + 10_000, text = "futuro"),
            notice(0, text = "sem hora"),
        )
        val recentes = recentNotices(lista, now, limit = 2, ttlMs = 60_000)
        assertEquals(listOf("recente", "meio"), recentes.map { it.text })
        // Fora do prazo, futuro ou sem hora nunca voltam; com folga no limite, só os dois valem.
        assertEquals(listOf("recente", "meio"), recentNotices(lista, now, limit = 10, ttlMs = 60_000).map { it.text })
    }

    @Test
    fun identificadorDoAvisoIgualAoDaConversa() {
        assertEquals(noticeId("a|b", " falhou ", true), noticeId("a|b", "falhou", true))
        assertFalse(noticeId("a|b", "falhou", true) == noticeId("a|b", "falhou", false))
        assertFalse(noticeId("a|b", "falhou", true) == noticeId("a|c", "falhou", true))
    }
}
