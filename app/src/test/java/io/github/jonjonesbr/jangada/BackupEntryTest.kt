package io.github.jonjonesbr.jangada

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupEntryTest {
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
}
