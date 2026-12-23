package io.github.jonjonesbr.jangada

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Fluxo cifrado por senha para arquivos grandes (AES-256-GCM em pedaços de 64 KB). Cada pedaço é conferido
 * antes de ser entregue; o número dele vai no nonce e o aviso de "último" é autenticado, então cortar,
 * repetir ou trocar pedaços de lugar é percebido.
 */
internal object SealedStream {
    private const val CHUNK = 64 * 1024
    private const val TAG_BYTES = 16
    private const val SALT_BYTES = 16
    private const val ITERATIONS = 300_000

    /** A senha não abre este arquivo (ou o começo dele foi alterado). */
    class WrongPassword : IOException("senha errada")

    /** Formato desconhecido, conteúdo alterado ou arquivo cortado: quem mostra o erro escolhe o texto. */
    class Damaged(message: String, cause: Throwable? = null) : IOException(message, cause)

    /** Escreve em [out] depois do cabeçalho de [EncryptedBackup]. Quem chamou fecha [out]. */
    fun seal(out: OutputStream, password: String): OutputStream {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        DataOutputStream(out).apply {
            writeInt(EncryptedBackup.MAGIC)
            writeInt(EncryptedBackup.VERSION_STREAM)
            writeInt(ITERATIONS)
            writeInt(salt.size)
            write(salt)
            flush()
        }
        return Sealer(DataOutputStream(out), EncryptedBackup.deriveKey(password, salt, ITERATIONS))
    }

    fun open(input: InputStream, password: String): Opener {
        val data = DataInputStream(input)
        if (data.readInt() != EncryptedBackup.MAGIC || data.readInt() != EncryptedBackup.VERSION_STREAM) {
            throw Damaged("formato de backup inválido")
        }
        val iterations = data.readInt()
        val saltSize = data.readInt()
        if (iterations !in 10_000..2_000_000 || saltSize !in 8..64) throw Damaged("formato de backup inválido")
        val salt = ByteArray(saltSize).also { data.readFully(it) }
        return Opener(data, EncryptedBackup.deriveKey(password, salt, iterations))
    }

    private fun cipher(mode: Int, key: SecretKey, index: Long, last: Boolean): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            // A chave é só deste arquivo (sal aleatório): basta o nonce não se repetir dentro dele.
            init(mode, key, GCMParameterSpec(TAG_BYTES * 8, ByteBuffer.allocate(12).putInt(0).putLong(index).array()))
            updateAAD(byteArrayOf(if (last) 1 else 0))
        }

    private class Sealer(private val out: DataOutputStream, private val key: SecretKey) : OutputStream() {
        private val buffer = ByteArray(CHUNK)
        private var size = 0
        private var index = 0L
        private var closed = false

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (closed) throw IOException("fluxo fechado")
            var from = off
            var left = len
            while (left > 0) {
                if (size == CHUNK) flushChunk(last = false)
                val n = minOf(left, CHUNK - size)
                b.copyInto(buffer, size, from, from + n)
                size += n
                from += n
                left -= n
            }
        }

        private fun flushChunk(last: Boolean) {
            val sealed = cipher(Cipher.ENCRYPT_MODE, key, index++, last).doFinal(buffer, 0, size)
            out.writeByte(if (last) 1 else 0)
            out.writeInt(sealed.size)
            out.write(sealed)
            size = 0
        }

        /** Grava o último pedaço. Sem isto, o arquivo é recusado na leitura. Não fecha o destino. */
        override fun close() {
            if (closed) return
            closed = true
            flushChunk(last = true)
            out.flush()
        }
    }

    class Opener(private val input: DataInputStream, private val key: SecretKey) : InputStream() {
        private var chunk = ByteArray(0)
        private var position = 0
        private var index = 0L
        private var finished = false

        /** O primeiro erro de leitura. Quem repassa este fluxo a outro processo confere aqui, porque o tar só vê um arquivo cortado. */
        var failure: IOException? = null
            private set

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (position == chunk.size) {
                if (finished) return -1
                next()
            }
            val n = minOf(len, chunk.size - position)
            chunk.copyInto(b, off, position, position + n)
            position += n
            return n
        }

        private fun next() {
            failure?.let { throw it }
            try {
                val last = input.readByte().toInt() == 1
                val size = input.readInt()
                if (size !in TAG_BYTES..CHUNK + TAG_BYTES) throw Damaged("backup corrompido")
                val sealed = ByteArray(size).also { input.readFully(it) }
                chunk = cipher(Cipher.DECRYPT_MODE, key, index, last).doFinal(sealed)
                position = 0
                index++
                finished = last
            } catch (e: GeneralSecurityException) {
                throw (if (index == 0L) WrongPassword() else Damaged("backup corrompido", e)).also { failure = it }
            } catch (e: EOFException) {
                throw Damaged("backup incompleto", e).also { failure = it }
            } catch (e: IOException) {
                failure = e
                throw e
            }
        }

        override fun close() = input.close()
    }
}
