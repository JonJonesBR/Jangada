package io.github.jonjonesbr.jangada.linux

import io.github.jonjonesbr.jangada.chat.Attachments
import io.github.jonjonesbr.jangada.chat.ChatHistory
import java.io.File
import java.io.IOException
import java.io.InputStream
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

    data class AttachmentFile(val name: String, val bytes: Long, val modifiedAt: Long) {
        val guestPath: String get() = "/$attachmentPath/$name"
    }

    fun listAttachments(rootfs: File): List<AttachmentFile> =
        directory(rootfs, attachmentPath)?.listFiles().orEmpty()
            .mapNotNull { attachmentFile(it) }
            .sortedByDescending { it.bytes }

    fun openAttachment(rootfs: File, entry: AttachmentFile): InputStream {
        val file = findAttachment(rootfs, entry) ?: throw IOException("Attachment changed or disappeared")
        return Files.newInputStream(file.toPath(), NOFOLLOW_LINKS)
    }

    fun deleteAttachments(
        rootfs: File,
        files: List<AttachmentFile>,
        protectedAttachments: Set<String>,
        cancelled: () -> Boolean,
    ): Long {
        var deleted = 0L
        for (entry in files) {
            if (cancelled()) break
            if (entry.guestPath in protectedAttachments) continue
            val file = findAttachment(rootfs, entry) ?: continue
            if (cancelled()) break
            if (runCatching { Files.deleteIfExists(file.toPath()) }.getOrDefault(false)) deleted++
        }
        return deleted
    }

    private fun findAttachment(rootfs: File, entry: AttachmentFile): File? {
        if (entry.name.isEmpty() || '/' in entry.name) return null
        val file = directory(rootfs, attachmentPath)?.resolve(entry.name) ?: return null
        return file.takeIf { attachmentFile(it) == entry }
    }

    private fun attachmentFile(file: File): AttachmentFile? = runCatching {
        val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (attrs.isRegularFile) AttachmentFile(file.name, attrs.size(), attrs.lastModifiedTime().toMillis()) else null
    }.getOrNull()

    fun clean(
        rootfs: File,
        now: Long,
        attachmentDays: Int,
        claudeDays: Int,
        protectedAttachments: Set<String>,
        onClaudeDeleted: (String) -> Unit = {},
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
                        if (ChatHistory.deleteIn(dir, id, canDelete = { !cancelled() })) onClaudeDeleted(id)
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
