package io.github.jonjonesbr.jangada.chat

import android.content.Context
import io.github.jonjonesbr.jangada.R

/**
 * Economia do Command Code: aplicada sem alterar `~/.commandcode/settings.json` em silêncio.
 *
 * Modos:
 * - [OFF]: desligada.
 * - [ON] (padrão): compacta mais cedo no ACP (256 mil tokens, respeitando teto menor do
 *   AutoCompact e omitido quando o AutoCompact está desligado) para manter qualidade e evitar
 *   leitura cara de cache em modelos de 1M. Em chamadas `jangada-call`, cai para um modelo
 *   `:free` quando os créditos acabam.
 * - [LIGHT]: além da compactação em 256 mil tokens, conversas novas começam num modelo rápido e
 *   barato do catálogo vivo (`deepseek/deepseek-v4.1-flash`, `z-ai/glm-5.3-flash` ou
 *   `MiniMaxAI/MiniMax-M3`) com esforço leve.
 * - [FREE]: opt-in para modelos `:free` do catálogo vivo (até 1.000 requisições/dia, sem gastar
 *   créditos). Conversas novas começam num modelo `:free`, modelos pagos lembrados são ignorados
 *   em conversas novas e avisos falsos de créditos baixos ficam silenciados no chat.
 *
 * Nos trabalhos, [GLOBAL] segue o ajuste geral.
 */
object CommandCodeEconomy {
    const val OFF = "off"
    const val ON = "on"
    /** Ligada, e conversas novas começam num modelo rápido e barato. */
    const val LIGHT = "light"
    /** Ligada, usando modelos `:free` (opt-in explícito). */
    const val FREE = "free"
    /** Padrão geral: compactação em 256 mil tokens sem trocar o modelo principal. */
    const val DEFAULT = ON
    /** Só nos trabalhos: segue o ajuste geral. */
    const val GLOBAL = "global"

    /** Valores do ajuste geral. */
    val GENERAL = listOf(OFF, ON, LIGHT, FREE)

    /** Valores de um trabalho: os do geral mais "global". */
    val JOB = listOf(GLOBAL, ON, LIGHT, FREE, OFF)

    /** Teto de compactação automática em tokens (evita degradar qualidade/cache em janelas de 1M). */
    const val COMPACT_TOKENS = 256_000L

    /** Teto recomendado de turnos por subagente no preset opcional de `~/.commandcode/settings.json`. */
    const val SUBAGENT_MAX_TURNS = 25

    /** Modelo auxiliar padrão quando há créditos ou plano pago. */
    const val DEFAULT_HELPER_MODEL = "deepseek/deepseek-v4.1-flash"

    /** Modelos rápidos/baratos preferidos no modo [LIGHT], na ordem de preferência. */
    val LIGHT_MODELS = listOf(
        "deepseek/deepseek-v4.1-flash",
        "z-ai/glm-5.3-flash",
        "MiniMaxAI/MiniMax-M3",
    )

    /** Modelos `:free` preferidos para execução/chat no modo [FREE]. */
    val FREE_EXEC_MODELS = listOf(
        "recursive/flint-v1.1:free",
        "reflection/beam-contributor:free",
        "stealth/crux-alpha:free",
        "stealth/glyph-cluster:free",
    )

    /** Modelos `:free` preferidos para planejamento/revisão (`jangada-call`). */
    val FREE_PLAN_MODELS = listOf(
        "stealth/crux-alpha:free",
        "stealth/glyph-cluster:free",
        "reflection/beam-contributor:free",
        "recursive/flint-v1.1:free",
    )

    /** Esforços aceitos no modo [LIGHT] (validados contra as opções oferecidas pelo modelo). */
    val LIGHT_EFFORTS = listOf("low", "medium")

    /** Valor do ajuste geral lido das preferências; desconhecido vira [OFF]. */
    fun normalizeGeneral(value: String?): String = if (value != null && value in GENERAL) value else OFF

    /** Valor de um trabalho lido das preferências; desconhecido vira [GLOBAL]. */
    fun normalizeJob(value: String?): String = if (value != null && value in JOB) value else GLOBAL

    /** Valor que vale para um trabalho: o dele, se tem um próprio; senão, o geral. */
    fun valueFor(global: String, perJob: String?): String =
        normalizeJob(perJob).takeIf { it != GLOBAL } ?: normalizeGeneral(global)

    /** Se a economia vale para um trabalho (qualquer modo diferente de [OFF]). */
    fun effective(global: String, perJob: String?): Boolean = valueFor(global, perJob) != OFF

    /** Se a conversa nova de um trabalho começa no modelo leve pago ([LIGHT]). */
    fun startsLight(global: String, perJob: String?): Boolean = valueFor(global, perJob) == LIGHT

    /** Se o trabalho usa modelos `:free` ([FREE]). */
    fun usesFreeModels(global: String, perJob: String?): Boolean = valueFor(global, perJob) == FREE

    /** Verdadeiro se [modelId] é um modelo gratuito (`:free`) válido do Command Code. */
    fun isFreeModel(modelId: String?): Boolean {
        if (modelId.isNullOrBlank()) return false
        if (modelId.any { it.isISOControl() || it == '"' || it == '\\' }) return false
        return modelId.endsWith(":free", ignoreCase = true)
    }

