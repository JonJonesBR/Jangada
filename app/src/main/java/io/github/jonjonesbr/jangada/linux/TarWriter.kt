package io.github.jonjonesbr.jangada.linux

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission

/**
 * Escreve um .tar (formato GNU) de uma pasta do Debian, sem precisar que o Debian funcione. Não segue
 * links simbólicos; os links duros que o proot imita entram com o conteúdo (ver [HardLinks]). Não fecha [out].
 */
internal class TarWriter(private val out: OutputStream, private val rootfs: File) {

    /** Arquivos que não deu para ler: ficam fora do backup, e quem chamou avisa. */
    val unreadable = ArrayList<String>()
    var entries = 0
        private set

    /** Grava [base]/[start] ("" = a pasta inteira, com nomes "./...") sem o que [excluded] recusar. */
    fun add(base: Path, start: String, excluded: (relative: String, name: String) -> Boolean) {
        val first = if (start.isEmpty()) base else base.resolve(start)
        Files.walkFileTree(first, object : SimpleFileVisitor<Path>() {
            private fun nameOf(path: Path): String {
                val relative = base.relativize(path).toString()
                return if (start.isNotEmpty()) relative else if (relative.isEmpty()) "." else "./$relative"
            }

            private fun skip(path: Path): Boolean {
                if (path == base) return false
                val name = path.fileName.toString()
                return name.startsWith(HardLinks.PREFIX) || excluded(base.relativize(path).toString(), name)
            }

            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (skip(dir)) return FileVisitResult.SKIP_SUBTREE
                header(nameOf(dir) + "/", '5', mode(dir, DIR_MODE), 0, attrs.lastModifiedTime().toMillis() / 1000)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (skip(file)) return FileVisitResult.CONTINUE
                val name = nameOf(file)
                val seconds = attrs.lastModifiedTime().toMillis() / 1000
                when {
                    attrs.isRegularFile -> file(name, file, attrs.size(), seconds)
                    attrs.isSymbolicLink -> {
                        val content = try {
                            HardLinks.contentOf(file, rootfs)
                        } catch (_: IOException) {
                            unreadable += name
                            return FileVisitResult.CONTINUE
                        }
                        if (content != null) {
                            file(name, content, Files.size(content), seconds)
                        } else {
                            header(name, '2', LINK_MODE, 0, seconds, Files.readSymbolicLink(file).toString())
                        }
                    }
                    // Soquetes e filas não têm conteúdo para guardar.
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                // Arquivo apagado durante a leitura não conta como perda.
                if (Fs.exists(file) && !skip(file)) unreadable += nameOf(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) unreadable += nameOf(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    /** Fecha o tar com os dois blocos vazios. */
    fun finish() {
        out.write(ByteArray(BLOCK * 2))
        out.flush()
    }

    private fun file(name: String, content: Path, size: Long, seconds: Long) {
        // Abre antes do cabeçalho: um arquivo ilegível não pode deixar o tar pela metade.
        val input = try {
            Files.newInputStream(content, NOFOLLOW_LINKS)
        } catch (_: IOException) {
            unreadable += name
            return
        }
        input.use {
            header(name, '0', mode(content, FILE_MODE), size, seconds)
            val buffer = ByteArray(BUFFER)
            var left = size
            while (left > 0) {
                val read = try {
                    it.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                } catch (_: IOException) {
                    unreadable += name
                    -1
                }
                if (read < 0) break
                out.write(buffer, 0, read)
                left -= read
            }
            // O arquivo encolheu durante a leitura: completa com zeros, como o tar.
            if (left > 0) buffer.fill(0)
            while (left > 0) {
                val n = minOf(buffer.size.toLong(), left).toInt()
                out.write(buffer, 0, n)
                left -= n
            }
            padding(size)
        }
    }

    private fun header(name: String, type: Char, mode: Int, size: Long, seconds: Long, link: String = "") {
        entries++
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val linkBytes = link.toByteArray(Charsets.UTF_8)
        if (linkBytes.size > NAME_BYTES) longRecord('K', linkBytes)
        if (nameBytes.size > NAME_BYTES) longRecord('L', nameBytes)
        block(nameBytes, type, mode, size, seconds, linkBytes)
    }

    /** Nome comprido no formato GNU: um registro só com ele, antes do cabeçalho de verdade. */
    private fun longRecord(type: Char, bytes: ByteArray) {
        val size = bytes.size + 1L
        block("././@LongLink".toByteArray(), type, 0, size, 0, ByteArray(0))
        out.write(bytes)
        out.write(0)
        padding(size)
    }

    private fun block(name: ByteArray, type: Char, mode: Int, size: Long, seconds: Long, link: ByteArray) {
        val header = ByteArray(BLOCK)
        name.copyInto(header, 0, 0, minOf(name.size, NAME_BYTES))
        octal(header, 100, 8, mode.toLong())
        octal(header, 108, 8, 0)
        octal(header, 116, 8, 0)
        octal(header, 124, 12, size)
        octal(header, 136, 12, seconds.coerceAtLeast(0))
        header[156] = type.code.toByte()
        link.copyInto(header, 157, 0, minOf(link.size, NAME_BYTES))
        "ustar  ".toByteArray().copyInto(header, 257)
        "root".toByteArray().copyInto(header, 265)
        "root".toByteArray().copyInto(header, 297)
        header.fill(' '.code.toByte(), 148, 156)
        val sum = header.sumOf { it.toInt() and 0xFF }
        octal(header, 148, 7, sum.toLong())
        header[154] = 0
        out.write(header)
    }

    private fun octal(header: ByteArray, offset: Int, length: Int, value: Long) {
        val digits = value.toString(8).padStart(length - 1, '0')
        if (digits.length < length) {
            digits.toByteArray().copyInto(header, offset)
            return
        }
        // Não cabe em octal (arquivo de 8 GB ou mais): binário, como o GNU tar.
        var rest = value
        for (i in offset + length - 1 downTo offset) {
            header[i] = (rest and 0xFF).toByte()
            rest = rest shr 8
        }
        header[offset] = (header[offset].toInt() or 0x80).toByte()
    }

    private fun padding(size: Long) {
        val rest = ((BLOCK - size % BLOCK) % BLOCK).toInt()
        if (rest > 0) out.write(ByteArray(rest))
    }

    private fun mode(path: Path, fallback: Int): Int = runCatching {
        Files.getPosixFilePermissions(path, NOFOLLOW_LINKS).fold(0) { bits, permission -> bits or PERMISSION_BITS.getValue(permission) }
    }.getOrDefault(fallback)

    private companion object {
        const val BLOCK = 512
        const val NAME_BYTES = 100
        const val BUFFER = 64 * 1024
        const val DIR_MODE = 0b111_101_101
        const val FILE_MODE = 0b110_100_100
        const val LINK_MODE = 0b111_111_111

        /** OWNER_READ é o bit mais alto dos nove, e a ordem da enumeração é a mesma do Unix. */
        val PERMISSION_BITS = PosixFilePermission.values().associateWith { 1 shl (8 - it.ordinal) }
    }
}
