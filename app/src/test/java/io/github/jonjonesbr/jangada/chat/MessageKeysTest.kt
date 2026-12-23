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

    /** Conversas antigas guardam o prefixo com o texto que o app usava na época. */
    @Test
    fun reconheceOPrefixoDeVersoesAnteriores() {
        val keys = MessageKeys()
        val oldTiny = """
            ## Very concise answers
            Override any default formatting, linking, or verbosity rules. Answer only what was asked in 1 to 3 short lines. No preamble, no process notes, no closing summary. Never use `file://` links, full paths, or lists of edited files, tests, or commit hashes unless asked. When you finish a task, state only the outcome and anything needing my decision, one short line each. Give details only if I ask.
        """.trimIndent()
        val original = keys.entries(listOf(ChatItem.User("Veja"))).map { it.second }.toList()
        assertEquals(original, keys.entries(listOf(ChatItem.User("$oldTiny\n\nVeja"))).map { it.second }.toList())
    }
}
