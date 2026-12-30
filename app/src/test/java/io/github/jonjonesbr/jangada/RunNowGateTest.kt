package io.github.jonjonesbr.jangada

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunNowGateTest {

    @Test
    fun doisToquesEmSeguidaSoComecamUm() {
        val gate = RunNowGate()
        assertTrue(gate.start())
        assertFalse(gate.start())
        assertTrue(gate.busy)
    }

    @Test
    fun falhaNaChecagemLiberaNovaTentativa() {
        val gate = RunNowGate()
        assertTrue(gate.start())
        gate.failed()
        assertFalse(gate.busy)
        assertTrue(gate.start())
    }

    @Test
    fun voltarParaATelaDepoisDeAbrirConversaLibera() {
        val gate = RunNowGate()
        assertTrue(gate.start())
        gate.launched()
        assertFalse(gate.start())
        gate.resume()
        assertTrue(gate.start())
    }

    @Test
    fun voltarComChecagemEmAndamentoContinuaBloqueado() {
        val gate = RunNowGate()
        assertTrue(gate.start())
        gate.resume()
        assertTrue(gate.busy)
        assertFalse(gate.start())
    }
}
