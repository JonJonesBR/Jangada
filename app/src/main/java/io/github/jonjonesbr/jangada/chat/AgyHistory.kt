package io.github.jonjonesbr.jangada.chat

import io.github.jonjonesbr.jangada.linux.LinuxEnv

/** Exclusão individual do Antigravity enquanto seu ACP só oferece a listagem. */
internal object AgyHistory {
    private val conversationId = Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")

    fun canDelete(id: String): Boolean = conversationId.matches(id)

    fun delete(linux: LinuxEnv, id: String): Boolean {
        // Sem um ID explícito, o comando de limpeza teria outro escopo.
        if (!canDelete(id)) return false
        return runCatching {
            linux.runBash("exec timeout -k 1s 8s agy conversations clean --yes -- $id") {} == 0
        }.getOrDefault(false)
    }
}
