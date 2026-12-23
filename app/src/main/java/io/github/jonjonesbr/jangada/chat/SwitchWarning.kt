package io.github.jonjonesbr.jangada.chat

import android.app.Activity
import android.app.AlertDialog
import io.github.jonjonesbr.jangada.R

/** O que se perde ao trocar um agente entre o chat e o terminal: a troca encerra um para abrir o outro. */
internal data class SwitchWarning(val stopsWork: Boolean, val losesConversation: Boolean) {
    val isNeeded: Boolean get() = stopsWork || losesConversation

    /** Pergunta antes, se houver o que perder; [onSwitch] só roda com a confirmação. */
    fun ask(activity: Activity, agentName: String, onSwitch: () -> Unit) {
        if (!isNeeded) return onSwitch()
        val message = listOfNotNull(
            if (stopsWork) activity.getString(R.string.switch_stops_work, agentName) else null,
            if (losesConversation) activity.getString(R.string.switch_new_conversation, agentName) else null,
        ).joinToString("\n\n")
        AlertDialog.Builder(activity)
            .setTitle(R.string.switch_title)
            .setMessage(message)
            .setPositiveButton(R.string.switch_confirm) { _, _ -> onSwitch() }
            .setNegativeButton(R.string.switch_stay, null)
            .show()
    }

    companion object {
        /** Do terminal para o chat. [running]: o programa da aba está aberto; [busy]: escreveu na tela agora há pouco. */
        fun toChat(resumes: Boolean, running: Boolean, busy: Boolean) =
            SwitchWarning(stopsWork = running && busy, losesConversation = running && !resumes)

        /** Do chat para o terminal. [talked]: já há conversa nele. */
        fun toTerminal(resumes: Boolean, busy: Boolean, talked: Boolean) =
            SwitchWarning(stopsWork = busy, losesConversation = talked && !resumes)
    }
}
