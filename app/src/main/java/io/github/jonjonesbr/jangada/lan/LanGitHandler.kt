package io.github.jonjonesbr.jangada.lan

import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.linux.Fs
import io.github.jonjonesbr.jangada.linux.Git
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Projects
import io.github.jonjonesbr.jangada.linux.Workspace
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

/** Operações git do painel LAN; rodam fora da thread principal. */
internal class LanGitHandler(private val service: TerminalService) {

    private fun gitCwd(folder: String): Pair<LinuxEnv, String>? {
        val linux = LinuxEnv(service)
        if (!linux.isReady) return null
        val clean = Workspace.existing(linux.rootfs, folder)
        return linux to Workspace.path(clean)
    }

    /**
     * Caminho relativo de um arquivo do projeto, ou null se ele puder sair da pasta: absoluto,
     * com ".."/"." ou com qualquer trecho que seja link simbólico. O diff não pode ler
     * `/root/.claude.json` nem seguir um link do repositório para fora dele.
     */
    private fun safeDiffPath(linux: LinuxEnv, cwd: String, path: String): String? {
        if (path.length > 4096 || path.startsWith("/") || '\u0000' in path) return null
        val parts = path.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        var host = Workspace.hostPath(linux.rootfs, cwd)
        for ((index, part) in parts.withIndex()) {
            host = File(host, part)
            if (Files.isSymbolicLink(host.toPath())) return null
            if (index < parts.lastIndex && !Fs.isDir(host.toPath())) return null
        }
        return path
    }

    fun gitStatus(folder: String): JSONObject {
        val (linux, cwd) = gitCwd(folder) ?: return JSONObject()
            .put("ok", false)
            .put("error", "linux_not_ready")
        val inside = Git.run(linux, cwd, "rev-parse", "--is-inside-work-tree")
        if (inside.code != 0) {
            return JSONObject()
                .put("ok", true)
                .put("isRepo", false)
                .put("branch", JSONObject.NULL)
                .put("changes", JSONArray())
        }
        val branch = Git.branchName(Git.run(linux, cwd, "symbolic-ref", "-q", "--short", "HEAD"))
        val statusRes = Git.status(linux, cwd)
        val list = statusChanges(statusRes)
        val arr = JSONArray()
        for (c in list) {
            arr.put(
                JSONObject()
                    .put("path", c.path)
                    .put("code", c.code)
                    .put("from", c.from ?: JSONObject.NULL)
                    .put("isUntrackedDir", c.isUntrackedDir),
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("isRepo", true)
            .put("branch", branch ?: JSONObject.NULL)
            .put("changes", arr)
            .put("cut", statusRes.cut)
    }

    fun gitDiff(folder: String, path: String?): JSONObject {
        val (linux, cwd) = gitCwd(folder) ?: return JSONObject()
            .put("ok", false)
            .put("error", "linux_not_ready")
        val safePath = if (path.isNullOrBlank()) null else safeDiffPath(linux, cwd, path)
        if (!path.isNullOrBlank() && safePath == null) {
            return JSONObject().put("ok", false).put("error", "invalid_path")
        }
        val res = if (safePath == null) {
            val head = Git.run(linux, cwd, "diff", "HEAD")
            if (head.code == 0) head else Git.run(linux, cwd, "diff")
        } else {
            val head = Git.run(linux, cwd, "diff", "HEAD", "--", safePath)
            if (head.code == 0 && head.output.isNotBlank()) {
                head
            } else {
                val cached = Git.run(linux, cwd, "diff", "--cached", "--", safePath)
                if (cached.code == 0 && cached.output.isNotBlank()) {
                    cached
                } else {
                    Git.run(linux, cwd, "diff", "--no-index", "--", "/dev/null", safePath)
                }
            }
        }
        return JSONObject()
            .put("ok", true)
            .put("diff", res.shown)
            .put("cut", res.cut)
    }

    /** Commit das mudanças em [paths] (null = todas). Os caminhos são conferidos no status de agora. */
    fun gitCommit(folder: String, message: String, paths: Set<String>?): JSONObject {
        val (linux, cwd) = gitCwd(folder) ?: return JSONObject()
            .put("ok", false)
            .put("output", service.getString(R.string.lan_error_linux_not_ready))
            .put("identityMissing", false)
        val selected = paths?.let { chosen ->
            val status = Git.status(linux, cwd)
            if (status.code != 0) {
                return JSONObject().put("ok", false).put("output", status.shown).put("identityMissing", false)
            }
            statusChanges(status).filter { it.path in chosen }
        }
        if (paths != null && selected?.size != paths.size) {
            return JSONObject().put("ok", false).put("error", "changes_moved").put("output", "").put("identityMissing", false)
        }
        val commitRes = Git.commit(linux, cwd, message.trim(), selected)
        return commitResponse(commitRes, service.getString(R.string.changes_identity))
    }

    fun gitSync(folder: String, action: String): JSONObject {
        val (linux, cwd) = gitCwd(folder) ?: return JSONObject()
            .put("ok", false)
            .put("output", service.getString(R.string.lan_error_linux_not_ready))
        val res = Git.run(linux, cwd, *syncCommand(action))
        val hint = syncHintRes(action, res.code, res.output)?.let { service.getString(it) }
        return syncResponse(res, hint)
    }

    internal companion object {
        /** `pull` só avança a branch, nunca junta sozinho, como em Mudanças. */
        fun syncCommand(action: String): Array<String> =
            if (action == "pull") Projects.SAFE_NETWORK + arrayOf("pull", "--ff-only")
            else Projects.SAFE_NETWORK + arrayOf(action)

        /** Descarta a última entrada quando a saída cortada pode tê-la deixado pela metade. */
        fun statusChanges(status: Git.Result): List<Git.Change> {
            val parsed = Git.parseStatus(status.output)
            return if (status.cut && parsed.isNotEmpty()) parsed.dropLast(1) else parsed
        }

        fun syncHintRes(action: String, code: Int, output: String): Int? {
            if (code == 0) return null
            val auth = Projects.authHint(output)
            return if (action == "pull") auth ?: Projects.pullHint(output) else auth
        }

        fun syncResponse(result: Git.Result, hint: String?): JSONObject = JSONObject()
            .put("ok", result.code == 0)
            .put("output", withHint(hint, result.shown))

        fun commitResponse(result: Git.Result, identityHint: String): JSONObject {
            val identityMissing = Git.identityMissing(result.output)
            return JSONObject()
                .put("ok", result.code == 0)
                .put("output", withHint(identityHint.takeIf { identityMissing }, result.shown))
                .put("identityMissing", identityMissing)
        }

        private fun withHint(hint: String?, output: String): String =
            listOfNotNull(hint, output.takeIf { it.isNotBlank() }).joinToString("\n\n")
    }
}
