package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.jonjonesbr.jangada.chat.McpServer
import io.github.jonjonesbr.jangada.chat.McpServers
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Skills
import io.github.jonjonesbr.jangada.linux.Workspace

/**
 * "MCP e skills": os servidores MCP que o app liga em todos os chats e as skills guardadas no Debian (as
 * suas e, vindo de um chat, as do projeto).
 */
class AgentToolsActivity : JangadaActivity() {

    private lateinit var settings: AppSettings
    private lateinit var list: LinearLayout
    private val skills by lazy { Skills(LinuxEnv(this).rootfs) }
    private var folder = ""
    private var renderSeq = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = AppSettings(this)
        folder = intent.getStringExtra(EXTRA_FOLDER).orEmpty().takeIf { Workspace.isValidName(it) }.orEmpty()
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
        bar.addView(text(R.string.tools_title, 16f, R.color.setup_text))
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

    private data class McpRow(
        val server: McpServer,
        val effectiveEnabled: Boolean,
        val isOverride: Boolean,
        val missing: List<String>,
    )

    private fun render() {
        val seq = ++renderSeq
        AppExecutors.io.execute {
            val found = runCatching { skills.list(folder) }.getOrDefault(emptyList())
            val store = SecretStore(this)
            val overrides = settings.mcpOverridesFor(folder)
            val servers = settings.mcpServers.map { server ->
                val override = overrides[server.name]
                McpRow(
                    server = server,
                    effectiveEnabled = override ?: server.enabled,
                    isOverride = override != null && override != server.enabled,
                    missing = McpServers.missingKeys(server, store::has),
                )
            }
            runOnUiThread {
                if (!isDestroyed && !isFinishing && seq == renderSeq) renderRows(servers, found, servers.any { it.isOverride })
            }
        }
    }

    private fun renderRows(servers: List<McpRow>, found: List<Skills.Skill>, hasProjectOverrides: Boolean) {
        list.removeAllViews()
        list.addView(heading(R.string.mcp_title))
        list.addView(
            if (folder.isNotEmpty()) text(getString(R.string.mcp_intro_project, folder), 14f, R.color.setup_muted_text)
            else text(R.string.mcp_intro, 14f, R.color.setup_muted_text),
        )
        for (row in servers) list.addView(serverCard(row))
        if (folder.isNotEmpty() && hasProjectOverrides) {
            list.addView(button(R.string.mcp_reset_project) {
                settings.clearMcpOverridesForFolder(folder)
                Toast.makeText(this, R.string.mcp_saved, Toast.LENGTH_SHORT).show()
                render()
            })
        }
        list.addView(button(R.string.mcp_add) { editServer(null) })
        list.addView(button(R.string.mcp_paste) { pasteServers() })

        list.addView(heading(R.string.skills_title))
        list.addView(text(if (found.isEmpty()) R.string.skills_none else R.string.skills_intro, 14f, R.color.setup_muted_text))
        for (skill in found) list.addView(skillCard(skill))
        list.addView(button(R.string.skills_add) { newSkill() })
    }

    // ---- MCP ----

    private fun serverCard(row: McpRow): View = card().apply {
        val server = row.server
        addView(CheckBox(this@AgentToolsActivity).apply {
            text = server.name
            textSize = 15f
            minHeight = dp(48)
            setTextColor(getColor(R.color.setup_text))
            isChecked = row.effectiveEnabled
            setOnCheckedChangeListener { _, checked ->
                if (folder.isNotEmpty()) {
                    settings.setMcpEnabledForFolder(folder, server.name, checked)
                    Toast.makeText(this@AgentToolsActivity, R.string.mcp_saved, Toast.LENGTH_SHORT).show()
                    render()
                } else {
                    save(server, server.copy(enabled = checked))
                }
            }
        })
        addView(text(server.target, 13f, R.color.setup_muted_text).apply { typeface = android.graphics.Typeface.MONOSPACE })
        if (row.isOverride) {
            addView(text(R.string.mcp_project_override, 13f, R.color.accent_text))
        }
        if (row.missing.isNotEmpty()) {
            addView(text(getString(R.string.mcp_missing_keys, row.missing.joinToString(", ")), 13f, R.color.setup_error_text))
        }
        addView(actions(
            button(R.string.mcp_edit) { editServer(server) },
            button(R.string.chat_delete, R.color.setup_error_text) {
                confirm(getString(R.string.mcp_delete_title, server.name), null) { save(server, null) }
            },
        ))
    }

