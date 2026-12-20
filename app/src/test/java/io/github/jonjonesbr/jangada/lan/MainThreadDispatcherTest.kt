package io.github.jonjonesbr.jangada.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class MainThreadDispatcherTest {

    @Test
    fun timeoutImpedeBlocoAgendadoDeExecutarDepois() {
        var posted: Runnable? = null
        val executions = AtomicInteger(0)
        val dispatcher = MainThreadDispatcher(
            postMain = { posted = it },
            isMainThread = { false },
        )

        assertThrows(IllegalStateException::class.java) {
            dispatcher.run(timeoutMs = 10) { executions.incrementAndGet() }
        }
        assertTrue(posted != null)
        // Mesmo que o main finalmente processe a mensagem, o bloco abortado não executa.
        posted!!.run()
        assertEquals(0, executions.get())
    }

    @Test
    fun timeoutNaoInterrompeBlocoQueJaComecou() {
        val postedLatch = CountDownLatch(1)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executions = AtomicInteger(0)
        var posted: Runnable? = null
        val dispatcher = MainThreadDispatcher(
            postMain = {
                posted = it
                postedLatch.countDown()
            },
            isMainThread = { false },
        )
        var failure: Throwable? = null
        val caller = thread {
            failure = runCatching {
                dispatcher.run(timeoutMs = 500) {
                    executions.incrementAndGet()
                    started.countDown()
                    assertTrue(release.await(1, TimeUnit.SECONDS))
                    "ok"
                }
            }.exceptionOrNull()
        }

        assertTrue(postedLatch.await(1, TimeUnit.SECONDS))
        val runner = thread { posted!!.run() }
        assertTrue(started.await(1, TimeUnit.SECONDS))
        caller.join(2_000)
        assertFalse(caller.isAlive)
        assertTrue(failure is IllegalStateException)
        // O bloco já tinha começado: o timeout avisa a chamada, mas não desfaz nem repete o efeito.
        release.countDown()
        runner.join(1_000)
        assertFalse(runner.isAlive)
        assertEquals(1, executions.get())
    }

    @Test
    fun bloqueioExecutadoNoPrazoDevolveValorEPreservaExcecao() {
        val dispatcher = MainThreadDispatcher(
            postMain = { it.run() },
            isMainThread = { false },
        )
        assertEquals("resultado", dispatcher.run(timeoutMs = 500) { "resultado" })

        val error = IllegalArgumentException("falha")
        val thrown = assertThrows(IllegalArgumentException::class.java) {
            dispatcher.run<Unit>(timeoutMs = 500) { throw error }
        }
        assertSame(error, thrown)
    }

    @Test
    fun naThreadPrincipalExecutaDiretoSemAgendar() {
        var posted = false
        val dispatcher = MainThreadDispatcher(
            postMain = { posted = true },
            isMainThread = { true },
        )
        assertEquals(7, dispatcher.run { 7 })
        assertFalse(posted)
    }
}
