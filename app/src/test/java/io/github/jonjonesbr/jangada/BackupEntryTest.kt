package io.github.jonjonesbr.jangada

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BackupEntryTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Nomes dentro do .tar.gz, lidos pelo tar do sistema. */
    private fun saved(everything: Boolean): Set<String> {
        val rootfs = tmp.newFolder()
        for (path in listOf("a.txt", "node_modules/x/y.js", "api/.venv/bin/python", "api/main.py")) {
            File(rootfs, "root/projetos/app/$path").apply { parentFile!!.mkdirs() }.writeText("x")
        }
        val archive = tmp.newFile()
        val result = archive.outputStream().use { Backup.writeArchive(rootfs, it, everything) }
        assertEquals(emptyList<String>(), result.unreadable)
        val tar = ProcessBuilder("tar", "-tzf", archive.path).redirectErrorStream(true).start()
        val names = tar.inputStream.bufferedReader().readLines()
        assertEquals(names.joinToString("\n"), 0, tar.waitFor())
        return names.filterNot { it.endsWith("/") }.map { it.removePrefix("./") }.toSet()
    }

    @Test fun pastasDeDependenciasFicamForaDosDoisBackups() {
        val expected = setOf("projetos/app/a.txt", "projetos/app/api/main.py")
        assertEquals(expected, saved(everything = false))
        assertEquals(expected, saved(everything = true))
    }

    @Test fun entradaNormalPassa() {
        assertNull(Backup.unsafeEntry("-rw-r--r-- root/root 12 2026-12-14 12:00 projetos/a.txt"))
    }

    @Test fun caminhoAbsolutoEPontoPontoSaoRecusados() {
        assertEquals("/etc/passwd", Backup.unsafeEntry("-rw-r--r-- root/root 1 2026-12-14 12:00 /etc/passwd"))
        assertEquals("a/../../x", Backup.unsafeEntry("-rw-r--r-- root/root 1 2026-12-14 12:00 a/../../x"))
    }

    @Test fun linkSimbolicoRelativoPassa() {
        assertNull(Backup.unsafeEntry("lrwxrwxrwx root/root 0 2026-12-14 12:00 projetos/l -> ../x"))
    }

    @Test fun linkFisicoParaForaERecusado() {
        assertEquals("a", Backup.unsafeEntry("hrwxr-xr-x root/root 0 2026-12-14 12:00 a link to /etc/passwd"))
    }

    @Test fun entradasNoLinkCelularSaoRecusadasMesmoComPontoBarra() {
        assertEquals("celular", Backup.unsafeEntry("drwxr-xr-x root/root 0 2026-12-14 12:00 celular"))
        assertEquals("./celular", Backup.unsafeEntry("lrwxrwxrwx root/root 0 2026-12-14 12:00 ./celular -> /tmp"))
        assertEquals("././celular", Backup.unsafeEntry("-rw-r--r-- root/root 1 2026-12-14 12:00 ././celular"))
        assertEquals("././celular/foto.jpg", Backup.unsafeEntry("-rw-r--r-- root/root 1 2026-12-14 12:00 ././celular/foto.jpg"))
        assertEquals("a", Backup.unsafeEntry("hrwxr-xr-x root/root 0 2026-12-14 12:00 a link to ././celular/x"))
        assertNull(Backup.unsafeEntry("-rw-r--r-- root/root 12 2026-12-14 12:00 projetos/celular/a.txt"))
    }
}
