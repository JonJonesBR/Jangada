package io.github.jonjonesbr.jangada.service

import io.github.jonjonesbr.jangada.chat.ChatAttention
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * Como terminou a última vez de uma tarefa agendada. Enviada ([STARTED]), ela passa a [DONE], [WAITING]
 * (o agente espera a pessoa) ou [FAILED] conforme o agente avisa. [INTERRUPTED]: o app fechou antes disso.
 */
enum class ScheduleResult { STARTED, MISSED, BUSY, NOT_READY, DONE, WAITING, FAILED, INTERRUPTED }

/**
 * Um pedido que o app manda a um agente na hora marcada. Sem [days], roda uma vez e se desliga.
 * [approveAll]: o agente faz tudo sem perguntar; null (tarefas antigas) segue o "Aprovar tudo" lembrado do agente.
 * [nextRunMs] é a próxima hora marcada (0 = nenhuma); [attempts], quantas vezes esta já foi adiada.
 */
data class ScheduledTask(
    val id: String,
    val agentId: String,
    val agentName: String,
    val folder: String,
    val text: String,
    val minuteOfDay: Int,
    val days: Set<DayOfWeek> = emptySet(),
    val enabled: Boolean = true,
    val nextRunMs: Long = 0L,
    val attempts: Int = 0,
    val lastRunMs: Long = 0L,
    val lastResult: ScheduleResult? = null,
    val approveAll: Boolean? = null,
)

/** Contas e formatos das tarefas agendadas. Puro, para os testes. */
object Schedules {
    /** Passou disto da hora (celular desligado, app parado), a vez é pulada em vez de rodar fora de hora. */
    const val GRACE_MS = 60 * 60_000L
    /** Com o agente ocupado ou sem vaga, tenta de novo daqui a pouco. */
    const val RETRY_MS = 10 * 60_000L
    const val MAX_ATTEMPTS = 6
    /** O Android pode entregar o alarme um pouco antes. */
    private const val EARLY_MS = 30_000L

