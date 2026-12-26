package io.github.jonjonesbr.jangada.chat

import android.content.Context
import io.github.jonjonesbr.jangada.R

/**
 * Compactação automática da conversa. A parte pura (sem Android) fica no objeto, para teste.
 *
 * Valores: "auto" (padrão do app: o Claude compacta em 200 mil tokens, a não ser que já tenha um tamanho
 * configurado nele, ver ClaudeEconomy; nos outros agentes vale o padrão deles), "default" (o app não interfere), "off" (desligada; só o Claude deixa), "150k".."300k"
 * (compacta ao chegar a esse tamanho em tokens) e "20".."90" (ao chegar a esse percentual do
 * contexto; só nos agentes ACP, ver [forClaude]). No trabalho, "global" usa o ajuste geral.
 *
 * - No Claude, o app passa a variável de ambiente ao iniciar (ver [claudeEnvPrefix]).
 * - Nos agentes ACP, o app manda /compact ao fim do turno (ver AcpChat) e, no agy, também
 *   configura a compactação nativa pela variável de ambiente ([agyEnvPrefix]).
 */
object AutoCompact {
    const val AUTO = "auto"
    const val DEFAULT = "default"
    const val OFF = "off"
    /** Só nos trabalhos: segue o ajuste geral. */
    const val GLOBAL = "global"

    /** Percentuais que o usuário pode escolher. */
    val PERCENTS = listOf(20, 30, 40, 50, 60, 70, 80, 90)

    /** Tamanhos em milhares de tokens. Abaixo de 150 mil, o resumo repetido perde detalhes demais da conversa. */
    val SIZES = listOf("150k", "200k", "300k")

    /** Valores do ajuste geral. */
    val GENERAL = listOf(AUTO, DEFAULT, OFF) + SIZES + PERCENTS.map { it.toString() }

    /** O que o Claude oferece no trabalho: sem percentual (ver [forClaude]). */
    val CLAUDE = listOf(AUTO, DEFAULT, OFF) + SIZES

    /** O que os agentes ACP oferecem no trabalho: sem desligar, e sem "auto" (lá é o mesmo que o padrão). */
    val ACP_JOB = GENERAL - OFF - AUTO

    /** Valores de um trabalho: os do geral mais "global". */
    val JOB = listOf(GLOBAL) + GENERAL

    /** Valor do ajuste geral lido das preferências; desconhecido vira [AUTO]. */
    fun normalizeGeneral(value: String?): String = if (value != null && value in GENERAL) value else AUTO

    /** Valor de um trabalho lido das preferências; desconhecido vira [GLOBAL]. */
    fun normalizeJob(value: String?): String = if (value != null && value in JOB) value else GLOBAL

    /** Valor que vale para um trabalho: o dele, ou o geral se ele segue o geral (perJob null ou "global"). */
    fun effectiveAutoCompact(global: String, perJob: String?): String {
        val job = perJob?.takeIf { it != GLOBAL && it in GENERAL }
        return normalizeGeneral(job ?: global)
    }

    /** Percentual de um valor, ou null quando não é um percentual (default, off ou desconhecido). */
    fun percentOf(value: String): Int? = value.toIntOrNull()?.takeIf { it in PERCENTS }

    /** Milhares de tokens de um valor, ou null quando ele não é um tamanho. */
    fun sizeKOf(value: String): Int? = if (value in SIZES) value.removeSuffix("k").toInt() else null

    /**
     * O valor que vale no Claude. Lá o percentual conta sobre 1 milhão de tokens, e o padrão já
     * compacta perto de 367 mil: de 40% em diante, o ajuste faria gastar mais. Então 20% e 30% viram
     * o tamanho equivalente, e os outros percentuais seguem o padrão do agente.
     */
    fun forClaude(value: String): String = when (percentOf(value)) {
        null -> value
        20 -> "200k"
        30 -> "300k"
        else -> DEFAULT
    }

