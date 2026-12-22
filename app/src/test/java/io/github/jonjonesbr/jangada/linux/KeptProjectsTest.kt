package io.github.jonjonesbr.jangada.linux

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KeptProjectsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var rootfs: File
    private lateinit var projects: File
    private lateinit var kept: KeptProjects

    @Before
    fun montar() {
        rootfs = File(tmp.root, "linux/rootfs")
        projects = File(rootfs, "root/projetos")
        File(projects, "app/.git/objects").mkdirs()
        File(projects, "app/main.py").writeText("print(1)")
        val l2s = File(rootfs, ".l2s").apply { mkdirs() }
        File(l2s, ".l2s.obj0001").writeText("commit")
        Files.createSymbolicLink(File(projects, "app/.git/objects/obj").toPath(), File(l2s, ".l2s.obj0001").toPath())
        kept = KeptProjects(tmp.root)
    }

    private fun erase() = Fs.deleteTree(File(tmp.root, "linux").toPath())

    @Test
    fun osProjetosVoltamInclusiveOConteudoDosLinksDoProot() {
        kept.stash(rootfs)
        assertFalse(projects.exists())
        erase()
        // O Debian novo já pode ter criado a pasta vazia.
        projects.mkdirs()
        kept.restore(rootfs)
        assertEquals("print(1)", File(projects, "app/main.py").readText())
        assertEquals("commit", File(projects, "app/.git/objects/obj").readText())
        assertFalse(File(tmp.root, "projetos-guardados").exists())
        kept.restore(rootfs) // de novo: nada a fazer
        assertEquals(listOf("app"), projects.list()!!.toList())
    }

    @Test
    fun reinstalarDuasVezesNaoSubstituiNada() {
        kept.stash(rootfs)
        // A preparação não chegou ao fim; o usuário criou outro "app" e pediu para reinstalar de novo.
        File(projects, "app").mkdirs()
        File(projects, "app/novo.txt").writeText("novo")
        File(projects, "anexos").mkdirs()
        File(projects, "anexos/foto.png").writeText("x")
        kept.stash(rootfs)
        erase()
        kept.restore(rootfs)
        assertTrue(File(projects, "app/main.py").exists())
        assertEquals("novo", File(projects, "app-2/novo.txt").readText())
        assertTrue(File(projects, "anexos/foto.png").exists())
    }

    @Test
    fun seOConteudoSumiuNadaSaiDoLugar() {
        File(rootfs, ".l2s/.l2s.obj0001").delete()
        assertThrows(IOException::class.java) { kept.stash(rootfs) }
        assertEquals("print(1)", File(projects, "app/main.py").readText())
        assertFalse(File(tmp.root, "projetos-guardados").exists())
    }

    @Test
    fun apagarTudoTambemApagaOGuardado() {
        kept.stash(rootfs)
        kept.discard()
        kept.restore(rootfs)
        assertFalse(projects.exists())
    }
}
