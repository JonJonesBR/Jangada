package io.github.jonjonesbr.jangada.chat

import android.content.Context
import io.github.jonjonesbr.jangada.R

/**
 * Preset de economia do OpenCode: o app inicia o agente com `OPENCODE_CONFIG` apontando para um
 * arquivo próprio (ver OpenCodePreset). O OpenCode mescla esse arquivo por cima da configuração
 * global, então o modelo barato vale só nos chats abertos com o preset ligado; o
 * `opencode.json` do usuário nunca é alterado.
 *
 * Valores: "off", "on" e, nos trabalhos, "global" (segue o ajuste geral).
 */
object OpenCodeEconomy {
    const val OFF = "off"
    const val ON = "on"
    /** Só nos trabalhos: segue o ajuste geral. */
    const val GLOBAL = "global"

    /** Valores do ajuste geral. */
    val GENERAL = listOf(OFF, ON)

    /** Valores de um trabalho: os do geral mais "global". */
    val JOB = listOf(GLOBAL, ON, OFF)

    /** Provedor dos modelos do plano OpenCode Go. */
    private const val GO_PREFIX = "opencode-go/"

    /** Modelo do preset: o barato do plano OpenCode Go. */
    const val MODEL = "${GO_PREFIX}deepseek-v4.1-flash"

    /** Modelo grátis do Zen usado no preset quando a cota do Go acaba ou o chat já está em modelo grátis. */
    const val FREE_MODEL = "opencode/deepseek-v4.1-flash-free"

    /** Agentes do OpenCode que também passam a usar o modelo barato. */
    private val AGENT_NAMES = listOf("title", "summary", "compaction")

    /** Verdadeiro se [modelId] é um modelo gratuito do OpenCode Zen (`opencode`). */
    fun isFreeModel(modelId: String?): Boolean {
        if (modelId == null || !modelId.startsWith("opencode/")) return false
        val id = modelId.removePrefix("opencode/")
        return id.endsWith("-free") || id == "big-pickle"
    }

    /** Verdadeiro se alguma janela de cota do OpenCode Go atingiu 100%. */
    fun isGoExhausted(limits: PlanLimits?): Boolean =
        limits?.windows?.any { it.usedPercent >= 100 } == true

    /** Modelo do preset: cai para [FREE_MODEL] quando o Go acabou ou o usuário escolheu um modelo grátis do Zen. */
    fun modelFor(goExhausted: Boolean, savedModel: String?): String =
        if (goExhausted || isFreeModel(savedModel)) FREE_MODEL else MODEL

    /**
     * Modelo com que a conversa deve seguir: o salvo ou, sem nenhum, o do preset. Com o Go esgotado, o
     * salvo do Go não responde e a pessoa passa ao gratuito, então vale o do preset.
     */
    fun chatModel(goExhausted: Boolean, savedModel: String?): String {
        val preset = modelFor(goExhausted, savedModel)
        return if (savedModel == null || goExhausted && savedModel.startsWith(GO_PREFIX)) preset else savedModel
    }

    /** Modelo para `jangada-call` no OpenCode: usa o grátis salvo ou [FREE_MODEL] quando o Go acabou; null mantém o do papel. */
    fun callModel(goExhausted: Boolean, savedModel: String?): String? = when {
        isFreeModel(savedModel) -> savedModel
        goExhausted -> FREE_MODEL
        else -> null
    }

    /** Valor do ajuste geral lido das preferências; desconhecido vira [OFF]. */
    fun normalizeGeneral(value: String?): String = if (value != null && value in GENERAL) value else OFF

    /** Valor de um trabalho lido das preferências; desconhecido vira [GLOBAL]. */
    fun normalizeJob(value: String?): String = if (value != null && value in JOB) value else GLOBAL

    /** Se o preset vale para um trabalho: o dele, se tem um próprio; senão, o geral. */
    fun effective(global: String, perJob: String?): Boolean {
        val job = normalizeJob(perJob)
        return (if (job != GLOBAL) job else normalizeGeneral(global)) == ON
    }

    /**
     * Conteúdo do arquivo do preset (só as chaves dele; nada de permissões). Texto literal, sem
     * JSONObject: o conteúdo fica sempre igual (ordem das chaves inclusive), e o arquivo só é
     * regravado quando muda.
     *
     * [chatModel] é o modelo da conversa. Nos do Go (janela de ~1M), o `buffer` de 70% compacta perto
     * de 300k tokens, e `keep.tokens` mantém 30k recentes. Nos outros vale o padrão do OpenCode (85%
     * da janela): numa de 200k, compactar em 30% seria a cada 60k, e o resumo repetido gasta e perde
     * contexto.
     */
    fun configJson(model: String = MODEL, chatModel: String = model): String = buildString {
        append("{\n")
        append("  \"\$schema\": \"https://opencode.ai/config.json\",\n")
        append("  \"model\": \"").append(model).append("\",\n")
        if (chatModel.startsWith(GO_PREFIX)) {
            append("  \"compaction\": {\n")
            append("    \"keep\": { \"tokens\": 30000 },\n")
            append("    \"buffer\": \"70%\"\n")
            append("  },\n")
        }
        append("  \"agents\": {\n")
        for ((i, name) in AGENT_NAMES.withIndex()) {
            append("    \"").append(name).append("\": { \"model\": \"").append(model).append("\" }")
            append(if (i < AGENT_NAMES.lastIndex) ",\n" else "\n")
        }
        append("  }\n")
        append("}\n")
    }
}

/** Texto de um valor do preset para mostrar; "global" é tratado pelo chamador. */
fun openCodeEconomyText(context: Context, value: String): String = context.getString(
    if (value == OpenCodeEconomy.ON) R.string.opencode_economy_on else R.string.opencode_economy_off,
)
