package io.github.jonjonesbr.jangada.service

import android.os.Handler
import android.os.Looper
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.FakePrefsContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceMaintenanceTest {

    @Test
    fun limpezaAutomaticaSeReagendaECancela() {
        val postDelayed = mutableListOf<Pair<Runnable, Long>>()
        val removed = mutableListOf<Runnable>()
        val context = FakePrefsContext()
        AppSettings(context).autoClean = false
        val maintenance = ServiceMaintenance(
            context = context,
            main = Handler(Looper.getMainLooper()),
            isAgentTaskBusy = { false },
            isIdleForFullClean = { true },
            canCleanStoredData = { true },
            hasActiveCall = { false },
            onGoForeground = {},
            onRunNextQueued = {},
            onUpdateNotification = {},
            onLeaveForegroundIfIdle = {},
            postDelayed = { runnable, delayMs -> postDelayed += runnable to delayMs },
            removeCallbacks = { runnable -> removed += runnable },
        )

        maintenance.scheduleAutoClean()
        assertEquals(1, postDelayed.size)
        val (check, delay) = postDelayed.single()
        assertEquals(2L * 60 * 1000, delay)

        check.run()
        assertEquals(2, postDelayed.size)
        assertSame(check, postDelayed[1].first)
        assertEquals(delay, postDelayed[1].second)

        check.run()
        assertEquals(3, postDelayed.size)
        assertSame(check, postDelayed[2].first)

        maintenance.stopCallbacks()
        assertTrue(removed.contains(check))
    }
}