    /** Troca [old] por [new] na lista guardada: null em [old] acrescenta, null em [new] apaga. */
    private fun save(old: McpServer?, new: McpServer?) {
        val servers = settings.mcpServers.toMutableList()
        val index = if (old == null) -1 else servers.indexOfFirst { it.name == old.name }
        if (index >= 0) servers.removeAt(index)
        if (new != null) servers.add(if (index >= 0) index else servers.size, new)
        settings.mcpServers = servers
        if (old != null && old.name != new?.name) settings.renameMcpServerOverrides(old.name, new?.name)
        Toast.makeText(this, R.string.mcp_saved, Toast.LENGTH_SHORT).show()
        render()
    }

    private fun editServer(server: McpServer?) {
        val name = field(R.string.mcp_name_hint, server?.name.orEmpty())
        val target = field(R.string.mcp_target_hint, server?.target.orEmpty())
        val values = field(R.string.mcp_values_hint, server?.let(McpServers::formatValues).orEmpty(), lines = 2)
        form(R.string.mcp_add, R.string.mcp_warning, listOf(name, target, values)) {
            val edited = try {
                McpServers.parse(name.text.toString().trim(), target.text.toString(), values.text.toString())
            } catch (e: McpServers.Invalid) {
                val wrong = when (e.reason) {
                    McpServers.Reason.NAME -> name
                    McpServers.Reason.VALUES -> values
                    else -> target
                }
                wrong.error = getString(message(e.reason))
                return@form false
            }
            if (edited.name != server?.name && settings.mcpServers.any { it.name == edited.name }) {
                name.error = getString(R.string.mcp_error_exists)
                return@form false
            }
            save(server, edited.copy(enabled = server?.enabled ?: true))
            true
        }
    }

    private fun pasteServers() {
        val snippet = field(R.string.mcp_paste_hint, "", lines = 6)
        form(R.string.mcp_paste, R.string.mcp_warning, listOf(snippet)) {
            val added = try {
                McpServers.parseSnippet(snippet.text.toString())
            } catch (e: McpServers.Invalid) {
                snippet.error = getString(message(e.reason))
                return@form false
            }
            val current = settings.mcpServers
            if (added.any { new -> current.any { it.name == new.name } }) {
                snippet.error = getString(R.string.mcp_error_exists)
                return@form false
            }
            settings.mcpServers = current + added
            Toast.makeText(this, R.string.mcp_saved, Toast.LENGTH_SHORT).show()
            render()
            true
        }
    }

    private fun message(reason: McpServers.Reason): Int = when (reason) {
        McpServers.Reason.NAME -> R.string.mcp_error_name
        McpServers.Reason.TARGET -> R.string.mcp_error_target
        McpServers.Reason.INSECURE_URL -> R.string.mcp_error_insecure
        McpServers.Reason.VALUES -> R.string.mcp_error_values
        McpServers.Reason.JSON -> R.string.mcp_error_json
    }

    // ---- Skills ----

