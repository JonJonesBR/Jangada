package io.github.jonjonesbr.jangada.linux

import io.github.jonjonesbr.jangada.chat.Attachments
import io.github.jonjonesbr.jangada.chat.ChatHistory
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.TimeUnit

/** Expiração dos anexos copiados pelo app e das conversas locais do Claude. */
internal object DataRetention {
    private val transcriptName =
        Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}\\.jsonl")
    private val attachmentPath = "root/${LinuxEnv.WORKSPACE}/${Attachments.DIR}"
    private const val CLAUDE_PROJECTS = "root/.claude/projects"

    fun clean(
        rootfs: File,
        now: Long,
        attachmentDays: Int,
        claudeDays: Int,
        protectedAttachments: Set<String>,
        cancelled: () -> Boolean,
    ) {
        if (attachmentDays > 0 && !cancelled()) {
            val cutoff = now - TimeUnit.DAYS.toMillis(attachmentDays.toLong())
            val dir = directory(rootfs, attachmentPath)
            for (file in dir?.listFiles().orEmpty()) {
                if (cancelled()) return
                if ("/$attachmentPath/${file.name}" in protectedAttachments) continue
                runCatching {
                    if (directory(rootfs, attachmentPath) != null && oldFile(file, cutoff) && !cancelled()) {
                        Files.deleteIfExists(file.toPath())
                    }
                }
            }
        }
        if (claudeDays <= 0 || cancelled()) return
        val cutoff = now - TimeUnit.DAYS.toMillis(claudeDays.toLong())
        val projects = directory(rootfs, CLAUDE_PROJECTS)
        for (project in projects?.listFiles().orEmpty()) {
            if (cancelled()) return
            val relative = "$CLAUDE_PROJECTS/${project.name}"
            val dir = directory(rootfs, relative) ?: continue
            for (file in dir.listFiles().orEmpty()) {
                if (cancelled()) return
                if (!transcriptName.matches(file.name)) continue
                runCatching {
                    if (!oldFile(file, cutoff)) return@runCatching
                    val id = file.name.removeSuffix(".jsonl")
                    if (oldTree(dir.resolve(id).toPath(), cutoff, cancelled) &&
                        directory(rootfs, relative) != null && oldFile(file, cutoff) && !cancelled()
                    ) {
                        ChatHistory.deleteIn(dir, id, canDelete = { !cancelled() })
                    }
                }
            }
        }
    }

    /** Confere cada ancestral dentro do rootfs antes de listar ou excluir. */
    private fun directory(rootfs: File, relative: String): File? {
        var dir = rootfs
        if (!Fs.isDir(dir.toPath())) return null
        for (name in relative.split('/')) {
            dir = dir.resolve(name)
            if (!Fs.isDir(dir.toPath())) return null
        }
        return dir
    }

    private fun oldFile(file: File, cutoff: Long): Boolean {
        val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        return attrs.isRegularFile && attrs.lastModifiedTime().toMillis() < cutoff
    }

    /** Conversa e pasta irmã só expiram juntas, quando todo o conteúdo ainda é antigo. */
    private fun oldTree(path: Path, cutoff: Long, cancelled: () -> Boolean): Boolean {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return true
        if (!Fs.isDir(path)) return false
        return Files.walk(path).use { entries ->
            entries.allMatch { entry ->
                if (cancelled()) return@allMatch false
                val attrs = Files.readAttributes(entry, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                (attrs.isDirectory || attrs.isRegularFile) && attrs.lastModifiedTime().toMillis() < cutoff
            }
        }
    }
}
