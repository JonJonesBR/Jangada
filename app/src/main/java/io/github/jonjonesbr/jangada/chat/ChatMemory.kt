package io.github.jonjonesbr.jangada.chat

/**
 * Teto de memória da conversa: ao dormir, as mensagens mais antigas saem da memória (o agente
 * continua com o contexto no próprio arquivo de sessão). A tela mostra quantas saíram.
 */
object ChatMemory {
    /** Quantos itens ficam ao dormir. */
    const val KEEP_ON_SLEEP = 1000

    /** Abaixo disto não vale a pena mexer (o marcador também ocuparia espaço). */
    const val TRIM_ABOVE = 1200

    /** Remove os primeiros itens até sobrarem [keep]; pedidos de permissão/login ainda abertos ficam. */
    fun trim(items: MutableList<ChatItem>, keep: Int = KEEP_ON_SLEEP): Int {
        var toRemove = items.size - keep
        if (toRemove <= 0) return 0
        var removed = 0
        val iterator = items.iterator()
        while (toRemove > 0 && iterator.hasNext()) {
            val item = iterator.next()
            if (item is ChatItem.Permission && item.chosen == null) continue
            if (item is ChatItem.Login &&
                (item.state == ChatItem.Login.State.WAITING || item.state == ChatItem.Login.State.WORKING)
            ) {
                continue
            }
            iterator.remove()
            removed++
            toRemove--
        }
        return removed
    }
}
