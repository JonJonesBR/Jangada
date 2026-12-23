package io.github.jonjonesbr.jangada.lan

import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.chat.ChatEngine
import io.github.jonjonesbr.jangada.chat.ChatItem
import io.github.jonjonesbr.jangada.chat.PermissionCard
import io.github.jonjonesbr.jangada.chat.PermissionOption
import io.github.jonjonesbr.jangada.chat.Question
import io.github.jonjonesbr.jangada.chat.QuestionOption
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Os testes do painel (web-test) desenham `pedidos-claude.json`. Este confere que o arquivo é o que o app manda
 * de verdade: com dados inventados, os testes passavam enquanto os botões saíam sem nome.
 */
class WebFixtureTest {

    private val strings: Map<String, String> by lazy {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/values-pt-rBR/strings.xml")).getElementsByTagName("string")
        (0 until nodes.length).associate { nodes.item(it).attributes.getNamedItem("name").nodeValue to nodes.item(it).textContent }
    }

    private fun text(id: Int): String {
        val name = R.string::class.java.fields.first { it.getInt(null) == id }.name
        return checkNotNull(strings[name]) { name }
    }

    private fun send(index: Int, item: ChatItem.Permission): JSONObject = LanJson.itemToJson(index, item) {
        val risk = PermissionCard.risk(it, "/root/projetos/app")
        LanJson.PermissionView(
            offered = PermissionCard.offered(it, acp = false, high = risk.high),
            risks = risk.reasons.map { reason -> text(PermissionCard.riskLabel(reason)) },
            label = { option ->
                val label = PermissionCard.label(it, option)
                label.res?.let { id -> text(id).replace("%1\$s", label.arg.orEmpty()) } ?: label.plain
            },
        )
    }

    /** Mesmo conteúdo em qualquer ordem de campos. */
    private fun canonical(value: Any?): String = when (value) {
        is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",\n", "{", "}") { "$it=${canonical(value.get(it))}" }
        is JSONArray -> (0 until value.length()).joinToString(",\n", "[", "]") { canonical(value.get(it)) }
        else -> value.toString()
    }

    @Test
    fun pedidosDoClaudeSaoOsQueOAppManda() {
        val allow = PermissionOption("allow", "", PermissionOption.Kind.ALLOW_ONCE)
        val always = PermissionOption("always", "", PermissionOption.Kind.ALLOW_ALWAYS)
        val deny = PermissionOption("deny", "", PermissionOption.Kind.REJECT_ONCE)
        val question = Question(
            "Qual ambiente?", "Ambiente", listOf(QuestionOption("Teste", "Sem usuários"), QuestionOption("Produção", "")), false,
        )
        val sent = listOf(
            ChatItem.Permission("r0", "Rodar comando", "ls", listOf(allow, always, deny), toolName = "Bash"),
            ChatItem.Permission("r1", "Rodar comando", "git -C app push", listOf(allow, always, deny), toolName = "Bash"),
            ChatItem.Permission("r2", "Plano", "1. Ler\n2. git push", listOf(allow, deny), toolName = ChatEngine.PLAN_TOOL, markdown = true),
            ChatItem.Permission("r3", "Pergunta", "", listOf(allow, deny), toolName = "AskUserQuestion", questions = listOf(question)),
        ).mapIndexed(::send)
        val saved = JSONArray(File("../web-test/fixtures/pedidos-claude.json").readText())
        assertEquals(canonical(saved), canonical(JSONArray(sent)))
    }
}
