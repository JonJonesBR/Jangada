package io.github.jonjonesbr.jangada.service

import android.app.NotificationManager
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
import java.time.DayOfWeek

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
        // Enviada e, quando o agente falso termina, terminada.
        val end = System.currentTimeMillis() + 20_000
        while (settings.scheduledTasks.single().lastResult != ScheduleResult.DONE && System.currentTimeMillis() < end) Thread.sleep(200)
        val task = settings.scheduledTasks.single()
        assertEquals(ScheduleResult.DONE, task.lastResult)
        assertFalse("a tarefa de uma vez só continuou ligada", task.enabled)
    }

    @Test
    fun aprovarTudoDaTarefaValeSoNaConversaDela() {
        settings.scheduledTasks = listOf(
            ScheduledTask(
                id = "aprova", agentId = TerminalService.CLAUDE, agentName = "Claude", folder = "", text = "rode um comando",
                minuteOfDay = 0, nextRunMs = System.currentTimeMillis() + 5_000, approveAll = true,
            ),
        )
        ScheduleHost.arm(context)
        val log = ChatUi.waitLog("claude", "ANSWERED Bash", timeoutMs = 120_000)
        assertTrue("a permissão não foi dada sozinha. Tarefas: ${settings.scheduledTasks}\nLog:\n$log", log.contains("ANSWERED Bash"))
        val key = TerminalService.chatKey(TerminalService.CLAUDE, "")
        ChatUi.withService { service ->
            assertTrue("a conversa da tarefa não ficou em Aprovar tudo", ChatUi.onMain { service.chats.getValue(key).chat.autoApprove })
            val next = ChatUi.onMain { service.openChat(TerminalService.CLAUDE, "", restart = true).autoApprove }
            assertFalse("a conversa seguinte herdou o Aprovar tudo da tarefa", next)
        }
    }

    @Test
    fun horaPerdidaAvisaAoAbrir() {
        val notices = context.getSystemService(NotificationManager::class.java)
        notices.cancelAll()
        settings.scheduledTasks = listOf(
            ScheduledTask(
                id = "perdida", agentId = TerminalService.CLAUDE, agentName = "Claude", folder = "", text = "pedido perdido",
                minuteOfDay = 0, days = DayOfWeek.values().toSet(), nextRunMs = System.currentTimeMillis() - 2 * 3_600_000L,
            ),
        )
        InstrumentationRegistry.getInstrumentation().runOnMainSync { ScheduleHost.refresh(context) }
        val task = settings.scheduledTasks.single()
        assertEquals(ScheduleResult.MISSED, task.lastResult)
        assertTrue("a próxima vez não foi marcada", task.enabled && task.nextRunMs > System.currentTimeMillis())
        val end = System.currentTimeMillis() + 10_000
        fun warned() = notices.activeNotifications.any { it.notification.extras.getCharSequence("android.bigText")?.contains("pedido perdido") == true }
        while (!warned() && System.currentTimeMillis() < end) Thread.sleep(200)
        assertTrue("o aviso da tarefa perdida não apareceu", warned())
        notices.cancelAll()
    }
}
