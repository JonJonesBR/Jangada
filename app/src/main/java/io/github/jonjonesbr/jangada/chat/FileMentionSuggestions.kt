package io.github.jonjonesbr.jangada.chat

import io.github.jonjonesbr.jangada.linux.Fs
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Autocomplete de `@arquivo` no campo do chat: identifica a menção sob o cursor, filtra e ordena
 * caminhos relativos do projeto, aplica a substituição preservando o resto da mensagem e lista os
 * arquivos da pasta do projeto sem seguir links simbólicos.
 */
object FileMentionSuggestions {
    const val DEFAULT_LIMIT = 6
    const val MAX_FILES = 2000
    const val MAX_DEPTH = 10

    private val NOFOLLOW = LinkOption.NOFOLLOW_LINKS

    private val IGNORED_DIRS = setOf(
        ".git", ".hg", ".svn", ".gradle", ".idea", ".vscode", ".next", ".nuxt",
        ".cache", ".venv", "venv", "__pycache__", "node_modules", "build",
        "dist", "target", "out", Attachments.DIR,
    )

    private val IGNORED_FILES = setOf(
        "package-lock.json", "pnpm-lock.yaml", "yarn.lock", "bun.lock", "bun.lockb",
        "Cargo.lock", "composer.lock", "Gemfile.lock", "poetry.lock", "uv.lock",
        ".DS_Store",
    )

    private val IGNORED_SUFFIXES = listOf(".min.js", ".min.css", ".map", ".log")

    private val OPENING_DELIMS = setOf('(', '[', '{', '"', '\'', ',', ';', ':')
    private val CLOSING_DELIMS = setOf(')', ']', '}', '"', '\'', ',', ';', ':')

    /** Menção `@query` ativa no texto entre [start] (inclusive, posição do `@`) e [end] (exclusivo). */
    data class MentionToken(val start: Int, val end: Int, val query: String)

    /**
     * Encontra a menção `@arquivo` ativa no cursor [cursor] dentro de [text], ou null se o cursor
     * não está numa menção válida (ex.: e-mails como `user@dominio.com`, `..` ou caminho absoluto).
     */
    fun activeMention(text: String, cursor: Int): MentionToken? {
        val pos = cursor.coerceIn(0, text.length)
        var i = pos
        while (i > 0) {
            val ch = text[i - 1]
            if (ch.isWhitespace()) {
                if (!isEscaped(text, i - 1)) break
            } else if (ch in OPENING_DELIMS) {
                break
            }
            i--
        }
        val at = text.indexOf('@', i)
        if (at < 0 || at >= pos) return null
        if (at > 0 && isWordOrPathChar(text[at - 1])) return null
        val query = decodeQuery(text.substring(at + 1, pos)) ?: return null
        var end = pos
        while (end < text.length) {
            val ch = text[end]
            if (ch.isWhitespace()) {
                if (!isEscaped(text, end)) break
            } else if (ch in CLOSING_DELIMS) {
                break
            }
            end++
        }
        return MentionToken(start = at, end = end, query = query)
    }

