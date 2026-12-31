package io.github.jonjonesbr.jangada.linux

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

class HardLinksTest {

    private val tmp: Path = Files.createTempDirectory("jangada-l2s")
    private val rootfs: File = tmp.resolve("rootfs").toFile().apply { mkdirs() }
    private val l2s: Path = rootfs.toPath().resolve(".l2s").also { Files.createDirectories(it) }
    private val project: Path = rootfs.toPath().resolve("root/projetos/app").also { Files.createDirectories(it) }

    @After
    fun tearDown() {
        Fs.deleteTree(tmp)
    }

    private fun content(name: String, text: String): Path = l2s.resolve(name).also { Files.write(it, text.toByteArray()) }

    @Test
    fun arquivoComumELinkComumNaoSaoDoProot() {
        val plain = project.resolve("a.txt").also { Files.write(it, "oi".toByteArray()) }
        assertNull(HardLinks.contentOf(plain, rootfs))
        val link = Files.createSymbolicLink(project.resolve("b.txt"), Paths.get("a.txt"))
        assertNull(HardLinks.contentOf(link, rootfs))
    }

    @Test
    fun achaOConteudoPeloCaminhoDoDebianOuRelativo() {
        val obj = content(".l2s.obj0001", "dados")
        val debian = Files.createSymbolicLink(project.resolve("x"), Paths.get("/.l2s/.l2s.obj0001"))
        assertEquals(obj, HardLinks.contentOf(debian, rootfs))
        val relative = Files.createSymbolicLink(project.resolve("y"), project.relativize(obj))
        assertTrue(Files.isSameFile(obj, HardLinks.contentOf(relative, rootfs)))
    }

    @Test
    fun cadeiaDeLinksDoProotChegaAoConteudo() {
        val obj = content(".l2s.obj0002", "dados")
        Files.createSymbolicLink(l2s.resolve(".l2s.obj0002.0001"), Paths.get(".l2s.obj0002"))
        val link = Files.createSymbolicLink(project.resolve("z"), Paths.get("/.l2s/.l2s.obj0002.0001"))
        assertEquals(obj, HardLinks.contentOf(link, rootfs))
    }

    @Test
    fun conteudoSumidoOuCicloLancamIOException() {
        val missing = Files.createSymbolicLink(project.resolve("sumiu"), Paths.get("/.l2s/.l2s.nada"))
        assertThrows(IOException::class.java) { HardLinks.contentOf(missing, rootfs) }
        Files.createSymbolicLink(l2s.resolve(".l2s.a"), Paths.get(".l2s.b"))
        Files.createSymbolicLink(l2s.resolve(".l2s.b"), Paths.get(".l2s.a"))
        val cycle = Files.createSymbolicLink(project.resolve("ciclo"), Paths.get("/.l2s/.l2s.a"))
        assertThrows(IOException::class.java) { HardLinks.contentOf(cycle, rootfs) }
    }

    @Test
    fun destinoForaDoDebianNaoVale() {
        val outside = Files.createDirectories(tmp.resolve("fora")).resolve(".l2s.segredo")
        Files.write(outside, "de fora".toByteArray())
        val link = Files.createSymbolicLink(project.resolve("fuga"), outside)
        assertThrows(IOException::class.java) { HardLinks.contentOf(link, rootfs) }
    }

    @Test
    fun materializeTrocaSoOsLinksDoProotPorCopias() {
        content(".l2s.obj0003", "conteúdo")
        val l2sLink = Files.createSymbolicLink(project.resolve("objeto"), Paths.get("/.l2s/.l2s.obj0003"))
        Files.write(project.resolve("comum.txt"), "c".toByteArray())
        val plainLink = Files.createSymbolicLink(project.resolve("atalho"), Paths.get("comum.txt"))
        HardLinks.materialize(project, rootfs)
        assertFalse(Files.isSymbolicLink(l2sLink))
        assertEquals("conteúdo", String(Files.readAllBytes(l2sLink)))
        assertTrue(Files.isSymbolicLink(plainLink))
        assertTrue(Files.list(project).noneMatch { it.fileName.toString().startsWith(".jangada-tmp-") })
    }
}
