package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatCpuTest {

    @Test
    fun chatParadoOuDormindoNaoPrecisaDoProcessador() {
        assertFalse(chatNeedsCpu(running = true, busy = false, backgroundCount = 0, runningChildren = 0, watching = false, awakeScheduled = false))
        // Dormindo: processo fechado, mesmo que os sinais antigos ainda estejam ligados.
        assertFalse(chatNeedsCpu(running = false, busy = true, backgroundCount = 1, runningChildren = 1, watching = true, awakeScheduled = true))
    }

    @Test
    fun turnoEmAndamentoPrecisaDoProcessador() {
        assertTrue(chatNeedsCpu(running = true, busy = true, backgroundCount = 0, runningChildren = 0, watching = false, awakeScheduled = false))
    }

    @Test
    fun tarefaEmSegundoPlanoPrecisaDoProcessador() {
        assertTrue(chatNeedsCpu(running = true, busy = false, backgroundCount = 1, runningChildren = 0, watching = false, awakeScheduled = false))
    }

    @Test
    fun subagenteRodandoPrecisaDoProcessador() {
        assertTrue(chatNeedsCpu(running = true, busy = false, backgroundCount = 0, runningChildren = 1, watching = false, awakeScheduled = false))
    }

    @Test
    fun vigiaOuDespertarAgendadoPrecisamDoProcessador() {
        assertTrue(chatNeedsCpu(running = true, busy = false, backgroundCount = 0, runningChildren = 0, watching = true, awakeScheduled = false))
        assertTrue(chatNeedsCpu(running = true, busy = false, backgroundCount = 0, runningChildren = 0, watching = false, awakeScheduled = true))
    }
}
