package io.github.jonjonesbr.jangada.chat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.IdentityHashMap

class LocalMessageEditsTest {

    private fun chaves(items: List<ChatItem>) = MessageKeys().entries(items).toList()

    @Test
    fun aplicaEdicaoMantendoAnexosEHorario() {
        val user = ChatItem.User("oi", listOf("a.txt"), 123L)
        val assistant = ChatItem.Assistant("resposta", streaming = false, timestampMs = 456L)
        val items = listOf(user, assistant)
        val keys = chaves(items)
        val edited = JSONObject()
            .put(keys[0].second, "editado")
            .put(keys[1].second, "nova")
        val sources = IdentityHashMap<ChatItem, ChatItem>()

        val out = LocalMessageEdits.applyEdits(items, edited, sources = sources)

        assertEquals(2, out.size)
        assertEquals("editado", (out[0] as ChatItem.User).text)
        assertEquals(listOf("a.txt"), (out[0] as ChatItem.User).attachments)
        assertEquals(123L, (out[0] as ChatItem.User).timestampMs)
        assertEquals("nova", (out[1] as ChatItem.Assistant).text)
        assertFalse((out[1] as ChatItem.Assistant).streaming)
        assertEquals(456L, (out[1] as ChatItem.Assistant).timestampMs)
        assertSame(user, sources[out[0]])
        assertSame(assistant, sources[out[1]])
    }

    @Test
    fun exclusaoRemoveSoOItemMarcado() {
        val user = ChatItem.User("oi")
        val assistant = ChatItem.Assistant("resposta", streaming = false)
        val key = chaves(listOf(user, assistant)).first().second

        val out = LocalMessageEdits.applyEdits(listOf(user, assistant), JSONObject().put(key, JSONObject.NULL))

        assertEquals(listOf(assistant), out)
    }

    @Test
    fun semEdicoesDevolveAMesmaLista() {
        val items = listOf(ChatItem.User("oi"), ChatItem.Assistant("ok", streaming = false))

        assertSame(items, LocalMessageEdits.applyEdits(items, null))
    }

    @Test
    fun pendentesEAutoNaoRecebemEdicao() {
        val queued = ChatItem.User("fila").apply { queued = true }
        val streaming = ChatItem.Assistant("parcial", streaming = true)
        val auto = ChatItem.User("auto").apply { auto = true }
        val dropped = ChatItem.User("caiu").apply { dropped = true }
        val items = listOf(queued, streaming, auto, dropped)

        val out = LocalMessageEdits.applyEdits(items, JSONObject().put("qualquer", "x"))

        assertEquals(items, out)
    }
}
