package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.content.Intent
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
import android.widget.Toast
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.service.ScheduleHost
import io.github.jonjonesbr.jangada.service.ScheduledTask
import io.github.jonjonesbr.jangada.service.Schedules
import io.github.jonjonesbr.jangada.ui.ScheduleForm
import io.github.jonjonesbr.jangada.ui.Sheet

internal class RunNowGate {
    private enum class State { IDLE, CHECKING, LAUNCHED }
    private var state = State.IDLE

    val busy: Boolean get() = state != State.IDLE

    fun start(): Boolean {
        if (busy) return false
        state = State.CHECKING
        return true
    }

    fun failed() {
        state = State.IDLE
    }

    fun launched() {
        state = State.LAUNCHED
    }

    fun resume() {
        if (state == State.LAUNCHED) state = State.IDLE
    }
}

/** "Tarefas agendadas": criar, ligar, desligar, editar e apagar. Também nascem no menu de um chat. */
class ScheduledTasksActivity : JangadaActivity() {

    private lateinit var settings: AppSettings
    private lateinit var list: LinearLayout
    private val runNowGate = RunNowGate()
    private val runButtons = mutableListOf<Button>()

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
        runNowGate.resume()
        render()
        // O que está na tela conta como visto: a tela inicial não repete.
        settings.scheduleSeen = settings.scheduledTasks.map(Schedules::outcomeKey).toSet()
    }

    private fun render() {
        list.removeAllViews()
        runButtons.clear()
        list.addView(text(getString(R.string.schedule_intro), 14f, R.color.setup_muted_text))
        list.addView(button(R.string.schedule_new, R.color.accent_text) { chooseAgent() })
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
                ScheduleHost.save(here, task.copy(enabled = checked))
                render()
            }
        })
        addView(text("${task.agentName} · ${task.folder.ifEmpty { "~/projetos" }}", 13f, R.color.setup_muted_text))
        addView(text(task.text, 14f, R.color.setup_text).apply { maxLines = 4 })
        if (ScheduleHost.approvesAll(here, task)) {
            addView(text(getString(R.string.schedule_approves_all), 13f, R.color.setup_error_text))
        }
        if (task.enabled && task.nextRunMs > 0) {
            addView(text(getString(R.string.schedule_next, ScheduleForm.date(here, task.nextRunMs)), 13f, R.color.setup_muted_text))
        }
        task.lastResult?.let { result ->
            val last = getString(R.string.schedule_last, ScheduleForm.date(here, task.lastRunMs), ScheduleHost.message(here, result))
            addView(text(last, 13f, R.color.setup_muted_text))
        }
        val run = button(R.string.schedule_run_now, R.color.accent_text) { runNow(task) }.apply {
            isEnabled = !runNowGate.busy
        }
        runButtons += run
        addView(LinearLayout(here).apply {
            addView(run)
            addView(button(R.string.mcp_edit, R.color.accent_text) { ScheduleForm(here) { render() }.show(task) })
            addView(button(R.string.chat_delete, R.color.setup_error_text) { confirmDelete(task) })
        })
    }

    /** Executa o pedido agora, como na hora marcada: abre a conversa nova do agente na pasta da tarefa e envia. */
    private fun runNow(task: ScheduledTask) {
        if (!runNowGate.start()) return
        runButtons.forEach { it.isEnabled = false }
        AppExecutors.io.execute {
            val available = runCatching {
                val linux = LinuxEnv(this)
                val recipe = AgentCatalog.load(this).firstOrNull { it.id == task.agentId && it.hasChat }
                val installed = AgentPrefs.installedCommands(this).orEmpty()
                linux.isReady && recipe != null && recipe.command in installed &&
                    Workspace.existing(linux.rootfs, task.folder) == task.folder
            }.getOrDefault(false)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (!available) {
                    releaseRunNow()
                    Toast.makeText(this, R.string.schedule_run_unavailable, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                runNowGate.launched()
                startActivity(
                    Intent(this, ChatActivity::class.java)
                        .putExtra(ChatActivity.EXTRA_AGENT_ID, task.agentId)
                        .putExtra(ChatActivity.EXTRA_FOLDER, task.folder)
                        .putExtra(ChatActivity.EXTRA_NEW, true)
                        .putExtra(ChatActivity.EXTRA_SEND, task.text)
                        .putExtra(ChatActivity.EXTRA_APPROVE_ALL, ScheduleHost.approvesAll(this, task)),
                )
            }
        }
    }

    private fun releaseRunNow() {
        runNowGate.failed()
        runButtons.forEach { it.isEnabled = true }
    }

    /** Nova tarefa: o agente, a pasta e o formulário. */
    private fun chooseAgent() {
        val installed = AgentPrefs.installedCommands(this).orEmpty()
        val agents = AgentCatalog.load(this).filter { it.hasChat && it.command in installed }
        when (agents.size) {
            0 -> Toast.makeText(this, R.string.schedule_no_agent, Toast.LENGTH_LONG).show()
            1 -> chooseFolder(agents.single())
            else -> Sheet(this)
                .title(getString(R.string.home_job_pick_agent))
                .rows(agents.map { agent -> Sheet.Row(title = agent.name) { chooseFolder(agent) } })
                .show()
        }
    }

    private fun chooseFolder(agent: AgentRecipe) {
        AppExecutors.io.execute {
            val folders = runCatching { Workspace.list(LinuxEnv(this)) }.getOrDefault(emptyList())
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                val rows = folders.map { folder ->
                    Sheet.Row(title = folder.name, description = Workspace.describe(this, folder)) { newTask(agent, folder.name) }
                }
                Sheet(this)
                    .title(getString(R.string.home_job_pick_folder))
                    .rows(rows + Sheet.Row(title = getString(R.string.chat_folder_root)) { newTask(agent, "") })
                    .show()
            }
        }
    }

    private fun newTask(agent: AgentRecipe, folder: String) =
        ScheduleForm(this) { render() }.show(ScheduleForm.draft(agent.id, agent.name, folder))

    private fun confirmDelete(task: ScheduledTask) {
        AlertDialog.Builder(this)
            .setTitle(R.string.schedule_delete_title)
            .setMessage(task.text.take(300))
            .setPositiveButton(R.string.chat_delete) { _, _ ->
                ScheduleHost.delete(this, task.id)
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
