package io.github.jonjonesbr.jangada.linux

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun criaEditaRenomeiaEApagaParteDoProjeto() {
        val project = tmp.newFolder("root", "projetos", "demo")
        val files = ProjectFiles(tmp.root, "demo")
        val folder = listOf("src")
        files.create(emptyList(), "src", isDirectory = true)
        files.create(folder, "script.txt", isDirectory = false)
        files.save(folder, "script.txt", "", "Olá\n")
        files.rename(folder, "script.txt", "outro.txt")
        assertEquals("Olá\n", files.read(folder, "outro.txt"))

        project.resolve("preservar.txt").writeText("outro arquivo")
        assertThrows(FileAlreadyExistsException::class.java) {
            files.rename(emptyList(), "src", "preservar.txt")
        }
        files.delete(emptyList(), "src")
        assertFalse(project.resolve("src").exists())
        assertEquals("outro arquivo", project.resolve("preservar.txt").readText())
    }

    @Test
    fun naoAtravessaLinksNemSobrescreveEdicaoConcorrente() {
        val project = tmp.newFolder("root", "projetos", "demo")
        val outside = tmp.newFolder("fora").resolve("nota.txt").apply { writeText("fora") }
        Files.createSymbolicLink(project.resolve("link").toPath(), outside.parentFile.toPath())
        val files = ProjectFiles(tmp.root, "demo")
        assertThrows(IOException::class.java) { files.read(listOf("link"), outside.name) }
        assertThrows(IllegalArgumentException::class.java) { files.delete(emptyList(), "..") }
        files.delete(emptyList(), "link")
        assertEquals("fora", outside.readText())

        val note = project.resolve("nota.txt").apply { writeText("original") }
        val original = files.read(emptyList(), note.name)!!
        note.writeText("mais recente")
        assertThrows(ProjectFiles.FileChanged::class.java) {
            files.save(emptyList(), note.name, original, "editei")
        }
        assertEquals("mais recente", note.readText())
        assertEquals(listOf(note.name), files.list(emptyList()).map { it.name })
    }

    @Test
    fun abreQualquerArquivoMasNaoPastaNemLink() {
        val project = tmp.newFolder("root", "projetos", "demo")
        val bytes = ByteArray(300 * 1024) { it.toByte() }
        project.resolve("imagem.png").writeBytes(bytes)
        project.resolve("pasta").mkdir()
        val outside = tmp.newFile("segredo.txt").apply { writeText("fora") }
        Files.createSymbolicLink(project.resolve("link.txt").toPath(), outside.toPath())
        val files = ProjectFiles(tmp.root, "demo")

        val content = files.open(emptyList(), "imagem.png")
        assertEquals(bytes.size.toLong(), content.size)
        assertArrayEquals(bytes, content.input.use { it.readBytes() })
        assertThrows(IOException::class.java) { files.open(emptyList(), "pasta") }
        assertThrows(IOException::class.java) { files.open(emptyList(), "link.txt") }
        assertThrows(IOException::class.java) { files.open(emptyList(), "sumiu.txt") }
    }
}
