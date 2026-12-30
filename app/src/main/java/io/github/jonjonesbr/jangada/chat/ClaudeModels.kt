package io.github.jonjonesbr.jangada.chat

import io.github.jonjonesbr.jangada.R

/**
 * Modelos do Claude oferecidos no chat, nos Ajustes e no painel. [ALIASES] são apelidos do Claude Code,
 * que os liga à versão atual de cada um ("" é o padrão da conta). [SPECIFIC] são versões específicas da
 * Anthropic, pelo id completo que o Claude Code aceita (conferidos no CLI 2.1.358).
 */
object ClaudeModels {
    private const val FABLE = "fable"
    const val PLAN = "opusplan"

    val ALIASES = listOf("", FABLE, "opus", PLAN, "sonnet", "haiku")

    /** Versões específicas -> nome mostrado (nomes próprios, iguais nos dois idiomas). */
    private val SPECIFIC_LABELS = linkedMapOf(
        "claude-opus-5-6" to "Opus 5.6",
        "claude-opus-5-5" to "Opus 5.5",
        "claude-sonnet-5-6" to "Sonnet 5.6",
        "claude-sonnet-5-5" to "Sonnet 5.5",
        "claude-haiku-5-5" to "Haiku 5.5",
        "claude-fable-5-2" to "Fable 5.2",
    )
    val SPECIFIC: List<String> = SPECIFIC_LABELS.keys.toList()

    /** Tudo o que o app oferece para escolher: apelidos e versões específicas. */
    val CHOICES: List<String> = ALIASES + SPECIFIC

    /** Id de modelo aceito no argumento do Claude Code (apelido ou id da Anthropic). */
    private val MODEL_ID = Regex("""^[A-Za-z0-9._:/\-\[\]]{0,120}$""")

    /** Um valor das listas oferecidas pelo app. */
    fun isChoice(value: String): Boolean = value in CHOICES

    /** Um id de modelo aceito no Claude Code, inclusive um digitado fora das listas. */
    fun isAllowed(value: String): Boolean = value in CHOICES || MODEL_ID.matches(value)

    /** O modelo é (ou é um Haiku específico), para a economia não encarecer os subagentes. */
    fun isHaiku(model: String): Boolean = model == "haiku" || model.startsWith("claude-haiku-")

    /** Texto traduzido de [alias], ou null quando o nome próprio basta (ver [name]). */
    fun labelRes(alias: String): Int? = when (alias) {
        "" -> R.string.chat_model_default
        PLAN -> R.string.model_opusplan
        else -> null
    }

    /** O que a pessoa precisa saber antes de escolher [alias], ou null. */
    fun noteRes(alias: String): Int? = when (alias) {
        FABLE, "claude-fable-5-2" -> R.string.model_fable_note
        PLAN -> R.string.model_opusplan_note
        else -> null
    }

    fun name(alias: String): String = alias.replaceFirstChar { it.uppercase() }

    fun label(alias: String, text: (Int) -> String): String =
        labelRes(alias)?.let(text) ?: SPECIFIC_LABELS[alias] ?: name(alias)
}
