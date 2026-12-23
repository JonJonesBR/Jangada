package io.github.jonjonesbr.jangada

import java.net.URLEncoder

/** O endereço que abre um relato novo no GitHub já com o diagnóstico. Quem publica é a pessoa, na página. */
internal object IssueReport {
    private const val NEW = "https://github.com/JonJonesBR/jangada/issues/new"

    /** Navegadores e o GitHub recusam endereços muito longos. */
    private const val MAX_URL = 7_000

    /** [sections]: as perguntas do modelo do repositório. Sem caber no endereço, o [diagnostics] fica de fora. */
    fun url(sections: List<String>, diagnosticsTitle: String, diagnostics: String): Pair<String, Boolean> {
        val questions = sections.joinToString("") { "**$it**\n\n\n\n" }
        // Uma cerca maior que qualquer sequência de crases do texto: um log não fecha o bloco por acidente.
        val fence = "`".repeat(maxOf(3, (Regex("`+").findAll(diagnostics).maxOfOrNull { it.value.length } ?: 0) + 1))
        val full = address("$questions**$diagnosticsTitle**\n\n$fence\n${diagnostics.trim()}\n$fence\n")
        return if (full.length <= MAX_URL) full to true else address("$questions**$diagnosticsTitle**\n\n") to false
    }

    private fun address(body: String) = "$NEW?body=" + URLEncoder.encode(body, "UTF-8").replace("+", "%20")
}
