package io.github.jonjonesbr.jangada.lan

import io.github.jonjonesbr.jangada.service.ScheduledTask
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek

class LanToolsHandlerTest {

    private val base = ScheduledTask("t1", "claude-code", "Claude Code", "app", "antigo", 60, enabled = false, approveAll = true)

    private fun form(json: String) = LanToolsHandler.edited(base, JSONObject(json))

    @Test
    fun formularioMudaSoOPedidoEOHorario() {
        val task = checkNotNull(form("""{"text":" novo ","minute":450,"days":[1,7],"approveAll":false,"agentId":"outro","folder":"x"}"""))
        assertEquals("novo", task.text)
        assertEquals(450, task.minuteOfDay)
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.SUNDAY), task.days)
        assertEquals(false, task.approveAll)
        assertTrue(task.enabled)
        // Agente e pasta de uma tarefa que já existe não mudam por aqui.
        assertEquals("claude-code" to "app", task.agentId to task.folder)
    }

    @Test
    fun recusaPedidoVazioHoraEDiaQueNaoExistem() {
        assertNull(form("""{"text":"  ","minute":450}"""))
        assertNull(form("""{"text":"a","minute":-1}"""))
        assertNull(form("""{"text":"a","minute":1440}"""))
        assertNull(form("""{"text":"a"}"""))
        assertNull(form("""{"text":"a","minute":1,"days":[0]}"""))
        assertNull(form("""{"text":"a","minute":1,"days":[8]}"""))
    }

    @Test
    fun semAprovarTudoOPadraoEhEsperar() {
        assertEquals(false, form("""{"text":"a","minute":1}""")?.approveAll)
    }
}
