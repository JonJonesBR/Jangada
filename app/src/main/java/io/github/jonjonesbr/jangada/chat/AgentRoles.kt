package io.github.jonjonesbr.jangada.chat

/**
 * Papéis de um agente chamado por outro (ver `jangada-call`): o que ele pode fazer e com que
 * modelo. "Ler" nunca escreve na pasta; "executar" só roda com o Aprovar tudo do chat chamador.
 */
object AgentRoles {

    /** O que o agente chamado pode fazer na pasta. */
    enum class Scope { READ, WRITE }

    /** Nível de esforço/custo esperado do papel (usado para escolher modelo leve ou forte). */
    enum class Tier(val id: String) { LIGHT(TIER_LIGHT), CRITICAL(TIER_CRITICAL) }

    /**
     * Um papel: [prompt] é a instrução fixa (em inglês, porque é lida pelos agentes) e
     * [models] e [efforts] fixam modelo e esforço por agente (id da receita).
     * Quando um valor é omitido, o próprio agente decide.
     */
    class Role(
        val id: String,
        val scope: Scope,
        val prompt: String,
        private val models: Map<String, String> = emptyMap(),
        private val efforts: Map<String, String> = emptyMap(),
    ) {
        fun model(agentId: String): String? = models[agentId]
        fun effort(agentId: String): String? = efforts[agentId]
        val tier: Tier get() = tierOf(id)
    }

    const val TIER_LIGHT = "light"
    const val TIER_CRITICAL = "critical"

    const val AUXILIAR = "auxiliar"
    const val REVISOR = "revisor"
    const val PLANEJADOR = "planejador"
    const val IMPLEMENTADOR = "implementador"
    const val ORQUESTRADOR = "orquestrador"

    /** Modelos baratos do plano Go (a economia é o motivo da chamada). */
    private const val GO_FLASH = "opencode-go/deepseek-v4.1-flash"
    private const val GO_PRO = "opencode-go/deepseek-v4-pro"

    /** Modelos do Command Code: Flash para implementação (esforço low), Pro para revisão/planejamento. */
    private const val CMD_FLASH = "deepseek/deepseek-v4.1-flash"
    private const val CMD_PRO = "deepseek/deepseek-v4-pro"

    /** Modelos do Antigravity (agy): Hydrogen para volume/implementação, Neon para revisão/planejamento. */
    const val AGY_HYDROGEN = "gemini-4-hydrogen-low"
    const val AGY_NEON = "gemini-4-neon-medium"
    const val AGY_NEON_HIGH = "gemini-4-neon-high"

    /** Apelidos que acompanham as versões atuais do Claude. */
    private const val CLAUDE_HAIKU = "haiku"
    private const val CLAUDE_SONNET = "sonnet"
    private val reviewModels = mapOf(
        "claude-code" to CLAUDE_SONNET,
        "opencode" to GO_PRO,
        "codex" to "gpt-6.2-sol",
        "antigravity" to AGY_NEON_HIGH,
        "command-code" to CMD_PRO,
    )
    private val reviewEfforts = mapOf("claude-code" to "medium", "codex" to "medium")

    val ALL = listOf(
        Role(
            AUXILIAR, Scope.READ,
            "You are a fast helper called by another agent. Perform the requested read-only search, " +
                "log inspection, triage or summary concisely, quoting file:line. Do not change any file. " +
                "Answer in the language of the request.",
            mapOf(
                "claude-code" to CLAUDE_HAIKU,
                "opencode" to GO_FLASH,
                "codex" to "gpt-6-luna",
                "antigravity" to AGY_HYDROGEN,
                "command-code" to CMD_FLASH,
            ),
            mapOf("claude-code" to "low", "codex" to "low", "command-code" to "low"),
        ),
        Role(
            REVISOR, Scope.READ,
            "You are an independent reviewer and judge called by another agent. Inspect the code or diff, " +
                "report concrete problems (correctness, security, regressions, missing tests) quoting file:line, " +
                "and finish with a clear verdict (APPROVED or NEEDS CHANGES, in the language of the request). " +
                "Do not change any file. Answer with a short list.",
            reviewModels, reviewEfforts,
        ),
        Role(
            PLANEJADOR, Scope.READ,
            "You are a planner called by another agent. Inspect the code and answer with a short " +
                "step-by-step plan: files to touch, order and risks. Do not change any file. " +
                "Answer in the language of the request.",
            reviewModels, reviewEfforts,
        ),
        Role(
            IMPLEMENTADOR, Scope.WRITE,
            "You are an implementer called by another agent. Make the requested change in the " +
                "current folder, following the existing style, and answer briefly with what changed. " +
                "Answer in the language of the request.",
            mapOf(
                "claude-code" to CLAUDE_SONNET,
                "opencode" to GO_FLASH,
                "codex" to "gpt-6.2-sol",
                "antigravity" to AGY_HYDROGEN,
                "command-code" to CMD_FLASH,
            ),
            mapOf("claude-code" to "low", "codex" to "medium", "command-code" to "low"),
        ),
        Role(
            ORQUESTRADOR, Scope.WRITE,
            "You are an orchestrator called by another agent. Split the request into steps, do the " +
                "ones you can in the current folder and answer with what was done and what is left " +
                "for the main agent. Keep the answer short, in the language of the request.",
            mapOf(
                "claude-code" to CLAUDE_SONNET,
                "opencode" to GO_PRO,
                "codex" to "gpt-6.3-astra",
                "antigravity" to AGY_NEON,
                "command-code" to CMD_PRO,
            ),
            mapOf("codex" to "medium"),
        ),
    )

    fun byId(id: String): Role? = ALL.firstOrNull { it.id == id }

    /** Classificação leve/crítico usada nos overrides de modelo e nos perfis de economia. */
    fun tierOf(roleId: String): Tier = when (roleId) {
        AUXILIAR, IMPLEMENTADOR -> Tier.LIGHT
        else -> Tier.CRITICAL
    }

    fun isLight(roleId: String): Boolean = tierOf(roleId) == Tier.LIGHT

    /** Papel efetivo: o fixo dos Ajustes vence o pedido; sem fixo válido, vale o pedido. */
    fun resolve(fixedId: String, requestedId: String): Role? =
        (if (fixedId.isEmpty()) null else byId(fixedId)) ?: byId(requestedId)

    /** Ids que o seletor mostra (ordem fixa). */
    val IDS: List<String> = ALL.map { it.id }
}
