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

/** Expiração dos anexos copiados pelo app e das conversas locais dos agentes. */
internal object DataRetention {
    private val transcriptName =
        Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}\\.jsonl")
    private val attachmentPath = "root/${LinuxEnv.WORKSPACE}/${Attachments.DIR}"
    private const val CLAUDE_PROJECTS = "root/.claude/projects"
    private const val AGY_CONVERSATIONS = "root/.gemini/antigravity-cli/conversations"
    private const val AGY_BRAIN = "root/.gemini/antigravity-cli/brain"
    private const val CODEX_SESSIONS = "root/.codex/sessions"
    private const val CODEX_ARCHIVED = "root/.codex/archived_sessions"
    private const val HERMES_SESSIONS = "root/.hermes/sessions"
    private const val OMP_SESSIONS = "root/.omp/agent/sessions"
    private const val PI_SESSIONS = "root/.pi/agent/sessions"
    private const val OPENCODE_STORAGE = "root/.local/share/opencode/storage"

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
        cleanAntigravity(rootfs, cutoff, cancelled)
        cleanTreeFiles(rootfs, CODEX_SESSIONS, cutoff, cancelled) { it.endsWith(".jsonl") }
        cleanFlatFiles(rootfs, CODEX_ARCHIVED, cutoff, cancelled) { it.endsWith(".jsonl") }
        cleanFlatFiles(rootfs, HERMES_SESSIONS, cutoff, cancelled) { it.endsWith(".json") || it.endsWith(".jsonl") }
        cleanTreeFiles(rootfs, OMP_SESSIONS, cutoff, cancelled) { true }
        cleanTreeFiles(rootfs, PI_SESSIONS, cutoff, cancelled) { true }
        cleanTreeFiles(rootfs, OPENCODE_STORAGE, cutoff, cancelled) { true }
    }

    /** Conversas do Antigravity (conversations/<id>.pb + brain/<id>/) só expiram quando ambos estão antigos. */
    private fun cleanAntigravity(rootfs: File, cutoff: Long, cancelled: () -> Boolean) {
        val convsDir = directory(rootfs, AGY_CONVERSATIONS)
        val brainDir = directory(rootfs, AGY_BRAIN)
        val ids = LinkedHashSet<String>()
        for (file in convsDir?.listFiles().orEmpty()) {
            if (file.name.endsWith(".pb")) ids.add(file.name.removeSuffix(".pb"))
        }
        for (entry in brainDir?.listFiles().orEmpty()) {
            if (Fs.isDir(entry.toPath())) ids.add(entry.name)
        }
        for (id in ids) {
            if (cancelled()) return
            if (id.isEmpty() || '/' in id || id == "." || id == "..") continue
            runCatching {
                val convFile = convsDir?.resolve("$id.pb")
                val brainEntry = brainDir?.resolve(id)
                val convExists = convFile != null && Fs.exists(convFile.toPath())
                val brainExists = brainEntry != null && Fs.exists(brainEntry.toPath())
                if (!convExists && !brainExists) return@runCatching
                if (convExists && !oldFile(convFile!!, cutoff)) return@runCatching
                if (brainExists && !oldTree(brainEntry!!.toPath(), cutoff, cancelled)) return@runCatching
                if (cancelled()) return@runCatching
                if (convExists && directory(rootfs, AGY_CONVERSATIONS) != null && oldFile(convFile!!, cutoff)) {
                    Files.deleteIfExists(convFile.toPath())
                }
                if (brainExists && directory(rootfs, AGY_BRAIN) != null && !cancelled()) {
                    Fs.deleteTree(brainEntry!!.toPath()) { !cancelled() }
                }
            }
        }
    }

    /** Remove arquivos regulares antigos diretamente em [relative] que passem em [matches]. */
    private fun cleanFlatFiles(
        rootfs: File,
        relative: String,
        cutoff: Long,
        cancelled: () -> Boolean,
        matches: (String) -> Boolean,
    ) {
        val dir = directory(rootfs, relative) ?: return
        for (file in dir.listFiles().orEmpty()) {
            if (cancelled()) return
            if (!matches(file.name)) continue
            runCatching {
                if (directory(rootfs, relative) != null && oldFile(file, cutoff) && !cancelled()) {
                    Files.deleteIfExists(file.toPath())
                }
            }
        }
    }

    /** Remove arquivos regulares antigos em [relative] e subpastas (sem seguir links), limpando subpastas vazias. */
    private fun cleanTreeFiles(
        rootfs: File,
        relative: String,
        cutoff: Long,
        cancelled: () -> Boolean,
        matches: (String) -> Boolean,
    ) {
        val root = directory(rootfs, relative) ?: return
        val stack = ArrayDeque<File>()
        val visitedDirs = ArrayList<File>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            if (cancelled()) return
            val dir = stack.removeLast()
            if (dir != root) visitedDirs.add(dir)
            for (entry in dir.listFiles().orEmpty()) {
                if (cancelled()) return
                val path = entry.toPath()
                if (Fs.isDir(path)) {
                    stack.add(entry)
                } else if (matches(entry.name)) {
                    runCatching {
                        if (oldFile(entry, cutoff) && !cancelled()) Files.deleteIfExists(path)
                    }
                }
            }
        }
        for (dir in visitedDirs.asReversed()) {
            if (cancelled()) return
            runCatching {
                if (Fs.isDir(dir.toPath()) && dir.list().isNullOrEmpty()) Files.deleteIfExists(dir.toPath())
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
