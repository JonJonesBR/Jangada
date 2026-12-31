package io.github.jonjonesbr.jangada.chat

import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.ui.Sheet
import io.github.jonjonesbr.jangada.AppExecutors

/** Os avisos de [ConversationCost] na tela do chat, com as saídas mais baratas. */
internal class ConversationCostFlow(private val activity: ChatActivity) {
    /** Há uma leitura ou um aviso na tela: outro toque em Enviar não abre um segundo. */
    private var open = false

    /**
     * Antes de enviar o que está na caixa: chama [send] já, ou depois do aviso de volta com a conversa
     * longa. Fechar o aviso não envia nada, e o texto fica na caixa.
     */
    fun beforeSend(send: () -> Unit) = check(ConversationCost::warnsOnReturn, send) { state ->
        Sheet(activity)
            .title(activity.getString(R.string.cost_return_title))
            .message(activity.getString(R.string.cost_return_message, state.tokensK))
            .rows(
                listOf(
                    freshRow(),
                    Sheet.Row(
                        title = activity.getString(R.string.cost_compact_send),
                        description = activity.getString(R.string.cost_compact_send_desc),
                        icon = "🗜",
                    ) {
                        // A mensagem entra na fila e vai quando a compactação acabar.
                        activity.sendAwake("/compact")
                        if (activity.engine?.busy == true) send()
                    },
                    Sheet.Row(title = activity.getString(R.string.cost_send_anyway), icon = "➤") { send() },
                ),
            )
    }

    /** Antes de trocar o modelo do Claude: chama [switch] já, ou depois do aviso de conversa longa. */
    fun beforeModelSwitch(switch: () -> Unit) = check(ConversationCost::warnsOnModelSwitch, switch) { state ->
        Sheet(activity)
            .title(activity.getString(R.string.cost_model_title))
            .message(activity.getString(R.string.cost_model_message, state.tokensK))
            .rows(
                listOf(
                    Sheet.Row(
                        title = activity.getString(R.string.chat_compact_now),
                        description = activity.getString(R.string.cost_model_compact_desc),
                        icon = "🗜",
                    ) { activity.sendAwake("/compact") },
                    freshRow(),
                    Sheet.Row(title = activity.getString(R.string.cost_model_anyway), icon = "🧠") { switch() },
                ),
            )
    }

    /** Antes de trocar o esforço do Claude: avisa se a conversa está longa com cache quente. */
    fun beforeEffortSwitch(switch: () -> Unit) = check(ConversationCost::warnsOnEffortSwitch, switch) { state ->
        Sheet(activity)
            .title(activity.getString(R.string.cost_effort_title))
            .message(activity.getString(R.string.cost_effort_message, state.tokensK))
            .rows(
                listOf(
                    Sheet.Row(
                        title = activity.getString(R.string.chat_compact_now),
                        description = activity.getString(R.string.cost_effort_compact_desc),
                        icon = "🗜",
                    ) { activity.sendAwake("/compact") },
                    freshRow(),
                    Sheet.Row(title = activity.getString(R.string.cost_model_anyway), icon = "⚡") { switch() },
                ),
            )
    }

    private fun freshRow() = Sheet.Row(
        title = activity.getString(R.string.chat_handoff_fresh),
        description = activity.getString(R.string.chat_handoff_fresh_desc),
        icon = "＋",
    ) { activity.startFreshHandoff() }

    /** Só o Claude, com a conversa parada: no meio de um turno o cache está em uso. */
    private fun check(
        warns: (ConversationCost.State?, Long) -> Boolean,
        proceed: () -> Unit,
        sheet: (ConversationCost.State) -> Sheet,
    ) {
        val chat = activity.engine
        val id = chat?.sessionId
        if (!activity.isClaude || chat == null || id == null || chat.busy) return proceed()
        if (open) return
        open = true
        val linux = activity.linux
        val cwd = Workspace.path(activity.folder)
        AppExecutors.io.execute {
            val state = ChatHistory.file(linux, cwd, id)?.let(ConversationCost::read)
            activity.runOnUiThread {
                open = false
                if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                if (state != null && warns(state, System.currentTimeMillis())) sheet(state).show() else proceed()
            }
        }
    }
}
