package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcpOpenRequestGateTest {
    @Test
    fun adiaConsumoAteTelaEParEstaremValidosEConsomeUmaVez() {
        val gate = AcpOpenRequestGate()

        assertFalse(gate.consume(started = false, currentBinding = true, folderBusy = false))
        assertFalse(gate.consume(started = true, currentBinding = false, folderBusy = false))
        assertFalse(gate.consume(started = true, currentBinding = true, folderBusy = true))
        assertTrue(gate.consume(started = true, currentBinding = true, folderBusy = false))
        assertFalse(gate.consume(started = true, currentBinding = true, folderBusy = false))
    }
}
