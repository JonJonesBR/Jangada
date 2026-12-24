package io.github.jonjonesbr.jangada.chat

import io.github.jonjonesbr.jangada.R

/**
 * Modelos do Claude oferecidos no chat, nos Ajustes e no painel. São apelidos do Claude Code, que os liga à
 * versão atual de cada um; "" é o padrão da conta.
 */
object ClaudeModels {
    private const val FABLE = "fable"
    private const val PLAN = "opusplan"

    val ALIASES = listOf("", FABLE, "opus", PLAN, "sonnet", "haiku")

    /** Texto traduzido de [alias], ou null quando o nome próprio basta (ver [name]). */
    fun labelRes(alias: String): Int? = when (alias) {
        "" -> R.string.chat_model_default
        PLAN -> R.string.model_opusplan
        else -> null
    }

    /** O que a pessoa precisa saber antes de escolher [alias], ou null. */
    fun noteRes(alias: String): Int? = when (alias) {
        FABLE -> R.string.model_fable_note
        PLAN -> R.string.model_opusplan_note
        else -> null
    }

    fun name(alias: String): String = alias.replaceFirstChar { it.uppercase() }

    fun label(alias: String, text: (Int) -> String): String = labelRes(alias)?.let(text) ?: name(alias)
}
