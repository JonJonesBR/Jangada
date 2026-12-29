package io.github.jonjonesbr.jangada.chat

/**
 * Guarda de esforço extremo (`xhigh`/`max`/`ultra`/`persistent`): evita que um nível muito caro
 * fique colado em conversas novas. Na conversa em andamento, a pessoa pode escolhê-lo à vontade; em
 * conversas novas, o app não reaplica esforço extremo salvo e rebaixa para `medium` no Claude (ou
 * `high`/`medium` no ACP) quando o agente sobe nele por conta própria.
 */
object EffortGuard {
    /** Esforço seguro ao rebaixar esforço extremo numa conversa nova do Claude. */
    const val FALLBACK_EFFORT = "medium"

    private val EXTREME_EFFORTS = setOf("xhigh", "max", "ultra", "persistent")
    private val EXTREME_ID_SUFFIX = Regex("^(.*?)(?:([-_/:]))(xhigh|max|ultra|persistent)$", RegexOption.IGNORE_CASE)
    private val EXTREME_ID_EXACT = Regex("^(xhigh|max|ultra|persistent)$", RegexOption.IGNORE_CASE)
    private val EXTREME_NAME_WORD = Regex("(?:^|[\\s(\\[/_-])(xhigh|max|ultra|persistent)(?:[\\s)\\]/_-]|$)", RegexOption.IGNORE_CASE)
    private val MODEL_EFFORT_SEPS = listOf("-", "_", "/", ":")

    /** Verdadeiro para esforços extremos (`xhigh`, `max`, `ultra` ou `persistent`). */
    fun isExtremeEffort(value: String): Boolean = value.trim().lowercase() in EXTREME_EFFORTS

    /**
     * Verdadeiro quando o modelo representa uma variante `xhigh`/`max` (pelo sufixo no id, como
     * `gemini-4-neon-xhigh`, ou por palavra isolada no nome, como `Neon (XHigh)`). Evita falsos
     * positivos em nomes como `minimax`.
     */
    fun isExtremeModel(id: String, name: String = ""): Boolean {
        val cleanId = id.trim()
        if (EXTREME_ID_EXACT.matches(cleanId) || EXTREME_ID_SUFFIX.matches(cleanId)) return true
        val cleanName = name.trim()
        return cleanName.isNotEmpty() && EXTREME_NAME_WORD.containsMatchIn(cleanName)
    }

    /**
     * Verdadeiro se a opção ACP ([category] `"model"` ou `"thought_level"`) está em `xhigh`/`max`.
     * Num modelo, o sufixo só conta como esforço quando [choices] traz a variante irmã segura
     * (`-high`/`-medium`): sem ela, `-max` ou `-ultra` fazem parte do nome (ex.: `gpt-5.1-codex-max`).
     */
    fun isExtremeOption(
        category: String,
        value: String,
        name: String = "",
        choices: List<Pair<String, String>> = emptyList(),
    ): Boolean = when (category) {
        "thought_level" -> isExtremeEffort(value) || isExtremeModel(value, name)
        "model" -> isExtremeModel(value, name) && pickSafeModel(value, name, choices) != null
        else -> false
    }

    /** Para o Claude: se o esforço está em `xhigh`/`max`, devolve [FALLBACK_EFFORT]; senão, null. */
    fun stepDownEffort(effort: String): String? =
        if (isExtremeEffort(effort)) FALLBACK_EFFORT else null

    /**
     * Para uma opção ACP em `xhigh`/`max`, escolhe a alternativa segura mais próxima (`high`,
     * depois `medium`) dentro de [choices] (`id` para `name`). Devolve null se [currentId] não for
     * extremo ou se nenhuma alternativa segura da mesma família existir.
     */
    fun stepDownOption(
        category: String,
        currentId: String,
        choices: List<Pair<String, String>>,
    ): Pair<String, String>? {
        val currentName = choices.firstOrNull { it.first == currentId }?.second.orEmpty()
        if (!isExtremeOption(category, currentId, currentName, choices)) return null
        return when (category) {
            "thought_level" -> pickSafeEffort(currentId, choices)
            "model" -> pickSafeModel(currentId, currentName, choices)
            else -> null
        }
    }

    private fun pickSafeEffort(
        currentId: String,
        choices: List<Pair<String, String>>,
    ): Pair<String, String>? {
        for (target in listOf("high", "medium")) {
            val match = choices.firstOrNull { (id, name) ->
                id != currentId &&
                    !isExtremeOption("thought_level", id, name) &&
                    (id.equals(target, ignoreCase = true) || name.equals(target, ignoreCase = true))
            }
            if (match != null) return match
        }
        return null
    }

    private fun pickSafeModel(
        currentId: String,
        currentName: String,
        choices: List<Pair<String, String>>,
    ): Pair<String, String>? {
        val idMatch = EXTREME_ID_SUFFIX.matchEntire(currentId.trim())
        if (idMatch != null) {
            val prefix = idMatch.groupValues[1]
            val preferredSep = idMatch.groupValues[2]
            val seps = listOf(preferredSep) + MODEL_EFFORT_SEPS.filter { it != preferredSep }
            for (target in listOf("high", "medium")) {
                for (sep in seps) {
                    val candidateId = "$prefix$sep$target"
                    val match = choices.firstOrNull { (id, name) ->
                        id != currentId &&
                            id.equals(candidateId, ignoreCase = true) &&
                            !isExtremeModel(id, name)
                    }
                    if (match != null) return match
                }
            }
        }
        if (currentName.isNotBlank()) {
            val baseName = EXTREME_NAME_WORD.replace(currentName, " ").trim().lowercase()
            if (baseName.isNotEmpty()) {
                for (target in listOf("high", "medium")) {
                    val targetWord = Regex("(?:^|[\\s(\\[/_-])$target(?:[\\s)\\]/_-]|$)", RegexOption.IGNORE_CASE)
                    val match = choices.firstOrNull { (id, name) ->
                        id != currentId &&
                            !isExtremeModel(id, name) &&
                            targetWord.containsMatchIn(name) &&
                            targetWord.replace(name, " ").trim().lowercase() == baseName
                    }
                    if (match != null) return match
                }
            }
        }
        return null
    }
}
