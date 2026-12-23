package io.github.jonjonesbr.jangada

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SealedStreamTest {

    private val chunk = 64 * 1024
    private val header = 4 * 4 + 16
    private val sealedChunk = 1 + 4 + chunk + 16

    private fun seal(data: ByteArray, password: String = "segredo", finish: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        val sealed = SealedStream.seal(out, password)
        sealed.write(data)
        if (finish) sealed.close()
        return out.toByteArray()
    }

    private fun open(blob: ByteArray, password: String = "segredo"): ByteArray =
        SealedStream.open(ByteArrayInputStream(blob), password).readBytes()

    @Test
    fun voltaIgualEmQualquerTamanho() {
        for (size in listOf(0, 1, chunk - 1, chunk, chunk + 1, 3 * chunk + 7)) {
            val data = ByteArray(size) { (it * 31).toByte() }
            val blob = seal(data)
            assertArrayEquals("$size", data, open(blob))
            assertEquals(EncryptedBackup.Kind.COMPLETE, EncryptedBackup.kindOf(blob.copyOf(8)))
        }
    }

    @Test
    fun senhaErradaEAvisada() {
        assertThrows(SealedStream.WrongPassword::class.java) { open(seal(ByteArray(10)), "outra") }
    }

    @Test
    fun percebeArquivoCortadoAlteradoOuForaDeOrdem() {
        val data = ByteArray(3 * chunk) { (it / chunk).toByte() }
        val blob = seal(data)
        assertThrows(IOException::class.java) { open(blob.copyOf(blob.size - 1)) }
        // Cortado bem no fim de um pedaço: só o aviso de "último" denuncia.
        assertThrows(IOException::class.java) { open(blob.copyOf(header + sealedChunk)) }
        assertThrows(IOException::class.java) { open(seal(data, finish = false)) }

        val changed = blob.copyOf().also { it[header + sealedChunk + 100] = (it[header + sealedChunk + 100] + 1).toByte() }
        assertThrows(IOException::class.java) { open(changed) }

        val swapped = blob.copyOf()
        blob.copyInto(swapped, header, header + sealedChunk, header + 2 * sealedChunk)
        blob.copyInto(swapped, header + sealedChunk, header, header + sealedChunk)
        assertThrows(IOException::class.java) { open(swapped) }
    }

    @Test
    fun reconheceOTipoDoArquivo() {
        val device = EncryptedBackup.encrypt(EncryptedBackup.Payload(emptyMap(), emptyMap()), "segredo-comprido")
        assertEquals(EncryptedBackup.Kind.DEVICE, EncryptedBackup.kindOf(device.copyOf(8)))
        assertEquals(EncryptedBackup.Kind.PLAIN, EncryptedBackup.kindOf(byteArrayOf(0x1f, 0x8b.toByte(), 8, 0, 0, 0, 0, 0)))
        assertEquals(EncryptedBackup.Kind.PLAIN, EncryptedBackup.kindOf(ByteArray(0)))
    }

    @Test
    fun guardaOErroParaQuemRepassaOFluxo() {
        val stream = SealedStream.open(ByteArrayInputStream(seal(ByteArray(10)).copyOf(header + 20)), "segredo")
        assertFalse(stream.failure != null)
        assertThrows(IOException::class.java) { stream.readBytes() }
        assertTrue(stream.failure != null)
    }
}
