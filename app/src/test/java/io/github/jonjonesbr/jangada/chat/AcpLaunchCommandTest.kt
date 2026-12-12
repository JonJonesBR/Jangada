package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class AcpLaunchCommandTest {
    @Test
    fun agyComAprovarTudoSobeAprovandoTudo() {
        assertEquals("agy acp --dangerously-skip-permissions", AcpChat.launchCommand("agy acp", AcpChat.AGY_ID, true))
    }

    @Test
    fun semAprovarTudoOuEmOutroAgenteNaoMuda() {
        assertEquals("agy acp", AcpChat.launchCommand("agy acp", AcpChat.AGY_ID, false))
        assertEquals("opencode acp", AcpChat.launchCommand("opencode acp", "opencode", true))
    }

    @Test
    fun naoRepeteAOpcao() {
        val c = "agy acp --dangerously-skip-permissions"
        assertEquals(c, AcpChat.launchCommand(c, AcpChat.AGY_ID, true))
    }

    @Test
    fun loginNoTerminalDoAgyUsaAcpLogin() {
        val option = AuthOption("terminal-login", "Terminal", "", AuthOption.Kind.TERMINAL, args = listOf("--login"))
        assertEquals(
            "cd '/root/projetos/poco-f3' && agy acp '--login'",
            AcpChat.terminalLoginScript("/root/projetos/poco-f3", "agy acp", option),
        )
    }

    @Test
    fun loginNoTerminalNaoDuplicaSubcomandoAcp() {
        val option = AuthOption("terminal-login", "Terminal", "", AuthOption.Kind.TERMINAL, args = listOf("acp", "--login"))
        assertEquals(
            "cd '/root/projetos/poco-f3' && agy acp '--login'",
            AcpChat.terminalLoginScript("/root/projetos/poco-f3", "agy acp", option),
        )
    }

    @Test
    fun loginNoTerminalDoOpenCodeECommandCode() {
        val openCode = AuthOption("opencode-login", "OpenCode", "", AuthOption.Kind.TERMINAL, args = listOf("--login"))
        assertEquals(
            "cd '/root/projetos/app' && opencode acp '--login'",
            AcpChat.terminalLoginScript("/root/projetos/app", "opencode acp", openCode),
        )
        val cmd = AuthOption(
            "command-code-login", "Command Code", "", AuthOption.Kind.TERMINAL,
            args = listOf("login"), env = mapOf("FOO" to "bar"),
        )
        assertEquals(
            "cd '/root/projetos/app' && export FOO='bar'; cmd 'login'",
            AcpChat.terminalLoginScript("/root/projetos/app", "cmd", cmd),
        )
    }

    @Test
    fun variavelHostilNoLoginNaoViraComando() {
        val option = AuthOption(
            "terminal-login", "Terminal", "", AuthOption.Kind.TERMINAL,
            args = listOf("login"),
            env = mapOf("A=1; rm -rf /" to "x", "OK_NAME" to "v"),
        )
        assertEquals(
            "cd '/root/projetos/app' && export OK_NAME='v'; cmd 'login'",
            AcpChat.terminalLoginScript("/root/projetos/app", "cmd", option),
        )
    }

    @Test
    fun loginNoTerminalSemArgsNaoDeixaEspacoNoFim() {
        val option = AuthOption("terminal-login", "Terminal", "", AuthOption.Kind.TERMINAL)
        assertEquals(
            "cd '/root/projetos/app' && agy acp",
            AcpChat.terminalLoginScript("/root/projetos/app", "agy acp", option),
        )
    }
}
