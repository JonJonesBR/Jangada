package io.github.jonjonesbr.jangada.linux

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE

/** Um arquivo aberto para copiar inteiro (qualquer tipo e tamanho). Quem recebe fecha o [input]. */
class FileContent(val input: InputStream, val size: Long)

/** Ações em arquivos de um projeto, sem atravessar links simbólicos. */
internal class ProjectFiles(private val rootfs: File, private val project: String) {
    data class Entry(val name: String, val directory: Boolean)

    fun list(folder: List<String>): List<Entry> = Files.newDirectoryStream(directory(folder)).use { entries ->
        entries.map { Entry(it.fileName.toString(), Fs.isDir(it)) }
            .sortedWith(compareByDescending<Entry> { it.directory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    fun create(folder: List<String>, name: String, isDirectory: Boolean) {
        val path = directory(folder).resolve(nameChecked(name))
        if (isDirectory) Files.createDirectory(path) else Files.createFile(path)
    }

    fun rename(folder: List<String>, old: String, new: String) {
        val parent = directory(folder)
        Files.move(parent.resolve(nameChecked(old)), parent.resolve(nameChecked(new)))
    }

    fun delete(folder: List<String>, name: String) {
        Fs.deleteTree(directory(folder).resolve(nameChecked(name)))
    }

    /** Null para arquivos grandes, binários ou links, que não abrem no editor de texto. */
    fun read(folder: List<String>, name: String): String? {
        val file = directory(folder).resolve(nameChecked(name))
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return null
        val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(MAX_TEXT_BYTES + 1)
            var size = 0
            while (size < buffer.size) {
                val count = input.read(buffer, size, buffer.size - size)
                if (count < 0) break
                size += count
            }
            if (size > MAX_TEXT_BYTES) return null
            buffer.copyOf(size)
        }
        val decoded = runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }.getOrNull()
        return decoded?.takeUnless { '\u0000' in it }
    }

    /** Abre o arquivo para leitura. Pasta, link ou arquivo que sumiu: [IOException]. */
    fun open(folder: List<String>, name: String): FileContent {
        val file = directory(folder).resolve(nameChecked(name))
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw IOException("Not a regular file")
        val size = Files.size(file)
        return FileContent(Files.newInputStream(file, NOFOLLOW_LINKS), size)
    }

    fun save(folder: List<String>, name: String, original: String, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_TEXT_BYTES) throw TextTooLarge()
        val parent = directory(folder)
        val target = parent.resolve(nameChecked(name))
        val tmp = Files.createTempFile(parent, ".jangada-edit-", ".tmp")
        try {
            Files.write(tmp, bytes, WRITE, TRUNCATE_EXISTING, NOFOLLOW_LINKS)
            if (read(folder, name) != original) throw FileChanged()
            Files.setPosixFilePermissions(tmp, Files.getPosixFilePermissions(target, NOFOLLOW_LINKS))
            Files.move(tmp, target, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    private fun directory(folder: List<String>): Path {
        if (!Workspace.isListable(project)) throw IOException("Invalid project")
        var path = rootfs.toPath()
        if (!Fs.isDir(path)) throw IOException("Invalid root directory")
        for (name in listOf("root", LinuxEnv.WORKSPACE, project) + folder) {
            path = path.resolve(nameChecked(name))
            if (!Fs.isDir(path)) throw IOException("Not a project directory")
        }
        return path
    }

    class FileChanged : IOException()
    class TextTooLarge : IOException()

    companion object {
        const val MAX_TEXT_BYTES = 256 * 1024

        fun validName(name: String) = name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\u0000' !in name

        private fun nameChecked(name: String): String {
            require(validName(name))
            return name
        }
    }
}
