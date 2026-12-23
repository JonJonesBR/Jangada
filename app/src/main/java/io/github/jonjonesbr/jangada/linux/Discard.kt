package io.github.jonjonesbr.jangada.linux

import java.io.File

/** Descartar as mudanças de um arquivo, pela tela de mudanças ou pelo painel. */
internal object Discard {
    enum class Refusal { RENAME, NO_HEAD }

    /** Por que [change] não pode ser descartada, ou null se pode. */
    fun refusal(change: Git.Change, hasHead: Boolean): Refusal? = when {
        change.from != null || 'R' in change.code || 'C' in change.code -> Refusal.RENAME
        change.code != "??" && !change.code.startsWith("A") && !hasHead -> Refusal.NO_HEAD
        else -> null
    }

    /** O arquivo volta ao último commit; o que nunca teve commit é apagado. Fora da thread principal. */
    fun run(linux: LinuxEnv, cwd: String, change: Git.Change): Git.Result {
        val path = change.path
        if (change.code != "??" && !change.code.startsWith("A")) {
            return Git.run(linux, cwd, "--literal-pathspecs", "restore", "--source=HEAD", "--staged", "--worktree", "--", path)
        }
        if (change.code != "??") {
            val removed = Git.run(linux, cwd, "--literal-pathspecs", "rm", "-f", "--cached", "--", path)
            if (removed.code != 0) return removed
        }
        return Git.Result(if (deleteOnHost(Workspace.hostPath(linux.rootfs, cwd), path)) 0 else 1, "")
    }

    /** Apaga um arquivo (ou link) dentro de [hostRoot], sem sair da pasta nem seguir links. */
    internal fun deleteOnHost(hostRoot: File, path: String): Boolean {
        if (path.isEmpty() || File(path).isAbsolute) return false
        val root = hostRoot.canonicalFile
        val file = File(root, path)
        val parent = file.parentFile?.canonicalFile ?: return false
        if (parent.path != root.path && !parent.path.startsWith(root.path + File.separator)) return false
        return runCatching { Fs.deleteTree(file.toPath()) }.isSuccess
    }
}
