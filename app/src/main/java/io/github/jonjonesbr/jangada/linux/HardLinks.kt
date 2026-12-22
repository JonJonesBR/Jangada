package io.github.jonjonesbr.jangada.linux

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * Os "links duros" que o proot imita (--link2symlink): o arquivo vira um link simbólico para
 * `.l2s/.l2s.<nome>`, na raiz do Debian. Dentro do proot ele parece um arquivo comum; aqui no Android é
 * preciso achar o conteúdo. O git guarda assim boa parte dos objetos de um repositório: copiar ou mover
 * a pasta sem isto perderia commits.
 */
internal object HardLinks {
    const val PREFIX = ".l2s."
    private const val MAX_HOPS = 8

    /**
     * O arquivo de verdade por trás de [path], ou null se [path] é um link simbólico comum.
     * Lança IOException se é um link do proot e o conteúdo sumiu.
     */
    fun contentOf(path: Path, rootfs: File): Path? {
        if (!Files.isSymbolicLink(path)) return null
        var current = path
        for (hop in 0 until MAX_HOPS) {
            val target = Files.readSymbolicLink(current)
            if (target.fileName?.toString()?.startsWith(PREFIX) != true) {
                if (hop == 0) return null
                break
            }
            current = locate(current, target, rootfs) ?: break
            if (!Files.isSymbolicLink(current)) {
                if (Files.isRegularFile(current, NOFOLLOW_LINKS)) return current
                break
            }
        }
        throw IOException("conteúdo não encontrado: ${path.fileName}")
    }

    /** O destino pode estar gravado como caminho do Android, do Debian ou relativo; só vale dentro do Debian. */
    private fun locate(link: Path, target: Path, rootfs: File): Path? {
        val candidates = if (target.isAbsolute) {
            listOf(target, File(rootfs, target.toString().removePrefix("/")).toPath())
        } else {
            listOf(link.resolveSibling(target))
        }
        val root = rootfs.canonicalPath + File.separator
        return candidates.firstOrNull { candidate ->
            Fs.exists(candidate) && (candidate.parent.toFile().canonicalPath + File.separator).startsWith(root)
        }
    }

    /** Troca, em [folder], cada link do proot por uma cópia do conteúdo. Se algo falhar, nada se perde: lança IOException. */
    fun materialize(folder: Path, rootfs: File) {
        Files.walkFileTree(folder, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!attrs.isSymbolicLink) return FileVisitResult.CONTINUE
                val content = contentOf(file, rootfs) ?: return FileVisitResult.CONTINUE
                val copy = file.resolveSibling(".jangada-tmp-${System.nanoTime()}")
                try {
                    Files.copy(content, copy, StandardCopyOption.COPY_ATTRIBUTES, NOFOLLOW_LINKS)
                    Files.move(copy, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    Files.deleteIfExists(copy)
                }
                return FileVisitResult.CONTINUE
            }
        })
    }
}
