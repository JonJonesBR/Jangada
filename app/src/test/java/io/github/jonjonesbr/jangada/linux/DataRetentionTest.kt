package io.github.jonjonesbr.jangada.linux

import io.github.jonjonesbr.jangada.chat.ChatHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class DataRetentionTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun prazosIndependentesRespeitamDataERascunhos() {
        val old = file("$attachments/velho.txt", 31)
        val boundary = file("$attachments/no-limite.txt", 30)
        val draft = file("$attachments/rascunho.txt", 100)
        val nested = file("$attachments/pasta/foto.jpg", 100)
        val transcript = file("$project/$id.jsonl", 100)

        clean()
        assertTrue(old.exists())
        assertTrue(transcript.exists())

        clean(attachmentDays = 30, protectedAttachments = setOf("/$attachments/rascunho.txt"))
        assertFalse(old.exists())
        assertTrue(boundary.exists())
        assertTrue(draft.exists())
        assertTrue(nested.exists())
        assertTrue(transcript.exists())
    }

    @Test
    fun exclusaoManualPreservaRascunhosArquivosAlteradosELinks() {
        val selected = file("$attachments/selecionado.txt", 1)
        val draft = file("$attachments/rascunho.txt", 1)
        val changed = file("$attachments/alterado.txt", 1)
        val outside = file("fora/alvo.txt", 1)
        val link = File(selected.parentFile, "link")
        Files.createSymbolicLink(link.toPath(), outside.toPath())

        val shown = DataRetention.listAttachments(tmp.root)
        assertEquals(setOf(selected.name, draft.name, changed.name), shown.map { it.name }.toSet())
        changed.appendText(" edição posterior")

        val deleted = DataRetention.deleteAttachments(tmp.root, shown, setOf("/$attachments/${draft.name}")) { false }
        assertEquals(1L, deleted)
        assertFalse(selected.exists())
        assertTrue(draft.exists())
        assertTrue(changed.exists())
        assertTrue(outside.exists())
        assertTrue(Files.isSymbolicLink(link.toPath()))
    }

    @Test
    fun copiaLeApenasAVersaoSelecionadaDoAnexo() {
        val file = file("$attachments/copia.txt", 1)
        val shown = DataRetention.listAttachments(tmp.root).single()
        val content = DataRetention.openAttachment(tmp.root, shown).bufferedReader().use { it.readText() }
        assertEquals("teste", content)

        file.appendText(" mudança")
        assertThrows(IOException::class.java) { DataRetention.openAttachment(tmp.root, shown) }
    }

    @Test
    fun conversasExpiramComTodosOsDadosAntigos() {
        val old = file("$project/$id.jsonl", 100)
        val oldData = file("$project/$id/dados.txt", 100)
        assertTrue(oldData.parentFile!!.setLastModified(age(100)))
        val recentId = "01234567-abcd-1234-abcd-123456789def"
        val recent = file("$project/$recentId.jsonl", 100)
        val recentData = file("$project/$recentId/tarefa.txt", 1)
        assertTrue(recentData.parentFile!!.setLastModified(age(100)))
        val unrelated = file("$project/not-a-session.jsonl", 100)

        clean(claudeDays = 30)
        assertFalse(old.exists())
        assertFalse(oldData.parentFile!!.exists())
        assertTrue(recent.exists())
        assertTrue(recentData.exists())
        assertTrue(unrelated.exists())
    }

    @Test
    fun preservaLinksESeusAlvos() {
        val target = file("fora/a.txt", 100)
        val link = File(tmp.root, "$attachments/link")
        assertTrue(link.parentFile!!.mkdirs())
        Files.createSymbolicLink(link.toPath(), target.toPath())
        val transcript = file("$project/$id.jsonl", 100)
        val outsideProject = file("fora/$id.jsonl", 100)
        Files.createSymbolicLink(File(transcript.parentFile!!, id).toPath(), target.parentFile!!.toPath())
        Files.createSymbolicLink(File(transcript.parentFile!!.parentFile!!, "outro").toPath(), target.parentFile!!.toPath())

        clean(attachmentDays = 30, claudeDays = 30)
        assertTrue(Files.isSymbolicLink(link.toPath()))
        assertTrue(transcript.exists())
        assertTrue(target.exists())
        assertTrue(outsideProject.exists())
    }

    @Test
    fun naoAtravessaDiretorioAncestralSimbolico() {
        val outside = file("fora/anexos/a.txt", 100)
        val workspace = File(tmp.root, "root/projetos")
        assertTrue(workspace.parentFile!!.mkdirs())
        Files.createSymbolicLink(workspace.toPath(), File(tmp.root, "fora").toPath())

        clean(attachmentDays = 30)
        assertTrue(outside.exists())
    }

    @Test
    fun cancelamentoImediatamenteAntesDeExcluirPreservaArquivo() {
        val old = file("$attachments/velho.txt", 100)
        var checks = 0
        DataRetention.clean(tmp.root, now, 30, 0, emptySet()) { ++checks >= 3 }
        assertTrue(old.exists())
    }

    @Test
    fun conversaContinuaDisponivelSeCancelarDuranteLimpezaDosDados() {
        val transcript = file("$project/$id.jsonl", 100)
        val oldData = file("$project/$id/dados.txt", 100)
        var cancelled = false

        val removed = ChatHistory.deleteIn(transcript.parentFile!!, id, canDelete = { !cancelled }) { directory ->
            Fs.deleteTree(directory)
            cancelled = true
        }

        assertFalse(removed)
        assertFalse(oldData.exists())
        assertTrue(transcript.exists())
    }

    @Test
    fun expiraConversasDeOutrosAgentesRespeitandoData() {
        val agyOldConv = file("root/.gemini/antigravity-cli/conversations/old-id.pb", 40)
        val agyOldBrain = file("root/.gemini/antigravity-cli/brain/old-id/note.md", 40)
        assertTrue(agyOldBrain.parentFile!!.setLastModified(age(40)))
        val agyRecentConv = file("root/.gemini/antigravity-cli/conversations/rec-id.pb", 40)
        val agyRecentBrain = file("root/.gemini/antigravity-cli/brain/rec-id/note.md", 1)
        val codexOld = file("root/.codex/sessions/2026/01/01/rollout.jsonl", 40)
        val codexRecent = file("root/.codex/sessions/2026/12/05/rollout.jsonl", 1)
        val codexArchOld = file("root/.codex/archived_sessions/old.jsonl", 40)
        val hermesOld = file("root/.hermes/sessions/s1.json", 40)
        val ompOld = file("root/.omp/agent/sessions/proj/s1.jsonl", 40)
        val openCodeOld = file("root/.local/share/opencode/storage/part/x.json", 40)

        clean(claudeDays = 30)

        assertFalse(agyOldConv.exists())
        assertFalse(agyOldBrain.parentFile!!.exists())
        assertTrue(agyRecentConv.exists())
        assertTrue(agyRecentBrain.exists())
        assertFalse(codexOld.exists())
        assertTrue(codexRecent.exists())
        assertFalse(codexArchOld.exists())
        assertFalse(hermesOld.exists())
        assertFalse(ompOld.exists())
        assertFalse(openCodeOld.exists())
    }

    private fun clean(
        attachmentDays: Int = 0,
        claudeDays: Int = 0,
        protectedAttachments: Set<String> = emptySet(),
    ) = DataRetention.clean(tmp.root, now, attachmentDays, claudeDays, protectedAttachments) { false }

    private fun file(path: String, days: Long): File = File(tmp.root, path).apply {
        parentFile!!.mkdirs()
        writeText("teste")
        assertTrue(setLastModified(age(days)))
    }

    private fun age(days: Long) = now - TimeUnit.DAYS.toMillis(days)

    private companion object {
        const val now = 1_800_000_000_000L
        const val attachments = "root/projetos/anexos"
        const val project = "root/.claude/projects/-root-projetos-app"
        const val id = "01234567-abcd-1234-abcd-123456789abc"
    }
}
