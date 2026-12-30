package io.github.jonjonesbr.jangada.chat

import android.content.Context
import io.github.jonjonesbr.jangada.R

/**
 * Preset de economia do OpenCode: o app inicia o agente com `OPENCODE_CONFIG` apontando para um
 * arquivo próprio (ver OpenCodePreset). O OpenCode mescla esse arquivo por cima da configuração
 * global, então o preset vale só nos chats abertos com ele ligado; o `opencode.json` do usuário
 * nunca é alterado.
 *
 * Modos:
 * - [OFF]: desligado.
 * - [ON]: usa o modelo barato do plano Go quando conectado e com cota (com compactação antecipada
 *   em 70% de buffer) ou o modelo grátis padrão sem retenção ([FREE_MODEL]) quando não há conta Go,
 *   quando a cota do Go acabou ou quando o chat já está em modelo grátis (com compactação em 25%
 *   de buffer). Também direciona os agentes auxiliares (`title`, `summary`, `compaction`, `explore`).
 * - [FREE]: opt-in para o catálogo grátis completo do OpenCode (modelos podem reter dados para
 *   treino conforme o provedor). Especializa `build`, `plan` e agentes auxiliares com listas de
 *   preferência filtradas pelo catálogo vivo do ACP.
 *
 * Nos trabalhos, [GLOBAL] segue o ajuste geral.
 */
object OpenCodeEconomy {
    const val OFF = "off"
    const val ON = "on"
    /** Ligada com o catálogo grátis completo (opt-in explícito, com especialização por papel). */
    const val FREE = "free"
    /** Só nos trabalhos: segue o ajuste geral. */
    const val GLOBAL = "global"

    /** Valores do ajuste geral. */
    val GENERAL = listOf(OFF, ON, FREE)

    /** Valores de um trabalho: os do geral mais "global". */
    val JOB = listOf(GLOBAL, ON, FREE, OFF)

    /** Provedor dos modelos do plano OpenCode Go. */
    const val GO_PREFIX = "opencode-go/"

    /** Modelo do preset: o barato do plano OpenCode Go. */
    const val MODEL = "${GO_PREFIX}deepseek-v4.1-flash"

    /** Modelo grátis padrão (sem retenção para treino): usado no modo [ON] sem Go ou quando a cota do Go acaba. */
    const val FREE_MODEL = "opencode/deepseek-v4.1-flash-free"

    /** Modelos preferidos no modo [FREE] (catálogo grátis completo), validados contra o catálogo vivo quando conhecido. */
    const val FREE_BUILD_MODEL = "opencode/flint-v1.1-free"
    const val FREE_PLAN_MODEL = "opencode/big-pickle"
    const val FREE_LIGHT_MODEL = "opencode/mimo-v2.6-flash-free"

    /** Preferências no modo grátis padrão (conservador em privacidade/retenção). */
    val FREE_SAFE_PREFERENCES = listOf(FREE_MODEL)

    /** Preferências para execução/edição no modo [FREE], em ordem de preferência. */
    val FREE_BUILD_PREFERENCES = listOf(
        FREE_BUILD_MODEL,
        FREE_MODEL,
        "opencode/nemotron-3.5-lightning-free",
        "opencode/iceman-free",
    )

    /** Preferências para planejamento/revisão no modo [FREE], em ordem de preferência. */
    val FREE_PLAN_PREFERENCES = listOf(
        FREE_PLAN_MODEL,
        FREE_MODEL,
        "opencode/hy4-flash-free",
    )

    /** Preferências para agentes auxiliares leves (`title`, `summary`, `compaction`, `explore`) no modo [FREE]. */
    val FREE_LIGHT_PREFERENCES = listOf(
        FREE_LIGHT_MODEL,
        FREE_MODEL,
    )

    /** Agentes auxiliares do OpenCode que também passam a usar o modelo barato/leve. */
    private val AGENT_NAMES = listOf("title", "summary", "compaction", "explore")

    /** Verdadeiro se [modelId] é um modelo do plano OpenCode Go. */
    fun isGoModel(modelId: String?): Boolean = modelId?.startsWith(GO_PREFIX) == true

    /** Verdadeiro se [modelId] é um modelo gratuito do OpenCode Zen (`opencode`). */
    fun isFreeModel(modelId: String?): Boolean {
        if (modelId == null || !modelId.startsWith("opencode/")) return false
        if (modelId.any { it.isISOControl() || it == '"' || it == '\\' }) return false
        val id = modelId.removePrefix("opencode/")
        return id.endsWith("-free") || id == "big-pickle"
    }

    /** Verdadeiro se alguma janela de cota do OpenCode Go atingiu 100%. */
    fun isGoExhausted(limits: PlanLimits?): Boolean =
        limits?.windows?.any { it.usedPercent >= 100 } == true

    /**
     * Verdadeiro se há conta OpenCode Go disponível para uso no preset.
     * Usa o estado observado no aparelho ([goConnected], atualizado pelo ACP e pela tela de contas);
     * antes da primeira leitura, infere dos limites do Go já salvos ou de um modelo Go lembrado.
     */
    fun isGoAvailable(goConnected: Boolean?, limits: PlanLimits?, savedModel: String?): Boolean =
        goConnected ?: (limits?.windows?.isNotEmpty() == true || isGoModel(savedModel))

