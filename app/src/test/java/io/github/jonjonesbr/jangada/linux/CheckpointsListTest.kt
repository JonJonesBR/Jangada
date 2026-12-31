package io.github.jonjonesbr.jangada.linux

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CheckpointsListTest {

    private val tmp = Files.createTempDirectory("jangada-pontos")
    private val rootfs: File = tmp.resolve("rootfs").toFile()

    @After
    fun tearDown() {
        Fs.deleteTree(tmp)
    }

    @Test
    fun listaIlegivelDevolveVazio() {
        // Uma pasta no lugar da lista: existe, é pequena, mas a leitura falha.
        File(rootfs, "root/.local/share/jangada/pontos/app.tsv").mkdirs()
        assertEquals(emptyList<Checkpoints.Point>(), Checkpoints.list(rootfs, "app"))
    }

    @Test
    fun semListaDevolveVazio() {
        assertEquals(emptyList<Checkpoints.Point>(), Checkpoints.list(rootfs, "app"))
    }
}
