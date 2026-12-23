package io.github.jonjonesbr.jangada

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.chat.ChatDrafts
import io.github.jonjonesbr.jangada.linux.FirstProject
import io.github.jonjonesbr.jangada.ui.Sheet

/**
 * Primeiro uso guiado, no cartão de boas-vindas da [HomeActivity]: que conta a pessoa já tem, a instalação do
 * agente certo e um projeto de exemplo com o pedido escrito na caixa do chat. O login fica com o próprio chat.
 */
internal class HomeGuideFlow(private val activity: HomeActivity, private val install: (AgentRecipe) -> Unit) {
    private var card: View? = null
    private var opening = false

    /** Que conta a pessoa tem e o agente que ela já pode usar. */
    private val accounts = listOf(
        R.string.guide_account_claude to TerminalService.CLAUDE,
        R.string.guide_account_chatgpt to "codex",
        R.string.guide_account_google to "antigravity",
        R.string.guide_account_none to "opencode",
    )

    fun bind(card: View) {
        this.card = card
        card.findViewById<Button>(R.id.welcome_dismiss).setOnClickListener { finish() }
        if (AppSettings(activity).welcomeDismissed || !activity.linux.isReady) remove() else render()
    }

    /** Chamado sempre que a lista de agentes muda. */
    fun render() {
        val view = card ?: return
        val chat = activity.recipes.filter { it.hasChat }
        val service = activity.service
        val busy = service?.queuedIds().orEmpty() +
            service?.tasks.orEmpty().filterValues { it.state == TerminalService.AgentTask.State.RUNNING }.keys
        val state = HomeGuideState.of(
            chosen = AppSettings(activity).guideAgent,
            chatAgents = chat.map { it.id },
            installed = chat.filter { it.command in activity.installed.orEmpty() }.map { it.id }.toSet(),
            busy = busy,
        )
        fun name(id: String) = chat.firstOrNull { it.id == id }?.name ?: id
        val step: Int
        val title: String
        val body: String
        val next = view.findViewById<Button>(R.id.welcome_next)
        when (state) {
            HomeGuideState.Choose -> {
                step = 1
                title = activity.getString(R.string.home_welcome_title)
                body = activity.getString(R.string.guide_choose_body)
                next.setText(R.string.guide_choose)
                next.setOnClickListener { askAccount() }
            }
            is HomeGuideState.Installing -> {
                step = 2
                title = activity.getString(R.string.guide_installing_title, name(state.agentId))
                body = activity.getString(R.string.guide_installing_body)
            }
            is HomeGuideState.Ready -> {
                step = 3
                title = activity.getString(R.string.guide_ready_title, name(state.agentId))
                body = activity.getString(R.string.guide_ready_body)
                next.setText(R.string.guide_ready)
                next.setOnClickListener { openExample(state.agentId) }
            }
        }
        view.findViewById<TextView>(R.id.welcome_title).text = title
        view.findViewById<TextView>(R.id.welcome_body).text = body
        view.findViewById<TextView>(R.id.welcome_step).text = activity.getString(R.string.home_welcome_step, step, 3)
        next.visibility = if (state is HomeGuideState.Installing) View.GONE else View.VISIBLE
    }

    private fun askAccount() {
        // Sem o serviço ou a detecção dos agentes, a instalação não teria como começar.
        if (activity.service == null || activity.installed == null) {
            Toast.makeText(activity, R.string.home_agents_checking, Toast.LENGTH_SHORT).show()
            return
        }
        val rows = accounts.mapNotNull { (label, id) ->
            val recipe = activity.recipes.firstOrNull { it.id == id } ?: return@mapNotNull null
            Sheet.Row(
                title = activity.getString(label),
                description = listOfNotNull(recipe.name, recipe.account()).joinToString(": "),
            ) {
                AppSettings(activity).guideAgent = recipe.id
                install(recipe)
                render()
            }
        }
        Sheet(activity)
            .title(activity.getString(R.string.guide_account_title))
            .message(activity.getString(R.string.guide_account_message))
            .rows(rows)
            .show()
    }

    /** Projeto de exemplo com o pedido já escrito: a pessoa lê e toca em enviar. */
    private fun openExample(agentId: String) {
        if (opening) return
        opening = true
        AppExecutors.io.execute {
            val folder = runCatching { FirstProject.open(activity, activity.linux) }.getOrNull()
            activity.runOnUiThread {
                opening = false
                if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                if (folder == null) {
                    Toast.makeText(activity, R.string.chat_folder_create_failed, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val key = TerminalService.chatKey(agentId, folder)
                val drafts = ChatDrafts(activity)
                if (drafts.get(key).isEmpty()) drafts.put(key, activity.getString(R.string.guide_example_prompt))
                finish()
                activity.openChat(agentId, folder)
            }
        }
    }

    private fun finish() {
        AppSettings(activity).welcomeDismissed = true
        remove()
    }

    private fun remove() {
        (card?.parent as? ViewGroup)?.removeView(card)
        card = null
    }
}
