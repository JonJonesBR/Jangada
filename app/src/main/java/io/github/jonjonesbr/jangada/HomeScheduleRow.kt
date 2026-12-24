package io.github.jonjonesbr.jangada

import android.content.Intent
import android.view.View
import android.widget.TextView
import io.github.jonjonesbr.jangada.service.ScheduleHost
import io.github.jonjonesbr.jangada.service.Schedules
import io.github.jonjonesbr.jangada.ui.ScheduleForm

/** Linha das tarefas agendadas na Home: a que deu errado e ainda não foi vista ou, sem nenhuma, a próxima. */
internal class HomeScheduleRow(private val activity: HomeActivity) {

    fun render() {
        val row = activity.findViewById<TextView>(R.id.home_schedule) ?: return
        val settings = AppSettings(activity)
        val tasks = settings.scheduledTasks
        val trouble = Schedules.unseenTrouble(tasks, settings.scheduleSeen)
        val result = trouble?.lastResult
        val next = Schedules.next(tasks)
        when {
            result != null -> {
                row.text = activity.getString(R.string.schedule_home_trouble, trouble.agentName, ScheduleHost.message(activity, result))
                row.setTextColor(activity.getColor(R.color.setup_error_text))
            }
            next != null -> {
                row.text = activity.getString(R.string.schedule_home_next, ScheduleForm.date(activity, next.nextRunMs), next.agentName)
                row.setTextColor(activity.getColor(R.color.setup_text))
            }
        }
        row.visibility = if (result != null || next != null) View.VISIBLE else View.GONE
        row.setOnClickListener { activity.startActivity(Intent(activity, ScheduledTasksActivity::class.java)) }
    }
}
