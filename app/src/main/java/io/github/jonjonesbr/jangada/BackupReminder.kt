package io.github.jonjonesbr.jangada

import android.content.Context

/** Quando foi o último backup, e se já é hora de lembrar. Fora dos ajustes: é deste aparelho e não vai no backup. */
internal object BackupReminder {
    const val REMIND_AFTER_MS = 30L * 24 * 60 * 60 * 1000
    private const val PREFS = "backup_state"
    private const val LAST = "last"
    private const val SINCE = "since"

    /** [lastMs]: 0 = nunca. [due]: passou tempo demais sem backup (ou desde que há projetos). */
    data class State(val lastMs: Long, val due: Boolean)

    fun stateOf(lastMs: Long, sinceMs: Long, nowMs: Long): State {
        val from = maxOf(lastMs, sinceMs)
        return State(lastMs, due = from in 1..nowMs - REMIND_AFTER_MS)
    }

    /** Um backup terminou bem. */
    fun done(context: Context) {
        prefs(context).edit().putLong(LAST, System.currentTimeMillis()).apply()
    }

    /** O estado de agora; chame só quando há projetos: a primeira vez marca desde quando há o que perder. */
    fun check(context: Context): State {
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        val since = prefs.getLong(SINCE, 0L).takeIf { it > 0 } ?: now.also { prefs.edit().putLong(SINCE, it).apply() }
        return stateOf(prefs.getLong(LAST, 0L), since, now)
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
