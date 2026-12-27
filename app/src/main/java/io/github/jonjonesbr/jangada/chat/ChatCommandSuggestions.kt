package io.github.jonjonesbr.jangada.chat

/**
 * Comandos "/" atendidos pelo próprio app (além dos anunciados pelo agente).
 * O popup os mostra primeiro e evita duplicar os nomes que o agente também anuncia.
 */
enum class AppCommand(val command: String) {
    NEW("new"),
    CLEAR("clear"),
    RESET("reset"),
    RESUME("resume"),
    FORK("fork"),
    COMPACT("compact"),
}

/** Uma sugestão do popup de comandos "/": do próprio app ou anunciada pelo agente. */
sealed class CommandSuggestion {
    data class App(val command: AppCommand) : CommandSuggestion()
    data class Agent(val command: SlashCommand) : CommandSuggestion()
}

/** Destino de uma mensagem enviada pelo campo de texto quando começa com "/". */
enum class SlashSendAction {
    NEW_CONVERSATION,
    OPEN_HISTORY,
    FORK_CONVERSATION,
    SEND_NORMAL,
}

private val NEW_CONVERSATION_COMMANDS = setOf("/new", "/clear", "/reset")

/** Indica se o comando [cmd] do app deve aparecer no popup para este agente. */
fun offersApp(
    cmd: AppCommand,
    supportsHistory: Boolean,
    agentCommands: List<SlashCommand>,
    supportsFork: Boolean = false,
): Boolean = when (cmd) {
    AppCommand.NEW, AppCommand.CLEAR, AppCommand.RESET -> true
    AppCommand.RESUME -> supportsHistory
    AppCommand.FORK -> supportsFork
    AppCommand.COMPACT -> agentCommands.any { it.name.equals("compact", ignoreCase = true) }
}

/** Rótulo de exibição de um comando anunciado pelo agente. */
fun commandLabel(command: SlashCommand): String =
    if (command.description.isBlank()) "/${command.name}" else "/${command.name} — ${command.description}"

/**
 * Sugestões para [rawInput]: só quando começa com "/" e não tem espaços ou quebras de linha.
 * Comandos do app vêm primeiro; comandos do agente com o mesmo nome são omitidos, até [limit].
 */
fun suggestionsFor(
    rawInput: String,
    supportsHistory: Boolean,
    agentCommands: List<SlashCommand>,
    limit: Int = 6,
    supportsFork: Boolean = false,
): List<CommandSuggestion> {
    if (limit <= 0 || !rawInput.startsWith("/") || rawInput.any { it.isWhitespace() }) {
        return emptyList()
    }
    val query = rawInput.drop(1)
    val offeredApp = AppCommand.entries.filter { offersApp(it, supportsHistory, agentCommands, supportsFork) }
    val offeredNames = offeredApp.mapTo(HashSet()) { it.command }
    val appMatches = offeredApp
        .filter { it.command.startsWith(query, ignoreCase = true) }
        .map { CommandSuggestion.App(it) }
    val agentMatches = agentCommands
        .filter { it.name.startsWith(query, ignoreCase = true) && it.name.lowercase() !in offeredNames }
        .map { CommandSuggestion.Agent(it) }
    return (appMatches + agentMatches).take(limit)
}

/** Classifica um envio com "/": `/new`, `/clear`, `/reset`, `/resume` e `/fork` só agem no app se não há anexos. */
fun classifySlashSend(text: String, hasAttachments: Boolean, supportsFork: Boolean = false): SlashSendAction {
    if (hasAttachments) return SlashSendAction.SEND_NORMAL
    return when (text.trim().lowercase()) {
        in NEW_CONVERSATION_COMMANDS -> SlashSendAction.NEW_CONVERSATION
        "/resume" -> SlashSendAction.OPEN_HISTORY
        "/fork" -> if (supportsFork) SlashSendAction.FORK_CONVERSATION else SlashSendAction.SEND_NORMAL
        else -> SlashSendAction.SEND_NORMAL
    }
}
