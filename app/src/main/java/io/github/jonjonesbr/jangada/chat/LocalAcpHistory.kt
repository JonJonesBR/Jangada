package io.github.jonjonesbr.jangada.chat

import io.github.jonjonesbr.jangada.linux.LinuxEnv

/** Alternativas para agentes cujo ACP ainda não oferece session/delete. */
internal enum class LocalAcpHistory {
    ANTIGRAVITY,
    COMMAND_CODE;

    fun canDelete(id: String): Boolean = when (this) {
        ANTIGRAVITY -> AgyHistory.canDelete(id)
        COMMAND_CODE -> CommandCodeHistory.canDelete(id)
    }

    fun delete(linux: LinuxEnv, cwd: String, ids: List<String>): List<String> = when (this) {
        ANTIGRAVITY -> ids.filter { AgyHistory.delete(linux, it) }
        COMMAND_CODE -> CommandCodeHistory.delete(linux, cwd, ids)
    }
}
