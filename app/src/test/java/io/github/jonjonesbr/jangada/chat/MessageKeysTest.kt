package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class MessageKeysTest {
    @Test
    fun distingueMensagensIguaisEIgnoraItensPendentes() {
        val first = ChatItem.User("repetida")
        val queued = ChatItem.User("aguardando").apply { queued = true }
        val second = ChatItem.User("repetida")
        val draft = ChatItem.Assistant("parcial", streaming = true)
        val keys = MessageKeys()

        val visible = keys.entries(listOf(first, queued, second, draft)).toList()
        assertEquals(listOf(first, second), visible.map { it.first })
        assertNotEquals(visible[0].second, visible[1].second)
        assertEquals(visible.map { it.second }, keys.entries(listOf(ChatItem.User("repetida"), ChatItem.User("repetida"))).map { it.second }.toList())
    }

    @Test
    fun textoDoReplayPreservaAReferenciaMesmoComPrefixoEAnexo() {
        val keys = MessageKeys()
        val original = listOf(ChatItem.User("Veja", listOf("relatorio.txt")), ChatItem.Assistant("Certo", streaming = false))
        val saved = "${Conciseness.instruction(Conciseness.SHORT)}\n\nVeja\n\n(Anexos: /root/projetos/anexos/relatorio.txt)"
        val replay = listOf(ChatItem.User(saved), ChatItem.Assistant("Certo", streaming = false))
        assertEquals(keys.entries(original).map { it.second }.toList(), keys.entries(replay).map { it.second }.toList())
    }
}