    private fun skillCard(skill: Skills.Skill): View = card().apply {
        addView(text(skill.name, 15f, R.color.setup_text))
        if (skill.description.isNotEmpty()) {
            addView(text(skill.description, 13f, R.color.setup_muted_text).apply {
                maxLines = 3
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        if (skill.project != null) addView(text(getString(R.string.skills_from_project, skill.project), 13f, R.color.accent_text))
        addView(actions(
            button(R.string.skills_open) { showSkill(skill) },
            button(R.string.chat_delete, R.color.setup_error_text) {
                confirm(getString(R.string.skills_delete_title, skill.name), getString(R.string.skills_delete_message, skill.guestPath)) {
                    change { skills.delete(skill) }
                }
            },
        ))
    }

    private fun showSkill(skill: Skills.Skill) {
        AppExecutors.io.execute {
            val text = runCatching { skills.read(skill) }.getOrNull().orEmpty()
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                AlertDialog.Builder(this).setTitle(skill.name).setMessage(text).setPositiveButton(android.R.string.ok, null).show()
            }
        }
    }

    private fun newSkill() {
        val name = field(R.string.skills_name_hint, "")
        val description = field(R.string.skills_description_hint, "", lines = 2)
        val instructions = field(R.string.skills_instructions_hint, "", lines = 5)
        form(R.string.skills_add, R.string.skills_add_note, listOf(name, description, instructions)) {
            if (instructions.text.isBlank()) {
                instructions.error = getString(R.string.skills_error_instructions)
                return@form false
            }
            val problem = runCatching {
                skills.create(name.text.toString().trim(), description.text.toString(), instructions.text.toString())
            }.getOrElse { error ->
                Toast.makeText(this, getString(R.string.skills_error_save, error.message.orEmpty()), Toast.LENGTH_LONG).show()
                return@form false
            }
            when (problem) {
                Skills.Problem.NAME -> name.error = getString(R.string.skills_error_name)
                Skills.Problem.EXISTS -> name.error = getString(R.string.mcp_error_exists)
                Skills.Problem.DESCRIPTION -> description.error = getString(R.string.skills_error_description)
                null -> render()
            }
            problem == null
        }
    }

    private fun change(work: () -> Unit) {
        AppExecutors.io.execute {
            val error = runCatching(work).exceptionOrNull()
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (error != null) {
                    Toast.makeText(this, getString(R.string.skills_error_save, error.message.orEmpty()), Toast.LENGTH_LONG).show()
                }
                render()
            }
        }
    }

    // ---- Peças da tela ----

    private fun form(title: Int, note: Int, fields: List<EditText>, onSave: () -> Boolean) {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            for (field in fields) addView(field)
            addView(text(note, 13f, R.color.setup_muted_text))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton(R.string.keys_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        // Com erro, o diálogo fica aberto e nada do que foi digitado se perde.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { if (onSave()) dialog.dismiss() }
    }

    private fun confirm(title: String, message: String?, onYes: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.chat_delete) { _, _ -> onYes() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun field(hintRes: Int, value: String, lines: Int = 1) = EditText(this).apply {
        setHint(hintRes)
        inputType = InputType.TYPE_CLASS_TEXT or
            if (lines > 1) InputType.TYPE_TEXT_FLAG_MULTI_LINE else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        minLines = lines
        textSize = 15f
        setText(value)
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.card_bg)
        setPadding(dp(14), dp(10), dp(14), dp(6))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(10) }
    }

    private fun actions(vararg buttons: Button) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        for (button in buttons) addView(button)
    }

    private fun button(label: Int, color: Int = R.color.accent_text, onClick: () -> Unit) =
        Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            setText(label)
            isAllCaps = false
            minHeight = dp(48)
            setTextColor(getColor(color))
            setOnClickListener { onClick() }
        }

    private fun heading(label: Int) = text(label, 17f, R.color.setup_text).apply { setPadding(0, dp(18), 0, dp(4)) }

    private fun text(label: Int, size: Float, color: Int) = text(getString(label), size, color)

    private fun text(label: String, size: Float, color: Int) = TextView(this).apply {
        text = label
        textSize = size
        setTextColor(getColor(color))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val EXTRA_FOLDER = "folder"

        fun intent(context: Context, folder: String = ""): Intent =
            Intent(context, AgentToolsActivity::class.java).putExtra(EXTRA_FOLDER, folder)
    }
}
