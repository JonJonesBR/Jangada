package io.github.jonjonesbr.jangada.chat

import android.content.Context
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import org.json.JSONObject

/**
 * Preset de economia do Codex: configura o `codex-acp` por variável de ambiente (`CODEX_CONFIG`),
 * sem alterar `~/.codex/config.toml`.
 *
 * Com o preset ligado ([ON] ou [LIGHT]):
 * - desliga o modo Fast por padrão (`features.fast_mode = false`, ainda ligável no chat);
 * - compacta mais cedo (`model_auto_compact_token_limit`, padrão 180 mil tokens, respeitando teto
 *   menor do AutoCompact e omitido quando o AutoCompact está desligado);
 * - limita subagentes paralelos (máximo 2) e direciona subagentes para modelo barato (`gpt-6-luna`
 *   com esforço `high`) e `/review` para `gpt-6.2-sol`.
 *
 * Com [LIGHT], conversas novas também começam no modelo leve (`gpt-6.2-sol`) com esforço médio;
 * é escolha da pessoa, porque um modelo leve pode responder pior em tarefas difíceis.
 *
 * Valores: "off", "on", "light" e, nos trabalhos, "global" (segue o ajuste geral).
 */
object CodexEconomy {
    const val OFF = "off"
    const val ON = "on"
    /** Ligada, e conversas novas começam num modelo leve. */
    const val LIGHT = "light"
    /** Padrão geral: ligado para economizar cota em chats novos do Codex, sem trocar o modelo principal. */
    const val DEFAULT = ON
    /** Só nos trabalhos: segue o ajuste geral. */
    const val GLOBAL = "global"

    /** Valores do ajuste geral. */
    val GENERAL = listOf(OFF, ON, LIGHT)

    /** Valores de um trabalho: os do geral mais "global". */
    val JOB = listOf(GLOBAL, ON, LIGHT, OFF)

    /** Teto de compactação automática em tokens (bem abaixo da faixa cara de >272K). */
    const val COMPACT_TOKENS = 180_000L
    /** Máximo de subagentes simultâneos por sessão para não multiplicar o gasto de cota. */
    const val MAX_SUBAGENT_THREADS = 2
    /** Modelo padrão para subagentes do Codex (baixo custo para exploração/triagem). */
    const val SUBAGENT_MODEL = "gpt-6-luna"
    /** Esforço dos subagentes no modelo barato. */
    const val SUBAGENT_EFFORT = "high"
    /** Modelo padrão para revisões (`/review`). */
    const val REVIEW_MODEL = "gpt-6.2-sol"
    /** Raciocínio do modelo leve: médio. */
    const val EFFORT = "medium"

    /** Modelos leves do Codex, do preferido ao último recurso: o primeiro que o agente oferecer vence. */
    val MODEL_PREFERENCES = listOf(
        "gpt-6.2-sol",
        "gpt-6.1-sol",
    )

    /** Valor do ajuste geral lido das preferências; desconhecido vira [OFF]. */
    fun normalizeGeneral(value: String?): String = if (value != null && value in GENERAL) value else OFF

    /** Valor de um trabalho lido das preferências; desconhecido vira [GLOBAL]. */
    fun normalizeJob(value: String?): String = if (value != null && value in JOB) value else GLOBAL

    /** Valor que vale para um trabalho: o dele, se tem um próprio; senão, o geral. */
    private fun valueFor(global: String, perJob: String?): String =
        normalizeJob(perJob).takeIf { it != GLOBAL } ?: normalizeGeneral(global)

    /** Se o preset vale para um trabalho (com ou sem o modelo leve). */
    fun effective(global: String, perJob: String?): Boolean = valueFor(global, perJob) != OFF

    /** Se a conversa nova de um trabalho começa no modelo leve. */
    fun startsLight(global: String, perJob: String?): Boolean = valueFor(global, perJob) == LIGHT

    /** Teto de tokens da compactação automática para o preset, ou null se [AutoCompact.OFF]. */
    fun compactTokensFor(autoCompactSetting: String): Long? {
        if (autoCompactSetting == AutoCompact.OFF) return null
        val userTokens = AutoCompact.sizeKOf(autoCompactSetting)?.let { it * 1000L }
        return if (userTokens != null) minOf(COMPACT_TOKENS, userTokens) else COMPACT_TOKENS
    }

    /**
     * JSON passado ao `codex-acp` via `CODEX_CONFIG` (aplicado por sessão no `codex app-server`,
     * sem modificar `~/.codex/config.toml`).
     */
    fun configJson(autoCompactSetting: String = AutoCompact.DEFAULT): String {
        val agents = JSONObject()
            .put("max_concurrent_threads_per_session", MAX_SUBAGENT_THREADS)
            .put("default_subagent_model", SUBAGENT_MODEL)
            .put("default_subagent_reasoning_effort", SUBAGENT_EFFORT)
        val features = JSONObject()
            .put("fast_mode", false)
        val root = JSONObject()
            .put("agents", agents)
            .put("review_model", REVIEW_MODEL)
            .put("features", features)
        compactTokensFor(autoCompactSetting)?.let { root.put("model_auto_compact_token_limit", it) }
        return root.toString()
    }

    /** Export para o comando que sobe o `codex-acp` no chat (mesma linha, antes do `cd`). */
    fun envPrefix(autoCompactSetting: String = AutoCompact.DEFAULT): String =
        "export CODEX_CONFIG=${AgentRecipe.q(configJson(autoCompactSetting))}; "

    /** Prefixo de ambiente da sessão do Codex: só exporta `CODEX_CONFIG` com o preset ligado. */
    fun sessionEnv(economyOn: Boolean, autoCompactSetting: String = AutoCompact.DEFAULT): String =
        if (economyOn) envPrefix(autoCompactSetting) else ""

    /**
     * Modelo do preset entre as opções do ajuste "model" do ACP ([choices] = id para nome).
     * Primeiro o id exato de uma preferência; depois o id que começa pelo prefixo dela. Sem nada, null.
     */
    fun pickModel(choices: List<Pair<String, String>>): String? {
        for (preference in MODEL_PREFERENCES) {
            choices.firstOrNull { it.first.equals(preference, ignoreCase = true) }?.let { return it.first }
        }
        for (preference in MODEL_PREFERENCES) {
            choices.firstOrNull { (id, _) -> id.startsWith(preference, ignoreCase = true) }?.let { return it.first }
        }
        return null
    }

    /** Valor do raciocínio médio entre as opções do ACP (id ou nome "medium"); fallback para "low". */
    fun pickEffort(choices: List<Pair<String, String>>): String? =
        choices.firstOrNull { (id, name) ->
            id.equals(EFFORT, ignoreCase = true) || name.equals(EFFORT, ignoreCase = true)
        }?.first ?: choices.firstOrNull { (id, name) ->
            id.equals("low", ignoreCase = true) || name.equals("low", ignoreCase = true)
        }?.first
}

/** Texto de um valor do preset para mostrar; "global" é tratado pelo chamador. */
fun codexEconomyText(context: Context, value: String): String = context.getString(
    when (value) {
        CodexEconomy.ON -> R.string.codex_economy_on
        CodexEconomy.LIGHT -> R.string.codex_economy_light
        else -> R.string.codex_economy_off
    },
)
