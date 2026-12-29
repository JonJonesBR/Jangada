package io.github.jonjonesbr.jangada.chat

/**
 * Disjuntor humano do chat: conta falhas consecutivas de ferramenta ou de turno (no mesmo turno ou
 * entre turnos seguidos) e dispara uma única vez ao atingir [threshold], até que um sucesso
 * (ferramenta concluída ou turno encerrado sem falhas) ou um [reset] zere a sequência.
 */
class CircuitBreaker(val threshold: Int = DEFAULT_THRESHOLD) {

    var consecutiveFailures: Int = 0
        private set

    var tripped: Boolean = false
        private set

    /**
     * Registra uma falha. Devolve `true` apenas na transição que dispara o cartão (evita duplicar
     * o aviso enquanto a sequência de falhas continua).
     */
    fun onFailure(): Boolean {
        consecutiveFailures++
        if (tripped || consecutiveFailures < threshold) return false
        tripped = true
        return true
    }

    /** Registra sucesso (ferramenta concluída ou turno limpo), zerando a sequência e rearmando. */
    fun onSuccess() {
        consecutiveFailures = 0
        tripped = false
    }

    /** Limpa o estado (ex.: início de conversa ou reinício de processo). */
    fun reset() {
        consecutiveFailures = 0
        tripped = false
    }

    /** Como um lote de resultados de ferramenta conta para o disjuntor. */
    enum class BatchOutcome { FAILURE, SUCCESS, NONE }

    companion object {
        const val DEFAULT_THRESHOLD = 3

        /**
         * Um lote de resultados (as chamadas em paralelo voltam juntas) conta como uma falha só, e
         * as falhas que a própria pessoa causou ([causedByUser]: Parar, permissão recusada) não contam.
         */
        fun batchOutcome(errors: Int, successes: Int, causedByUser: Int): BatchOutcome = when {
            errors > causedByUser -> BatchOutcome.FAILURE
            successes > 0 -> BatchOutcome.SUCCESS
            else -> BatchOutcome.NONE
        }
    }
}
