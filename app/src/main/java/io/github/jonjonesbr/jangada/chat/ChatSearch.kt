package io.github.jonjonesbr.jangada.chat

/**
 * Busca dentro da conversa que está na tela (a mesma leitura do adaptador): devolve a posição do
 * item, a posição do trecho nele e um resumo em volta do acerto. Cada ocorrência conta, não só a
 * primeira de cada mensagem. A comparação ignora maiúsculas e minúsculas.
 */
internal object ChatSearch {
    data class Hit(val position: Int, val offset: Int, val snippet: String)

    fun find(items: List<ChatItem>, query: String): List<Hit> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val hits = mutableListOf<Hit>()
        for ((position, item) in items.withIndex()) {
            val text = searchable(item) ?: continue
            var from = 0
            while (from <= text.length - needle.length) {
                val at = text.indexOf(needle, from, ignoreCase = true)
                if (at < 0) break
                hits += Hit(position, at, snippet(text, at, needle.length))
                from = at + needle.length
            }
        }
        return hits
    }

    /**
     * Só as mensagens que o adaptador mostra por inteiro e marca visualmente (dono da conversa e
     * resposta). Saída de ferramenta fica de fora: conta acertos que o usuário não vê marcados.
     */
    private fun searchable(item: ChatItem): String? = when (item) {
        is ChatItem.User -> item.text
        is ChatItem.Assistant -> item.text
        else -> null
    }

    /** Trecho de [text] em volta do acerto, numa linha só (quebras viram espaço), com "…" nas pontas. */
    internal fun snippet(text: String, start: Int, length: Int, radius: Int = 40): String {
        var from = (start - radius).coerceAtLeast(0)
        var to = (start + length + radius).coerceAtMost(text.length)
        // Não corta um par de surrogates (emoji) ao meio.
        if (from > 0 && Character.isLowSurrogate(text[from])) from++
        if (to < text.length && Character.isHighSurrogate(text[to - 1])) to--
        val body = text.substring(from, to).replace('\n', ' ').replace('\r', ' ').trim()
        return (if (from > 0) "…" else "") + body + (if (to < text.length) "…" else "")
    }
}
