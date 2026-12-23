package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.text.InputType
import android.text.format.DateUtils
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import io.github.jonjonesbr.jangada.linux.Branches
import io.github.jonjonesbr.jangada.linux.Git
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.ui.Sheet
import kotlin.concurrent.thread

/** "Branch e histórico" da tela de mudanças: trocar ou criar uma branch e ver os últimos commits. */
internal class BranchFlow(
    private val activity: ChangesActivity,
    private val linux: LinuxEnv,
    private val showText: (title: Int, body: String) -> Unit,
    private val onChanged: () -> Unit,
) {
    private var working = false

    fun show(folder: String, cwd: String) = work({ Branches.list(linux, cwd) }) { branches ->
        if (branches == null) return@work toast(R.string.branch_failed)
        val rows = mutableListOf(
            Sheet.Row(activity.getString(R.string.branch_log), activity.getString(R.string.branch_log_desc), icon = "↺") { showLog(cwd) },
            Sheet.Row(activity.getString(R.string.branch_new), activity.getString(R.string.branch_new_desc), icon = "+") { askName(folder, cwd) },
        )
        branches.mapTo(rows) { branch ->
            Sheet.Row(
                title = branch.name,
                description = if (branch.elsewhere) activity.getString(R.string.branch_elsewhere) else branch.subject,
                checked = branch.current,
                enabled = !branch.elsewhere,
            ) { if (!branch.current) confirmSwitch(folder, cwd, branch.name) }
        }
        Sheet(activity).title(activity.getString(R.string.branch_title)).rows(rows).show()
    }

    private fun confirmSwitch(folder: String, cwd: String, name: String) {
        if (busy(folder)) return toast(R.string.points_busy)
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.branch_switch_title, name))
            .setMessage(R.string.branch_switch_message)
            .setPositiveButton(R.string.branch_switch) { _, _ -> change(folder) { Branches.switch(linux, cwd, name) } }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun askName(folder: String, cwd: String) {
        val field = EditText(activity).apply {
            setHint(R.string.branch_name_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
        }
        val side = (20 * activity.resources.displayMetrics.density).toInt()
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.branch_new)
            .setView(FrameLayout(activity).apply {
                setPadding(side, 0, side, 0)
                addView(field)
            })
            .setPositiveButton(R.string.branch_create, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = field.text.toString().trim()
            if (!Branches.validName(name)) {
                field.error = activity.getString(R.string.branch_name_invalid)
                return@setOnClickListener
            }
            dialog.dismiss()
            change(folder) { Branches.create(linux, cwd, name) }
        }
    }

    private fun showLog(cwd: String) = work({ Branches.log(linux, cwd) }) { commits ->
        if (commits.isNullOrEmpty()) return@work toast(R.string.branch_log_empty)
        val rows = commits.map { commit ->
            val time = DateUtils.getRelativeTimeSpanString(commit.timeMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            Sheet.Row(title = commit.subject.ifEmpty { commit.hash }, description = "$time · ${commit.author} · ${commit.hash}") {
                work({ Branches.describe(linux, cwd, commit) }) { result ->
                    if (result == null) toast(R.string.branch_failed) else showText(R.string.branch_commit, result.shown.trim())
                }
            }
        }
        Sheet(activity).title(activity.getString(R.string.branch_log)).rows(rows).show()
    }

    private fun change(folder: String, action: () -> Git.Result) {
        // Um agente trabalhando na pasta veria os arquivos mudarem no meio do que está fazendo.
        if (busy(folder)) return toast(R.string.points_busy)
        work(action) { result ->
            if (result?.code == 0) toast(R.string.branch_done) else showText(R.string.branch_failed, result?.shown.orEmpty())
            onChanged()
        }
    }

    private fun busy(folder: String): Boolean = TerminalService.diagnosticJobs().any { it.folder == folder && it.chat.busy }

    private fun <T> work(block: () -> T, then: (T?) -> Unit) {
        if (working) return
        working = true
        thread(name = "changes-branch") {
            val result = runCatching(block).getOrNull()
            activity.runOnUiThread {
                working = false
                if (!activity.isDestroyed && !activity.isFinishing) then(result)
            }
        }
    }

    private fun toast(message: Int) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
}
