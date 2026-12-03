package io.github.jonjonesbr.jangada.linux

/**
 * Sobreposição entre trabalhos isolados (worktrees) do mesmo repositório base: arquivos alterados
 * nas duas cópias podem gerar conflito na hora de juntar. Regras puras, testáveis na JVM; a leitura
 * do git fica em [Git.changedSince].
 */
object WorktreeOverlap {

    /** Quantos arquivos listar por irmã; o resto vira "e mais N". */
    const val MAX_FILES = 5

    /** Parte de uma lista de arquivos para mostrar, e quantos ficaram de fora. */
    class Preview(val files: List<String>, val more: Int)

    /**
     * Arquivos alterados desta cópia: os do `git diff --name-only -z base...HEAD` (desde o merge-base)
     * e os do `git status`, incluindo o caminho antigo de renomeações e cópias.
     */
    fun changedFiles(diffNul: String, statusOutput: String): Set<String> {
        val committed = Git.parseNul(diffNul)
        val uncommitted = Git.parseStatus(statusOutput).flatMap { listOfNotNull(it.path, it.from) }
        return (committed + uncommitted).toHashSet()
    }

    /**
     * Só as irmãs com arquivos em comum com [mine]: nome da irmã → arquivos em comum, ordenados.
     * Sem interseção, a irmã não entra. As irmãs saem por nome.
     */
    fun overlaps(mine: Set<String>, siblings: Map<String, Set<String>>): Map<String, List<String>> {
        if (mine.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, List<String>>()
        for (name in siblings.keys.sorted()) {
            val common = siblings.getValue(name).filter { it in mine }.sorted()
            if (common.isNotEmpty()) result[name] = common
        }
        return result
    }

    /** No máximo [MAX_FILES] arquivos, e quantos ficaram de fora. */
    fun preview(files: List<String>): Preview =
        Preview(files.take(MAX_FILES), (files.size - MAX_FILES).coerceAtLeast(0))
}
