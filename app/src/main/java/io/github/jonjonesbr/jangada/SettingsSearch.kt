package io.github.jonjonesbr.jangada

/** Regras puras da busca dos Ajustes: divisão em seções e casamento do texto. */
internal object SettingsSearch {

    /**
     * Divide os filhos da tela em seções: cada título conhecido começa uma nova. O que vem antes
     * do primeiro título também é uma seção (ex.: a introdução).
     */
    fun <T> sections(children: List<T>, titles: Set<String>, title: (T) -> String?): List<List<T>> {
        val out = ArrayList<List<T>>()
        var current = ArrayList<T>()
        for (child in children) {
            val text = title(child)
            if (text != null && text in titles) {
                if (current.isNotEmpty()) out += current
                current = ArrayList()
            }
            current += child
        }
        if (current.isNotEmpty()) out += current
        return out
    }

    /** A seção aparece se algum texto dela contém [needle] (sem diferenciar maiúsculas); vazio mostra tudo. */
    fun matches(texts: List<CharSequence?>, needle: String): Boolean {
        if (needle.isEmpty()) return true
        return texts.any { it?.contains(needle, ignoreCase = true) == true }
    }
}
