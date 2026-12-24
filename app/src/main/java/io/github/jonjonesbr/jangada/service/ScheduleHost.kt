package io.github.jonjonesbr.jangada.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.jonjonesbr.jangada.AgentPrefs
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.ScheduledTasksActivity
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.chat.AgentChat
import io.github.jonjonesbr.jangada.chat.ChatAttention
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Workspace
import java.time.ZoneId

/**
 * Manda aos agentes os pedidos agendados. Cada vez abre uma conversa nova naquele agente e naquela pasta;
 * a anterior continua no histórico. Só na thread principal.
 */
internal class ScheduleHost(private val service: TerminalService) {

    /** Conversas abertas por uma tarefa, enquanto o pedido dela não terminou: chat -> id da tarefa. */
    private val working = HashMap<AgentChat, String>()

    fun runDue() {
        val settings = AppSettings(service)
        settleInterrupted(settings)
        val zone = ZoneId.systemDefault()
        for (task in settings.scheduledTasks) {
            val now = System.currentTimeMillis()
            if (!Schedules.isDue(task, now)) continue
            val result = if (Schedules.isMissed(task, now)) ScheduleResult.MISSED else start(task)
            val after = Schedules.after(task, result, now, zone)
            // A lista é relida: a tarefa pode ter sido mudada ou apagada pela tela.
            settings.scheduledTasks = settings.scheduledTasks.map { if (it.id == task.id) after else it }
            // Adiada ainda não é notícia; iniciada avisa pelo próprio chat, quando o agente termina.
            if (result != ScheduleResult.STARTED && after.lastRunMs == now) warn(service, task, result)
        }
        arm(service)
    }

    private fun start(task: ScheduledTask): ScheduleResult {
        val linux = LinuxEnv(service)
        if (!linux.isReady || Workspace.existing(linux.rootfs, task.folder) != task.folder) return ScheduleResult.NOT_READY
        val recipe = AgentCatalog.load(service).firstOrNull { it.id == task.agentId && it.hasChat } ?: return ScheduleResult.NOT_READY
        // Agente desinstalado depois de agendar: sem isto, a tarefa constaria como enviada.
        if (AgentPrefs.installedCommands(service)?.contains(recipe.command) == false) return ScheduleResult.NOT_READY
        if (service.chat(task.agentId, task.folder)?.busy == true || service.folderBusy(task.folder)) return ScheduleResult.BUSY
        // Com o chat aberto na tela, uma conversa nova tiraria a que a pessoa está lendo ou escrevendo.
        if (service.visibleChat == TerminalService.chatKey(task.agentId, task.folder)) return ScheduleResult.BUSY
        if (!service.makeRoomFor(task.agentId, task.folder)) return ScheduleResult.BUSY
        val chat = service.openChat(task.agentId, task.folder, restart = true, scheduledApproval = approvesAll(service, task))
        working.values.remove(task.id)
        working[chat] = task.id
        chat.sendMessage(task.text)
        return ScheduleResult.STARTED
    }

    /** O agente de uma conversa avisou algo: se ela veio de uma tarefa, a lista passa a mostrar como o pedido ficou. */
    fun onAttention(chat: AgentChat, attention: ChatAttention) {
        val id = working[chat] ?: return
        val result = Schedules.resultOf(attention) ?: return
        // Depois do primeiro fim, o que a pessoa continuar na conversa não é mais da tarefa.
        if (result != ScheduleResult.WAITING) working.remove(chat)
        val settings = AppSettings(service)
        settings.scheduledTasks = settings.scheduledTasks.map { if (it.id == id) it.copy(lastResult = result) else it }
    }

