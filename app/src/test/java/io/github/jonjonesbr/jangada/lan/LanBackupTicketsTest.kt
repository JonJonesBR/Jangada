package io.github.jonjonesbr.jangada.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanBackupTicketsTest {
    private var now = 1_000L
    private val tickets = LanBackupTickets { now }

    @Test
    fun valeUmaVezEPorPoucoTempo() {
        val first = tickets.issue("senha-um")
        assertNull(tickets.take(null))
        assertNull(tickets.take("outro"))
        assertEquals("senha-um", tickets.take(first))
        assertNull(tickets.take(first))

        val second = tickets.issue("senha-dois")
        now += LanBackupTickets.VALID_MS
        assertNull(tickets.take(second))
    }

    @Test
    fun pedidoNovoTrocaOAnterior() {
        val first = tickets.issue("senha-um")
        val second = tickets.issue("senha-dois")
        assertNull(tickets.take(first))
        assertEquals("senha-dois", tickets.take(second))
    }
}
