package io.github.jonjonesbr.jangada.chat

/** O que fazer quando a conversa muda dentro da janela de [ThrottleAction]. */
internal enum class ThrottleAction { NOW, LATER, DROP }

/**
 * Avisa na hora quando a janela passou (NOW), marca um único aviso no fim dela (LATER) e
 * descarta os pedidos seguintes enquanto ele está marcado (DROP). Assim um streaming contínuo
 * não reinicia o timer a cada mensagem, e a tela continua sendo atualizada.
 */
internal fun throttleAction(
    nowMs: Long,
    lastPostMs: Long,
    trailingScheduled: Boolean,
    windowMs: Long,
): ThrottleAction = when {
    nowMs - lastPostMs >= windowMs -> ThrottleAction.NOW
    trailingScheduled -> ThrottleAction.DROP
    else -> ThrottleAction.LATER
}

/**
 * Fila de mensagens que chegam fora da thread principal e são entregues em lotes nela.
 * [add] devolve true só quando quem chamou deve agendar um único [drain].
 */
internal class BatchQueue<T> {
    private val pending = ArrayDeque<T>()
    private var drainScheduled = false

    fun add(item: T): Boolean = synchronized(this) {
        pending.addLast(item)
        if (drainScheduled) {
            false
        } else {
            drainScheduled = true
            true
        }
    }

    /** Próximo lote (até [max] itens); vazio quando acabou, liberando o próximo agendamento. */
    fun drain(max: Int = Int.MAX_VALUE): List<T> {
        require(max > 0) { "max deve ser positivo" }
        return synchronized(this) {
            if (pending.isEmpty()) {
                drainScheduled = false
                return emptyList()
            }
            val out = ArrayList<T>(minOf(max, pending.size))
            while (out.size < max && pending.isNotEmpty()) out.add(pending.removeFirst())
            // Esvaziou neste lote: o próximo add já pode agendar outro drain.
            if (pending.isEmpty()) drainScheduled = false
            out
        }
    }

    fun clear() = synchronized(this) {
        pending.clear()
        drainScheduled = false
    }
}