    /**
     * Prefixo do script do Claude: variável de ambiente que o Claude Code lê ao iniciar.
     * "off" desliga a compactação automática; um tamanho compacta ao chegar a ele;
     * qualquer outro valor não mexe em nada (vazio). Ver [forClaude] para os percentuais.
     */
    fun claudeEnvPrefix(value: String): String {
        // O número vem do Int já conferido (nunca do texto guardado), para o script só receber dígitos.
        val sizeK = sizeKOf(forClaude(value))
        return when {
            value == OFF -> "export DISABLE_AUTO_COMPACT=1; "
            sizeK != null -> "export CLAUDE_CODE_AUTO_COMPACT_WINDOW=${sizeK}000; "
            else -> ""
        }
    }

    /**
     * Fim do script do Claude no terminal: lá o shell continua aberto depois que o Claude sai, e as
     * variáveis do [claudeEnvPrefix] não devem valer para o que a pessoa rodar depois na mesma aba.
     */
    fun claudeEnvSuffix(value: String): String =
        if (claudeEnvPrefix(value).isEmpty()) "" else "; unset DISABLE_AUTO_COMPACT CLAUDE_CODE_AUTO_COMPACT_WINDOW"

    /**
     * Prefixo do Antigravity (agy): quando há tamanho ou percentual escolhido, exporta a variável nativa
     * para que o próprio agy compacte durante turnos longos (antes mesmo do /compact de fim de turno).
     */
    fun agyEnvPrefix(value: String): String {
        val limit = sizeKOf(value)?.let { "${it}K" } ?: percentOf(value)?.let { "$it%" } ?: return ""
        return "export AGY_CLI_AUTO_COMPACT_OVERRIDE=$limit; "
    }

    /**
     * Depois de um turno: volta a poder compactar quando o contexto está abaixo dos limites ativos
     * (percentual e/ou teto de tokens) ou ainda não há leitura.
     */
    fun rearms(
        percentSetting: Int?,
        usedPercent: Int?,
        tokenLimit: Long? = null,
        usedTokens: Long? = null,
    ): Boolean {
        val belowPercent = percentSetting == null || usedPercent == null || usedPercent < percentSetting
        val belowTokens = tokenLimit == null || usedTokens == null || usedTokens < tokenLimit
        return belowPercent && belowTokens
    }

    /**
     * Compactar agora (ACP, fim de turno)? Só quando armado, o agente tem /compact, sem mensagem na fila
     * e o contexto atingiu o percentual escolhido ou o teto de tokens (ex.: economia do agy em janela de 1M).
     */
    fun shouldCompact(
        percentSetting: Int?,
        usedPercent: Int?,
        armed: Boolean,
        hasCompact: Boolean,
        queued: Boolean,
        tokenLimit: Long? = null,
        usedTokens: Long? = null,
    ): Boolean {
        if (!armed || !hasCompact || queued) return false
        val byPercent = percentSetting != null && usedPercent != null && usedPercent >= percentSetting
        val byTokens = tokenLimit != null && usedTokens != null && usedTokens >= tokenLimit
        return byPercent || byTokens
    }
}

/** Texto de um valor (ajuste geral ou do trabalho, exceto "global"): "Padrão do agente", "Desligada", "Ao chegar a 200 mil tokens". */
fun autoCompactText(context: Context, value: String): String = when (value) {
    AutoCompact.OFF -> context.getString(R.string.auto_compact_off)
    AutoCompact.AUTO -> context.getString(R.string.auto_compact_auto)
    AutoCompact.DEFAULT -> context.getString(R.string.auto_compact_default)
    else -> AutoCompact.sizeKOf(value)?.let { context.getString(R.string.auto_compact_size, it) }
        ?: AutoCompact.percentOf(value)?.let { context.getString(R.string.auto_compact_percent, it) }
        ?: context.getString(R.string.auto_compact_default)
}

/** Forma curta, para o valor numa linha: "Padrão do agente", "Desligada", "200 mil" ou "80%". */
fun autoCompactShort(context: Context, value: String): String =
    AutoCompact.sizeKOf(value)?.let { context.getString(R.string.auto_compact_size_short, it) }
        ?: AutoCompact.percentOf(value)?.let { "$it%" }
        ?: autoCompactText(context, value)
