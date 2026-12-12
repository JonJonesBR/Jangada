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

    /** Numa conversa ativa (sem dormir), o teto é mais folgado para não cortar no meio de um turno. */
    const val KEEP_ACTIVE = 1500
    const val TRIM_ABOVE_ACTIVE = 2000

    /**
     * Remove os primeiros itens até sobrarem [keep]; pedidos de permissão/login ainda abertos ficam.
     * A última mensagem de texto antes do corte também fica: as chaves das edições locais da
     * mensagem seguinte dependem dela (`MessageKeys`), e sem a âncora a edição sumiria.
     */
    fun trim(items: MutableList<ChatItem>, keep: Int = KEEP_ON_SLEEP): Int {
        val cut = items.size - keep
        if (cut <= 0) return 0
        var anchor = -1
        for (i in cut - 1 downTo 0) {
            if (LocalMessageEdits.textOf(items[i]) != null) {
                anchor = i
                break
            }
        }
        val remove = ArrayList<Int>(cut)
        for (i in 0 until cut) {
            if (i == anchor) continue
            val item = items[i]
            if (item is ChatItem.Permission && item.chosen == null) continue
            if (item is ChatItem.Login &&
                (item.state == ChatItem.Login.State.WAITING || item.state == ChatItem.Login.State.WORKING)
            ) {
                continue
            }
            remove += i
        }
        for (i in remove.asReversed()) items.removeAt(i)
        return remove.size
    }
}
