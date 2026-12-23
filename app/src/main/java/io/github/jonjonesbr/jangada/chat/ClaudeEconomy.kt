package io.github.jonjonesbr.jangada.chat

import android.content.Context
import io.github.jonjonesbr.jangada.R

/**
 * Economia do Claude Code, desligada por padrão: compacta a conversa ao chegar a 200 mil tokens e
 * roda num modelo mais barato só os subagentes que não têm modelo próprio. O modelo da conversa fica
 * como a pessoa escolheu. Vai por variável de ambiente: nenhum ajuste do Claude é alterado.
 *
 * Valores: "off", "on" e, nos trabalhos, "global" (segue o ajuste geral).
 */
object ClaudeEconomy {
    const val OFF = "off"
    const val ON = "on"
    /** Só nos trabalhos: segue o ajuste geral. */
    const val GLOBAL = "global"

    /** Valores do ajuste geral. */
    val GENERAL = listOf(OFF, ON)

    /** Valores de um trabalho: os do geral mais "global". */
    private val JOB = listOf(GLOBAL, ON, OFF)

    /** Tamanho em que a conversa é compactada com a economia ligada. */
    const val COMPACT = "200k"

    /** Modelo dos subagentes sem modelo próprio (apelido: segue a versão atual). */
    const val SUBAGENT_MODEL = "sonnet"

    fun normalizeGeneral(value: String?): String = if (value != null && value in GENERAL) value else OFF

    fun normalizeJob(value: String?): String = if (value != null && value in JOB) value else GLOBAL

    /** Se a economia vale para um trabalho: o valor dele, ou o geral. */
    fun effective(global: String, perJob: String?): Boolean =
        (normalizeJob(perJob).takeIf { it != GLOBAL } ?: normalizeGeneral(global)) == ON

    /**
     * Prefixo do script do Claude: a compactação que vale e, com a economia [on], o modelo dos
     * subagentes. Quem escolheu um tamanho ou desligou a compactação mantém a escolha. Se a conversa
     * já roda no modelo mais barato ([model] haiku), os subagentes ficam nele.
     */
    fun envPrefix(on: Boolean, autoCompact: String, model: String): String {
        val compact = if (on && AutoCompact.forClaude(autoCompact) == AutoCompact.DEFAULT) COMPACT else autoCompact
        val subagents = if (on && model != "haiku") "export $SUBAGENT_VARIABLE=$SUBAGENT_MODEL; " else ""
        return AutoCompact.claudeEnvPrefix(compact) + subagents
    }

    /** Fim do script no terminal: as variáveis do [envPrefix] não valem para o que rodar depois na aba. */
    fun envSuffix(on: Boolean, autoCompact: String, model: String): String {
        val prefix = envPrefix(on, autoCompact, model)
        val names = listOf("DISABLE_AUTO_COMPACT", "CLAUDE_CODE_AUTO_COMPACT_WINDOW", SUBAGENT_VARIABLE)
        return names.filter { "export $it=" in prefix }.takeIf { it.isNotEmpty() }
            ?.joinToString(" ", prefix = "; unset ").orEmpty()
    }

    private const val SUBAGENT_VARIABLE = "CLAUDE_CODE_SUBAGENT_MODEL"
}

/** Texto de um valor do ajuste para mostrar; "global" é tratado pelo chamador. */
fun claudeEconomyText(context: Context, value: String): String =
    context.getString(if (value == ClaudeEconomy.ON) R.string.claude_economy_on else R.string.claude_economy_off)
