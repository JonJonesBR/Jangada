package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatMemoryTest {

    private fun conversa(n: Int): MutableList<ChatItem> =
        mutableListOf<ChatItem>().apply { for (i in 1..n) add(ChatItem.Info("m$i")) }

    @Test
    fun mantemAsUltimasEInformaQuantasSairam() {
        val items = conversa(10)

        val removed = ChatMemory.trim(items, keep = 4)

        assertEquals(6, removed)
        assertEquals(listOf("m7", "m8", "m9", "m10"), items.map { (it as ChatItem.Info).text })
    }

    @Test
    fun naoMexeQuandoCabeNoTeto() {
        val items = conversa(4)

        assertEquals(0, ChatMemory.trim(items, keep = 4))
        assertEquals(4, items.size)
    }

    @Test
    fun preservaPedidoDePermissaoAindaAberto() {
        val pedido = ChatItem.Permission(1, "Rodar", "ls", emptyList())
        val items = mutableListOf<ChatItem>(ChatItem.Info("a"), pedido, ChatItem.Info("b"), ChatItem.Info("c"))

        val removed = ChatMemory.trim(items, keep = 1)

        assertEquals(2, removed)
        assertEquals(pedido, items.first())
        assertEquals(2, items.size)
    }

    @Test
    fun ancoraAMensagemAnteriorParaNaoPerderAChaveDaEdicao() {
        val a = ChatItem.Assistant("a", streaming = false)
        val b = ChatItem.Assistant("b", streaming = false)
        val c = ChatItem.Assistant("c", streaming = false)
        val items = mutableListOf<ChatItem>(a, ChatItem.Info("x"), b, c)

        val removed = ChatMemory.trim(items, keep = 2)

        // "a" é a mensagem anterior de "b": fica para a chave de edição de "b" não mudar.
        assertEquals(1, removed)
        assertEquals(listOf(a, b, c), items)
    }
}
