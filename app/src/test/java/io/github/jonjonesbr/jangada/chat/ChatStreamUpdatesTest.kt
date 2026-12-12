package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatStreamUpdatesTest {

    private val window = 150L

    @Test
    fun primeiroAvisoSaiNaHora() {
        assertEquals(
            ThrottleAction.NOW,
            throttleAction(nowMs = 1_000, lastPostMs = 0, trailingScheduled = false, windowMs = window),
        )
    }

    @Test
    fun avisoDentroDaJanelaFicaParaOFim() {
        assertEquals(
            ThrottleAction.LATER,
            throttleAction(nowMs = 1_120, lastPostMs = 1_000, trailingScheduled = false, windowMs = window),
        )
    }

    @Test
    fun avisoJaMarcadoNaoEReagendado() {
        assertEquals(
            ThrottleAction.DROP,
            throttleAction(nowMs = 1_149, lastPostMs = 1_000, trailingScheduled = true, windowMs = window),
        )
    }

    @Test
    fun janelaVencidaAvisaNaHora() {
        assertEquals(
            ThrottleAction.NOW,
            throttleAction(nowMs = 1_150, lastPostMs = 1_000, trailingScheduled = true, windowMs = window),
        )
    }

    @Test
    fun loteAgendaUmaVezEEntregaNaOrdem() {
        val queue = BatchQueue<Int>()
        assertTrue(queue.add(1))
        assertFalse(queue.add(2))
        assertFalse(queue.add(3))
        assertEquals(listOf(1, 2, 3), queue.drain())

        assertTrue(queue.add(4))
        assertEquals(listOf(4), queue.drain())
        assertTrue(queue.drain().isEmpty())
        assertTrue("depois de esvaziar, o próximo add agenda de novo", queue.add(5))
    }

    @Test
    fun loteRespeitaOLimiteEContinuaPendente() {
        val queue = BatchQueue<Int>()
        assertTrue(queue.add(1))
        queue.add(2)
        queue.add(3)
        assertEquals(listOf(1, 2), queue.drain(max = 2))
        assertEquals(listOf(3), queue.drain(max = 2))
        assertTrue(queue.drain().isEmpty())
    }

    @Test
    fun limparDescartaOPendenteELiberaOAgendamento() {
        val queue = BatchQueue<Int>()
        queue.add(1)
        queue.clear()
        assertTrue(queue.drain().isEmpty())
        assertTrue(queue.add(2))
    }
}
