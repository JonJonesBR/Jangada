package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.jonjonesbr.jangada.service.ScheduleHost
import io.github.jonjonesbr.jangada.service.ScheduledTask
import io.github.jonjonesbr.jangada.ui.ScheduleForm

/** "Tarefas agendadas": ligar, desligar, editar e apagar. As novas nascem no menu de um chat. */
class ScheduledTasksActivity : JangadaActivity() {

    private lateinit var settings: AppSettings
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = AppSettings(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.setup_bg))
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(getColor(R.color.bar_bg))
            minimumHeight = dp(48)
        }
        bar.addView(TextView(this).apply {
            setText(R.string.terminal_home_arrow)
            setTextColor(getColor(R.color.bar_text))
            textSize = 15f
            minHeight = dp(48)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener { finish() }
        })
        bar.addView(text(getString(R.string.schedule_title), 16f, R.color.setup_text))
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(24))
        }
        root.addView(ScrollView(this).apply { addView(list) })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        list.removeAllViews()
        list.addView(text(getString(R.string.schedule_intro), 14f, R.color.setup_muted_text))
        for (task in settings.scheduledTasks) list.addView(card(task))
    }

    private fun card(task: ScheduledTask): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.card_bg)
        setPadding(dp(14), dp(10), dp(14), dp(6))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(10) }
        val here = this@ScheduledTasksActivity
        addView(CheckBox(here).apply {
            text = getString(R.string.schedule_row, ScheduleForm.time(here, task.minuteOfDay), ScheduleForm.days(here, task.days))
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            minHeight = dp(48)
            setTextColor(getColor(R.color.setup_text))
            isChecked = task.enabled
            setOnCheckedChangeListener { _, checked ->
                ScheduleForm.save(here, task.copy(enabled = checked))
                render()
            }
        })
        addView(text("${task.agentName} · ${task.folder.ifEmpty { "~/projetos" }}", 13f, R.color.setup_muted_text))
        addView(text(task.text, 14f, R.color.setup_text).apply { maxLines = 4 })
        if (task.enabled && task.nextRunMs > 0) {
            addView(text(getString(R.string.schedule_next, ScheduleForm.date(here, task.nextRunMs)), 13f, R.color.setup_muted_text))
        }
        task.lastResult?.let { result ->
            val last = getString(R.string.schedule_last, ScheduleForm.date(here, task.lastRunMs), ScheduleHost.message(here, result))
            addView(text(last, 13f, R.color.setup_muted_text))
        }
        addView(LinearLayout(here).apply {
            addView(button(R.string.mcp_edit, R.color.accent_text) { ScheduleForm(here) { render() }.show(task) })
            addView(button(R.string.chat_delete, R.color.setup_error_text) { confirmDelete(task) })
        })
    }

    private fun confirmDelete(task: ScheduledTask) {
        AlertDialog.Builder(this)
            .setTitle(R.string.schedule_delete_title)
            .setMessage(task.text.take(300))
            .setPositiveButton(R.string.chat_delete) { _, _ ->
                settings.scheduledTasks = settings.scheduledTasks.filter { it.id != task.id }
                ScheduleHost.arm(this)
                render()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun button(label: Int, color: Int, onClick: () -> Unit) =
        Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            setText(label)
            isAllCaps = false
            minHeight = dp(48)
            setTextColor(getColor(color))
            setOnClickListener { onClick() }
        }

    private fun text(label: String, size: Float, color: Int) = TextView(this).apply {
        text = label
        textSize = size
        setTextColor(getColor(color))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
