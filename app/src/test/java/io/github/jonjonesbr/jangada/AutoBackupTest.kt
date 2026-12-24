package io.github.jonjonesbr.jangada

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.OutputStream

class AutoBackupTest {
    @get:Rule
    val temp = TemporaryFolder()

    private inner class Folder : AutoBackup.Target {
        override fun list() = temp.root.listFiles().orEmpty().map { AutoBackup.Entry(it.name, it.path) }
        override fun create(name: String) = AutoBackup.Entry(name, File(temp.root, name).apply { createNewFile() }.path)
        override fun open(entry: AutoBackup.Entry): OutputStream = File(entry.id).outputStream()
        override fun read(entry: AutoBackup.Entry) = File(entry.id).inputStream()
        override fun delete(entry: AutoBackup.Entry) = check(File(entry.id).delete())
    }

    private fun names() = temp.root.list().orEmpty().sorted()

    @Test
    fun ficamSoOsUltimosEOQueNaoEDoAppNaoSai() {
        temp.newFile("jangada-backup-20260101-0000.tar.gz")
        temp.newFile("fotos.zip")
        for (day in 1..5) AutoBackup.save(Folder(), "2026120$day-0300") { it.write(day) }
        assertEquals(
            listOf(
                "fotos.zip", "jangada-auto-20261203-0300.tar.gz", "jangada-auto-20261204-0300.tar.gz",
                "jangada-auto-20261205-0300.tar.gz", "jangada-backup-20260101-0000.tar.gz",
            ),
            names(),
        )
    }

    @Test
    fun backupPelaMetadeSaiEOsAntigosFicam() {
        for (day in 1..3) AutoBackup.save(Folder(), "2026120$day-0300") { it.write(day) }
        val before = names()
        val marks = ArrayList<String?>()
        assertThrows(IOException::class.java) {
            AutoBackup.save(Folder(), "20261204-0300", writing = { marks += it }) {
                it.write(4)
                throw IOException("sem espaço")
            }
        }
        assertEquals(before, names())
        assertEquals("a metade fica anotada até ser apagada", 2, marks.size)
        assertEquals(null, marks.last())
    }

    @Test
    fun corrupcaoMesmoComTamanhoIgualOuParadaNaReleituraPreservaAntigos() {
        for (day in 1..3) AutoBackup.save(Folder(), "2026120$day-0300") { it.write(day) }
        val before = names()
        val corrupt = object : AutoBackup.Target by Folder() {
            override fun read(entry: AutoBackup.Entry) = byteArrayOf(5).inputStream()
        }
        assertThrows(IOException::class.java) { AutoBackup.save(corrupt, "20261204-0300") { it.write(4) } }
        assertEquals(before, names())
        assertThrows(IOException::class.java) {
            AutoBackup.save(Folder(), "20261204-0300", stopped = { true }) { it.write(4) }
        }
        assertEquals(before, names())
    }
}
