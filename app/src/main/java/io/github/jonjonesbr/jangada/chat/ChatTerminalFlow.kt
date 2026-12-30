package io.github.jonjonesbr.jangada.chat

import android.content.Intent
import android.widget.Toast
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.MainActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.chat.claudeLaunchScript as wrapClaudeLaunchScript

/**
 * Troca da tela de chat para o terminal e fluxo de login pelo navegador ou terminal.
 */
internal class ChatTerminalFlow(private val activity: ChatActivity) {
    /** Pergunta antes quando a troca interrompe o agente ou a conversa não continua no terminal. */
    fun switchToTerminal() {
        val engine = activity.engine
        SwitchWarning.toTerminal(
            resumes = activity.isClaude,
            busy = engine?.busy == true,
            talked = engine?.items?.any { it is ChatItem.User } == true,
        ).ask(activity, activity.agentName, ::openInTerminal)
    }

    private fun openInTerminal() {
        val svc = activity.service ?: return
        val recipe = activity.recipe
        val id = activity.engine?.sessionId
        val wasBusy = activity.engine?.busy == true
        val script: String
        if (activity.isClaude) {
            val resume = when {
                id == null -> ""
                wasBusy -> " --resume ${AgentRecipe.q(id)} " + AgentRecipe.q(activity.getString(R.string.chat_continue_prompt))
                else -> " --resume ${AgentRecipe.q(id)}"
            }
            val model = activity.settings.chatModel.takeIf { it.isNotEmpty() }?.let { " --model ${AgentRecipe.q(it)}" } ?: ""
            // Retomando a conversa, vale o esforço dela (pode ser um extremo escolhido só nela).
            val chosen = (activity.engine as? ChatEngine)?.effectiveEffort?.takeIf { id != null } ?: activity.settings.chatEffort
            val effort = chosen.takeIf { it.isNotEmpty() }?.let { " --effort $it" } ?: ""
            script = claudeLaunchScript(model + effort + resume)
        } else {
            script = recipe?.launchScript(Workspace.path(activity.folder)) ?: return
        }
        openTerminal(svc, script, conversation = if (activity.isClaude) id else null)
    }

    /**
     * Comando que abre o Claude Code na pasta de trabalho do chat; [args] vai depois do comando.
     * Sem [withCodeMode] (login), o Claude abre sem o Code Mode: a confirmação dele não fica na frente do login.
     */
    private fun claudeLaunchScript(args: String, withCodeMode: Boolean = true): String {
        val autoCompact = activity.settings.autoCompactFor(activity.chatKey)
        val economy = activity.settings.claudeEconomyFor(activity.chatKey)
        val model = activity.settings.chatModel
        val chat = activity.engine as? ChatEngine
        val codeMode = resolveClaudeCodeMode(
            withCodeMode = withCodeMode,
            hasSession = chat?.sessionId != null,
            codeModeKnown = chat?.codeModeKnown == true,
            codeModeActive = chat?.codeModeActive == true,
            settingCodeMode = activity.settings.codeModeFor(activity.chatKey),
        )
        val cwd = Workspace.path(activity.folder)
        val baseScript = ClaudeEconomy.envPrefix(economy, autoCompact, model, cwd) +
            AgentRecipe.claudeIn(cwd, exec = false) + args + ClaudeEconomy.args(economy, model) +
            Conciseness.chatArg(activity.settings.conciseness, activity.settings.concisenessOfJob(activity.chatKey)) +
            ClaudeEconomy.envSuffix(economy, autoCompact, model, cwd)
        return wrapClaudeLaunchScript(baseScript, codeMode)
    }

    /**
     * Fecha o chat e abre a tela de terminal com o [script], na pasta do chat;
     * esta tela termina em seguida.
     */
    fun openTerminal(svc: TerminalService, script: String, conversation: String? = null, login: Boolean = false) {
        svc.closeChat(activity.agentId, activity.folder) {
            activity.startActivity(
                Intent(activity, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_TITLE, activity.agentName)
                    .putExtra(MainActivity.EXTRA_AGENT, activity.agentId)
                    .putExtra(MainActivity.EXTRA_SCRIPT, script)
                    .putExtra(MainActivity.EXTRA_FOLDER, activity.folder)
                    .apply {
                        if (conversation != null) putExtra(MainActivity.EXTRA_CONVERSATION, conversation)
                        if (login) putExtra(MainActivity.EXTRA_LOGIN, true)
                    },
            )
            activity.finish()
        }
    }

    /**
     * Login: pelo navegador (o agente faz e o app só espera) ou pela tela
     * do agente no terminal. Neste caso, o chat fecha; depois do login, o
     * botão Chat no topo do terminal traz de volta para cá.
     */
    fun startLogin(card: ChatItem.Login, option: AuthOption) {
        if (option.kind == AuthOption.Kind.AGENT) {
            (activity.engine as? AcpChat)?.login(card, option)
            return
        }
        val svc = activity.service ?: return
        val script = when {
            option.kind == AuthOption.Kind.TERMINAL -> (activity.engine as? AcpChat)?.terminalLoginScript(option)
            activity.isClaude -> claudeLaunchScript("", withCodeMode = false)
            else -> activity.recipe?.launchScript(Workspace.path(activity.folder))
        } ?: return
        Toast.makeText(activity, activity.getString(R.string.login_come_back), Toast.LENGTH_LONG).show()
        openTerminal(svc, script, login = true)
    }
}