    /**
     * Escolhe o primeiro modelo de [preferences] presente em [availableFreeModels].
     * Sem lista conhecida (primeiro arranque), usa o primeiro da lista; se o catálogo mudou e nenhum
     * preferido existe mais, cai para [FREE_MODEL] ou o primeiro grátis em ordem determinística.
     */
    fun pickFrom(preferences: List<String>, availableFreeModels: Collection<String> = emptyList()): String {
        val live = availableFreeModels.filter(::isFreeModel)
        if (live.isEmpty()) return preferences.first()
        for (preferred in preferences) {
            if (preferred in live) return preferred
        }
        return if (FREE_MODEL in live) FREE_MODEL else live.sorted().first()
    }

    /**
     * Modelo grátis escolhido entre as opções vivas do ACP ([choices] = id para nome).
     * Em [fullFreeCatalog], prioriza [FREE_BUILD_PREFERENCES]; senão, [FREE_SAFE_PREFERENCES].
     * Devolve null se o catálogo não oferecer nenhum modelo gratuito do OpenCode.
     */
    fun pickModel(choices: List<Pair<String, String>>, fullFreeCatalog: Boolean = false): String? {
        val liveFree = choices.map { it.first }.filter(::isFreeModel)
        if (liveFree.isEmpty()) return null
        val preferences = if (fullFreeCatalog) FREE_BUILD_PREFERENCES else FREE_SAFE_PREFERENCES
        return pickFrom(preferences, liveFree)
    }

    /**
     * Modelo padrão do preset:
     * - no modo [FREE], usa a lista de execução do catálogo grátis completo;
     * - no modo [ON], cai para o grátis padrão quando não há Go, o Go acabou ou o chat já está em modelo grátis;
     * - nos demais casos com Go disponível, usa o modelo barato do Go ([MODEL]).
     */
    fun modelFor(
        goExhausted: Boolean,
        savedModel: String?,
        goAvailable: Boolean = true,
        mode: String = ON,
        availableFreeModels: Collection<String> = emptyList(),
    ): String = when {
        mode == FREE -> pickFrom(FREE_BUILD_PREFERENCES, availableFreeModels)
        !goAvailable || goExhausted || isFreeModel(savedModel) -> pickFrom(FREE_SAFE_PREFERENCES, availableFreeModels)
        else -> MODEL
    }

    /** Modelo dos agentes auxiliares (`title`, `summary`, `compaction`, `explore`). */
    fun helperModelFor(
        goExhausted: Boolean,
        savedModel: String?,
        goAvailable: Boolean = true,
        mode: String = ON,
        availableFreeModels: Collection<String> = emptyList(),
    ): String = if (mode == FREE) {
        pickFrom(FREE_LIGHT_PREFERENCES, availableFreeModels)
    } else {
        modelFor(goExhausted, savedModel, goAvailable, mode, availableFreeModels)
    }

    /** Modelo do agente `plan` no preset: só definido no modo opt-in [FREE]. */
    fun planModelFor(mode: String, availableFreeModels: Collection<String> = emptyList()): String? =
        if (mode == FREE) pickFrom(FREE_PLAN_PREFERENCES, availableFreeModels) else null

    /** Modelo do agente `build` no preset: só definido no modo opt-in [FREE]. */
    fun buildModelFor(mode: String, availableFreeModels: Collection<String> = emptyList()): String? =
        if (mode == FREE) pickFrom(FREE_BUILD_PREFERENCES, availableFreeModels) else null

    /**
     * Modelo com que a conversa deve seguir: o salvo ou, sem nenhum, o do preset. Com o Go bloqueado
     * (modo [FREE], sem conta Go ou Go esgotado) ou com um modelo grátis que saiu do catálogo, vale o
     * modelo do preset.
     */
    fun chatModel(
        goExhausted: Boolean,
        savedModel: String?,
        goAvailable: Boolean = true,
        mode: String = ON,
        availableFreeModels: Collection<String> = emptyList(),
    ): String {
        val preset = modelFor(goExhausted, savedModel, goAvailable, mode, availableFreeModels)
        val goBlocked = isGoModel(savedModel) && (mode == FREE || !goAvailable || goExhausted)
        val liveFree = availableFreeModels.filter(::isFreeModel)
        val freeRotated = isFreeModel(savedModel) && liveFree.isNotEmpty() && savedModel !in liveFree
        return if (savedModel == null || goBlocked || freeRotated) preset else savedModel
    }

