package io.github.jonjonesbr.jangada.chat

import android.content.Context
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ListPopupWindow
import io.github.jonjonesbr.jangada.R

/** Popup de sugestões de comandos "/" e menções "@arquivo" ancorado na caixa de texto do chat. */
internal class ChatCommandBar(
    private val context: Context,
    private val input: EditText,
    private val rowHeightPx: Int,
    private val maxSuggestions: Int,
    private val onPick: (CommandSuggestion) -> Unit,
    private val filePaths: () -> List<String> = { emptyList() },
    private val onPickFile: (FileMentionSuggestions.MentionToken, String) -> Unit = { _, _ -> },
) {
    private sealed class Entry {
        data class Command(val suggestion: CommandSuggestion) : Entry()
        data class File(val token: FileMentionSuggestions.MentionToken, val path: String) : Entry()
    }

    private var popup: ListPopupWindow? = null
    private var matches: List<Entry> = emptyList()

    fun update(resumed: Boolean, chat: AgentChat?) {
        val text = input.text.toString()
        val next: List<Entry> = if (resumed && chat != null && input.width > 0) {
            val commands = suggestionsFor(text, chat.supportsHistory, chat.commands, maxSuggestions, chat.supportsFork)
            if (commands.isNotEmpty()) {
                commands.map { Entry.Command(it) }
            } else {
                val cursor = input.selectionStart.takeIf { it >= 0 } ?: text.length
                val mention = FileMentionSuggestions.activeMention(text, cursor)
                if (mention != null) {
                    FileMentionSuggestions.filterPaths(filePaths(), mention.query, maxSuggestions)
                        .map { Entry.File(mention, it) }
                } else {
                    emptyList()
                }
            }
        } else {
            emptyList()
        }
        if (next.isEmpty()) {
            dismiss()
            return
        }
        val window = popup ?: ListPopupWindow(context).also {
            it.setAnchorView(input)
            it.isModal = false
            it.inputMethodMode = ListPopupWindow.INPUT_METHOD_NEEDED
            it.setBackgroundDrawable(context.getDrawable(R.drawable.card_bg))
            it.setOnItemClickListener { _, _, position, _ ->
                when (val entry = matches.getOrNull(position)) {
                    is Entry.Command -> onPick(entry.suggestion)
                    is Entry.File -> onPickFile(entry.token, entry.path)
                    null -> Unit
                }
            }
            popup = it
        }
        if (window.isShowing && next == matches) return
        matches = next
        window.setAdapter(ArrayAdapter(context, android.R.layout.simple_list_item_1, next.map(::label)))
        window.width = input.width
        val height = next.size * rowHeightPx
        window.height = height
        window.setVerticalOffset(-(input.height + height))
        window.show()
    }

    fun dismiss() {
        popup?.dismiss()
        matches = emptyList()
    }

    private fun label(entry: Entry): String = when (entry) {
        is Entry.File -> "@${entry.path}"
        is Entry.Command -> when (val suggestion = entry.suggestion) {
            is CommandSuggestion.App -> "/${suggestion.command.command} — ${context.getString(appCommandDescRes(suggestion.command))}"
            is CommandSuggestion.Agent -> commandLabel(suggestion.command)
        }
    }

    private fun appCommandDescRes(cmd: AppCommand): Int = when (cmd) {
        AppCommand.NEW -> R.string.chat_cmd_new
        AppCommand.CLEAR -> R.string.chat_cmd_clear
        AppCommand.RESET -> R.string.chat_cmd_reset
        AppCommand.RESUME -> R.string.chat_cmd_resume
        AppCommand.FORK -> R.string.chat_cmd_fork
        AppCommand.COMPACT -> R.string.chat_cmd_compact
    }
}
