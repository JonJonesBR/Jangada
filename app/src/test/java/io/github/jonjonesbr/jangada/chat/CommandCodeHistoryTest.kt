package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class CommandCodeHistoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val cwd = "/root/projetos/meu.app"
    private val key = "root-projetos-meu-app"
    private val id = "01234567-89ab-4cde-8fab-0123456789ab"
    private val data: File get() = tmp.root.resolve("root/.commandcode")
    private val project: File get() = data.resolve("projects/$key")

    private fun transcript(header: String = """{"type":"session","version":3,"cwd":"$cwd","id":"$id"}""") =
        project.resolve("$id.jsonl").apply {
            parentFile!!.mkdirs()
            writeText(header)
        }

    private fun delete(folder: String = cwd, session: String = id) =
        CommandCodeHistory.deleteIn(tmp.root.toPath(), folder, key, session)

    @Test
    fun apagaSessaoEArquivosAssociados() {
        val chat = transcript()
        val meta = project.resolve("$id.meta.json").apply { writeText("{}") }
        val tasks = project.resolve("$id.scheduled-tasks.json").apply { writeText("[]") }
        val history = data.resolve("file-history/$id").apply { mkdirs() }
        history.resolve("snapshot").writeText("snapshot")
        val other = project.resolve("outra.jsonl").apply { writeText("outra conversa") }

        assertTrue(delete())
        assertFalse(chat.exists())
        assertFalse(meta.exists())
        assertFalse(tasks.exists())
        assertFalse(history.exists())
        assertTrue(other.exists())
    }

    @Test
    fun preservaSessaoDeOutraPastaComMesmoSlug() {
        val chat = transcript()
        assertFalse(delete(folder = "/root/projetos/meu-app"))
        assertTrue(chat.exists())
    }

    @Test
    fun aceitaSessaoAntigaSemCabecalho() {
        val chat = transcript("""{"role":"user","content":"oi","metadata":{"version":2}}""")
        assertTrue(delete())
        assertFalse(chat.exists())
    }

    @Test
    fun preservaSessaoQuandoDiretorioDeHistoricoELinkSimbolico() {
        val chat = transcript()
        val external = tmp.newFolder()
        Files.createSymbolicLink(data.resolve("file-history").toPath(), external.toPath())
        val snapshot = external.resolve(id).apply { writeText("arquivo externo") }

        assertFalse(delete())
        assertTrue(chat.exists())
        assertTrue(snapshot.exists())
    }

    @Test
    fun preservaTranscricaoParaRepetirExclusaoSeArquivoAssociadoForInvalido() {
        val chat = transcript()
        val meta = project.resolve("$id.meta.json").apply { mkdir() }

        assertFalse(delete())
        assertTrue(chat.exists())
        assertTrue(meta.delete())
        assertTrue(delete())
    }
}
