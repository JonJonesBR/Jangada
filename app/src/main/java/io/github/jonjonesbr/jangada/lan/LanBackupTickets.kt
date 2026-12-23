package io.github.jonjonesbr.jangada.lan

import java.util.UUID

/**
 * A senha do backup pedido no painel. O download é um GET (o navegador grava direto no disco), e a senha não pode
 * ir no endereço, que fica no histórico: ela chega antes, por POST, e o endereço leva só um bilhete de uso único.
 */
internal class LanBackupTickets(private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private class Pending(val ticket: String, val password: String, val expiresAtMs: Long)

    private var pending: Pending? = null

    /** Guarda [password] por [VALID_MS] e devolve o bilhete; um pedido novo troca o anterior. */
    @Synchronized
    fun issue(password: String): String {
        val ticket = UUID.randomUUID().toString()
        pending = Pending(ticket, password, nowMs() + VALID_MS)
        return ticket
    }

    /** A senha de [ticket], uma vez só; null se não vale mais. */
    @Synchronized
    fun take(ticket: String?): String? {
        val current = pending ?: return null
        if (nowMs() >= current.expiresAtMs) {
            pending = null
            return null
        }
        if (ticket != current.ticket) return null
        pending = null
        return current.password
    }

    companion object {
        const val VALID_MS = 60_000L
    }
}
