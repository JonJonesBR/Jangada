package io.github.jonjonesbr.jangada

import io.github.jonjonesbr.jangada.linux.Workspace
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Bloco1AuditTest {

    @Test
    fun deleteWorktreeFileOnHostApagaArquivoNoHostERecusaEscape() {
        val temp = Files.createTempDirectory("jangada-discard").toFile()
        try {
            val repo = File(temp, "meu-app").apply { mkdirs() }
            val sub = File(repo, "sub").apply { mkdirs() }
            val alvo = File(sub, "novo.txt").apply { writeText("oi") }
            val fora = File(temp, "fora.txt").apply { writeText("protegido") }

            assertTrue(ChangesActivity.deleteWorktreeFileOnHost(repo, "sub/novo.txt"))
            assertFalse(alvo.exists())

            assertFalse(ChangesActivity.deleteWorktreeFileOnHost(repo, "../fora.txt"))
            assertFalse(ChangesActivity.deleteWorktreeFileOnHost(repo, fora.absolutePath))
            assertFalse(ChangesActivity.deleteWorktreeFileOnHost(repo, ""))
            assertTrue(fora.exists())
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun isInsideFolderRestringeEscritaAoTrabalhoChamador() {
        assertTrue(Workspace.isInsideFolder("app", "/root/projetos/app"))
        assertTrue(Workspace.isInsideFolder("app", "/root/projetos/app/"))
        assertTrue(Workspace.isInsideFolder("app", "/root/projetos/app/src/main"))
        assertFalse(Workspace.isInsideFolder("app", "/root/projetos/app2"))
        assertFalse(Workspace.isInsideFolder("app", "/root/projetos/outro"))
        assertFalse(Workspace.isInsideFolder("app", "/root/projetos/app/../outro"))
        assertFalse(Workspace.isInsideFolder("app", "/root/projetos"))
        assertTrue(Workspace.isInsideFolder("", "/root/projetos"))
        assertTrue(Workspace.isInsideFolder("", "/root/projetos/qualquer"))
        assertFalse(Workspace.isInsideFolder("", "/root/projetos/../etc"))
    }

    @Test
    fun newCallTokenGeraTokensAleatoriosDe32Hex() {
        val a = TerminalService.newCallToken()
        val b = TerminalService.newCallToken()
        assertEquals(32, a.length)
        assertEquals(32, b.length)
        assertTrue(a.all { it in '0'..'9' || it in 'a'..'f' })
        assertNotEquals(a, b)
    }
}
