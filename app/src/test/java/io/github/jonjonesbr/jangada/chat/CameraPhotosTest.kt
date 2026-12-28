package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class CameraPhotosTest {

    private fun tempCache(): File = Files.createTempDirectory("cache-camera").toFile().apply { deleteOnExit() }

    @Test
    fun createTempCriaArquivoJpgExclusivoNaPastaCamera() {
        val cache = tempCache()
        val now = 1_767_000_000_000L
        val first = CameraPhotos.createTemp(cache, now)
        val second = CameraPhotos.createTemp(cache, now)

        assertTrue(first.exists() && first.isFile && first.length() == 0L)
        assertTrue(first.name.startsWith("foto-") && first.name.endsWith(".jpg"))
        assertEquals(File(cache, CameraPhotos.DIR), first.parentFile)
        assertNotEquals(first.name, second.name)
        assertTrue(second.exists())
    }

    @Test
    fun createTempLimpaSobrasAntigasEPreservaRecentes() {
        val cache = tempCache()
        val now = 1_767_000_000_000L
        val dir = CameraPhotos.dir(cache)
        val antiga = File(dir, "antiga.jpg").apply {
            writeText("velha")
            setLastModified(now - 25 * 60 * 60 * 1000L)
        }
        val recente = File(dir, "recente.jpg").apply {
            writeText("nova")
            setLastModified(now - 60 * 1000L)
        }

        CameraPhotos.createTemp(cache, now)

        assertFalse("sobra antiga deveria ser removida", antiga.exists())
        assertTrue("foto recente deveria permanecer", recente.exists())
    }

    @Test
    fun createTempRecusaPastaCameraComoLinkSimbolico() {
        val cache = tempCache()
        val fora = tempCache()
        Files.createSymbolicLink(File(cache, CameraPhotos.DIR).toPath(), fora.toPath())

        try {
            CameraPhotos.createTemp(cache)
            fail("deveria recusar pasta camera como link simbólico")
        } catch (_: IOException) {
            // Esperado.
        }
    }

    @Test
    fun resolveTempAceitaApenasArquivoDiretoNaPastaCamera() {
        val cache = tempCache()
        val valid = CameraPhotos.createTemp(cache)
        val fora = File(cache, "outro.jpg").apply { writeText("x") }
        val sub = File(File(cache, CameraPhotos.DIR), "sub").apply { mkdirs() }
        val aninhado = File(sub, "foto.jpg").apply { writeText("x") }
        val link = Files.createSymbolicLink(
            File(File(cache, CameraPhotos.DIR), "link.jpg").toPath(),
            fora.toPath(),
        ).toFile()

        assertEquals(valid.absolutePath, CameraPhotos.resolveTemp(cache, valid.absolutePath)?.absolutePath)
        assertNull(CameraPhotos.resolveTemp(cache, null))
        assertNull(CameraPhotos.resolveTemp(cache, "   "))
        assertNull(CameraPhotos.resolveTemp(cache, fora.absolutePath))
        assertNull(CameraPhotos.resolveTemp(cache, File(File(cache, CameraPhotos.DIR), "../outro.jpg").path))
        assertNull(CameraPhotos.resolveTemp(cache, aninhado.absolutePath))
        assertNull(CameraPhotos.resolveTemp(cache, link.absolutePath))
    }

    @Test
    fun deleteTempRemoveValidoENaoTocaForaDaPastaCamera() {
        val cache = tempCache()
        val valid = CameraPhotos.createTemp(cache).apply { writeText("foto") }
        val fora = File(cache, "preservar.txt").apply { writeText("importante") }

        CameraPhotos.deleteTemp(cache, valid.absolutePath)
        CameraPhotos.deleteTemp(cache, valid.absolutePath) // idempotente
        CameraPhotos.deleteTemp(cache, fora.absolutePath)

        assertFalse(valid.exists())
        assertTrue(fora.exists())
        assertEquals("importante", fora.readText())
    }
}
