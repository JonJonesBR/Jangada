package io.github.jonjonesbr.jangada.chat

import android.content.Context
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.agents.AgentRecipe

/**
 * Economia do Claude Code, desligada por padrão: compacta a conversa ao chegar a 200 mil tokens, roda num
 * modelo mais barato só os subagentes que não têm modelo próprio, não carrega os conectores nem as skills da
 * conta do claude.ai e, sem modelo escolhido, usa o "Opus para planejar, Sonnet para fazer". Vai por variável
 * de ambiente e argumento: nenhum ajuste do Claude é alterado.
 *
 * Também monta aqui a compactação "automática" ([AutoCompact.AUTO]), que vale mesmo com a economia desligada.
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
     * Prefixo do script do Claude: a compactação que vale e, com a economia [on], o modelo dos subagentes, os
     * conectores desligados e o modelo da conversa (ver [args]). Quem escolheu um tamanho (no app ou no
     * Claude Code) ou desligou a compactação mantém a escolha. Se a conversa já roda no modelo mais barato ([model] haiku), os
     * subagentes ficam nele. [cwd] é a pasta do trabalho, onde pode haver ajustes do projeto.
     */
    fun envPrefix(on: Boolean, autoCompact: String, model: String, cwd: String): String {
        // Onde o Claude Code guarda ajustes: o que a pessoa configurou lá vence o padrão do app.
        val files = "\"\$HOME/.claude/settings.json\" " +
            AgentRecipe.q("$cwd/.claude/settings.json") + " " + AgentRecipe.q("$cwd/.claude/settings.local.json")
        val chosen = AutoCompact.forClaude(autoCompact)
        val unset = chosen == AutoCompact.DEFAULT || chosen == AutoCompact.AUTO
        // Sem escolha no app, os 200 mil da economia ou da "automática" não passam por cima de um tamanho do Claude.
        val compact = if (unset && (on || chosen == AutoCompact.AUTO)) {
            "grep -qsE 'autoCompactWindow|$WINDOW_VARIABLE' $files || export $WINDOW_VARIABLE=\${$WINDOW_VARIABLE:-200000}; "
        } else {
            AutoCompact.claudeEnvPrefix(autoCompact)
        }
        if (!on) return compact
        val subagents = if (!ClaudeModels.isHaiku(model)) "export $SUBAGENT_VARIABLE=$SUBAGENT_MODEL; " else ""
        // Só sem escolha nenhuma: nem no app, nem nos ajustes do Claude, nem na variável dele.
        val plan = if (model.isEmpty()) {
            "$MODEL_VARIABLE=; grep -qsE '\"(model|ANTHROPIC_MODEL)\"[[:space:]]*:' $files || [ -n \"\$ANTHROPIC_MODEL\" ] || " +
                "$MODEL_VARIABLE=${ClaudeModels.PLAN}; "
        } else {
            ""
        }
        return compact + subagents + "export $CONNECTORS_VARIABLE=false; " + plan
    }

    /**
     * Argumentos do Claude que acompanham o [envPrefix]. O Claude só lê um "--settings", então o do Code Mode
     * do chat ([codeMode]) vai junto no mesmo.
     */
    fun args(on: Boolean, model: String, codeMode: Boolean = false): String {
        if (!on) return CodeMode.chatArg(codeMode)
        val env = if (codeMode) "\"env\":{\"${CodeMode.ENV_NAME}\":\"1\"}," else ""
        val plan = if (model.isEmpty()) " \${$MODEL_VARIABLE:+--model \"\$$MODEL_VARIABLE\"}" else ""
        return " --settings '{$env\"syncClaudeAiSkills\":false}'$plan"
    }

    /** Fim do script no terminal: as variáveis do [envPrefix] não valem para o que rodar depois na aba. */
    fun envSuffix(on: Boolean, autoCompact: String, model: String, cwd: String): String {
        val prefix = envPrefix(on, autoCompact, model, cwd)
        val names = listOf("DISABLE_AUTO_COMPACT", WINDOW_VARIABLE, SUBAGENT_VARIABLE, CONNECTORS_VARIABLE)
        return names.filter { "export $it=" in prefix }.takeIf { it.isNotEmpty() }
            ?.joinToString(" ", prefix = "; unset ").orEmpty()
    }

    private const val SUBAGENT_VARIABLE = "CLAUDE_CODE_SUBAGENT_MODEL"
    private const val WINDOW_VARIABLE = "CLAUDE_CODE_AUTO_COMPACT_WINDOW"
    private const val CONNECTORS_VARIABLE = "ENABLE_CLAUDEAI_MCP_SERVERS"
    private const val MODEL_VARIABLE = "JANGADA_MODEL"
}

/** Texto de um valor do ajuste para mostrar; "global" é tratado pelo chamador. */
fun claudeEconomyText(context: Context, value: String): String =
    context.getString(if (value == ClaudeEconomy.ON) R.string.claude_economy_on else R.string.claude_economy_off)
