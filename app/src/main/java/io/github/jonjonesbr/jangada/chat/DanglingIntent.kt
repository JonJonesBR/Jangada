package io.github.jonjonesbr.jangada.chat

/**
 * Fim de turno que só promete: o agente termina dizendo que vai fazer algo, sem ter chamado nenhuma
 * ferramenta. A tela fica ociosa e a conversa trava, porque o protocolo só devolve o `end_turn`.
 *
 * O próprio Command Code tem uma rede de segurança para isso (createContinuationProvider /
 * endsWithDanglingIntent, no cli.mjs): ele reinjeta uma mensagem mandando executar. Mas os padrões
 * só reconhecem inglês ("let me", "I'll", "I will", "I'm going to"), então em português o turno
 * fica sem retentativa. Isto é o equivalente que falta do lado do app.
 *
 * Só vale quando nada foi feito no turno: com ação ou mensagem de verdade, o texto final é uma
 * resposta legítima, e cutucar o agente outra vez seria ruído.
 */
object DanglingIntent {

    /** Quantas vezes, no máximo, o app cutuca o agente por turno. */
    const val MAX_RETRIES = 2

    /** Prefixos que podem anteceder o anúncio ("Agora vou…", "Ok, deixa eu…"). */
    private const val PREFIX =
        """(?:now|next|first|then|so|ok|okay|alright|great|perfect|good""" +
            """|agora|agora sim|então|entao|bom|certo|primeiro|depois|em seguida|por fim|tá|ta|beleza)"""

    /** Verbos que anunciam uma ação a seguir. */
    private const val INTENT_VERB =
        """(?:let me|let's|i'll|i will|i'm going to|i am going to|we'll|we will""" +
            """|vou|vamos|irei|deixa eu|deixe-me|deixa-me|deixe eu""" +
            """|quero (?:ver|checar|conferir|saber|testar|validar|confirmar|terminar|fechar|rodar))"""

    /** Início de oração que anuncia uma ação; âncora no começo, para "vou" solto no meio não contar. */
    private val INTENT = Regex("""^(?:$PREFIX[,.!]?\s+)?$INTENT_VERB\b""", RegexOption.IGNORE_CASE)

    /**
     * Fim de oração que NÃO é promessa: pergunta, oferta ou espera pela pessoa (o pw do CLI, mais o
     * português). "Fico no aguardo" e "Vou aguardar você" não podem gerar cutucada.
     */
    private val NOT_A_PROMISE = Regex(
        """\b(?:let (?:me|us) know|let you know|i(?:'ll| will) (?:wait|stop|hold|pause|be here|leave|remember)""" +
            """|(?:i'm going to|i am going to|(?:i|we)(?:'ll| will)) need(?! to\b)""" +
            """|if you|when you|once you|whenever you|after you|unless you|shall i|should i|would you""" +
            """|want me to|feel free|happy to|glad to|over to you|up to you|your call|from now on""" +
            """|going forward|next time|keep (?:that|this|it) in mind""" +
            """|me avise|me diga|avise-me|diga-me|fico no aguardo|no aguardo|aguardo (?:você|voce|seu|sua)""" +
            """|aguardar (?:você|voce|seu|sua|o retorno|retorno|a resposta)""" +
            """|precis(?:o|ar|a) (?:que|de você|de voce|do seu|da sua|de uma confirmação)""" +
            """|se você|se voce|quando você|quando voce|assim que você|assim que voce|depois que você""" +
            """|caso você|caso voce|quer que eu|queres que eu|prefere que eu|se preferir|como preferir""" +
            """|você decide|voce decide|te aguardo|estou no aguardo|a seu critério|a seu criterio""" +
            """|me confirme|posso (?:seguir|continuar)|devo (?:seguir|continuar))""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * O turno terminou anunciando uma ação sem ter feito nada? Devolve o que mandar de volta ao agente,
     * ou null quando o turno foi legítimo.
     *
     * Turno vazio (só raciocínio, sem texto) não entra: o CLI já retenta esse caso sozinho (as
     * mensagens "Please continue your response", com `source: followup` no log), e duplicar aqui só
     * multiplicaria as tentativas.
     *
     * @param hasToolCalls alguma ação foi chamada neste turno (tool call do agente)?
     * @param retries quantas vezes já cutucamos neste turno (ver [MAX_RETRIES]).
     * @param lastText o texto da resposta deste turno; o último parágrafo é o que decide.
     */
    fun retryPrompt(hasToolCalls: Boolean, retries: Int, lastText: String): String? {
        if (hasToolCalls || retries >= MAX_RETRIES) return null
        return if (dangling(lastText)) INTENT_PROMPT else null
    }

    /** Turno que terminou anunciando uma ação: execute agora, sem repetir o plano. */
    const val INTENT_PROMPT =
        "You ended the turn right after announcing an action, without doing it. Execute it now: make the " +
            "tool calls or produce the output. Do not restate the plan."

    /**
     * O texto termina anunciando uma ação? Olha o último parágrafo e, se ele tiver várias orações, a
     * última: "Cheguei ao fim. Vou verificar." conta; "Verifiquei e está ok." não.
     */
    fun dangling(text: String): Boolean {
        val trimmed = text.replace('\u2018', '\'').replace('\u2019', '\'').trim()
        if (trimmed.isEmpty()) return false
        // Dois pontos no fim anunciam o que vem a seguir.
        if (trimmed.endsWith(":")) return true
        val paragraphs = trimmed.split(Regex("""(?<=[.!?])\s+|\n+"""))
        val last = stripEdges(paragraphs.lastOrNull().orEmpty())
        if (last.isEmpty() || last.endsWith("?")) return false
        if (NOT_A_PROMISE.containsMatchIn(last)) return false
        val clauses = last.split(Regex("""[:;]\s+|\s+[—–-]\s+|[—–]"""))
        return INTENT.containsMatchIn(stripEdges(clauses.lastOrNull().orEmpty()))
    }

    /** Texto que o próprio CLI manda nesse caso (createContinuationProvider, no modo ACP). */
    private const val CLI_CONTINUATION =
        "Please continue your response. Along with thinking, also tell the user what is happening or what " +
            "you plan to do next."

    /**
     * O texto é uma cutucada (nossa ou do próprio CLI)? Ao retomar a conversa, o CLI reenvia essas
     * mensagens como se fossem do usuário: elas aparecem como automáticas, não como fala da pessoa.
     */
    fun isContinuation(text: String): Boolean {
        val t = text.trim()
        return t == INTENT_PROMPT || t == CLI_CONTINUATION
    }

    /** Só oculta cutucadas conhecidas no replay do Command Code, após acumular os chunks do texto. */
    fun isReplayContinuation(text: String, isCommandCodeReplay: Boolean): Boolean =
        isCommandCodeReplay && isContinuation(text)

    /** Tira ênfase e marcadores de Markdown das pontas (o stripMarkdownEdges do CLI). */
    private fun stripEdges(text: String): String =
        text.replace(Regex("""^[\s>#*_`~-]+"""), "").replace(Regex("""[\s*_`~]+$"""), "")
}
