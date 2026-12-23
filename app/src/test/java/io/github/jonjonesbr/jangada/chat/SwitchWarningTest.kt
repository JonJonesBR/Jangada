package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SwitchWarningTest {
    @Test
    fun doTerminalParaOChat() {
        // O Claude parado troca direto: a conversa continua no chat.
        assertFalse(SwitchWarning.toChat(resumes = true, running = true, busy = false).isNeeded)
        assertEquals(SwitchWarning(true, false), SwitchWarning.toChat(resumes = true, running = true, busy = true))
        assertEquals(SwitchWarning(false, true), SwitchWarning.toChat(resumes = false, running = true, busy = false))
        assertEquals(SwitchWarning(true, true), SwitchWarning.toChat(resumes = false, running = true, busy = true))
        // Programa já encerrado: nada a perder.
        assertFalse(SwitchWarning.toChat(resumes = false, running = false, busy = true).isNeeded)
    }

    @Test
    fun doChatParaOTerminal() {
        assertFalse(SwitchWarning.toTerminal(resumes = true, busy = false, talked = true).isNeeded)
        // Chat vazio de outro agente: nada a perder.
        assertFalse(SwitchWarning.toTerminal(resumes = false, busy = false, talked = false).isNeeded)
        assertEquals(SwitchWarning(false, true), SwitchWarning.toTerminal(resumes = false, busy = false, talked = true))
        assertEquals(SwitchWarning(true, false), SwitchWarning.toTerminal(resumes = true, busy = true, talked = true))
    }
}
