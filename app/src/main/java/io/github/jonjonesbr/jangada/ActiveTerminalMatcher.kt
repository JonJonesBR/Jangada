package io.github.jonjonesbr.jangada

/** Critério comum para reusar e indicar um terminal de agente aberto na pasta. */
internal object ActiveTerminalMatcher {
    fun matches(
        agentId: String,
        folder: String,
        sessionAgent: String?,
        sessionFolder: String,
        isRunning: Boolean,
    ): Boolean = isRunning && sessionAgent == agentId && sessionFolder == folder
}