    /**
     * Modelo para `jangada-call` no OpenCode:
     * - no modo [FREE], especializa por papel (`revisor`/`planejador` usam raciocínio; `implementador`/
     *   `orquestrador` usam execução) sobre o catálogo vivo;
     * - fora do modo [FREE], mantém o modelo grátis salvo (se ainda existir) ou cai para o grátis padrão
     *   quando não há conta Go ou a cota do Go acabou; null mantém o modelo Go do papel.
     */
    fun callModel(
        goExhausted: Boolean,
        savedModel: String?,
        goAvailable: Boolean = true,
        mode: String = ON,
        roleId: String? = null,
        availableFreeModels: Collection<String> = emptyList(),
    ): String? {
        if (mode == FREE) {
            val prefs = when (roleId) {
                AgentRoles.AUXILIAR -> FREE_LIGHT_PREFERENCES
                AgentRoles.REVISOR, AgentRoles.PLANEJADOR -> FREE_PLAN_PREFERENCES
                else -> FREE_BUILD_PREFERENCES
            }
            return pickFrom(prefs, availableFreeModels)
        }
        val liveFree = availableFreeModels.filter(::isFreeModel)
        return when {
            isFreeModel(savedModel) ->
                if (liveFree.isEmpty() || savedModel in liveFree) savedModel
                else pickFrom(FREE_SAFE_PREFERENCES, liveFree)
            !goAvailable || goExhausted -> pickFrom(FREE_SAFE_PREFERENCES, liveFree)
            else -> null
        }
    }

    /** Valor do ajuste geral lido das preferências; desconhecido vira [OFF]. */
    fun normalizeGeneral(value: String?): String = if (value != null && value in GENERAL) value else OFF

    /** Valor de um trabalho lido das preferências; desconhecido vira [GLOBAL]. */
    fun normalizeJob(value: String?): String = if (value != null && value in JOB) value else GLOBAL

    /** Modo efetivo de um trabalho ([OFF], [ON] ou [FREE]): o dele, se tem um próprio; senão, o geral. */
    fun valueFor(global: String, perJob: String?): String =
        normalizeJob(perJob).takeIf { it != GLOBAL } ?: normalizeGeneral(global)

    /** Se o preset vale para um trabalho ([ON] ou [FREE]). */
    fun effective(global: String, perJob: String?): Boolean = valueFor(global, perJob) != OFF

    /** Se o trabalho usa o catálogo grátis completo ([FREE]). */
    fun usesFullFreeCatalog(global: String, perJob: String?): Boolean = valueFor(global, perJob) == FREE

    private fun jsonQuote(value: String): String = buildString(value.length + 2) {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (!ch.isISOControl()) append(ch)
            }
        }
        append('"')
    }

    /**
     * Conteúdo do arquivo do preset (só as chaves dele; nada de permissões). Texto literal, sem
     * JSONObject: o conteúdo fica sempre igual (ordem das chaves inclusive), e o arquivo só é
     * regravado quando muda.
     *
     * [chatModel] é o modelo da conversa. Quando [autoCompactSetting] é [AutoCompact.OFF], omite
     * `compaction`. Nos modelos do Go (janela de ~1M), `buffer` de 70% compacta perto de 300k tokens
     * mantendo 30k recentes. Nos modelos grátis (200K–262K), `buffer` de 25% compacta em 75% da janela
     * (~150k–196k) mantendo 12k recentes, evitando loops perto do teto. Nos demais provedores (BYOK),
     * vale o padrão do OpenCode.
     */
    fun configJson(
        model: String = MODEL,
        chatModel: String = model,
        autoCompactSetting: String = AutoCompact.DEFAULT,
        helperModel: String = model,
        planModel: String? = null,
        buildModel: String? = null,
    ): String = buildString {
        append("{\n")
        append("  \"\$schema\": \"https://opencode.ai/config.json\",\n")
        append("  \"model\": ").append(jsonQuote(model)).append(",\n")
        if (autoCompactSetting != AutoCompact.OFF) {
            when {
                isGoModel(chatModel) -> {
                    append("  \"compaction\": {\n")
                    append("    \"keep\": { \"tokens\": 30000 },\n")
                    append("    \"buffer\": \"70%\"\n")
                    append("  },\n")
                }
                isFreeModel(chatModel) -> {
                    append("  \"compaction\": {\n")
                    append("    \"keep\": { \"tokens\": 12000 },\n")
                    append("    \"buffer\": \"25%\"\n")
                    append("  },\n")
                }
            }
        }
        append("  \"agents\": {\n")
        val entries = ArrayList<Pair<String, String>>(AGENT_NAMES.size + 2)
        if (planModel != null) entries += "plan" to planModel
        if (buildModel != null) entries += "build" to buildModel
        for (name in AGENT_NAMES) entries += name to helperModel
        for ((i, entry) in entries.withIndex()) {
            append("    ").append(jsonQuote(entry.first))
                .append(": { \"model\": ").append(jsonQuote(entry.second)).append(" }")
            append(if (i < entries.lastIndex) ",\n" else "\n")
        }
        append("  }\n")
        append("}\n")
    }
}

/** Texto de um valor do preset para mostrar; "global" é tratado pelo chamador. */
fun openCodeEconomyText(context: Context, value: String): String = context.getString(
    when (value) {
        OpenCodeEconomy.ON -> R.string.opencode_economy_on
        OpenCodeEconomy.FREE -> R.string.opencode_economy_free
        else -> R.string.opencode_economy_off
    },
)
