package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ConversationCostTest {
    private val at = ChatTime.parseIso("2026-12-23T12:00:00Z")
    private val hour = 60 * 60_000L

    private fun reply(tokens: Long, extra: String = "") =
        """{"type":"assistant",$extra"timestamp":"2026-12-23T12:00:00Z","message":{"content":[],"usage":""" +
            """{"input_tokens":10,"cache_read_input_tokens":${tokens - 10}}}}"""

    @Test
    fun leOTamanhoDaUltimaResposta() {
        val state = ConversationCost.parse(
            listOf(
                reply(50_000),
                reply(230_000),
                reply(900_000, extra = "\"isSidechain\":true,"),
                """{"type":"user","message":{"content":"oi"}}""",
                "linha cortada {",
            ),
        )

        assertEquals(230_000L, state!!.tokens)
        assertEquals(230, state.tokensK)
        assertEquals(at, state.lastAtMs)
    }

    @Test
    fun depoisDeCompactarOTamanhoAntigoNaoVale() {
        val boundary = """{"type":"system","subtype":"compact_boundary"}"""

        assertNull(ConversationCost.parse(listOf(reply(230_000), boundary)))
        assertEquals(20_000L, ConversationCost.parse(listOf(reply(230_000), boundary, reply(20_000)))!!.tokens)
        assertNull(ConversationCost.parse(emptyList()))
    }

    @Test
    fun leSoOFimDeUmArquivoGrande() {
        val file = File.createTempFile("conversa", ".jsonl")
        try {
            file.writeText(reply(5_000_000) + "\n" + ("x".repeat(1000) + "\n").repeat(700) + reply(150_000) + "\n")

            assertEquals(150_000L, ConversationCost.read(file)!!.tokens)
        } finally {
            file.delete()
        }
        assertNull(ConversationCost.read(file))
    }

    @Test
    fun avisaNaVoltaSoComConversaLongaEDepoisDeUmaHora() {
        val long = ConversationCost.State(230_000, at)

        assertTrue(ConversationCost.warnsOnReturn(long, at + hour))
        assertFalse(ConversationCost.warnsOnReturn(long, at + hour - 1))
        assertFalse(ConversationCost.warnsOnReturn(ConversationCost.State(40_000, at), at + 5 * hour))
        assertFalse(ConversationCost.warnsOnReturn(ConversationCost.State(230_000, 0), at))
        assertFalse(ConversationCost.warnsOnReturn(null, at))
    }

    @Test
    fun avisaNaTrocaDeModeloEnquantoAConversaEstaGuardada() {
        val long = ConversationCost.State(230_000, at)

        assertTrue(ConversationCost.warnsOnModelSwitch(long, at + 60_000))
        // Passada uma hora, a releitura aconteceria mesmo sem trocar.
        assertFalse(ConversationCost.warnsOnModelSwitch(long, at + hour))
        assertFalse(ConversationCost.warnsOnModelSwitch(ConversationCost.State(40_000, at), at))
        assertFalse(ConversationCost.warnsOnModelSwitch(null, at))
    }

    @Test
    fun avisaNaTrocaDeEsforcoEnquantoCacheEstaQuente() {
        val long = ConversationCost.State(150_000, at)

        assertTrue(ConversationCost.warnsOnEffortSwitch(long, at + 60_000))
        assertFalse(ConversationCost.warnsOnEffortSwitch(long, at + hour))
        assertFalse(ConversationCost.warnsOnEffortSwitch(ConversationCost.State(80_000, at), at))
        assertFalse(ConversationCost.warnsOnEffortSwitch(null, at))
    }
}
