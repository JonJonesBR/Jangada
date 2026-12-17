package io.github.jonjonesbr.jangada.chat

import android.content.Context
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ListPopupWindow
import io.github.jonjonesbr.jangada.R

/** Popup de sugestões de comandos "/" ancorado na caixa de texto do chat. */
internal class ChatCommandBar(
    private val context: Context,
    private val input: EditText,
    private val rowHeightPx: Int,
    private val maxSuggestions: Int,
    private val onPick: (CommandSuggestion) -> Unit,
) {
    private var popup: ListPopupWindow? = null
    private var matches: List<CommandSuggestion> = emptyList()

    fun update(resumed: Boolean, chat: AgentChat?) {
        val text = input.text.toString()
        val next = if (resumed && chat != null && input.width > 0) {
            computeCommandSuggestions(text, chat.supportsHistory, chat.commands, maxSuggestions)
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
                matches.getOrNull(position)?.let(onPick)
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

    private fun label(suggestion: CommandSuggestion): String = when (suggestion) {
        is CommandSuggestion.App -> "/${suggestion.command.command} — ${context.getString(appCommandDescRes(suggestion.command))}"
        is CommandSuggestion.Agent -> commandLabel(suggestion.command)
    }

    private fun appCommandDescRes(cmd: AppCommand): Int = when (cmd) {
        AppCommand.NEW -> R.string.chat_cmd_new
        AppCommand.CLEAR -> R.string.chat_cmd_clear
        AppCommand.RESET -> R.string.chat_cmd_reset
        AppCommand.RESUME -> R.string.chat_cmd_resume
        AppCommand.COMPACT -> R.string.chat_cmd_compact
    }
}
