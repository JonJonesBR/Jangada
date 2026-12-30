package io.github.jonjonesbr.jangada.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Recebe um Process direto: exercita dreno, prazo e saída sem depender do proot. */
class CheckpointsProcessTest {

    @Test
    fun erroMaiorQueOPipeNaoTrava() {
        val process = ProcessBuilder("bash", "-c", "yes | head -c 200000 >&2; printf ok").start()
        val (code, output) = Checkpoints.runProcess(process, 10_000)
        assertEquals(0, code)
        assertEquals("ok", output)
    }

    @Test
    fun processoLentoVoltaNoPrazo() {
        val process = ProcessBuilder("sleep", "30").start()
        val start = System.nanoTime()
        val (code, _) = Checkpoints.runProcess(process, 200)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertEquals(-1, code)
        assertFalse("continuou vivo", process.isAlive)
        assertTrue("demorou ${elapsedMs}ms", elapsedMs < 5_000)
    }

    @Test
    fun saidaNormalChegaInteira() {
        val process = ProcessBuilder("bash", "-c", "printf 'linha1\\nlinha2\\n'; printf 'erro\\n' >&2").start()
        val (code, output) = Checkpoints.runProcess(process, 10_000)
        assertEquals(0, code)
        assertEquals("linha1\nlinha2\n", output)
    }

    @Test
    fun semPrazoEsperaTerminar() {
        val process = ProcessBuilder("bash", "-c", "sleep 0.3; printf fim").start()
        val (code, output) = Checkpoints.runProcess(process, null)
        assertEquals(0, code)
        assertEquals("fim", output)
    }
}
