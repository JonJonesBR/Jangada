package io.github.jonjonesbr.jangada.chat

/** Prepara uma resposta em Markdown para ser lida em voz alta (pura, sem Android). */
internal object SpokenText {
    private val FENCE = Regex("""^\s*(```|~~~)""")
    private val IMAGE = Regex("""!\[([^\]]*)]\([^)]*\)""")
    private val LINK = Regex("""\[([^\]]+)]\([^)]*\)""")
    private val URL = Regex("""https?://([^\s/)]+)\S*""")
    private val LINE_START = Regex("""^\s*(#{1,6}\s+|>\s?|[-*+]\s+(\[[ xX]]\s+)?)+""")
    private val RULE = Regex("""^\s*([-*_]\s*){3,}$""")
    private val TABLE_RULE = Regex("""^\s*\|?[\s:|-]*-{3,}[\s:|-]*$""")
    private val MARKS = Regex("""\*\*|__|~~|`|(?<![\w*])\*(?=\S)|(?<=\S)\*(?![\w*])""")

    /** O texto sem marcação. Cada bloco de código vira [codeLabel]: ouvir código não ajuda ninguém. */
    fun of(markdown: String, codeLabel: String): String {
        val out = ArrayList<String>()
        var fence: String? = null
        for (line in markdown.lines()) {
            val mark = FENCE.find(line)?.groupValues?.get(1)
            if (fence != null) {
                if (mark == fence) fence = null
                continue
            }
            if (mark != null) {
                fence = mark
                out += codeLabel
                continue
            }
            if (RULE.matches(line) || TABLE_RULE.matches(line)) continue
            out += plain(line)
        }
        return out.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun plain(line: String): String = line
        .replace(LINE_START, "")
        .replace(IMAGE, "$1")
        .replace(LINK, "$1")
        .replace(URL, "$1")
        .replace(MARKS, "")
        .replace('|', ' ')
        .trim()

    /** Divide em trechos de até [max] caracteres, de preferência no fim de linha, de frase ou de palavra. */
    fun chunks(text: String, max: Int): List<String> {
        require(max > 0)
        val out = ArrayList<String>()
        var rest = text.trim()
        while (rest.length > max) {
            val window = rest.substring(0, max)
            val cut = listOf(window.lastIndexOf('\n'), window.lastIndexOf(". ") + 1, window.lastIndexOf(' '))
                .firstOrNull { it > max / 2 } ?: max
            out += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out.filter { it.isNotEmpty() }
    }
}