    /** A próxima vez depois de [afterMs], na hora local de [zone]. */
    fun nextRun(minuteOfDay: Int, days: Set<DayOfWeek>, afterMs: Long, zone: ZoneId): Long {
        val after = Instant.ofEpochMilli(afterMs).atZone(zone)
        val time = LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)
        for (offset in 0L..7L) {
            val date = after.toLocalDate().plusDays(offset)
            if (days.isNotEmpty() && date.dayOfWeek !in days) continue
            // Hora que o horário de verão pulou vira a seguinte.
            val candidate = date.atTime(time).atZone(zone).toInstant().toEpochMilli()
            if (candidate > afterMs) return candidate
        }
        return 0L
    }

    /** A tarefa com a próxima vez calculada (ou nenhuma, se está desligada). */
    fun arm(task: ScheduledTask, nowMs: Long, zone: ZoneId): ScheduledTask =
        task.copy(nextRunMs = if (task.enabled) nextRun(task.minuteOfDay, task.days, nowMs, zone) else 0L, attempts = 0)

    /** O novo resultado de uma tarefa já enviada, ou null se o aviso do agente não muda nada. */
    fun resultOf(attention: ChatAttention): ScheduleResult? = when (attention) {
        ChatAttention.FINISHED -> ScheduleResult.DONE
        ChatAttention.PERMISSION, ChatAttention.LOGIN -> ScheduleResult.WAITING
        ChatAttention.FAILED -> ScheduleResult.FAILED
        ChatAttention.LIMIT -> null
    }

    /** O app acabou de nascer: nenhum agente sobreviveu, então o que estava em andamento parou no meio. */
    fun interrupted(tasks: List<ScheduledTask>): List<ScheduledTask> = tasks.map { task ->
        val open = task.lastResult == ScheduleResult.STARTED || task.lastResult == ScheduleResult.WAITING
        if (open) task.copy(lastResult = ScheduleResult.INTERRUPTED) else task
    }

    fun isDue(task: ScheduledTask, nowMs: Long): Boolean =
        task.enabled && task.nextRunMs in 1..nowMs + EARLY_MS

    fun isMissed(task: ScheduledTask, nowMs: Long): Boolean = isDue(task, nowMs) && nowMs - task.nextRunMs > GRACE_MS

    /** A tarefa depois de uma vez que terminou em [result]. Ocupado adia algumas vezes antes de desistir. */
    fun after(task: ScheduledTask, result: ScheduleResult, nowMs: Long, zone: ZoneId): ScheduledTask {
        if (result == ScheduleResult.BUSY && task.attempts + 1 < MAX_ATTEMPTS) {
            return task.copy(nextRunMs = nowMs + RETRY_MS, attempts = task.attempts + 1)
        }
        val done = task.copy(lastRunMs = nowMs, lastResult = result, enabled = task.days.isNotEmpty())
        // A partir da hora marcada, e não só de agora: o alarme adiantado não pode repetir a mesma vez.
        return arm(done, maxOf(nowMs, task.nextRunMs), zone)
    }

    /** Depois de religar o celular, mudar o fuso ou abrir o app: refaz as horas, marcando as que passaram. */
    fun refresh(tasks: List<ScheduledTask>, nowMs: Long, zone: ZoneId): List<ScheduledTask> = tasks.map { task ->
        when {
            isMissed(task, nowMs) -> after(task, ScheduleResult.MISSED, nowMs, zone)
            isDue(task, nowMs) || task.attempts > 0 -> task
            // Acabou de rodar com o alarme adiantado: contar a partir de agora repetiria a mesma vez.
            nowMs - task.lastRunMs in 0..EARLY_MS -> task
            else -> arm(task, nowMs, zone)
        }
    }

    /** A próxima tarefa a rodar, ou null se não há nada marcado. */
    fun next(tasks: List<ScheduledTask>): ScheduledTask? = tasks.filter { it.enabled && it.nextRunMs > 0 }.minByOrNull { it.nextRunMs }

    /** A hora do próximo alarme, ou null se não há nada marcado. */
    fun nextAlarm(tasks: List<ScheduledTask>): Long? = next(tasks)?.nextRunMs

    /** Identifica como uma vez da tarefa terminou, para saber se a pessoa já viu. */
    fun outcomeKey(task: ScheduledTask): String = "${task.id}|${task.lastRunMs}|${task.lastResult}"

    /** A mais recente que não terminou como devia, ou que espera a pessoa, fora as de [seen] (ver [outcomeKey]). */
    fun unseenTrouble(tasks: List<ScheduledTask>, seen: Set<String>): ScheduledTask? = tasks
        .filter { it.lastResult != null && it.lastResult != ScheduleResult.STARTED && it.lastResult != ScheduleResult.DONE }
        .filterNot { outcomeKey(it) in seen }
        .maxByOrNull { it.lastRunMs }

    fun toJson(tasks: List<ScheduledTask>): String = JSONArray().apply {
        for (task in tasks) {
            put(
                JSONObject().put("id", task.id).put("agentId", task.agentId).put("agentName", task.agentName)
                    .put("folder", task.folder).put("text", task.text).put("minute", task.minuteOfDay)
                    .put("days", JSONArray(task.days.map { it.value }.sorted())).put("enabled", task.enabled)
                    .put("next", task.nextRunMs).put("attempts", task.attempts)
                    .put("last", task.lastRunMs).put("result", task.lastResult?.name.orEmpty())
                    .put("approve", task.approveAll),
            )
        }
    }.toString()

    fun fromJson(json: String): List<ScheduledTask> {
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val days = item.optJSONArray("days") ?: JSONArray()
            ScheduledTask(
                id = item.optString("id"),
                agentId = item.optString("agentId"),
                agentName = item.optString("agentName"),
                folder = item.optString("folder"),
                text = item.optString("text"),
                minuteOfDay = item.optInt("minute", -1),
                days = (0 until days.length()).mapNotNull { runCatching { DayOfWeek.of(days.optInt(it)) }.getOrNull() }.toSet(),
                enabled = item.optBoolean("enabled"),
                nextRunMs = item.optLong("next"),
                attempts = item.optInt("attempts"),
                lastRunMs = item.optLong("last"),
                lastResult = ScheduleResult.values().firstOrNull { it.name == item.optString("result") },
                approveAll = if (item.has("approve")) item.optBoolean("approve") else null,
            ).takeIf { it.id.isNotEmpty() && it.agentId.isNotEmpty() && it.text.isNotBlank() && it.minuteOfDay in 0..1439 }
        }
    }
}
