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
        val parsed = Git.parseStatus(statusRes.output)
        val list = if (statusRes.cut && parsed.isNotEmpty()) parsed.dropLast(1) else parsed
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
            Git.parseStatus(status.output).filter { it.path in chosen }
        }
        if (paths != null && selected?.size != paths.size) {
            return JSONObject().put("ok", false).put("error", "changes_moved").put("output", "").put("identityMissing", false)
        }
        val commitRes = Git.commit(linux, cwd, message.trim(), selected)
        return JSONObject()
            .put("ok", commitRes.code == 0)
            .put("output", commitRes.shown)
            .put("identityMissing", Git.identityMissing(commitRes.output))
    }

    fun gitSync(folder: String, action: String): JSONObject {
        val (linux, cwd) = gitCwd(folder) ?: return JSONObject()
            .put("ok", false)
            .put("output", service.getString(R.string.lan_error_linux_not_ready))
        val res = Git.run(linux, cwd, *Projects.SAFE_NETWORK, action)
        return JSONObject()
            .put("ok", res.code == 0)
            .put("output", res.shown)
    }
}
