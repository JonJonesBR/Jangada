package io.github.jonjonesbr.jangada.linux

import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CancellationTest {

    private fun sleeper(): Process = ProcessBuilder("sleep", "30").start()

    @Test
    fun cancelarEncerraOProcessoEmCurso() {
        val cancellation = Cancellation()
        val process = sleeper()
        cancellation.track(process)
        assertTrue(process.isAlive)
        assertFalse(cancellation.cancelled)

        cancellation.cancel()

        assertTrue(process.waitFor(5, TimeUnit.SECONDS))
        assertTrue(cancellation.cancelled)
    }

    @Test
    fun processoIniciadoDepoisDoCancelamentoTambemEncerra() {
        val cancellation = Cancellation()
        cancellation.cancel()
        val process = sleeper()

        cancellation.track(process)

        assertTrue(process.waitFor(5, TimeUnit.SECONDS))
    }
}
