package io.github.jonjonesbr.jangada.linux

/** Branches e histórico de um repositório. O git recusa sozinho a troca que apagaria mudanças sem commit. */
internal object Branches {
    /** [elsewhere]: aberta em outra cópia do projeto; o git não deixa abrir a mesma branch em duas pastas. */
    data class Branch(val name: String, val current: Boolean, val elsewhere: Boolean, val subject: String)

    data class Commit(val hash: String, val timeMs: Long, val author: String, val subject: String)

    private const val MAX_COMMITS = 50
    private const val SEPARATOR = '\u001f'

    /** As branches deste aparelho, a de commit mais novo primeiro. Null se o git falhou. */
    fun list(linux: LinuxEnv, cwd: String): List<Branch>? {
        val format = listOf("%(refname:short)", "%(HEAD)", "%(worktreepath)", "%(contents:subject)").joinToString("%1f")
        val result = Git.run(linux, cwd, "for-each-ref", "--sort=-committerdate", "--format=$format", "refs/heads")
        return if (result.code == 0) parseBranches(result.output) else null
    }

    fun log(linux: LinuxEnv, cwd: String): List<Commit>? {
        val result = Git.run(linux, cwd, "log", "-n", "$MAX_COMMITS", "--format=%h%x1f%ct%x1f%an%x1f%s")
        return if (result.code == 0) parseLog(result.output) else null
    }

    /** A mensagem inteira de um commit e os arquivos que ele mudou. */
    fun describe(linux: LinuxEnv, cwd: String, commit: Commit): Git.Result =
        Git.run(linux, cwd, "show", "--stat=60", "--format=%B", commit.hash)

    fun switch(linux: LinuxEnv, cwd: String, name: String): Git.Result = Git.run(linux, cwd, "switch", "--no-guess", name)

    /** Cria a branch a partir de onde o projeto está e passa para ela, com as mudanças sem commit junto. */
    fun create(linux: LinuxEnv, cwd: String, name: String): Git.Result = Git.run(linux, cwd, "switch", "-c", name)

    /** As regras do `git check-ref-format` que uma pessoa pode esbarrar; o git confere o resto. */
    fun validName(name: String): Boolean =
        name.isNotEmpty() && name.length <= 200 && !name.startsWith("-") && name != "HEAD" && name != "@" &&
            name.none { it <= ' ' || it == '\u007f' || it in "~^:?*[\\" } && ".." !in name && "@{" !in name && !name.endsWith(".") &&
            name.split('/').all { it.isNotEmpty() && !it.startsWith(".") && !it.endsWith(".lock") }

    internal fun parseBranches(output: String): List<Branch> = output.lines().mapNotNull { line ->
        val fields = line.split(SEPARATOR, limit = 4)
        if (fields.size < 4 || fields[0].isEmpty()) return@mapNotNull null
        val current = fields[1] == "*"
        Branch(fields[0], current, elsewhere = !current && fields[2].isNotEmpty(), subject = fields[3])
    }

    internal fun parseLog(output: String): List<Commit> = output.lines().mapNotNull { line ->
        val fields = line.split(SEPARATOR, limit = 4)
        if (fields.size < 4) return@mapNotNull null
        Commit(fields[0], (fields[1].toLongOrNull() ?: return@mapNotNull null) * 1000, fields[2], fields[3])
    }
}
