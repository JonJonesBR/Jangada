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

    /**
     * No Modo Simples, seções e controles avançados ficam escondidos. A busca encontra tudo: quem
     * procura um ajuste pelo nome não precisa saber em que modo está.
     */
    fun hidesAdvanced(simpleMode: Boolean, showAll: Boolean, needle: String): Boolean =
        simpleMode && !showAll && needle.isEmpty()

    /** A seção aparece se algum texto dela contém [needle] (sem diferenciar maiúsculas); vazio mostra tudo. */
    fun matches(texts: List<CharSequence?>, needle: String): Boolean {
        if (needle.isEmpty()) return true
        return texts.any { it?.contains(needle, ignoreCase = true) == true }
    }

    /**
     * Seções de agentes que não estão instalados ficam escondidas. Sem a lista de comandos
     * (nunca lida), mostra tudo, para não esconder ajuste de um agente que talvez esteja lá.
     */
    fun missingAgentSections(
        installedCommands: Set<String>?,
        agentSections: List<Pair<String, String>>,
    ): Set<String> =
        if (installedCommands == null) emptySet()
        else agentSections.filter { (command, _) -> command !in installedCommands }.mapTo(HashSet()) { it.second }
}
