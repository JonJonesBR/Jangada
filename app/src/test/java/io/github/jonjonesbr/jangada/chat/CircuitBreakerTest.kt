package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CircuitBreakerTest {

    @Test
    fun disparaNaTerceiraFalhaENaoDuplicaNaQuarta() {
        val cb = CircuitBreaker()
        assertFalse(cb.onFailure())
        assertEquals(1, cb.consecutiveFailures)
        assertFalse(cb.onFailure())
        assertEquals(2, cb.consecutiveFailures)
        assertTrue(cb.onFailure())
        assertEquals(3, cb.consecutiveFailures)
        assertTrue(cb.tripped)
        assertFalse(cb.onFailure())
        assertFalse(cb.onFailure())
    }

    @Test
    fun sucessoZeraContadorEPermiteNovoDisparoAposTresNovasFalhas() {
        val cb = CircuitBreaker()
        assertFalse(cb.onFailure())
        assertFalse(cb.onFailure())
        cb.onSuccess()
        assertEquals(0, cb.consecutiveFailures)
        assertFalse(cb.tripped)

        assertFalse(cb.onFailure())
        assertFalse(cb.onFailure())
        assertTrue(cb.onFailure())

        cb.onSuccess()
        assertFalse(cb.tripped)
        assertFalse(cb.onFailure())
        assertFalse(cb.onFailure())
        assertTrue(cb.onFailure())
    }

    @Test
    fun loteParaleloContaUmaFalhaENaoContaOQueAPessoaCausou() {
        // Três ferramentas em paralelo falhando: uma falha só, não o cartão.
        assertEquals(CircuitBreaker.BatchOutcome.FAILURE, CircuitBreaker.batchOutcome(errors = 3, successes = 0, causedByUser = 0))
        // Duas recusas de permissão e nenhuma outra falha: nada conta.
        assertEquals(CircuitBreaker.BatchOutcome.NONE, CircuitBreaker.batchOutcome(errors = 2, successes = 0, causedByUser = 2))
        // Uma recusa e uma falha real: conta a falha real.
        assertEquals(CircuitBreaker.BatchOutcome.FAILURE, CircuitBreaker.batchOutcome(errors = 2, successes = 1, causedByUser = 1))
        // Recusa ao lado de um sucesso: o sucesso zera a sequência.
        assertEquals(CircuitBreaker.BatchOutcome.SUCCESS, CircuitBreaker.batchOutcome(errors = 1, successes = 1, causedByUser = 1))
    }

    @Test
    fun resetLimpaEstado() {
        val cb = CircuitBreaker(threshold = 2)
        assertFalse(cb.onFailure())
        assertTrue(cb.onFailure())
        cb.reset()
        assertEquals(0, cb.consecutiveFailures)
        assertFalse(cb.tripped)
        assertFalse(cb.onFailure())
        assertTrue(cb.onFailure())
    }
}
