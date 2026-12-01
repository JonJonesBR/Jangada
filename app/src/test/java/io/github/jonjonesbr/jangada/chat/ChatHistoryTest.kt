package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ChatHistoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val transcript = listOf(
        """{"type":"summary","summary":"Resumo"}""",
        """{"type":"user","message":{"role":"user","content":"Oi"}}""",
        """{"type":"user","isMeta":true,"message":{"role":"user","content":"interno"}}""",
        """{"type":"user","message":{"role":"user","content":"<command-name>/clear</command-name>"}}""",
        """{"type":"assistant","message":{"content":[{"type":"text","text":"Olá"},""" +
            """{"type":"tool_use","id":"t1","name":"Bash","input":{"command":"ls -la"}}]}}""",
        """{"type":"user","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"t1","content":"ok"}]}}""",
        """{"type":"assistant","isSidechain":true,"message":{"content":[{"type":"text","text":"subagente"}]}}""",
        "isto não é JSON",
        """{"type":"user","message":{"role":"user","content":[{"type":"text","text":"Valeu"}]}}""",
    )

    @Test
    fun leMensagensRespostasEAcoes() {
        val items = ChatHistory.parse(transcript.asSequence(), max = 100)

        assertEquals(4, items.size)
        assertEquals("Oi", (items[0] as ChatItem.User).text)
        assertEquals("Olá", (items[1] as ChatItem.Assistant).text)
        val tool = items[2] as ChatItem.Tool
        assertEquals("Bash", tool.name)
        assertEquals("ls -la", tool.summary)
        assertTrue(tool.done)
        assertEquals("ok", tool.output)
        assertEquals("Valeu", (items[3] as ChatItem.User).text)
    }

    @Test
    fun guardaSoAsUltimas() {
        val items = ChatHistory.parse(transcript.asSequence(), max = 2)

        assertEquals(2, items.size)
        assertTrue(items[0] is ChatItem.Tool)
        assertEquals("Valeu", (items[1] as ChatItem.User).text)
    }

    @Test
    fun mantemMensagemComTagMasDescarteMarcadorInterno() {
        val lines = sequenceOf(
            """{"type":"user","message":{"role":"user","content":"<div>oi</div>"}}""",
            """{"type":"user","message":{"role":"user","content":"<local-command-stdout>x</local-command-stdout>"}}""",
            """{"type":"user","message":{"role":"user","content":[{"type":"text","text":"<bash-stdout>ok</bash-stdout>"}]}}""",
            """{"type":"user","message":{"role":"user","content":[{"type":"text","text":"<p>sim</p>"}]}}""",
        )

        val items = ChatHistory.parse(lines, max = 10)

        assertEquals(2, items.size)
        assertEquals("<div>oi</div>", (items[0] as ChatItem.User).text)
        assertEquals("<p>sim</p>", (items[1] as ChatItem.User).text)
    }

    @Test
    fun acaoComErroAparecePorFalha() {
        val lines = sequenceOf(
            """{"type":"user","message":{"role":"user","content":"Roda dois comandos"}}""",
            """{"type":"assistant","message":{"content":[{"type":"tool_use","id":"e1","name":"Bash","input":{"command":"falha"}},""" +
                """{"type":"tool_use","id":"e2","name":"Bash","input":{"command":"ok"}}]}}""",
            """{"type":"user","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"e1","is_error":true,""" +
                """"content":"Exit code 1"},{"type":"tool_result","tool_use_id":"e2","content":"ok"}]}}""",
        )

        val items = ChatHistory.parse(lines, max = 100)

        assertEquals(3, items.size)
        val failed = items[1] as ChatItem.Tool
        val done = items[2] as ChatItem.Tool
        assertTrue(failed.done)
        assertTrue(failed.failed)
        assertEquals(ToolState.FAILED, failed.state)
        assertTrue(done.done)
        assertFalse(done.failed)
        assertEquals(ToolState.DONE, done.state)
    }

    @Test
    fun listaDeTarefasViraUmSoPlano() {
        val lines = sequenceOf(
            """{"type":"user","message":{"role":"user","content":"Faz duas coisas"}}""",
            """{"type":"assistant","message":{"content":[{"type":"tool_use","id":"w1","name":"TodoWrite","input":""" +
                """{"todos":[{"content":"Ler","status":"pending","activeForm":"Lendo"},""" +
                """{"content":"Escrever","status":"pending","activeForm":"Escrevendo"}]}}]}}""",
            """{"type":"user","message":{"role":"user","content":[{"type":"tool_result","tool_use_id":"w1","content":"ok"}]}}""",
            """{"type":"assistant","message":{"content":[{"type":"tool_use","id":"w2","name":"TodoWrite","input":""" +
                """{"todos":[{"content":"Ler","status":"completed","activeForm":"Lendo"},""" +
                """{"content":"Escrever","status":"in_progress","activeForm":"Escrevendo"}]}}]}}""",
        )

        val items = ChatHistory.parse(lines, max = 100)

        assertEquals(2, items.size)
        assertTrue(items[1] is ChatItem.Plan)
        val entries = (items[1] as ChatItem.Plan).entries
        assertEquals(listOf("Ler", "Escrever"), entries.map { it.text })
        assertEquals(listOf("completed", "in_progress"), entries.map { it.status })
    }

    @Test
    fun nomeAmigavelDoModelo() {
        assertEquals("Haiku 4.5", friendlyModel("claude-haiku-4-5-20251001"))
        assertEquals("Sonnet 4", friendlyModel("claude-sonnet-4-20250514"))
        assertEquals("Opus 4.1", friendlyModel("claude-opus-4-1[1m]"))
        assertNull(friendlyModel(""))
        assertNull(friendlyModel(null))
    }

    @Test
    fun resumoDaFerramenta() {
        val input = org.json.JSONObject().put("file_path", "/root/a.txt").put("content", "x")
        assertEquals("/root/a.txt", ToolText.summary("Write", input))
        assertEquals("", ToolText.summary("Write", null))
        assertEquals(null, ToolText.labelRes("FerramentaNova"))
    }

    @Test
    fun trechoDaBusca() {
        assertEquals("Oi mundo", ChatHistory.snippet("Oi mundo", "mundo", radius = 60))
        // Ignora maiúsculas e corta dos dois lados com reticências.
        assertEquals("…aaaa BUSCA bbbb…", ChatHistory.snippet("xxxxaaaa BUSCA bbbbyyyy", "busca", radius = 5))
        // Quebra de linha vira espaço.
        assertEquals("linha um linha dois", ChatHistory.snippet("linha um\nlinha dois", "dois", radius = 60))
        assertNull(ChatHistory.snippet("nada aqui", "outra"))
        assertNull(ChatHistory.snippet("nada aqui", "   "))
    }

    @Test
    fun buscaComparaTextoDecodificadoEIgnoraLinhasInvalidasEInternas() {
        val decoded = "Aspas \" e barra \\ e quebra\n Unicode ☺"
        val escaped = org.json.JSONObject()
            .put("type", "user")
            .put("message", org.json.JSONObject().put("content", decoded))
            .toString().replace("☺", "\\u263A")
        val internal = org.json.JSONObject()
            .put("type", "user")
            .put("message", org.json.JSONObject().put("content", "alvo interno"))
            .put("isMeta", true)
            .toString()

        assertTrue(ChatHistory.findSnippet(sequenceOf("inválido", internal, escaped), "BARRA \\ e quebra", { false })!!.contains("barra \\ e quebra"))
        assertNull(ChatHistory.findSnippet(sequenceOf("inválido", internal), "alvo interno", { false }))
    }

    @Test
    fun exclusaoTotalEnumeraMaisDeCinquentaEIncluiJsonlSemTitulo() {
        val dir = tmp.newFolder("delete-many")
        repeat(55) { index -> File(dir, "sessao-$index.jsonl").writeText("{}") }
        File(dir, "sem-titulo.jsonl").writeText("{}")
        File(dir, "arquivo-alheio.txt").writeText("preservar")
        File(dir, "nao-e-anexo.jsonl").mkdir()

        val ids = ChatHistory.idsIn(dir)
        assertEquals(56, ids.size)
        for (id in ids) assertTrue(ChatHistory.deleteIn(dir, id))

        assertTrue(ChatHistory.idsIn(dir).isEmpty())
        assertEquals("preservar", File(dir, "arquivo-alheio.txt").readText())
        assertTrue(File(dir, "nao-e-anexo.jsonl").isDirectory)
        assertTrue(ChatHistory.deleteIn(dir, "ja-ausente"))
    }

    @Test
    fun exclusaoRemoveAnexosJuntoComJsonl() {
        val dir = tmp.newFolder("delete-attachments")
        File(dir, "id.jsonl").writeText("transcript")
        val attachment = File(dir, "id").apply { mkdir() }
        File(attachment, "image.png").writeText("attachment")

        assertTrue(ChatHistory.deleteIn(dir, "id"))
        assertFalse(File(dir, "id.jsonl").exists())
        assertFalse(attachment.exists())
    }

    @Test
    fun exclusaoNaoRemoveArquivoComNomeIgualAoId() {
        val dir = tmp.newFolder("delete-unrelated")
        File(dir, "id.jsonl").writeText("transcript")
        File(dir, "id").writeText("arquivo alheio")

        assertTrue(ChatHistory.deleteIn(dir, "id"))
        assertEquals("arquivo alheio", File(dir, "id").readText())
    }

    @Test
    fun listaPulaArquivosSemTituloAntesDoLimite() {
        val dir = tmp.newFolder("conv")
        val valida = File(dir, "real.jsonl").apply {
            writeText("""{"type":"user","message":{"role":"user","content":"Primeira conversa"}}""")
            setLastModified(10_000L)
        }
        val antiga = File(dir, "antiga.jsonl").apply {
            writeText("""{"type":"user","message":{"role":"user","content":"Mais antiga"}}""")
            setLastModified(5_000L)
        }
        val semTitulo = File(dir, "so-meta.jsonl").apply {
            writeText("""{"type":"user","isMeta":true,"message":{"role":"user","content":"interno"}}""")
            setLastModified(20_000L)
        }
        assertTrue(valida.exists() && antiga.exists() && semTitulo.exists())

        val uma = ChatHistory.listIn(dir, limit = 1)
        assertEquals(listOf("real"), uma.map { it.id })
        assertEquals(listOf("Primeira conversa"), uma.map { it.title })

        val duas = ChatHistory.listIn(dir, limit = 2)
        assertEquals(listOf("real", "antiga"), duas.map { it.id })
    }

    @Test
    fun leTimestampDasMensagensDoHistorico() {
        val lines = sequenceOf(
            """{"type":"user","timestamp":"2026-11-18T22:10:00.000Z","message":{"role":"user","content":"Oi"}}""",
            """{"type":"assistant","timestamp":"2026-11-18T22:10:15.500Z","message":{"content":[{"type":"text","text":"Olá"}]}}""",
            """{"type":"user","message":{"role":"user","content":"Sem hora"}}""",
        )

        val items = ChatHistory.parse(lines, max = 10)

        assertEquals(3, items.size)
        assertEquals(java.time.Instant.parse("2026-11-18T22:10:00.000Z").toEpochMilli(), (items[0] as ChatItem.User).timestampMs)
        assertEquals(java.time.Instant.parse("2026-11-18T22:10:15.500Z").toEpochMilli(), (items[1] as ChatItem.Assistant).timestampMs)
        assertEquals(0L, (items[2] as ChatItem.User).timestampMs)
    }
}
