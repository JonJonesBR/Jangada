package io.github.jonjonesbr.jangada.service

import android.os.Looper
import android.os.SystemClock
import com.termux.terminal.TerminalSession

/**
 * Dono das sessões de terminal e seus metadados, com invariante de acesso na thread principal.
 * Encapsula o teto de sessões abertas e a limpeza de metadados ao encerrar uma aba.
 */
internal class SessionHost(
    private val maxSessions: Int = DEFAULT_MAX_SESSIONS,
    private val checkMainThread: Boolean = false,
) {
    val sessions = mutableListOf<TerminalSession>()
    val sessionAgent = mutableMapOf<String, String>()
    val sessionConversation = mutableMapOf<String, String>()
    val sessionFolder = mutableMapOf<String, String>()
    val sessionStartedAt = mutableMapOf<String, Long>()
    val lastOutputAt = mutableMapOf<String, Long>()

    private fun requireMain() {
        if (checkMainThread) {
            check(Looper.myLooper() == Looper.getMainLooper()) { "SessionHost deve ser acessado na thread principal" }
        }
    }

    fun register(session: TerminalSession, title: String, folder: String, nowMs: Long = System.currentTimeMillis()): List<TerminalSession> {
        requireMain()
        val evicted = mutableListOf<TerminalSession>()
        while (sessions.size >= maxSessions) {
            val victim = sessions.firstOrNull { !it.isRunning } ?: sessions.firstOrNull() ?: break
            sessions.remove(victim)
            forget(victim.mHandle)
            evicted += victim
        }
        session.mSessionName = title
        sessionStartedAt[session.mHandle] = nowMs
        lastOutputAt[session.mHandle] = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(nowMs)
        sessionFolder[session.mHandle] = folder
        sessions += session
        return evicted
    }

    fun find(handle: String): TerminalSession? = sessions.firstOrNull { it.mHandle == handle }

    fun remove(session: TerminalSession): Boolean {
        requireMain()
        val removed = sessions.remove(session)
        forget(session.mHandle)
        return removed
    }

    fun forget(handle: String) {
        sessionAgent.remove(handle)
        sessionConversation.remove(handle)
        sessionFolder.remove(handle)
        sessionStartedAt.remove(handle)
        lastOutputAt.remove(handle)
    }

    fun liveCount(): Int = sessions.count { it.isRunning }

    fun hasRecentOutput(windowMs: Long, nowElapsedMs: Long = SystemClock.elapsedRealtime()): Boolean =
        sessions.any { s -> s.isRunning && (lastOutputAt[s.mHandle]?.let { nowElapsedMs - it < windowMs } == true) }

    companion object {
        const val DEFAULT_MAX_SESSIONS = 12
    }
}
