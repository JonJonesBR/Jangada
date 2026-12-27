package io.github.jonjonesbr.jangada.chat

import io.github.jonjonesbr.jangada.linux.Git

/**
 * Monta o pedido de revisão apenas do `git diff` atual (usado no botão "Revisar mudanças" da tela
 * de Mudanças), respeitando os arquivos marcados e avisando quando há arquivos novos ainda fora
 * do índice.
 */
object DiffReviewPrompt {
    const val MAX_FILES = 30

    /**
     * Monta o prompt de revisão. Se [excluded] desmarcar todos os arquivos, cai de volta para
     * todos os itens em [changes] (evita enviar um pedido vazio).
     */
    fun build(
        changes: List<Git.Change>,
        excluded: Set<String>,
        hasHead: Boolean,
        basePrompt: String,
        filesHeader: String,
        untrackedTag: String,
        untrackedNote: String,
        moreLabel: (Int) -> String,
    ): String {
        val selected = changes.filter { it.path !in excluded }.ifEmpty { changes }
        val diffCmd = if (hasHead) "git diff HEAD" else "git diff"
        val out = StringBuilder(basePrompt.trim())
        if (selected.isNotEmpty()) {
            out.append("\n\n").append(filesHeader.trim()).append(" (`").append(diffCmd).append("`):")
            val shown = selected.take(MAX_FILES)
            for (entry in shown) {
                out.append("\n- ").append(entry.path)
                if (entry.code == "??") out.append(" (").append(untrackedTag).append(')')
            }
            val extra = selected.size - shown.size
            if (extra > 0) out.append("\n").append(moreLabel(extra))
            if (selected.any { it.code == "??" }) {
                out.append("\n\n").append(untrackedNote.trim())
            }
        }
        return out.toString()
    }
}
