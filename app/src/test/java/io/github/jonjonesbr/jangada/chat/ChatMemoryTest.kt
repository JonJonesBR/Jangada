package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatMemoryTest {

    private fun conversa(n: Int) = (1..n).map { ChatItem.Info("m$it") }.toMutableList()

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

        assertEquals(3, removed)
        assertEquals(listOf(pedido), items)
    }
}
