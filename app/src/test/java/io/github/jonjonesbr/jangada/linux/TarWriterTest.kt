package io.github.jonjonesbr.jangada.linux

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TarWriterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var rootfs: File
    private lateinit var home: File
    private val longName = "pasta/" + "nome-comprido-".repeat(12) + "ção.txt"

    @Before
    fun montar() {
        rootfs = tmp.newFolder("rootfs")
        home = File(rootfs, "root/projetos/app")
        File(home, "pasta").mkdirs()
        File(home, "vazio.txt").createNewFile()
        File(home, "bloco.bin").writeBytes(ByteArray(512) { it.toByte() })
        File(home, longName).writeText("olá")
        File(home, "rodar.sh").writeText("echo oi")
        Fs.setMode(File(home, "rodar.sh").toPath(), 0b111_101_101)
        Files.createSymbolicLink(File(home, "atalho").toPath(), Paths.get("rodar.sh"))
        // Como o proot guarda um link duro: dois saltos até o conteúdo, em .l2s.
        val l2s = File(rootfs, ".l2s").apply { mkdirs() }
        File(l2s, ".l2s.objeto0001.0002").writeText("commit")
        Files.createSymbolicLink(File(l2s, ".l2s.objeto0001").toPath(), File(l2s, ".l2s.objeto0001.0002").toPath())
        Files.createSymbolicLink(File(home, "objeto").toPath(), File(l2s, ".l2s.objeto0001").toPath())
    }

    private fun write(start: String = "projetos", excluded: (String, String) -> Boolean = { _, _ -> false }): Pair<ByteArray, TarWriter> {
        val out = ByteArrayOutputStream()
        val tar = TarWriter(out, rootfs)
        tar.add(File(rootfs, "root").toPath(), start, excluded)
        tar.finish()
        return out.toByteArray() to tar
    }

    @Test
    fun voltaIgualPeloLeitorDoApp() {
        val (bytes, tar) = write()
        assertEquals(emptyList<String>(), tar.unreadable)
        val target = tmp.newFolder("volta")
        TarExtractor(target).extract(ByteArrayInputStream(bytes))
        val back = File(target, "projetos/app")
        assertEquals("olá", File(back, longName).readText())
        assertArrayEquals(File(home, "bloco.bin").readBytes(), File(back, "bloco.bin").readBytes())
        assertTrue(File(back, "vazio.txt").isFile)
        assertTrue(File(back, "rodar.sh").canExecute())
        assertFalse(File(back, "vazio.txt").canExecute())
        assertEquals("rodar.sh", Files.readSymbolicLink(File(back, "atalho").toPath()).toString())
        assertFalse(Files.isSymbolicLink(File(back, "objeto").toPath()))
        assertEquals("commit", File(back, "objeto").readText())
    }

    @Test
    fun oTarDoSistemaAceita() {
        val archive = tmp.newFile("a.tar").apply { writeBytes(write("").first) }
        val process = runCatching {
            ProcessBuilder("tar", "-tvf", archive.path).redirectErrorStream(true).start()
        }.getOrNull()
        assumeTrue("sem tar neste sistema", process != null)
        val listing = process!!.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(20, TimeUnit.SECONDS))
        assertEquals(listing, 0, process.exitValue())
        assertTrue(listing, "./projetos/app/rodar.sh" in listing)
        assertTrue(listing, "atalho -> rodar.sh" in listing)
    }

    @Test
    fun deixaDeForaOQueFoiPedido() {
        File(home, "node_modules/x").mkdirs()
        File(home, "node_modules/x/y.js").writeText("1")
        val (bytes, _) = write("") { relative, name -> name == "node_modules" || relative == "projetos/app/pasta" }
        val target = tmp.newFolder("volta")
        TarExtractor(target).extract(ByteArrayInputStream(bytes))
        assertFalse(File(target, "projetos/app/node_modules").exists())
        assertFalse(File(target, "projetos/app/pasta").exists())
        assertTrue(File(target, "projetos/app/rodar.sh").exists())
    }

    @Test
    fun avisaDoConteudoQueSumiuSemQuebrarOArquivo() {
        File(rootfs, ".l2s/.l2s.objeto0001.0002").delete()
        val (bytes, tar) = write()
        assertEquals(listOf("projetos/app/objeto"), tar.unreadable)
        val target = tmp.newFolder("volta")
        TarExtractor(target).extract(ByteArrayInputStream(bytes))
        assertTrue(File(target, "projetos/app/rodar.sh").exists())
    }
}
