package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.chat.CodeHighlight
import io.github.jonjonesbr.jangada.chat.CodeSpans
import io.github.jonjonesbr.jangada.chat.FileMentionSuggestions
import io.github.jonjonesbr.jangada.linux.ProjectFiles
import io.github.jonjonesbr.jangada.ui.Sheet
import java.nio.file.FileAlreadyExistsException
import kotlin.concurrent.thread

internal class ProjectFilesFlow(
    private val activity: ProjectsActivity,
    private val files: ProjectFiles,
    private val project: String,
    private val export: ProjectFileExport,
    private val service: () -> TerminalService?,
    private val onModified: () -> Unit,
) {
    private var pending = false

    fun browse(folder: List<String> = emptyList(), page: Int = 0): Unit = run({ files.list(folder) }) { entries ->
        val sheet = Sheet(activity).title((listOf(project) + folder).joinToString("/"))
        if (folder.isNotEmpty()) {
            sheet.row(Sheet.Row(activity.getString(R.string.project_files_parent), icon = "↑") { browse(folder.dropLast(1)) })
        }
        sheet.row(Sheet.Row(activity.getString(R.string.project_files_new_file), icon = "＋") {
            askName(R.string.project_files_new_file, folder) { files.create(folder, it, isDirectory = false) }
        })
        sheet.row(Sheet.Row(activity.getString(R.string.project_files_new_folder), icon = "＋") {
            askName(R.string.project_files_new_folder, folder) { files.create(folder, it, isDirectory = true) }
        })
        val start = page * PAGE_SIZE
        sheet.rows(entries.drop(start).take(PAGE_SIZE).map { entry ->
            Sheet.Row(entry.name, icon = if (entry.directory) "📁" else null) { showEntry(folder, entry) }
        })
        // A pasta vazia se explica; antes, só aparecia "Criar arquivo/pasta".
        if (entries.isEmpty()) {
            sheet.row(Sheet.Row(activity.getString(R.string.project_files_empty), enabled = false) {})
        }
        // Paginação no fim: quem acabou de rolar a página chega ao "Próxima" sem voltar ao topo.
        if (page > 0) {
            sheet.row(Sheet.Row(activity.getString(R.string.project_files_previous_page)) { browse(folder, page - 1) })
        }
        if (start + PAGE_SIZE < entries.size) {
            sheet.row(Sheet.Row(activity.getString(R.string.project_files_next_page)) { browse(folder, page + 1) })
        }
        sheet.show()
    }

    private fun showEntry(folder: List<String>, entry: ProjectFiles.Entry) {
        val sheet = Sheet(activity).title(entry.name)
        if (entry.directory) {
            sheet.row(Sheet.Row(activity.getString(R.string.project_files_open_folder)) { browse(folder + entry.name) })
        } else {
            sheet.row(Sheet.Row(activity.getString(R.string.project_files_open)) { export.open(project, folder, entry.name) })
            sheet.row(Sheet.Row(activity.getString(R.string.project_files_edit)) { openEditor(folder, entry.name) })
            if (chatAgents().isNotEmpty()) {
                sheet.row(Sheet.Row(activity.getString(R.string.project_files_ask_agent)) {
                    askAgent(folder, entry.name)
                })
            }
            sheet.row(Sheet.Row(activity.getString(R.string.project_files_share)) { export.share(project, folder, entry.name) })
            sheet.row(Sheet.Row(activity.getString(R.string.project_files_save_phone)) { export.save(project, folder, entry.name) })
        }
        sheet.row(Sheet.Row(activity.getString(R.string.projects_rename)) {
            askName(R.string.projects_rename, folder, entry.name) { files.rename(folder, entry.name, it) }
        })
        sheet.row(Sheet.Row(activity.getString(R.string.chat_delete), destructive = true) {
            confirmDelete(folder, entry)
        }).onDismiss { browse(folder) }.show()
    }

    private fun askName(title: Int, folder: List<String>, original: String = "", change: (String) -> Unit) {
        val input = EditText(activity).apply {
            isSingleLine = true
            setText(original)
            setSelection(text.length)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(input)
            .setNegativeButton(android.R.string.cancel) { _, _ -> browse(folder) }
            .setPositiveButton(android.R.string.ok, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.toString()
            if (!ProjectFiles.validName(name)) {
                input.error = activity.getString(R.string.project_files_invalid_name)
            } else if (name == original) {
                dialog.dismiss()
                browse(folder)
            } else {
                mutate(folder, { change(name) }) { dialog.dismiss() }
            }
        }
    }

    private fun openEditor(folder: List<String>, name: String) = run({ files.read(folder, name) }) { original ->
        if (original == null) {
            toast(R.string.project_files_text_only)
            browse(folder)
        } else {
            val density = activity.resources.displayMetrics.density
            fun dp(value: Int) = (value * density).toInt()
            val input = EditText(activity).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                gravity = Gravity.TOP or Gravity.START
                setHorizontallyScrolling(false)
                setText(original)
                typeface = android.graphics.Typeface.MONOSPACE
                setPadding(dp(16), dp(8), dp(16), dp(8))
            }
            var dirty = false
            var sheet: android.app.Dialog? = null
            val cancel = Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
                setText(android.R.string.cancel)
                isAllCaps = false
                textSize = 14f
                minHeight = dp(48)
                setTextColor(activity.getColor(R.color.setup_muted_text))
            }
            val save = Button(activity).apply {
                setText(R.string.project_files_save)
                isAllCaps = false
                textSize = 14f
                minHeight = dp(48)
                backgroundTintList = ColorStateList.valueOf(activity.getColor(R.color.key_active))
                setTextColor(activity.getColor(R.color.setup_on_accent))
            }
            save.isEnabled = false
            val syntax = CodeHighlight.forFile(name)
            val painter = CodeSpans(activity)
            val repaint = Runnable { painter.paint(input.text, syntax) }
            repaint.run()
            input.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    dirty = s?.toString() != original
                    save.isEnabled = dirty
                    // Colore quando a digitação para: refazer a cada tecla pesaria num arquivo grande.
                    if (syntax != null) {
                        input.removeCallbacks(repaint)
                        input.postDelayed(repaint, REPAINT_MS)
                    }
                }
            })
            val footer = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(16), dp(8), dp(16), dp(8))
                addView(cancel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(
                    save,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) },
                )
            }
            // Tela cheia: o teclado aberto não esconde o Salvar, que fica no rodapé.
            val confirmDiscard: (() -> Unit) -> Unit = { after ->
                AlertDialog.Builder(activity)
                    .setTitle(R.string.project_files_discard_title)
                    .setMessage(R.string.project_files_discard_message)
                    .setPositiveButton(R.string.project_files_discard) { _, _ ->
                        dirty = false
                        after()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            sheet = Sheet(activity)
                .title(name)
                .scrollingContent(input)
                .footer(footer)
                .fillScreen()
                .beforeDismiss {
                    if (!dirty) {
                        true
                    } else {
                        confirmDiscard {
                            sheet?.dismiss()
                            browse(folder)
                        }
                        false
                    }
                }
                .show()
            cancel.setOnClickListener {
                if (!dirty) {
                    sheet?.dismiss()
                    browse(folder)
                } else {
                    confirmDiscard {
                        sheet?.dismiss()
                        browse(folder)
                    }
                }
            }
            save.setOnClickListener {
                val edited = input.text.toString()
                mutate(folder, { files.save(folder, name, original, edited) }) {
                    dirty = false
                    sheet?.dismiss()
                }
            }
            input.requestFocus()
        }
    }

    /** Agentes com chat instalados: quem pode ser perguntado sobre um arquivo do projeto. */
    private fun chatAgents(): List<AgentRecipe> {
        val installed = AgentPrefs.installedCommands(activity).orEmpty()
        return AgentCatalog.load(activity).filter { it.hasChat && it.command in installed }
    }

    /**
     * Abre o chat do agente na pasta deste projeto, com `@caminho` na caixa para a pessoa completar
     * a pergunta. Reaproveita a conversa aberta do agente na pasta, se houver; senão abre uma nova.
     */
    private fun askAgent(folder: List<String>, name: String) {
        val agents = chatAgents()
        if (agents.isEmpty()) {
            toast(R.string.schedule_no_agent)
            return
        }
        val relative = (folder + name).joinToString("/")
        fun open(agent: AgentRecipe) {
            activity.startActivity(
                Intent(activity, ChatActivity::class.java)
                    .putExtra(ChatActivity.EXTRA_AGENT_ID, agent.id)
                    .putExtra(ChatActivity.EXTRA_FOLDER, project)
                    .putExtra(ChatActivity.EXTRA_NEW_IF_NONE, true)
                    .putExtra(ChatActivity.EXTRA_SHARED_TEXT, FileMentionSuggestions.formatMention(relative) + " "),
            )
        }
        if (agents.size == 1) {
            open(agents.single())
        } else {
            Sheet(activity)
                .title(activity.getString(R.string.home_job_pick_agent))
                .rows(agents.map { agent -> Sheet.Row(agent.name) { open(agent) } })
                .show()
        }
    }

    private fun confirmDelete(folder: List<String>, entry: ProjectFiles.Entry) {
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.project_files_delete_title, entry.name))
            .setMessage(if (entry.directory) R.string.project_files_delete_folder else R.string.project_files_delete_file)
            .setNegativeButton(android.R.string.cancel) { _, _ -> browse(folder) }
            .setPositiveButton(R.string.chat_delete) { _, _ ->
                mutate(folder, { files.delete(folder, entry.name) })
            }
            .show()
    }

    private fun mutate(folder: List<String>, work: () -> Unit, close: () -> Unit = {}) {
        if (pending) return
        val svc = service()
        if (svc == null || !svc.reserveProjectFiles(project)) {
            toast(R.string.projects_folder_busy)
            return
        }
        run(work, onComplete = { svc.releaseFolder(project) }) {
            close()
            onModified()
            browse(folder)
        }
    }

    private fun <T> run(work: () -> T, onComplete: () -> Unit = {}, done: (T) -> Unit) {
        if (pending) return
        pending = true
        thread(name = "jangada-project-files") {
            val result = runCatching(work)
            activity.runOnUiThread {
                pending = false
                onComplete()
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                result.fold(done) { error ->
                    toast(when (error) {
                        is FileAlreadyExistsException -> R.string.project_files_exists
                        is ProjectFiles.FileChanged -> R.string.project_files_changed
                        is ProjectFiles.TextTooLarge -> R.string.project_files_text_only
                        else -> R.string.project_files_failed
                    })
                }
            }
        }
    }

    private fun toast(message: Int) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()

    private companion object {
        const val PAGE_SIZE = 50
        const val REPAINT_MS = 300L
    }
}
