package io.github.jonjonesbr.jangada.chat

import io.github.jonjonesbr.jangada.linux.Fs
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import org.json.JSONObject
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** O ACP do Command Code lista sessões locais, mas ainda não expõe session/delete. */
internal object CommandCodeHistory {
    private val projectKey = Regex("[a-z0-9-]+")
    private val sessionId = Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
    private val sidecars = listOf(
        ".meta.json", ".share.json", ".checkpoints.jsonl", ".prompts.jsonl",
        ".scheduled-tasks.json", ".v2.bak",
    )

    fun canDelete(id: String): Boolean = sessionId.matches(id)

    fun delete(linux: LinuxEnv, cwd: String, ids: List<String>): List<String> {
        val key = runCatching { resolveProjectKey(linux, cwd) }.getOrNull() ?: return emptyList()
        val rootfs = linux.rootfs.toPath()
        return ids.filter { id -> deleteIn(rootfs, cwd, key, id) }
    }

    private fun resolveProjectKey(linux: LinuxEnv, cwd: String): String? {
        // Usa o mesmo slugify do CLI, inclusive para acentos e camelCase.
        val script = """
            set -e
            cmd_path=${'$'}(type -P cmd)
            exec timeout -k 1s 5s node --input-type=module -e '
                import {realpathSync} from "node:fs";
                import {createRequire} from "node:module";
                import {pathToFileURL} from "node:url";
                const require = createRequire(realpathSync(process.argv[1]));
                const slug = await import(pathToFileURL(require.resolve("@sindresorhus/slugify")));
                console.log("jangada-project-key:" + (slug.default(process.argv[2]) || "root"));
            ' "${'$'}cmd_path" '${cwd.replace("'", "'\\''")}'
        """.trimIndent()
        var key: String? = null
        val status = linux.runBash(script) { line ->
            if (line.startsWith("jangada-project-key:")) key = line.substringAfter(':')
        }
        return key?.takeIf { status == 0 && projectKey.matches(it) }
    }

    internal fun deleteIn(rootfs: Path, cwd: String, key: String, id: String): Boolean = runCatching {
        if (!canDelete(id) || !projectKey.matches(key)) return false

        val data = rootfs.resolve("root/.commandcode")
        val project = data.resolve("projects").resolve(key)
        if (!Fs.isDir(rootfs) || !generateSequence(project) { it.parent }
                .takeWhile { it != rootfs }.all(Fs::isDir)
        ) return false
        val transcript = project.resolve("$id.jsonl")
        if (!Files.isRegularFile(transcript, NOFOLLOW_LINKS)) return false

        // Slugs podem coincidir. O cabeçalho v3 identifica a pasta original.
        val firstLine = Files.newInputStream(transcript, NOFOLLOW_LINKS).bufferedReader().useLines { lines ->
            lines.firstOrNull { it.isNotBlank() }
        } ?: return false
        val first = JSONObject(firstLine)
        if (first.optString("type") == "session" &&
            first.optString("cwd").trimEnd('/') != cwd.trimEnd('/')) return false

        val history = data.resolve("file-history")
        if (!Files.notExists(history, NOFOLLOW_LINKS) && !Fs.isDir(history)) return false
        val metadata = sidecars.map { project.resolve(id + it) }
        if (metadata.any(Fs::isDir)) return false

        // Mantém a conversa disponível para nova tentativa se a limpeza falhar.
        metadata.forEach { Files.deleteIfExists(it) }
        if (Fs.isDir(history)) Fs.deleteTree(history.resolve(id))
        Files.delete(transcript)
        true
    }.getOrDefault(false)
}