    companion object {
        private const val TAG = "JangadaSchedule"
        private const val NOTIFICATION = 9002

        /** Já refeito desde que o processo do app nasceu (ver [refreshOnOpen]). Só na thread principal. */
        private var refreshed = false
        /** Já se marcou, neste processo, o que o anterior deixou pela metade. Só na thread principal. */
        private var settled = false

        /** Antes de qualquer tarefa deste processo rodar, senão ela mesma pareceria interrompida. */
        private fun settleInterrupted(settings: AppSettings) {
            if (settled) return
            settled = true
            val tasks = settings.scheduledTasks
            val checked = Schedules.interrupted(tasks)
            if (checked != tasks) settings.scheduledTasks = checked
        }

        private fun warn(context: Context, task: ScheduledTask, result: ScheduleResult) {
            val open = Intent(context, ScheduledTasksActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val text = message(context, result)
            val notice = ServiceNotifications.attention(context, NOTIFICATION, context.getString(R.string.schedule_notify_title), text, open)
                .setStyle(Notification.BigTextStyle().bigText(text + "\n" + task.text.take(200)))
            // Um aviso por tarefa: com o mesmo número, a segunda apagaria a primeira.
            context.getSystemService(NotificationManager::class.java)?.notify(task.id, NOTIFICATION, notice.build())
        }

        /** Grava a tarefa (nova ou editada) com a próxima vez calculada, e refaz o alarme. */
        fun save(context: Context, task: ScheduledTask) {
            val settings = AppSettings(context)
            val armed = Schedules.arm(task, System.currentTimeMillis(), ZoneId.systemDefault())
            val tasks = settings.scheduledTasks
            settings.scheduledTasks = if (tasks.any { it.id == task.id }) tasks.map { if (it.id == task.id) armed else it } else tasks + armed
            arm(context)
        }

        fun delete(context: Context, id: String) {
            val settings = AppSettings(context)
            settings.scheduledTasks = settings.scheduledTasks.filter { it.id != id }
            arm(context)
        }

        /** Se o agente vai fazer tudo sem perguntar quando a tarefa rodar. */
        fun approvesAll(context: Context, task: ScheduledTask): Boolean =
            task.approveAll ?: AppSettings(context).approveAllFor(task.agentId)

        fun message(context: Context, result: ScheduleResult): String = context.getString(
            when (result) {
                ScheduleResult.STARTED -> R.string.schedule_result_started
                ScheduleResult.MISSED -> R.string.schedule_result_missed
                ScheduleResult.BUSY -> R.string.schedule_result_busy
                ScheduleResult.NOT_READY -> R.string.schedule_result_not_ready
                ScheduleResult.DONE -> R.string.schedule_result_done
                ScheduleResult.WAITING -> R.string.schedule_result_waiting
                ScheduleResult.FAILED -> R.string.schedule_result_failed
                ScheduleResult.INTERRUPTED -> R.string.schedule_result_interrupted
            },
        )

        /** Marca no Android o alarme da próxima tarefa, ou desmarca se não há nenhuma. */
        fun arm(context: Context, notBeforeMs: Long = 0L) {
            val alarms = context.getSystemService(AlarmManager::class.java) ?: return
            val intent = Intent(context, ScheduleReceiver::class.java).setAction(ScheduleReceiver.ACTION_DUE)
            val pending = PendingIntent.getBroadcast(
                context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val next = Schedules.nextAlarm(AppSettings(context).scheduledTasks) ?: return alarms.cancel(pending)
            val at = maxOf(next, notBeforeMs)
            // Exato e mesmo em repouso: é também o que deixa o serviço ir ao primeiro plano no Android 12+.
            runCatching { alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending) }.onFailure {
                Log.w(TAG, "alarme exato recusado", it)
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            }
        }

        /**
         * Refaz as horas e o alarme: celular ligado de novo, app atualizado, hora ou fuso trocado, backup
         * restaurado. Com [warnMissed], avisa das tarefas cuja hora passou sem rodar.
         */
        fun refresh(context: Context, warnMissed: Boolean = true) {
            refreshed = true
            val settings = AppSettings(context)
            settleInterrupted(settings)
            val tasks = settings.scheduledTasks
            if (tasks.isNotEmpty()) {
                val now = System.currentTimeMillis()
                settings.scheduledTasks = Schedules.refresh(tasks, now, ZoneId.systemDefault())
                val missed = tasks.filter { Schedules.isMissed(it, now) }
                if (warnMissed && missed.isNotEmpty()) {
                    ServiceNotifications.createChannels(context)
                    missed.forEach { warn(context, it, ScheduleResult.MISSED) }
                }
            }
            arm(context)
        }

        /**
         * Uma tela do app abriu. Uma parada forçada apaga os alarmes do app e encerra o processo, sem avisar:
         * na primeira tela de cada processo, o alarme é refeito.
         */
        fun refreshOnOpen(context: Context) {
            if (!refreshed) refresh(context)
        }
    }
}

/** Recebe o alarme das tarefas agendadas e os avisos do Android que apagam ou mudam alarmes. */
class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_DUE) {
            ScheduleHost.refresh(context)
            return
        }
        val run = Intent(context, TerminalService::class.java).setAction(TerminalService.ACTION_RUN_SCHEDULED)
        runCatching { context.startForegroundService(run) }.onFailure {
            Log.w("JangadaSchedule", "serviço não iniciou", it)
            // O alarme já foi gasto: marca outro para daqui a pouco, senão as tarefas parariam até o app abrir.
            ScheduleHost.arm(context, notBeforeMs = System.currentTimeMillis() + Schedules.RETRY_MS)
        }
    }

    companion object {
        const val ACTION_DUE = "io.github.jonjonesbr.jangada.SCHEDULE_DUE"
    }
}