    /** Teto de tokens da compactação automática para a economia, ou null se [AutoCompact.OFF]. */
    fun compactTokensFor(autoCompactSetting: String): Long? {
        if (autoCompactSetting == AutoCompact.OFF) return null
        val userTokens = AutoCompact.sizeKOf(autoCompactSetting)?.let { it * 1000L }
        return if (userTokens != null) minOf(COMPACT_TOKENS, userTokens) else COMPACT_TOKENS
    }

    /**
     * Escolhe o primeiro modelo de [preferences] presente em [availableFreeModels].
     * Sem lista conhecida, usa o primeiro da lista; se o catálogo rodou e nenhum preferido
     * existe mais, cai para o primeiro `:free` em ordem determinística.
     */
    fun pickFrom(preferences: List<String>, availableFreeModels: Collection<String> = emptyList()): String {
        val live = availableFreeModels.filter(::isFreeModel)
        if (live.isEmpty()) return preferences.first()
        for (preferred in preferences) {
            live.firstOrNull { it.equals(preferred, ignoreCase = true) }?.let { return it }
        }
        return live.sorted().first()
    }

    /**
     * Modelo do preset entre as opções vivas do ajuste "model" do ACP ([choices] = id para nome).
     * Em [LIGHT], escolhe o primeiro de [LIGHT_MODELS] disponível; em [FREE], escolhe um `:free`
     * do catálogo vivo. Nos demais modos (ou sem candidato vivo), devolve null.
     */
    fun pickModel(choices: List<Pair<String, String>>, mode: String): String? = when (mode) {
        LIGHT -> {
            LIGHT_MODELS.firstNotNullOfOrNull { pref ->
                choices.firstOrNull { it.first.equals(pref, ignoreCase = true) }?.first
            } ?: LIGHT_MODELS.firstNotNullOfOrNull { pref ->
                choices.firstOrNull { it.first.startsWith(pref, ignoreCase = true) }?.first
            }
        }
        FREE -> {
            val liveFree = choices.map { it.first }.filter(::isFreeModel)
            if (liveFree.isEmpty()) null else pickFrom(FREE_EXEC_MODELS, liveFree)
        }
        else -> null
    }

    /**
     * Esforço leve entre as opções vivas do ACP para o modo [LIGHT] (`low` preferido; `medium`
     * como alternativa). Nos outros modos, devolve null.
     */
    fun pickEffort(choices: List<Pair<String, String>>, mode: String): String? {
        if (mode != LIGHT) return null
        for (preferred in LIGHT_EFFORTS) {
            choices.firstOrNull { (id, name) ->
                id.equals(preferred, ignoreCase = true) || name.equals(preferred, ignoreCase = true)
            }?.let { return it.first }
        }
        return null
    }

    /** Verdadeiro se os créditos/janelas registrados para o Command Code atingiram 100%. */
    fun isCreditsExhausted(limits: PlanLimits?): Boolean =
        limits?.windows?.any { it.usedPercent >= 100 } == true

    /**
     * Suprime o aviso de créditos baixos (`LimitWindow.Kind.OTHER`) no chat quando a conversa está
     * usando modelo `:free` ou o trabalho está no modo [FREE], evitando alerta falso de créditos.
     */
    fun shouldDropCreditsWarning(currentModel: String?, mode: String): Boolean =
        mode == FREE || isFreeModel(currentModel)

    /**
     * Modelo para uma chamada `jangada-call` ao Command Code; null deixa valer o modelo padrão
     * do papel em [AgentRoles].
     * - No modo [FREE] ou com economia ligada e créditos esgotados: usa um modelo `:free`
     *   (lista de planejamento para revisor/planejador, execução para os demais).
     * - No modo [LIGHT]: usa [DEFAULT_HELPER_MODEL] (barato e rápido).
     * - Em [OFF] ou [ON] com créditos disponíveis: devolve null.
     */
    fun callModel(
        mode: String,
        roleId: String,
        creditsExhausted: Boolean,
        availableFreeModels: Collection<String> = emptyList(),
    ): String? = when {
        mode == FREE || (mode != OFF && creditsExhausted) -> {
            val prefs = if (roleId == AgentRoles.REVISOR || roleId == AgentRoles.PLANEJADOR) {
                FREE_PLAN_MODELS
            } else {
                FREE_EXEC_MODELS
            }
            pickFrom(prefs, availableFreeModels)
        }
        mode == LIGHT -> DEFAULT_HELPER_MODEL
        else -> null
    }

    /** Modelo auxiliar sugerido para o preset opcional de `~/.commandcode/settings.json`. */
    fun helperModel(mode: String, availableFreeModels: Collection<String> = emptyList()): String =
        if (mode == FREE) pickFrom(FREE_EXEC_MODELS, availableFreeModels) else DEFAULT_HELPER_MODEL
}

/** Texto de um valor da economia do Command Code para mostrar; "global" é tratado pelo chamador. */
fun commandCodeEconomyText(context: Context, value: String): String = context.getString(
    when (value) {
        CommandCodeEconomy.ON -> R.string.command_code_economy_on
        CommandCodeEconomy.LIGHT -> R.string.command_code_economy_light
        CommandCodeEconomy.FREE -> R.string.command_code_economy_free
        else -> R.string.command_code_economy_off
    },
)
