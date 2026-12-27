package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatCommandSuggestionsTest {

    @Test
    fun offersAppSegueRegrasDeHistoricoECompactacao() {
        val semCompact = listOf(SlashCommand("review", "Revisar"))
        val comCompact = listOf(SlashCommand("COMPACT", "Compactar"))

        assertTrue(offersApp(AppCommand.NEW, supportsHistory = false, agentCommands = emptyList()))
        assertTrue(offersApp(AppCommand.CLEAR, supportsHistory = false, agentCommands = emptyList()))
        assertTrue(offersApp(AppCommand.RESET, supportsHistory = false, agentCommands = emptyList()))

        assertFalse(offersApp(AppCommand.RESUME, supportsHistory = false, agentCommands = emptyList()))
        assertTrue(offersApp(AppCommand.RESUME, supportsHistory = true, agentCommands = emptyList()))

        assertFalse(offersApp(AppCommand.COMPACT, supportsHistory = true, agentCommands = semCompact))
        assertTrue(offersApp(AppCommand.COMPACT, supportsHistory = false, agentCommands = comCompact))

        assertFalse(offersApp(AppCommand.FORK, supportsHistory = true, agentCommands = emptyList(), supportsFork = false))
        assertTrue(offersApp(AppCommand.FORK, supportsHistory = false, agentCommands = emptyList(), supportsFork = true))
    }

    @Test
    fun suggestionsForExigeBarraSemEspacoNemQuebra() {
        val agent = listOf(SlashCommand("review", "Revisar"))

        assertEquals(emptyList<CommandSuggestion>(), suggestionsFor("", supportsHistory = true, agent))
        assertEquals(emptyList<CommandSuggestion>(), suggestionsFor("new", supportsHistory = true, agent))
        assertEquals(emptyList<CommandSuggestion>(), suggestionsFor("/new ", supportsHistory = true, agent))
        assertEquals(emptyList<CommandSuggestion>(), suggestionsFor("/re view", supportsHistory = true, agent))
        assertEquals(emptyList<CommandSuggestion>(), suggestionsFor("/re\nview", supportsHistory = true, agent))
        assertEquals(emptyList<CommandSuggestion>(), suggestionsFor("/re\tview", supportsHistory = true, agent))
        assertEquals(emptyList<CommandSuggestion>(), suggestionsFor("/", supportsHistory = true, agent, limit = 0))
    }

    @Test
    fun suggestionsForColocaAppPrimeiroEvitaDuplicarERespeitaLimite() {
        val agent = listOf(
            SlashCommand("New", "Duplicado do app"),
            SlashCommand("clear", "Duplicado"),
            SlashCommand("reset", "Duplicado"),
            SlashCommand("Resume", "Duplicado"),
            SlashCommand("compact", "Compactar conversa"),
            SlashCommand("review", "Revisar"),
            SlashCommand("research", "Pesquisar"),
            SlashCommand("plan", "Planejar"),
        )

        val all = suggestionsFor("/", supportsHistory = true, agentCommands = agent)
        assertEquals(6, all.size)
        assertEquals(
            listOf(
                CommandSuggestion.App(AppCommand.NEW),
                CommandSuggestion.App(AppCommand.CLEAR),
                CommandSuggestion.App(AppCommand.RESET),
                CommandSuggestion.App(AppCommand.RESUME),
                CommandSuggestion.App(AppCommand.COMPACT),
                CommandSuggestion.Agent(SlashCommand("review", "Revisar")),
            ),
            all,
        )

        val re = suggestionsFor("/Re", supportsHistory = true, agentCommands = agent)
        assertEquals(
            listOf(
                CommandSuggestion.App(AppCommand.RESET),
                CommandSuggestion.App(AppCommand.RESUME),
                CommandSuggestion.Agent(SlashCommand("review", "Revisar")),
                CommandSuggestion.Agent(SlashCommand("research", "Pesquisar")),
            ),
            re,
        )

        // Sem histórico nem compactação, apenas new/clear/reset do app + comandos do agente.
        val semHistorico = suggestionsFor("/", supportsHistory = false, agentCommands = listOf(SlashCommand("plan", "")))
        assertEquals(
            listOf(
                CommandSuggestion.App(AppCommand.NEW),
                CommandSuggestion.App(AppCommand.CLEAR),
                CommandSuggestion.App(AppCommand.RESET),
                CommandSuggestion.Agent(SlashCommand("plan", "")),
            ),
            semHistorico,
        )
    }

    @Test
    fun commandLabelFormataComESemDescricao() {
        assertEquals("/review", commandLabel(SlashCommand("review", "   ")))
        assertEquals("/review — Revisar código", commandLabel(SlashCommand("review", "Revisar código")))
    }

    @Test
    fun classifySlashSendClassificaComandosSemAnexos() {
        assertEquals(SlashSendAction.NEW_CONVERSATION, classifySlashSend("/new", hasAttachments = false))
        assertEquals(SlashSendAction.NEW_CONVERSATION, classifySlashSend(" /CLEAR ", hasAttachments = false))
        assertEquals(SlashSendAction.NEW_CONVERSATION, classifySlashSend("/Reset", hasAttachments = false))
        assertEquals(SlashSendAction.OPEN_HISTORY, classifySlashSend("/resume", hasAttachments = false))
        assertEquals(SlashSendAction.OPEN_HISTORY, classifySlashSend(" /RESUME ", hasAttachments = false))

        // Com anexos, nunca intercepta para o app.
        assertEquals(SlashSendAction.SEND_NORMAL, classifySlashSend("/new", hasAttachments = true))
        assertEquals(SlashSendAction.SEND_NORMAL, classifySlashSend("/clear", hasAttachments = true))
        assertEquals(SlashSendAction.SEND_NORMAL, classifySlashSend("/reset", hasAttachments = true))
        assertEquals(SlashSendAction.SEND_NORMAL, classifySlashSend("/resume", hasAttachments = true))

        // Outros comandos ou textos vão normalmente ao agente.
        assertEquals(SlashSendAction.SEND_NORMAL, classifySlashSend("/compact", hasAttachments = false))
        assertEquals(SlashSendAction.SEND_NORMAL, classifySlashSend("/new coisa", hasAttachments = false))
        assertEquals(SlashSendAction.SEND_NORMAL, classifySlashSend("new", hasAttachments = false))
        assertEquals(SlashSendAction.SEND_NORMAL, classifySlashSend("", hasAttachments = false))

        // /fork só vira ação do app quando o agente suporta session/fork e não há anexos.
        assertEquals(SlashSendAction.FORK_CONVERSATION, classifySlashSend("/fork", hasAttachments = false, supportsFork = true))
        assertEquals(SlashSendAction.FORK_CONVERSATION, classifySlashSend(" /FORK ", hasAttachments = false, supportsFork = true))
        assertEquals(SlashSendAction.SEND_NORMAL, classifySlashSend("/fork", hasAttachments = false, supportsFork = false))
        assertEquals(SlashSendAction.SEND_NORMAL, classifySlashSend("/fork", hasAttachments = true, supportsFork = true))
    }

    @Test
    fun suggestionsForIncluiForkSoQuandoSuportadoESemDuplicar() {
        val agent = listOf(SlashCommand("fork", "Fork do agente"))
        assertEquals(
            listOf(CommandSuggestion.App(AppCommand.FORK)),
            suggestionsFor("/fo", supportsHistory = true, agentCommands = agent, supportsFork = true),
        )
        assertEquals(
            listOf(CommandSuggestion.Agent(SlashCommand("fork", "Fork do agente"))),
            suggestionsFor("/fo", supportsHistory = true, agentCommands = agent, supportsFork = false),
        )
    }
}
