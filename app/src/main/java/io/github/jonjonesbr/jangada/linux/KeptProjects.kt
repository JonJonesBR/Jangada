package io.github.jonjonesbr.jangada.linux

import io.github.jonjonesbr.jangada.chat.Attachments
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Guarda ~/projetos fora do Debian enquanto ele é apagado e reinstalado. A pasta guardada só some depois
 * que tudo voltou: se o app fechar no meio, a próxima preparação continua de onde parou.
 */
internal class KeptProjects(filesDir: File) {
    private val kept: Path = File(filesDir, "projetos-guardados").toPath()

    /** Tira ~/projetos do Debian. Se falhar, devolve o que já tinha saído e lança IOException: nada pode ser apagado. */
    @Throws(IOException::class)
    fun stash(rootfs: File) {
        val projects = projectsIn(rootfs)
        if (!Fs.isDir(projects)) return
        try {
            HardLinks.materialize(projects, rootfs)
            if (!Fs.exists(kept)) {
                Files.move(projects, kept, StandardCopyOption.ATOMIC_MOVE)
            } else {
                merge(projects, kept)
            }
        } catch (e: IOException) {
            runCatching { restore(rootfs) }
            throw e
        }
    }

    /** Põe os projetos guardados de volta em [rootfs]. Não faz nada se não há o que voltar. */
    @Throws(IOException::class)
    fun restore(rootfs: File) {
        if (!Fs.isDir(kept)) return
        val projects = projectsIn(rootfs)
        Files.createDirectories(projects.parent)
        if (Fs.exists(projects)) merge(kept, projects) else Files.move(kept, projects, StandardCopyOption.ATOMIC_MOVE)
    }

    /** Apaga o que estiver guardado (o usuário escolheu apagar tudo). */
    fun discard() = Fs.deleteTree(kept)

    /** Move o conteúdo de [from] para [to] sem substituir nada: nome repetido ganha um número. */
    private fun merge(from: Path, to: Path) {
        val children = Files.newDirectoryStream(from).use { it.toList() }
        for (child in children) {
            val name = child.fileName.toString()
            val target = to.resolve(name)
            when {
                !Fs.exists(target) -> Files.move(child, target, StandardCopyOption.ATOMIC_MOVE)
                name == Attachments.DIR && Fs.isDir(child) && Fs.isDir(target) -> merge(child, target)
                else -> Files.move(child, freeName(to, name), StandardCopyOption.ATOMIC_MOVE)
            }
        }
        Files.delete(from)
    }

    private fun freeName(folder: Path, name: String): Path =
        generateSequence(2) { it + 1 }.map { folder.resolve("$name-$it") }.first { !Fs.exists(it) }

    private fun projectsIn(rootfs: File): Path = File(rootfs, "root/${LinuxEnv.WORKSPACE}").toPath()
}
