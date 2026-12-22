package io.github.jonjonesbr.jangada.service

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.chat.ChatUi
import io.github.jonjonesbr.jangada.linux.LinuxFixture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/** Tarefa agendada de ponta a ponta: o alarme do Android acorda o app, que manda o pedido ao agente falso. */
@RunWith(AndroidJUnit4::class)
class ScheduledRunTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun preparar() = LinuxFixture.withFakes
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val settings = AppSettings(context)

    @Before
    fun comecarDoZero() {
        ChatUi.closeAllChats()
        LinuxFixture.clearFakeLogs()
    }

    @After
    fun limpar() {
        settings.scheduledTasks = emptyList()
        ScheduleHost.arm(context)
        ChatUi.closeAllChats()
    }

    @Test
    fun oAlarmeMandaOPedidoUmaVez() {
        settings.scheduledTasks = listOf(
            ScheduledTask(
                id = "teste", agentId = TerminalService.CLAUDE, agentName = "Claude", folder = "", text = "pedido agendado",
                minuteOfDay = 0, nextRunMs = System.currentTimeMillis() + 5_000,
            ),
        )
        ScheduleHost.arm(context)
        val log = ChatUi.waitLog("claude", "pedido agendado", timeoutMs = 120_000)
        assertTrue("o pedido não chegou. Tarefas: ${settings.scheduledTasks}\nLog:\n$log", log.contains("pedido agendado"))
        val task = settings.scheduledTasks.single()
        assertEquals(ScheduleResult.STARTED, task.lastResult)
        assertFalse("a tarefa de uma vez só continuou ligada", task.enabled)
    }
}
