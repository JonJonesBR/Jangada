package io.github.jonjonesbr.jangada.chat

import io.github.jonjonesbr.jangada.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionCardTest {

    // Como o ChatEngine cria: sem texto, na ordem permitir, sempre, recusar.
    private val claude = listOf(
        PermissionOption("allow", "", PermissionOption.Kind.ALLOW_ONCE),
        PermissionOption("always", "", PermissionOption.Kind.ALLOW_ALWAYS),
        PermissionOption("deny", "", PermissionOption.Kind.REJECT_ONCE),
    )

    private fun request(
        summary: String,
        tool: String = "Bash",
        options: List<PermissionOption> = claude,
        questions: List<Question> = emptyList(),
    ) = ChatItem.Permission("r1", "Rodar comando", summary, options, toolName = tool, questions = questions)

    private fun labels(item: ChatItem.Permission) = item.options.map { PermissionCard.label(item, it) }

    @Test
    fun todaOpcaoDoClaudeTemTexto() {
        assertEquals(
            listOf(R.string.chat_allow, R.string.chat_allow_always_command, R.string.chat_deny),
            labels(request("ls")).map { it.res },
        )
        assertEquals(
            PermissionCard.Label(R.string.chat_allow_always_tool, "Rodar comando"),
            labels(request("/projeto/a.kt", tool = "Edit"))[1],
        )
    }

    @Test
    fun planoEPerguntaTemTextoProprio() {
        val plan = request("1. git push", tool = ChatEngine.PLAN_TOOL, options = listOf(claude[0], claude[2]))
        assertEquals(listOf(R.string.chat_plan_approve, R.string.chat_plan_keep), labels(plan).map { it.res })
        // O texto do plano cita comandos, mas aprovar o plano não roda nenhum.
        assertFalse(PermissionCard.risk(plan, "/projeto").high)
        val question = request("", options = listOf(claude[0], claude[2]), questions = listOf(Question("Qual?", "", emptyList(), false)))
        assertEquals(listOf(R.string.chat_question_answer, R.string.chat_question_skip), labels(question).map { it.res })
    }

    @Test
    fun tipoDesconhecidoMostraONomeDoAgente() {
        val item = request("ls", options = listOf(
            PermissionOption("allow_session", "Allow for session", PermissionOption.Kind.OTHER),
            PermissionOption("x", "", PermissionOption.Kind.OTHER),
        ))
        assertEquals(listOf("Allow for session", "x"), labels(item).map { it.plain })
    }

    @Test
    fun altoRiscoEAcpNaoOferecemOpcaoAmpla() {
        val item = request("git push", options = claude + PermissionOption("s", "Sessão", PermissionOption.Kind.OTHER))
        fun ids(acp: Boolean, high: Boolean) = PermissionCard.offered(item, acp, high).map { it.id }
        assertEquals(listOf("allow", "deny", "always", "s"), ids(acp = false, high = false))
        assertEquals(listOf("allow", "deny"), ids(acp = false, high = true))
        assertEquals(listOf("allow", "deny"), ids(acp = true, high = false))
    }

    @Test
    fun riscoUsaOComandoEOCaminhoDoArquivo() {
        assertTrue(PermissionCard.risk(request("git push"), "/projeto").high)
        assertFalse(PermissionCard.risk(request("ls"), "/projeto").high)
        assertEquals(
            listOf(PermissionRisk.Reason.OUTSIDE),
            PermissionCard.risk(request("/etc/hosts", tool = "Edit"), "/projeto").reasons,
        )
    }
}
