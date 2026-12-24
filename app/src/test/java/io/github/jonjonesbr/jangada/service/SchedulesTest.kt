package io.github.jonjonesbr.jangada.service

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId
import io.github.jonjonesbr.jangada.chat.ChatAttention
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SchedulesTest {

    private val zone = ZoneId.of("America/Sao_Paulo")

    private fun at(text: String, zone: ZoneId = this.zone) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private fun task(days: Set<DayOfWeek> = emptySet()) =
        ScheduledTask("1", "claude-code", "Claude", "app", "Rode os testes", 8 * 60 + 30, days)

    @Test
    fun proximaVezNosDiasEscolhidos() {
        // 22/12/2026 é uma terça.
        val tuesday = at("2026-12-22T10:00:00")
        assertEquals(at("2026-12-23T08:30:00"), Schedules.nextRun(510, emptySet(), tuesday, zone))
        assertEquals(at("2026-12-22T10:01:00"), Schedules.nextRun(601, emptySet(), tuesday, zone))
        assertEquals(at("2026-12-28T08:30:00"), Schedules.nextRun(510, setOf(DayOfWeek.MONDAY), tuesday, zone))
        // Hoje, mas a hora já passou: só daqui a uma semana.
        assertEquals(at("2026-12-29T08:30:00"), Schedules.nextRun(510, setOf(DayOfWeek.TUESDAY), tuesday, zone))
    }

    @Test
    fun horarioDeVeraoNaoPulaODia() {
        val berlin = ZoneId.of("Europe/Berlin")
        // Em 28/03/2027 o relógio pula de 2h para 3h.
        val next = Schedules.nextRun(150, emptySet(), at("2027-03-27T12:00:00", berlin), berlin)
        assertEquals(at("2027-03-28T03:30:00", berlin), next)
    }

    @Test
    fun umaVezSeDesligaERepetidaSegue() {
        val now = at("2026-12-22T08:30:01")
        val once = Schedules.after(Schedules.arm(task(), at("2026-12-22T07:00:00"), zone), ScheduleResult.STARTED, now, zone)
        assertFalse(once.enabled)
        assertNull(Schedules.nextAlarm(listOf(once)))

        val daily = task(DayOfWeek.values().toSet())
        // O alarme chegou 10 segundos antes: a mesma vez não pode repetir.
        val early = at("2026-12-22T08:29:50")
        val armed = Schedules.arm(daily, at("2026-12-22T07:00:00"), zone)
        assertTrue(Schedules.isDue(armed, early))
        val after = Schedules.after(armed, ScheduleResult.STARTED, early, zone)
        assertEquals(at("2026-12-23T08:30:00"), after.nextRunMs)
        assertEquals(ScheduleResult.STARTED, after.lastResult)
    }

    @Test
    fun ocupadoAdiaEDepoisDesiste() {
        var current = Schedules.arm(task(setOf(DayOfWeek.TUESDAY)), at("2026-12-22T07:00:00"), zone)
        var now = current.nextRunMs
        repeat(Schedules.MAX_ATTEMPTS - 1) {
            current = Schedules.after(current, ScheduleResult.BUSY, now, zone)
            assertEquals(now + Schedules.RETRY_MS, current.nextRunMs)
            assertNull(current.lastResult)
            now = current.nextRunMs
            assertFalse(Schedules.isMissed(current, now))
        }
        current = Schedules.after(current, ScheduleResult.BUSY, now, zone)
        assertEquals(ScheduleResult.BUSY, current.lastResult)
        assertEquals(0, current.attempts)
        assertEquals(at("2026-12-29T08:30:00"), current.nextRunMs)
    }

    @Test
    fun celularDesligadoNaHoraPulaAVez() {
        val armed = Schedules.arm(task(DayOfWeek.values().toSet()), at("2026-12-22T07:00:00"), zone)
        val late = Schedules.refresh(listOf(armed), at("2026-12-22T12:00:00"), zone).single()
        assertEquals(ScheduleResult.MISSED, late.lastResult)
        assertEquals(at("2026-12-23T08:30:00"), late.nextRunMs)
        // Ligado poucos minutos depois, ainda roda.
        val soon = Schedules.refresh(listOf(armed), at("2026-12-22T08:40:00"), zone).single()
        assertTrue(Schedules.isDue(soon, at("2026-12-22T08:40:00")))
        // Fuso trocado: a hora local continua 8h30.
        val lisbon = ZoneId.of("Europe/Lisbon")
        assertEquals(at("2026-12-23T08:30:00", lisbon), Schedules.refresh(listOf(armed), at("2026-12-22T07:00:00"), lisbon).single().nextRunMs)
    }

    @Test
    fun guardaELeDeVolta() {
        val tasks = listOf(
            task(setOf(DayOfWeek.SUNDAY, DayOfWeek.MONDAY)).copy(nextRunMs = 5, attempts = 2, lastRunMs = 3, lastResult = ScheduleResult.BUSY),
            task().copy(id = "2", enabled = false),
            task().copy(id = "3", approveAll = true, lastResult = ScheduleResult.WAITING),
            task().copy(id = "4", approveAll = false),
        )
        assertEquals(tasks, Schedules.fromJson(Schedules.toJson(tasks)))
        assertEquals(emptyList<ScheduledTask>(), Schedules.fromJson("estragado"))
        assertEquals(emptyList<ScheduledTask>(), Schedules.fromJson("""[{"id":"1","agentId":"a","text":" ","minute":5}]"""))
    }

    @Test
    fun avisoDoAgenteDizComoOPedidoFicou() {
        assertEquals(ScheduleResult.DONE, Schedules.resultOf(ChatAttention.FINISHED))
        assertEquals(ScheduleResult.WAITING, Schedules.resultOf(ChatAttention.PERMISSION))
        assertEquals(ScheduleResult.WAITING, Schedules.resultOf(ChatAttention.LOGIN))
        assertEquals(ScheduleResult.FAILED, Schedules.resultOf(ChatAttention.FAILED))
        assertNull(Schedules.resultOf(ChatAttention.LIMIT))
    }

    @Test
    fun abrirOAppLogoDepoisNaoRepeteAVez() {
        val daily = Schedules.arm(task(DayOfWeek.values().toSet()), at("2026-12-22T07:00:00"), zone)
        // O alarme chegou 20 segundos antes e a tarefa rodou; o app é aberto antes das 8h30.
        val ran = Schedules.after(daily, ScheduleResult.STARTED, at("2026-12-22T08:29:40"), zone)
        val opened = Schedules.refresh(listOf(ran), at("2026-12-22T08:29:50"), zone).single()
        assertEquals(at("2026-12-23T08:30:00"), opened.nextRunMs)
    }

    @Test
    fun oQueEstavaEmAndamentoQuandoOAppFechouFicaInterrompido() {
        val before = listOf(
            ScheduleResult.STARTED, ScheduleResult.WAITING, ScheduleResult.DONE, ScheduleResult.FAILED, ScheduleResult.MISSED, null,
        )
        val after = Schedules.interrupted(before.map { task().copy(lastResult = it) }).map { it.lastResult }
        assertEquals(
            listOf(
                ScheduleResult.INTERRUPTED, ScheduleResult.INTERRUPTED, ScheduleResult.DONE, ScheduleResult.FAILED, ScheduleResult.MISSED, null,
            ),
            after,
        )
    }

    @Test
    fun aTelaInicialMostraAProximaEOQueAindaNaoFoiVisto() {
        fun ran(id: String, last: Long, result: ScheduleResult?) = task().copy(id = id, lastRunMs = last, lastResult = result)
        val failed = ran("a", 10, ScheduleResult.FAILED)
        val tasks = listOf(failed, ran("b", 30, ScheduleResult.DONE), ran("c", 20, ScheduleResult.MISSED), ran("d", 40, ScheduleResult.STARTED))
        assertEquals("c", Schedules.unseenTrouble(tasks, emptySet())?.id)
        val seen = tasks.map(Schedules::outcomeKey).toSet()
        assertNull(Schedules.unseenTrouble(tasks, seen))
        assertEquals("a mesma tarefa falhou de novo", "a", Schedules.unseenTrouble(listOf(failed.copy(lastRunMs = 50)), seen)?.id)

        val later = task().copy(id = "depois", nextRunMs = 200)
        val sooner = task().copy(id = "antes", nextRunMs = 100)
        assertEquals("antes", Schedules.next(listOf(later, sooner, sooner.copy(id = "desligada", nextRunMs = 50, enabled = false)))?.id)
        assertNull(Schedules.next(listOf(task())))
    }
}
