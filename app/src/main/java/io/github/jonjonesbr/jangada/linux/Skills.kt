package io.github.jonjonesbr.jangada.linux

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.Paths

/**
 * As skills (instruções que o agente carrega quando a tarefa pede) guardadas no Debian. A pasta padrão é
 * a do Claude Code, que o OpenCode também lê; o Codex lê ~/.agents/skills, onde fica um link para ela.
 */
internal class Skills(private val rootfs: File) {

    /** [project]: pasta do projeto, ou null se vale para todos. [guestPath]: onde está, como o Debian vê. */
    data class Skill(val name: String, val description: String, val project: String?, val guestPath: String)

    enum class Problem { NAME, DESCRIPTION, EXISTS }

    /** As skills pessoais e, com [folder], as do projeto. A mesma skill em duas pastas aparece uma vez. */
    fun list(folder: String = ""): List<Skill> {
        val seen = HashSet<Path>()
        val places = PERSONAL.map { "root/$it" to null } +
            if (folder.isEmpty()) emptyList() else PROJECT.map { "root/${LinuxEnv.WORKSPACE}/$folder/$it" to folder }
        return places.flatMap { (place, project) ->
            val children = resolve("/$place")?.toFile()?.listFiles().orEmpty().sortedBy { it.name }
            children.mapNotNull { child ->
                if (child.name.startsWith(".")) return@mapNotNull null
                val real = resolve("/$place/${child.name}") ?: return@mapNotNull null
                val text = readHead(real.resolve(FILE)) ?: return@mapNotNull null
                if (!seen.add(real)) return@mapNotNull null
                val front = frontmatter(text)
                Skill(child.name, front["description"].orEmpty(), project, "/$place/${child.name}")
            }
        }
    }

    /** Cria uma skill pessoal. Devolve o que está errado, ou null se deu certo. */
    @Throws(IOException::class)
    fun create(name: String, description: String, instructions: String): Problem? {
        val summary = description.replace(Regex("\\s+"), " ").trim()
        if (!VALID_NAME.matches(name)) return Problem.NAME
        if (summary.isEmpty() || summary.length > MAX_DESCRIPTION) return Problem.DESCRIPTION
        if (list().any { it.name == name } || Fs.exists(personal(CLAUDE).resolve(name))) return Problem.EXISTS
        val folder = personal(CLAUDE).resolve(name)
        Files.createDirectories(folder)
        val quoted = "\"" + summary.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        Files.write(folder.resolve(FILE), "---\nname: $name\ndescription: $quoted\n---\n\n${instructions.trim()}\n".toByteArray())
        val link = personal(AGENTS).resolve(name)
        // Sem o link, só o Codex deixa de ver: não vale desfazer a skill por isso.
        runCatching {
            Files.createDirectories(link.parent)
            if (!Fs.exists(link)) Files.createSymbolicLink(link, Paths.get("../../$CLAUDE/$name"))
        }
        return null
    }

    /** O texto da skill, para mostrar. */
    fun read(skill: Skill): String? = resolve(skill.guestPath)?.let { readHead(it.resolve(FILE)) }

    /** Apaga a skill e os links pessoais que apontam para ela. */
    @Throws(IOException::class)
    fun delete(skill: Skill) {
        val real = resolve(skill.guestPath) ?: return
        for (place in PERSONAL) {
            val link = personal(place).resolve(skill.name)
            if (Files.isSymbolicLink(link) && resolve("/root/$place/${skill.name}") == real) Files.delete(link)
        }
        val direct = hostPath(skill.guestPath)
        // Só apaga pasta de verdade no lugar mostrado: um link para outro canto (um repositório seu) perde só o link.
        if (Files.isSymbolicLink(direct)) Files.delete(direct) else Fs.deleteTree(direct)
    }

    private fun personal(place: String): Path = File(rootfs, "root/$place").toPath()

    private fun hostPath(guestPath: String): Path = File(rootfs, guestPath.removePrefix("/")).toPath()

    /** O arquivo ou a pasta de [guestPath], seguindo os links como o Debian seguiria; null se não existe. */
    private fun resolve(guestPath: String): Path? {
        var pending = ArrayDeque(guestPath.split('/'))
        val done = ArrayList<String>()
        var hops = 0
        while (pending.isNotEmpty()) {
            val part = pending.removeFirst()
            if (part.isEmpty() || part == ".") continue
            if (part == "..") {
                done.removeLastOrNull()
                continue
            }
            val path = hostPath("/" + (done + part).joinToString("/"))
            if (!Files.isSymbolicLink(path)) {
                if (!Fs.exists(path)) return null
                done += part
                continue
            }
            if (++hops > MAX_HOPS) return null
            val target = Files.readSymbolicLink(path).toString()
            if (target.startsWith("/")) done.clear()
            pending = ArrayDeque(target.split('/') + pending)
        }
        return hostPath("/" + done.joinToString("/"))
    }

    private fun readHead(file: Path): String? = runCatching {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return null
        Files.newInputStream(file, NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(MAX_READ)
            var size = 0
            while (size < buffer.size) {
                val read = input.read(buffer, size, buffer.size - size)
                if (read < 0) break
                size += read
            }
            String(buffer, 0, size, Charsets.UTF_8)
        }
    }.getOrNull()

    companion object {
        private const val CLAUDE = ".claude/skills"
        private const val AGENTS = ".agents/skills"
        private val PERSONAL = listOf(CLAUDE, AGENTS, ".config/opencode/skills", ".codex/skills")
        private val PROJECT = listOf(CLAUDE, AGENTS, ".opencode/skills")
        private const val FILE = "SKILL.md"
        private const val MAX_READ = 64 * 1024
        private const val MAX_HOPS = 16
        private const val MAX_DESCRIPTION = 1024
        val VALID_NAME = Regex("(?=.{1,64}$)[a-z0-9]+(-[a-z0-9]+)*")

        /** Os campos simples do cabeçalho YAML; textos em bloco (`>` e `|`) viram uma linha. */
        internal fun frontmatter(text: String): Map<String, String> {
            val lines = text.removePrefix("\uFEFF").lines()
            if (lines.firstOrNull()?.trim() != "---") return emptyMap()
            val result = LinkedHashMap<String, String>()
            var key: String? = null
            for (line in lines.drop(1)) {
                if (line.trim() == "---") break
                val indented = line.startsWith(" ") || line.startsWith("\t")
                if (indented) {
                    key?.let { result[it] = (result[it].orEmpty() + " " + line.trim()).trim() }
                    continue
                }
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                key = line.substring(0, colon).trim()
                val value = line.substring(colon + 1).trim()
                result[key] = if (value.matches(Regex("[>|][+-]?"))) "" else unquote(value)
            }
            return result
        }

        private fun unquote(value: String): String = when {
            value.length >= 2 && value.startsWith("\"") && value.endsWith("\"") ->
                value.substring(1, value.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
            value.length >= 2 && value.startsWith("'") && value.endsWith("'") -> value.substring(1, value.length - 1).replace("''", "'")
            else -> value
        }
    }
}