    /**
     * Filtra e ranqueia [paths] para [query], priorizando:
     * 1. prefixo do nome do arquivo;
     * 2. prefixo do caminho;
     * 3. trecho no nome do arquivo;
     * 4. trecho no caminho.
     * Empates favorecem caminhos mais curtos e ordem alfabética.
     */
    fun filterPaths(paths: List<String>, query: String, limit: Int = DEFAULT_LIMIT): List<String> {
        if (limit <= 0 || paths.isEmpty()) return emptyList()
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            return paths
                .sortedWith(compareBy<String>({ depthOf(it) }, { it.length }, { it.lowercase() }))
                .take(limit)
        }
        data class Scored(val path: String, val tier: Int)
        val scored = ArrayList<Scored>()
        for (path in paths) {
            val lower = path.lowercase()
            val base = lower.substringAfterLast('/')
            val tier = when {
                base.startsWith(q) -> 0
                lower.startsWith(q) -> 1
                base.contains(q) -> 2
                lower.contains(q) -> 3
                else -> -1
            }
            if (tier >= 0) scored += Scored(path, tier)
        }
        scored.sortWith(compareBy<Scored>({ it.tier }, { it.path.length }, { it.path.lowercase() }))
        return scored.take(limit).map { it.path }
    }

    /**
     * Substitui [token] por `@path` (com espaço ao fim quando o caractere seguinte não é espaço)
     * e devolve `(novoTexto, novaPosiçãoDoCursor)`.
     */
    fun applyMention(text: String, token: MentionToken, path: String): Pair<String, Int> {
        val before = text.substring(0, token.start)
        val after = text.substring(token.end)
        val needsSpace = after.isEmpty() || !after[0].isWhitespace()
        val inserted = formatMention(path) + if (needsSpace) " " else ""
        return (before + inserted + after) to (before.length + inserted.length)
    }

    /** Texto de menção de [path], com espaço escapado por barra invertida (estilo do Claude Code). */
    fun formatMention(path: String): String = buildString {
        append('@')
        for (ch in path) {
            if (ch.isWhitespace()) append('\\')
            append(ch)
        }
    }

    /**
     * Lista arquivos regulares relativos a [projectDir] em largura (BFS), ignorando pastas de
     * build/dependências, lockfiles/logs e NUNCA seguindo links simbólicos.
     */
    fun listProjectFiles(
        projectDir: Path,
        maxFiles: Int = MAX_FILES,
        maxDepth: Int = MAX_DEPTH,
    ): List<String> {
        if (maxFiles <= 0 || !Fs.isDir(projectDir)) return emptyList()
        val result = ArrayList<String>()
        val queue = ArrayDeque<Pair<Path, Int>>()
        queue.addLast(projectDir to 0)
        while (queue.isNotEmpty() && result.size < maxFiles) {
            val (dir, depth) = queue.removeFirst()
            val entries = runCatching {
                Files.newDirectoryStream(dir).use { stream ->
                    stream.sortedBy { it.fileName?.toString().orEmpty().lowercase() }
                }
            }.getOrNull() ?: continue
            for (entry in entries) {
                val name = entry.fileName?.toString() ?: continue
                if (Files.isSymbolicLink(entry)) continue
                if (Fs.isDir(entry)) {
                    if (depth < maxDepth && name !in IGNORED_DIRS) {
                        queue.addLast(entry to (depth + 1))
                    }
                } else if (Files.isRegularFile(entry, NOFOLLOW)) {
                    if (!isIgnoredFile(name)) {
                        result += projectDir.relativize(entry).toString().replace('\\', '/')
                        if (result.size >= maxFiles) break
                    }
                }
            }
        }
        return result
    }

    private fun isWordOrPathChar(ch: Char): Boolean =
        ch.isLetterOrDigit() || ch == '_' || ch == '.' || ch == '-' || ch == '/'

    /** O caractere em [index] vem depois de um número ímpar de barras invertidas. */
    private fun isEscaped(text: String, index: Int): Boolean {
        var count = 0
        var i = index - 1
        while (i >= 0 && text[i] == '\\') {
            count++
            i--
        }
        return count % 2 == 1
    }

    /** Desfaz os escapes de espaço em [raw]; null se sobrar barra invertida ou caractere inválido. */
    private fun decodeQuery(raw: String): String? {
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\') {
                if (i + 1 >= raw.length) return null
                val next = raw[i + 1]
                if (!next.isWhitespace()) return null
                out.append(next)
                i += 2
            } else {
                if (ch == '@' || ch == '\u0000') return null
                out.append(ch)
                i++
            }
        }
        val query = out.toString()
        if (query.contains("..") || query.startsWith('/')) return null
        return query
    }

    private fun depthOf(path: String): Int {
        var count = 0
        for (ch in path) if (ch == '/') count++
        return count
    }

    private fun isIgnoredFile(name: String): Boolean {
        if (name in IGNORED_FILES) return true
        val lower = name.lowercase()
        return IGNORED_SUFFIXES.any { lower.endsWith(it) }
    }
}
