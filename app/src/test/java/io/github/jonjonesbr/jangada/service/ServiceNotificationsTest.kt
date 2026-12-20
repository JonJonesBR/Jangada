package io.github.jonjonesbr.jangada.service

import android.app.NotificationManager
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.TerminalService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Definição única dos canais: atenção em alta importância e sem ids repetidos. */
class ServiceNotificationsTest {

    @Test
    fun canaisUnicosEComAtencaoEmAltaImportancia() {
        val channels = ServiceNotifications.CHANNELS
        assertEquals(channels.size, channels.map { it.id }.toSet().size)
        val attention = channels.single { it.id == TerminalService.CHANNEL_ATTENTION }
        assertEquals(NotificationManager.IMPORTANCE_HIGH, attention.importance)
        assertEquals(R.string.channel_attention, attention.nameRes)
        val sessions = channels.single { it.id == TerminalService.CHANNEL_SESSIONS }
        assertEquals(NotificationManager.IMPORTANCE_LOW, sessions.importance)
        assertFalse(sessions.showBadge)
    }
}
