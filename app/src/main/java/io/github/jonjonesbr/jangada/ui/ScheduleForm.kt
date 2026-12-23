package io.github.jonjonesbr.jangada.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.os.PowerManager
import android.text.InputType
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.service.ScheduleHost
import io.github.jonjonesbr.jangada.service.ScheduledTask
import io.github.jonjonesbr.jangada.service.Schedules
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Calendar
import java.util.Locale
import java.util.UUID

/** Cria ou edita uma tarefa agendada: o pedido, a hora e os dias. */
internal class ScheduleForm(private val activity: Activity, private val onSaved: () -> Unit = {}) {

    fun show(task: ScheduledTask) {
        var minute = task.minuteOfDay
        var days = task.days
        var approveAll = ScheduleHost.approvesAll(activity, task)
        fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
        val text = EditText(activity).apply {
            setHint(R.string.schedule_text_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            gravity = Gravity.TOP or Gravity.START
            minLines = 3
            maxLines = 8
            setText(task.text)
        }
        fun button() = Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
            isAllCaps = false
            minHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setTextColor(activity.getColor(R.color.accent_text))
        }
        val timeButton = button()
        val daysButton = button()
        val approveButton = button()
        val whenText = TextView(activity).apply { setTextColor(activity.getColor(R.color.setup_muted_text)) }
        fun render() {
            timeButton.text = activity.getString(R.string.schedule_time, time(activity, minute))
            daysButton.text = activity.getString(R.string.schedule_days, days(activity, days))
            val next = Schedules.nextRun(minute, days, System.currentTimeMillis(), ZoneId.systemDefault())
            approveButton.text = activity.getString(
                R.string.schedule_permissions,
                activity.getString(if (approveAll) R.string.schedule_permissions_all else R.string.schedule_permissions_wait),
            )
            approveButton.setTextColor(activity.getColor(if (approveAll) R.color.setup_error_text else R.color.accent_text))
            whenText.text = activity.getString(R.string.schedule_next, date(activity, next)) + notes(approveAll)
        }
        timeButton.setOnClickListener {
            TimePickerDialog(activity, { _, hour, min ->
                minute = hour * 60 + min
                render()
            }, minute / 60, minute % 60, DateFormat.is24HourFormat(activity)).show()
        }
        daysButton.setOnClickListener {
            val week = weekOrder()
            val chosen = days.toMutableSet()
            AlertDialog.Builder(activity)
                .setTitle(R.string.schedule_days_title)
                .setMultiChoiceItems(
                    week.map { it.getDisplayName(TextStyle.FULL, locale(activity)) }.toTypedArray(),
                    week.map { it in days }.toBooleanArray(),
                ) { _, which, checked -> if (checked) chosen += week[which] else chosen -= week[which] }
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    days = chosen
                    render()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        approveButton.setOnClickListener {
            if (approveAll) {
                approveAll = false
                render()
                return@setOnClickListener
            }
            AlertDialog.Builder(activity)
                .setTitle(R.string.chat_auto_approve)
                .setMessage(R.string.schedule_note_approves)
                .setPositiveButton(R.string.chat_mode_risky_yes) { _, _ ->
                    approveAll = true
                    render()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        render()
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            listOf(text, timeButton, daysButton, approveButton, whenText).forEach { addView(it) }
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.schedule_form_title, task.agentName, task.folder.ifEmpty { "~/projetos" }))
            .setView(ScrollView(activity).apply { addView(content) })
            .setPositiveButton(R.string.keys_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (text.text.isBlank()) {
                text.error = activity.getString(R.string.schedule_text_empty)
                return@setOnClickListener
            }
            val saved = task.copy(
                text = text.text.toString().trim(), minuteOfDay = minute, days = days, enabled = true, approveAll = approveAll,
            )
            save(activity, saved)
            Toast.makeText(activity, R.string.schedule_saved, Toast.LENGTH_SHORT).show()
            dialog.dismiss()
            onSaved()
        }
    }

    /** O que o agente faz se precisar de permissão e, sem a isenção de bateria, que o Android pode cortar a rede do app parado. */
    private fun notes(approveAll: Boolean): String {
        val exempt = runCatching {
            activity.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(activity.packageName)
        }.getOrDefault(true)
        val permissions = activity.getString(if (approveAll) R.string.schedule_note_approves else R.string.schedule_note)
        return "\n\n" + permissions + if (exempt) "" else "\n\n" + activity.getString(R.string.schedule_battery_note)
    }

    companion object {
        /** Tarefa nova, ainda não gravada, para a próxima hora cheia depois de agora. */
        fun draft(agentId: String, agentName: String, folder: String, text: String = "") = ScheduledTask(
            id = UUID.randomUUID().toString(),
            agentId = agentId,
            agentName = agentName,
            folder = folder,
            text = text,
            minuteOfDay = LocalTime.now().plusHours(1).hour * 60,
        )

        /** Grava a tarefa (nova ou editada) com a próxima vez calculada, e refaz o alarme. */
        fun save(activity: Activity, task: ScheduledTask) {
            val settings = AppSettings(activity)
            val armed = Schedules.arm(task, System.currentTimeMillis(), ZoneId.systemDefault())
            val tasks = settings.scheduledTasks
            settings.scheduledTasks = if (tasks.any { it.id == task.id }) tasks.map { if (it.id == task.id) armed else it } else tasks + armed
            ScheduleHost.arm(activity)
        }

        fun time(activity: Activity, minuteOfDay: Int): String {
            val calendar = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, minuteOfDay / 60)
                set(Calendar.MINUTE, minuteOfDay % 60)
            }
            return DateFormat.getTimeFormat(activity).format(calendar.time)
        }

        fun date(activity: Activity, timeMs: Long): String = DateUtils.formatDateTime(
            activity, timeMs, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME,
        )

        fun days(activity: Activity, days: Set<DayOfWeek>): String = when (days.size) {
            0 -> activity.getString(R.string.schedule_once)
            7 -> activity.getString(R.string.schedule_every_day)
            else -> weekOrder().filter { it in days }.joinToString(", ") { it.getDisplayName(TextStyle.SHORT, locale(activity)) }
        }

        private fun weekOrder(): List<DayOfWeek> = listOf(DayOfWeek.SUNDAY) + DayOfWeek.values().filter { it != DayOfWeek.SUNDAY }

        private fun locale(activity: Activity): Locale = activity.resources.configuration.locales[0]
    }
}
