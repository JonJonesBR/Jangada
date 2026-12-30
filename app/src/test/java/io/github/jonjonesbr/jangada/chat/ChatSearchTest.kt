package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ChatSearchTest {

    @Test
    fun achaNoUsuarioENaResposta() {
        val items = listOf(
            ChatItem.User("Primeira linha"),
            ChatItem.Assistant("Resposta com a Agulha no meio", streaming = false),
            ChatItem.DateHeader(LocalDate.of(2026, 12, 12)),
            ChatItem.Tool("t1", "Rodar", "comando agulha"),
        )
        // Saída de ferramenta não conta: o acerto não fica marcado na tela.
        assertEquals(listOf(1), ChatSearch.find(items, "AGULHA").map { it.position })
    }

    @Test
    fun contaCadaOcorrenciaDaMesmaMensagem() {
        val items = listOf(ChatItem.User("agulha e mais agulha"))
        val hits = ChatSearch.find(items, "agulha")
        assertEquals(2, hits.size)
        assertEquals(listOf(0, 0), hits.map { it.position })
        assertEquals(listOf(0, 14), hits.map { it.offset })
    }

    @Test
    fun buscaVaziaOuSemAcertoNaoDevolveNada() {
        val items = listOf(ChatItem.User("oi"), ChatItem.Assistant("tudo certo", streaming = false))
        assertTrue(ChatSearch.find(items, "").isEmpty())
        assertTrue(ChatSearch.find(items, "   ").isEmpty())
        assertTrue(ChatSearch.find(items, "inexistente").isEmpty())
    }

    @Test
    fun trechoFicaNumaLinhaSoENaoRepeteOAcerto() {
        val text = "antes ".repeat(20) + "agulha\nno meio" + " depois".repeat(20)
        val hit = ChatSearch.find(listOf(ChatItem.Assistant(text, streaming = false)), "agulha").single()
        assertTrue(hit.snippet.startsWith("…"))
        assertTrue(hit.snippet.endsWith("…"))
        assertTrue(hit.snippet.contains("agulha"))
        assertFalse(hit.snippet.contains("\n"))
    }

    @Test
    fun textoCurtoNaoGanhaReticencias() {
        val hit = ChatSearch.find(listOf(ChatItem.User("a agulha aqui")), "agulha").single()
        assertEquals("a agulha aqui", hit.snippet)
    }

    @Test
    fun trechoNaoCortaEmojiAoMeio() {
        val text = "a".repeat(39) + "\uD83D\uDE00" + "b".repeat(39) + "agulha"
        val hit = ChatSearch.find(listOf(ChatItem.User(text)), "agulha").single()
        assertTrue(hit.snippet.startsWith("…b"))
    }
}
