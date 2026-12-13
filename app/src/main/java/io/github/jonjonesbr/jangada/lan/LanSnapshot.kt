package io.github.jonjonesbr.jangada.lan

import io.github.jonjonesbr.jangada.chat.ChatItem

/**
 * Escolha do trecho da conversa que vai no snapshot do painel. Ele é a visão ao vivo: cada mudança
 * leva só o fim da conversa, para o custo não crescer com o histórico (a conversa inteira fica no
 * celular). Os índices originais são mantidos.
 */
internal object LanSnapshot {

    /** Teto de caracteres por mudança; o suficiente para uma tela cheia de conversa. */
    const val CHAR_BUDGET = 300_000

    /**
     * Índice do primeiro item que vai no snapshot: desce do fim até caber no orçamento e, se houver
     * pedido de permissão sem resposta antes disso, começa nele (o painel não pode contar um cartão
     * que não veio).
     */
    fun itemsStart(items: List<ChatItem>): Int {
        var used = 0
        var start = items.size
        while (start > 0 && used < CHAR_BUDGET) {
            start--
            used += weight(items[start])
        }
        val pending = items.indexOfFirst { it is ChatItem.Permission && it.chosen == null }
        return if (pending in 0 until start) pending else start
    }

    /** Ordem de grandeza do que o item ocupa no JSON; o texto é o que pesa. */
    private fun weight(item: ChatItem): Int = when (item) {
        is ChatItem.User -> item.text.length
        is ChatItem.Assistant -> item.text.length
        is ChatItem.Tool -> item.summary.length + (item.output?.length ?: 0)
        is ChatItem.Thinking -> item.text.length
        is ChatItem.Info -> item.text.length
        is ChatItem.Permission -> item.summary.length + item.detail.length + (item.diff?.length ?: 0)
        is ChatItem.Child -> item.result.length + item.description.length
        is ChatItem.Plan -> item.entries.sumOf { it.text.length }
        else -> 200
    }
}
