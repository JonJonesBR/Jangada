package io.github.jonjonesbr.jangada

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupReminderTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_000 * day

    private fun state(last: Long, since: Long) = BackupReminder.stateOf(last, since, now)

    @Test
    fun lembraDepoisDeUmMes() {
        // Quem nunca fez: conta desde que há projetos.
        assertFalse(state(last = 0, since = now - 5 * day).due)
        assertTrue(state(last = 0, since = now - 30 * day).due)
        assertFalse(state(last = now - 29 * day, since = now - 90 * day).due)
        assertTrue(state(last = now - 31 * day, since = now - 90 * day).due)
        assertEquals(now - 31 * day, state(last = now - 31 * day, since = now - 90 * day).lastMs)
    }
}
