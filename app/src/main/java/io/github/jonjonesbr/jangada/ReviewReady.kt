package io.github.jonjonesbr.jangada

import io.github.jonjonesbr.jangada.chat.ChatState
import io.github.jonjonesbr.jangada.linux.Git

/**
 * Regras puras do "pronto para revisar" da lista de trabalhos: um trabalho isolado (worktree)
 * parado, com commits à frente do HEAD do repositório base e/ou arquivos sem commit. A leitura
 * do git fica na HomeActivity; aqui só a interpretação e as decisões, testáveis na JVM.
 */
internal object ReviewReady {

    /**
     * Commits desta cópia à frente do base e arquivos sem commit. [base] é o repositório de origem
     * (worktreeOf) e [files] os arquivos alterados desde o base: para o aviso de sobreposição.
     */
    data class Review(val commits: Int, val uncommitted: Int, val base: String? = null, val files: Set<String> = emptySet())

    private val SHA = Regex("[0-9a-f]{40,64}")

    /** Um SHA de HEAD válido (64 hex no máximo, 40 no mínimo). */
    fun isSha(text: String): Boolean = SHA.matches(text)

    /**
     * Interpreta as duas leituras do git. Falha de comando, saída cortada ou número inválido: null
     * (a linha não mostra nada, sem erro na tela). Sem nada à frente nem sem commit, também null.
     */
    fun parse(
        commitsCode: Int,
        commitsOutput: String,
        statusCode: Int,
        statusOutput: String,
        statusCut: Boolean,
    ): Review? {
        if (commitsCode != 0 || statusCode != 0 || statusCut) return null
        val commits = commitsOutput.trim().toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val uncommitted = Git.parseStatus(statusOutput).size
        return Review(commits, uncommitted).takeIf { commits > 0 || uncommitted > 0 }
    }

    /** Mostra só com o trabalho parado (pronto, dormindo ou parado) e algo para revisar. */
    fun shows(state: ChatState, review: Review?): Boolean =
        review != null && (state == ChatState.READY || state == ChatState.ASLEEP || state == ChatState.STOPPED)

    /** Vence a leitura se nunca foi feita ou se o intervalo passou (ou o relógio andou para trás). */
    fun isStale(lastReadMs: Long?, nowMs: Long, intervalMs: Long = 30_000): Boolean =
        lastReadMs == null || nowMs - lastReadMs !in 0 until intervalMs
}
