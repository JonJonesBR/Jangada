package io.github.jonjonesbr.jangada.chat

import android.app.AlertDialog
import android.widget.Toast
import io.github.jonjonesbr.jangada.AgentToolsActivity
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.OpenCodeAuth
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.ui.ScheduleForm
import io.github.jonjonesbr.jangada.ui.Sheet
import io.github.jonjonesbr.jangada.AppExecutors

/**
 * Menu (⋮), ajustes da conversa, chips de modelo/modo/visualização e preferências por trabalho
 * da [ChatActivity]. Fica fora da tela para enxugar a activity sem mudar textos, ordem ou fluxos.
 */
internal class ChatSettingsFlow(private val activity: ChatActivity) {
    /** Os recursos e o estado da conversa ficam com a tela; lidos a cada uso. */
    private val linux: LinuxEnv get() = activity.linux
    private val service get() = activity.service
    private val engine get() = activity.engine
    private val settings get() = activity.settings
    private val recipe get() = activity.recipe
    private val folder get() = activity.folder
    private val agentId get() = activity.agentId
    private val agentName get() = activity.agentName
    private val isClaude get() = activity.isClaude
    private val chatKey get() = activity.chatKey

    /** As pastas dos ajustes estão sendo lidas (evita abrir o diálogo duas vezes). */
    private var loadingSettings = false

    private fun getString(id: Int) = activity.getString(id)

    private fun getString(id: Int, vararg args: Any) = activity.getString(id, *args)

    /**
     * Menu (⋮) do topo: as ações que saíram da barra, cada uma com uma linha de explicação. Mudanças
     * só aparece numa pasta git; encerrar, só num trabalho isolado (worktree).
     */
    fun showMenu() {
        val rows = mutableListOf<Sheet.Row>()
        fun group(title: Int) {
            rows += Sheet.Row(title = getString(title), header = true) {}
        }
        group(R.string.chat_menu_group_main)
        rows += Sheet.Row(title = getString(R.string.chat_new), description = getString(R.string.chat_menu_new_desc), icon = "＋") {
            if (!activity.busyBlocks(R.string.chat_new_wait)) activity.newConversation()
        }
        rows += Sheet.Row(title = getString(R.string.chat_menu_history), description = getString(R.string.chat_menu_history_desc), icon = "🕘") {
            activity.requestHistory()
        }
        if (activity.folderBranch != null) rows += Sheet.Row(
            title = getString(R.string.chat_menu_changes),
            description = getString(R.string.sheet_desc_changes),
            icon = "⎇",
        ) { activity.openChanges() }
        rows += Sheet.Row(
            title = getString(R.string.schedule_menu),
            description = getString(R.string.schedule_menu_desc),
            icon = "⏰",
        ) { newSchedule() }
        rows += Sheet.Row(
            title = getString(R.string.chat_menu_settings),
            description = getString(R.string.chat_menu_settings_desc),
            icon = "⚙",
        ) { showChatSettings() }

        group(R.string.chat_menu_group_chat)
        val currentChat = engine
        if (currentChat?.supportsFork == true) {
            val canFork = currentChat.sessionId != null && ChatHandoff.hasConversation(currentChat.items.toList())
            rows += Sheet.Row(
                title = getString(R.string.chat_fork),
                description = getString(if (canFork) R.string.chat_fork_desc else R.string.chat_fork_empty),
                icon = "↱",
                enabled = canFork,
            ) {
                if (!activity.busyBlocks(R.string.chat_fork_wait)) activity.forkConversation()
            }
        }
        rows += Sheet.Row(
            title = getString(R.string.chat_search),
            description = getString(R.string.chat_search_desc),
            icon = "🔎",
            enabled = engine?.items?.isNotEmpty() == true,
        ) { activity.searchConversation() }
        rows += Sheet.Row(
            title = getString(R.string.chat_export),
            description = getString(R.string.chat_export_desc),
            icon = "⇩",
        ) { activity.exportConversation() }
        val canHandoff = ChatHandoff.hasConversation(engine?.items?.toList().orEmpty())
        rows += Sheet.Row(
            title = getString(R.string.chat_handoff),
            description = getString(if (canHandoff) R.string.chat_handoff_desc else R.string.chat_handoff_empty),
            icon = "⇢",
            enabled = canHandoff,
        ) { activity.handoff.start() }
        if (settings.agentCalls) {
            val canJudge = canHandoff || activity.folderBranch != null
            rows += Sheet.Row(
                title = getString(R.string.chat_judge_other),
                description = getString(R.string.chat_judge_other_desc),
                icon = "⚖",
                enabled = canJudge,
            ) { startJudgeWithAnotherAgent() }
        }
        rows += Sheet.Row(title = getString(R.string.chat_jobs), description = getString(R.string.chat_menu_jobs_desc), icon = "⇄") {
            activity.jobSwitcher.showJobs()
        }
        if (activity.hasDeletableMessages()) {
            rows += Sheet.Row(title = getString(R.string.chat_messages_delete_selection), destructive = true) {
                activity.showDeleteMessages()
            }
        }
        if (activity.hasLocalMessageEdits()) {
            rows += Sheet.Row(title = getString(R.string.chat_message_restore)) { activity.restoreLocalMessages() }
        }

        group(R.string.chat_menu_group_project)
        if (activity.folder.isNotEmpty()) rows += Sheet.Row(
            title = getString(R.string.points_title),
            description = getString(R.string.points_menu_desc),
            icon = "↶",
        ) { activity.points.show() }
        if (activity.folderWorktreeOf != null) rows += Sheet.Row(
            title = getString(R.string.chat_worktree_finish),
            description = getString(R.string.chat_menu_finish_desc),
            icon = "⏏",
        ) { loadFolders { folders -> activity.worktrees.showWorktreeFinish(folders) } }
        rows += Sheet.Row(
            title = getString(R.string.preview_title),
            description = getString(R.string.preview_menu_desc),
            icon = "🌐",
        ) { activity.preview.show() }

        group(R.string.chat_menu_group_tools)
        rows += Sheet.Row(
            title = getString(R.string.tools_title),
            description = getString(R.string.tools_menu_desc),
            icon = "🧩",
        ) { activity.startActivity(AgentToolsActivity.intent(activity, activity.folder)) }
        rows += Sheet.Row(
            title = getString(R.string.chat_mode_title),
            description = getString(R.string.chat_menu_mode_desc),
            icon = "🛡",
            enabled = engine != null,
        ) { showModeSheet() }
        rows += autoCompactRow()
        rows += concisenessRow()
        if (recipe?.id == OpenCodeAuth.AGENT_ID) rows += openCodeEconomyRow()
        if (recipe?.id == AcpChat.AGY_ID) rows += agyEconomyRow()
        if (recipe?.id == AcpChat.CODEX_ID) rows += codexEconomyRow()
        if (recipe?.id == AcpChat.COMMAND_CODE_ID) rows += commandCodeEconomyRow()
        if (isClaude) rows += claudeEconomyRow()
        if (isClaude) rows += codeModeRow()
        Sheet(activity).title(agentName).rows(rows).show()
    }

    /** Agenda um pedido para este agente nesta pasta; o que já foi digitado na caixa vira o pedido. */
    private fun newSchedule() {
        val draft = ScheduleForm.draft(activity.agentId, agentName, activity.folder, activity.input.text.toString().trim())
        ScheduleForm(activity).show(draft)
    }

    /**
     * Ajustes da conversa (toque no nome do modelo): modelo e esforço do
     * Claude; nos agentes ACP, os ajustes que cada um oferece (modelo,
     * nível de raciocínio, modo...).
     */
    fun showChatSettings() {
        // As pastas (e o branch de cada uma) são lidas fora da thread principal; o diálogo abre depois.
        if (loadingSettings) return
        loadingSettings = true
        loadFolders { folders ->
            loadingSettings = false
            showSettingsDialog(folders)
        }
    }

    /** Lê as pastas (com o branch de cada uma) fora da thread principal; [then] roda na principal, se a tela existir. */
    fun loadFolders(then: (List<Workspace.Folder>) -> Unit) {
        AppExecutors.io.execute {
            val folders = runCatching { Workspace.list(linux) }.getOrDefault(emptyList())
            activity.onUi { then(folders) }
        }
    }

    private fun showSettingsDialog(folders: List<Workspace.Folder>) {
        // Cada linha leva a sua ação; a ordem da lista é a da tela.
        val rows = mutableListOf<Sheet.Row>()
        rows += Sheet.Row(
            title = getString(R.string.chat_setting_folder),
            value = activity.jobSwitcher.folderLabel(folders),
            icon = "📁",
            description = getString(R.string.sheet_desc_folder),
        ) { activity.jobSwitcher.chooseFolder(folders) }
        val current = folders.firstOrNull { it.name == folder }
        if (current?.branch != null) rows += Sheet.Row(
            title = getString(R.string.chat_setting_changes),
            icon = "⎇",
            description = getString(R.string.sheet_desc_changes),
        ) { activity.openChanges() }
        if (current?.worktreeOf != null) rows += Sheet.Row(title = getString(R.string.chat_worktree_finish), icon = "⏏") {
            activity.worktrees.showWorktreeFinish(folders)
        }
        if (isClaude) {
            rows += claudeModelRow()
            rows += claudeEffortRow()
        }
        rows += viewRow()
        // O OpenCode tem contas e chaves próprias: conectadas pelo app, sem passar pelo chat.
        if (recipe?.id == OpenCodeAuth.AGENT_ID) rows += Sheet.Row(
            title = getString(R.string.opencode_auth_row),
            description = getString(R.string.opencode_auth_row_desc),
            icon = "🔑",
        ) { activity.openCode.openAccounts() }
        if (recipe?.id == OpenCodeAuth.AGENT_ID) rows += Sheet.Row(
            title = getString(R.string.opencode_usage_row),
            description = getString(R.string.opencode_usage_row_desc, OpenCodeStats.DAYS),
            icon = "📊",
        ) { activity.openCode.openUsage() }
        if (recipe?.id == OpenCodeAuth.AGENT_ID) rows += openCodeEconomyRow()
        if (recipe?.id == AcpChat.AGY_ID) rows += agyEconomyRow()
        if (recipe?.id == AcpChat.CODEX_ID) rows += codexEconomyRow()
        if (recipe?.id == AcpChat.COMMAND_CODE_ID) rows += commandCodeEconomyRow()
        // Sem ajustes do agente (ou sem chat pronto), o painel mostra a pasta e a visualização, que são do app.
        if (!isClaude) rows += optionRows(engine as? AcpChat)
        // Agente pronto que não oferece modos: diz que ele pergunta antes de agir (em vez de sumir sem explicação).
        if (!isClaude && engine is AcpChat && engine?.modeChoices.isNullOrEmpty() && engine?.running == true) {
            val noModes = if (engine?.autoApprove == true) R.string.chat_mode_none_approve else R.string.chat_mode_none
            rows += Sheet.Row(title = getString(noModes), icon = "🛡", enabled = false) {}
        }
        Sheet(activity).title(getString(R.string.chat_settings_title)).rows(rows).show()
    }

    /** Toque no chip de modelo: no Claude, as linhas Modelo e Esforço; no ACP, as opções que o agente oferece. */
    fun showModelSheet() {
        if (isClaude) {
            Sheet(activity)
                .title(getString(R.string.chat_model_effort_title))
                .rows(listOf(claudeModelRow(), claudeEffortRow()))
                .show()
        } else {
            Sheet(activity).title(agentName).rows(optionRows(engine as? AcpChat)).show()
        }
    }

    /** Linha do modelo do Claude (ajustes e painel do chip de modelo). */
    private fun claudeModelRow() = Sheet.Row(title = getString(R.string.chat_setting_model), value = modelLabel(settings.chatModel), icon = "🧠") {
        chooseClaude(
            R.string.chat_setting_model, ClaudeModels.CHOICES, settings.chatModel, ::modelLabel,
            note = { ClaudeModels.noteRes(it)?.let { res -> getString(res) } },
            confirm = activity.costWarnings::beforeModelSwitch,
        ) { settings.chatModel = it }
    }

    /** Linha do esforço do Claude (ajustes e painel do chip de modelo). */
    private fun claudeEffortRow(): Sheet.Row {
        val current = currentClaudeEffort()
        return Sheet.Row(title = getString(R.string.chat_setting_effort), value = effortLabel(current), icon = "⚡") {
            chooseClaude(
                R.string.chat_setting_effort, AppSettings.CHAT_EFFORTS, current, ::effortLabel,
                confirm = activity.costWarnings::beforeEffortSwitch,
                effortOverride = { it },
            ) {
                if (!EffortGuard.isExtremeEffort(it)) settings.chatEffort = it
            }
        }
    }

    private fun currentClaudeEffort(): String =
        (engine as? ChatEngine)?.effectiveEffort ?: settings.chatEffort

    /** Linhas dos ajustes que o agente ACP oferece (modelo, raciocínio, modo...). */
    private fun optionRows(acp: AcpChat?): List<Sheet.Row> = acp?.configOptions.orEmpty().map { option ->
        val fastOn = isFastModeActive(option)
        Sheet.Row(
            title = option.name,
            value = option.currentName,
            description = if (fastOn) getString(R.string.chat_fast_mode_warning) else null,
            icon = if (fastOn) "⚡" else "⚙",
            destructive = fastOn,
        ) { chooseOption(acp, option) }
    }

    /** Escolha do modo de permissão direto do chat: nomes simples e uma frase sobre cada um. */
    fun showModeSheet() {
        val chat = engine ?: return
        val choices = chat.modeChoices
        val rows = choices.map { (id, name) ->
            Sheet.Row(
                title = ModeText.label(activity, id, name),
                description = ModeText.description(activity, id),
                checked = id == chat.currentMode,
                destructive = ModeText.isRisky(id),
            ) { chooseMode(chat, id, name) }
        }.toMutableList()
        // "Aprovar tudo" só aparece quando o agente não oferece um modo arriscado próprio.
        if (choices.none { ModeText.isRisky(it.first) }) rows += approveAllRow(chat)
        Sheet(activity)
            .title(getString(R.string.chat_mode_title))
            .message(getString(R.string.chat_mode_note))
            .rows(rows)
            .show()
    }

    /** Linha "Aprovar tudo" do painel do chip de modo (ver AutoApprove). */
    private fun approveAllRow(chat: AgentChat) = Sheet.Row(
        title = getString(R.string.chat_auto_approve),
        description = getString(R.string.chat_auto_approve_desc),
        checked = chat.autoApprove,
        destructive = true,
    ) { toggleApproveAll(chat) }

    /** Liga o "Aprovar tudo" com confirmação; desligar não pede nada. */
    private fun toggleApproveAll(chat: AgentChat) {
        if (chat.autoApprove) {
            chat.setAutoApprove(false)
            settings.setApproveAllFor(agentId, false)
            return
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.chat_auto_approve)
            .setMessage(R.string.chat_mode_risky_confirm)
            .setPositiveButton(R.string.chat_mode_risky_yes) { _, _ ->
                chat.setAutoApprove(true)
                settings.setApproveAllFor(agentId, true)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun chooseMode(chat: AgentChat, id: String, name: String) {
        if (id == chat.currentMode) return
        if (!ModeText.isRisky(id)) return chat.setMode(id)
        AlertDialog.Builder(activity)
            .setTitle(ModeText.label(activity, id, name))
            .setMessage(R.string.chat_mode_risky_confirm)
            .setPositiveButton(R.string.chat_mode_risky_yes) { _, _ -> chat.setMode(id) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Escolha de uma opção do agente ACP (modelo, nível de raciocínio, modo...). */
    private fun chooseOption(acp: AcpChat?, option: AcpChat.ConfigOption) {
        Sheet(activity)
            .title(option.name)
            .rows(option.choices.map { (id, name) ->
                val fastChoice = option.category == "speed" && id.equals("on", ignoreCase = true)
                Sheet.Row(
                    title = name,
                    description = if (fastChoice) getString(R.string.chat_fast_mode_warning) else null,
                    checked = id == option.current,
                    destructive = fastChoice,
                ) { acp?.setOption(option, id) }
            })
            .show()
    }

    /** Linha "Visualização" dos ajustes: o modo atual como valor, e o que ele mostra como descrição. */
    private fun viewRow() = Sheet.Row(
        title = getString(R.string.chat_setting_view),
        value = getString(viewLabelRes(settings.chatView)),
        icon = "👁",
        description = getString(R.string.sheet_desc_view),
    ) { chooseView() }

    /** Escolha do modo de visualização; muda só a tela, a conversa continua a mesma. */
    fun chooseView() {
        val modes = listOf(AppSettings.VIEW_DETAILED, AppSettings.VIEW_NORMAL, AppSettings.VIEW_SUMMARY)
        Sheet(activity)
            .title(getString(R.string.chat_setting_view))
            .rows(modes.map { mode ->
                Sheet.Row(
                    title = getString(viewLabelRes(mode)),
                    description = getString(viewHintRes(mode)),
                    checked = mode == settings.chatView,
                ) {
                    settings.chatView = mode
                    activity.refresh()
                }
            })
            .show()
    }

    /** Nome curto do modo (linha de ajustes e escolha). */
    fun viewLabelRes(mode: String) = when (mode) {
        AppSettings.VIEW_DETAILED -> R.string.chat_view_detailed
        AppSettings.VIEW_SUMMARY -> R.string.chat_view_summary
        else -> R.string.chat_view_normal
    }

    /** Descrição curta do modo, mostrada ao lado do nome na escolha. */
    private fun viewHintRes(mode: String) = when (mode) {
        AppSettings.VIEW_DETAILED -> R.string.chat_view_detailed_hint
        AppSettings.VIEW_SUMMARY -> R.string.chat_view_summary_hint
        else -> R.string.chat_view_normal_hint
    }

    /** Escolha de modelo/esforço do Claude: reabre a mesma conversa com o novo ajuste. */
    private fun chooseClaude(
        titleRes: Int,
        values: List<String>,
        current: String,
        label: (String) -> String,
        note: (String) -> String? = { null },
        confirm: (() -> Unit) -> Unit = { it() },
        effortOverride: (String) -> String? = { (engine as? ChatEngine)?.effectiveEffort?.takeIf(EffortGuard::isExtremeEffort) },
        save: (String) -> Unit,
    ) {
        Sheet(activity)
            .title(getString(titleRes))
            .rows(values.map { value ->
                Sheet.Row(title = label(value), description = note(value), checked = value == current) {
                    if (value != current && !activity.busyBlocks()) confirm {
                        // O aviso pode ter ficado aberto enquanto um turno começava.
                        if (activity.busyBlocks()) return@confirm
                        save(value)
                        val svc = service
                        if (svc != null) {
                            val id = engine?.sessionId
                            val override = effortOverride(value)
                            activity.reopenChat(svc) {
                                svc.openChat(agentId, folder = folder, resume = id, restart = true, effortOverride = override)
                            }
                        }
                    }
                }
            })
            .show()
    }

    /** O valor como vale neste agente: no Claude, percentual não se aplica (ver AutoCompact.forClaude). */
    private fun autoCompactHere(value: String): String = if (isClaude) AutoCompact.forClaude(value) else value

    /**
     * Linha da compactação automática deste trabalho (painel do chip de contexto e menu ⋮). O valor é
     * curto (o efetivo); quando ele vem do ajuste geral, a descrição diz isso.
     */
    fun autoCompactRow(): Sheet.Row {
        val job = settings.autoCompactOfJob(chatKey)
        val fromGeneral = job == AutoCompact.GLOBAL
        return Sheet.Row(
            title = getString(R.string.auto_compact_title),
            description = if (fromGeneral) getString(R.string.auto_compact_from_general) else null,
            value = autoCompactShort(activity, autoCompactHere(if (fromGeneral) settings.autoCompact else job)),
            icon = "🗜",
        ) { chooseAutoCompact() }
    }

    /**
     * Escolha da compactação deste trabalho: o ajuste geral, o padrão do agente, desligada (só no Claude),
     * os tamanhos e, nos agentes ACP, os percentuais. A nota diz o que esperar em cada caso.
     */
    private fun chooseAutoCompact() {
        val job = settings.autoCompactOfJob(chatKey)
        val rows = mutableListOf(
            Sheet.Row(
                title = getString(R.string.auto_compact_global, autoCompactShort(activity, autoCompactHere(settings.autoCompact))),
                checked = job == AutoCompact.GLOBAL,
            ) { saveAutoCompact(AutoCompact.GLOBAL) },
        )
        val values = if (isClaude) AutoCompact.CLAUDE else AutoCompact.ACP_JOB
        rows += values.map { value ->
            Sheet.Row(title = autoCompactText(activity, value), checked = autoCompactHere(job) == value) { saveAutoCompact(value) }
        }
        Sheet(activity)
            .title(getString(R.string.auto_compact_title))
            .message(getString(if (isClaude) R.string.auto_compact_claude_note else R.string.auto_compact_acp_note))
            .rows(rows)
            .show()
    }

    /**
     * Guarda a compactação do trabalho. O Claude só lê o ajuste ao iniciar: se o valor que vale mudou,
     * reabre a mesma conversa (como o modelo e o esforço). Nos ACP, o valor é lido a cada fim de turno.
     */
    private fun saveAutoCompact(value: String) {
        // Só o Claude reabre a conversa; no ACP, mudar o valor não corta nada. Escolher o valor atual não conta.
        if (isClaude && settings.autoCompactOfJob(chatKey) != value && activity.busyBlocks()) return
        val before = autoCompactHere(settings.autoCompactFor(chatKey))
        settings.setAutoCompactOfJob(chatKey, value)
        if (!isClaude || autoCompactHere(settings.autoCompactFor(chatKey)) == before) return
        val svc = service ?: return
        val id = engine?.sessionId
        activity.reopenChat(svc) { svc.openChat(agentId, folder = folder, resume = id, restart = true) }
    }

    /**
     * Linha da concisão das respostas deste trabalho (painel do chip de contexto e menu ⋮). O valor é o
     * efetivo; quando vem do ajuste geral, a descrição diz isso.
     */
    fun concisenessRow(): Sheet.Row {
        val job = settings.concisenessOfJob(chatKey)
        val fromGeneral = job == Conciseness.GLOBAL
        return Sheet.Row(
            title = getString(R.string.conciseness_title),
            description = if (fromGeneral) getString(R.string.conciseness_from_general) else null,
            value = concisenessText(activity, if (fromGeneral) settings.conciseness else job),
            icon = "✂",
        ) { chooseConciseness() }
    }

    /**
     * Escolha da concisão deste trabalho: o ajuste geral ou um dos níveis. A nota diz quando a escolha
     * vale: o Claude guarda as instruções do começo da conversa até compactá-la; nos agentes ACP, o
     * texto vai na primeira mensagem de uma conversa nova.
     */
    private fun chooseConciseness() {
        val job = settings.concisenessOfJob(chatKey)
        val rows = mutableListOf(
            Sheet.Row(
                title = getString(R.string.conciseness_global, concisenessText(activity, settings.conciseness)),
                checked = job == Conciseness.GLOBAL,
            ) { saveConciseness(Conciseness.GLOBAL) },
        )
        rows += Conciseness.GENERAL.map { value ->
            Sheet.Row(title = concisenessText(activity, value), checked = job == value) { saveConciseness(value) }
        }
        Sheet(activity)
            .title(getString(R.string.conciseness_title))
            .message(getString(if (isClaude) R.string.conciseness_claude_note else R.string.conciseness_note))
            .rows(rows)
            .show()
    }

    /**
     * Guarda a concisão do trabalho. No Claude a flag vai na linha de comando do chat: se o nível que
     * vale mudou, reabre a mesma conversa, que passa a usá-lo quando for compactada. Nos ACP, a instrução só entra na
     * próxima conversa nova: aqui só salva.
     */
    private fun saveConciseness(value: String) {
        if (settings.concisenessOfJob(chatKey) == value) return
        val before = settings.concisenessFor(chatKey)
        val after = Conciseness.effective(settings.conciseness, value)
        if (after == before) {
            settings.setConcisenessOfJob(chatKey, value)
            return
        }
        // Mesmo critério da compactação: com turno ou tarefa em andamento, não salva nem reinicia.
        if (isClaude && activity.busyBlocks()) return
        settings.setConcisenessOfJob(chatKey, value)
        if (!isClaude) return
        val svc = service ?: return
        activity.reopenChat(svc) { svc.openChat(agentId, folder = folder, resume = engine?.sessionId, restart = true) }
    }

    /**
     * Linha do Code Mode deste trabalho (só no Claude; painel do chip de contexto e menu ⋮). O valor é o
     * efetivo; quando vem do ajuste geral, a descrição diz isso.
     */
    fun codeModeRow(): Sheet.Row {
        val job = settings.codeModeOfJob(chatKey)
        val fromGeneral = job == CodeMode.GLOBAL
        return Sheet.Row(
            title = getString(R.string.code_mode_title),
            description = if (fromGeneral) getString(R.string.code_mode_from_general) else null,
            value = codeModeText(activity, if (fromGeneral) settings.codeMode else job),
            icon = "⌘",
        ) { chooseCodeMode() }
    }

    /** Escolha do Code Mode deste trabalho: o ajuste geral, ligado ou desligado, com o aviso de segurança. */
    fun chooseCodeMode() {
        val job = settings.codeModeOfJob(chatKey)
        val rows = mutableListOf(
            Sheet.Row(
                title = getString(R.string.code_mode_global, codeModeText(activity, settings.codeMode)),
                checked = job == CodeMode.GLOBAL,
            ) { saveCodeMode(CodeMode.GLOBAL) },
        )
        rows += CodeMode.GENERAL.map { value ->
            Sheet.Row(title = codeModeText(activity, value), checked = job == value) { saveCodeMode(value) }
        }
        Sheet(activity)
            .title(getString(R.string.code_mode_title))
            .message(getString(R.string.code_mode_note))
            .rows(rows)
            .show()
    }

    /**
     * Guarda o Code Mode do trabalho. O modo é lido ao iniciar a conversa e fica fixo nela: se o que vale
     * muda, a conversa nova (sem mensagens) reabre no modo novo; a que já tem mensagens continua como
     * começou, e o painel oferece uma conversa nova.
     */
    private fun saveCodeMode(value: String) {
        if (value == settings.codeModeOfJob(chatKey)) return
        val before = settings.codeModeFor(chatKey)
        val after = CodeMode.effective(settings.codeMode, value)
        if (after == before) {
            settings.setCodeModeOfJob(chatKey, value)
            return
        }
        // Mesmo critério da compactação: com turno ou tarefa em andamento, não salva nem reinicia.
        if (activity.busyBlocks()) return
        settings.setCodeModeOfJob(chatKey, value)
        val svc = service ?: return
        if (engine?.sessionId == null) {
            // Conversa nova (sem mensagens): reabre já no modo novo, sem retomar nada.
            activity.reopenChat(svc) { svc.openChat(agentId, folder = folder, resume = null, restart = true) }
        } else {
            showCodeModeFixed()
        }
    }

    /** Linha da economia do Claude neste trabalho (menu ⋮). O valor é o efetivo, como nas dos outros agentes. */
    private fun claudeEconomyRow(): Sheet.Row {
        val job = settings.claudeEconomyOfJob(chatKey)
        val fromGeneral = job == ClaudeEconomy.GLOBAL
        return Sheet.Row(
            title = getString(R.string.claude_economy_title),
            description = if (fromGeneral) getString(R.string.agy_economy_from_general) else null,
            value = claudeEconomyText(activity, if (fromGeneral) settings.claudeEconomy else job),
            icon = "💰",
        ) { chooseClaudeEconomy() }
    }

    /** Escolha da economia do Claude deste trabalho; vale quando o agente inicia, e a nota avisa. */
    private fun chooseClaudeEconomy() {
        val job = settings.claudeEconomyOfJob(chatKey)
        val rows = mutableListOf(
            Sheet.Row(
                title = getString(R.string.agy_economy_global, claudeEconomyText(activity, settings.claudeEconomy)),
                checked = job == ClaudeEconomy.GLOBAL,
            ) { settings.setClaudeEconomyOfJob(chatKey, ClaudeEconomy.GLOBAL) },
        )
        rows += ClaudeEconomy.GENERAL.map { value ->
            Sheet.Row(title = claudeEconomyText(activity, value), checked = job == value) {
                settings.setClaudeEconomyOfJob(chatKey, value)
            }
        }
        Sheet(activity)
            .title(getString(R.string.claude_economy_title))
            .message(getString(R.string.claude_economy_note))
            .rows(rows)
            .show()
    }

    /**
     * Linha do preset de economia do OpenCode neste trabalho (menu ⋮ e ajustes). O valor é o efetivo;
     * quando vem do ajuste geral, a descrição diz isso.
     */
    fun openCodeEconomyRow(): Sheet.Row {
        val job = settings.openCodeEconomyOfJob(chatKey)
        val fromGeneral = job == OpenCodeEconomy.GLOBAL
        return Sheet.Row(
            title = getString(R.string.opencode_economy_title),
            description = if (fromGeneral) getString(R.string.opencode_economy_from_general) else null,
            value = openCodeEconomyText(activity, if (fromGeneral) settings.openCodeEconomy else job),
            icon = "💰",
        ) { chooseOpenCodeEconomy() }
    }

    /**
     * Escolha do preset de economia deste trabalho: o ajuste geral, ligado ou desligado. O preset é
     * lido quando o agente inicia; a nota avisa disso e que o opencode.json do usuário não muda.
     */
    private fun chooseOpenCodeEconomy() {
        val job = settings.openCodeEconomyOfJob(chatKey)
        val rows = mutableListOf(
            Sheet.Row(
                title = getString(R.string.opencode_economy_global, openCodeEconomyText(activity, settings.openCodeEconomy)),
                checked = job == OpenCodeEconomy.GLOBAL,
            ) { settings.setOpenCodeEconomyOfJob(chatKey, OpenCodeEconomy.GLOBAL) },
        )
        rows += OpenCodeEconomy.GENERAL.map { value ->
            Sheet.Row(title = openCodeEconomyText(activity, value), checked = job == value) {
                settings.setOpenCodeEconomyOfJob(chatKey, value)
            }
        }
        Sheet(activity)
            .title(getString(R.string.opencode_economy_title))
            .message(getString(R.string.opencode_economy_note))
            .rows(rows)
            .show()
    }

    /**
     * Linha do preset de economia do agy neste trabalho (menu ⋮ e ajustes). O valor é o efetivo;
     * quando vem do ajuste geral, a descrição diz isso.
     */
    fun agyEconomyRow(): Sheet.Row {
        val job = settings.agyEconomyOfJob(chatKey)
        val fromGeneral = job == AgyEconomy.GLOBAL
        return Sheet.Row(
            title = getString(R.string.agy_economy_title),
            description = if (fromGeneral) getString(R.string.agy_economy_from_general) else null,
            value = agyEconomyText(activity, if (fromGeneral) settings.agyEconomy else job),
            icon = "💰",
        ) { chooseAgyEconomy() }
    }

    /**
     * Escolha do preset de economia deste trabalho: o ajuste geral, desligado, ligado ou ligado com o
     * modelo leve. O preset é lido quando o agente inicia; a nota avisa disso.
     */
    private fun chooseAgyEconomy() {
        val job = settings.agyEconomyOfJob(chatKey)
        val rows = mutableListOf(
            Sheet.Row(
                title = getString(R.string.agy_economy_global, agyEconomyText(activity, settings.agyEconomy)),
                checked = job == AgyEconomy.GLOBAL,
            ) { settings.setAgyEconomyOfJob(chatKey, AgyEconomy.GLOBAL) },
        )
        rows += AgyEconomy.GENERAL.map { value ->
            Sheet.Row(title = agyEconomyText(activity, value), checked = job == value) {
                settings.setAgyEconomyOfJob(chatKey, value)
            }
        }
        Sheet(activity)
            .title(getString(R.string.agy_economy_title))
            .message(getString(R.string.agy_economy_note))
            .rows(rows)
            .show()
    }

    /**
     * Linha do preset de economia do Codex neste trabalho (menu ⋮ e ajustes). O valor é o efetivo;
     * quando vem do ajuste geral, a descrição diz isso.
     */
    fun codexEconomyRow(): Sheet.Row {
        val job = settings.codexEconomyOfJob(chatKey)
        val fromGeneral = job == CodexEconomy.GLOBAL
        return Sheet.Row(
            title = getString(R.string.codex_economy_title),
            description = if (fromGeneral) getString(R.string.codex_economy_from_general) else null,
            value = codexEconomyText(activity, if (fromGeneral) settings.codexEconomy else job),
            icon = "💰",
        ) { chooseCodexEconomy() }
    }

    /**
     * Escolha do preset de economia do Codex deste trabalho: o ajuste geral, desligado, ligado ou
     * ligado com o modelo leve. O preset é lido quando o agente inicia; a nota avisa disso.
     */
    private fun chooseCodexEconomy() {
        val job = settings.codexEconomyOfJob(chatKey)
        val rows = mutableListOf(
            Sheet.Row(
                title = getString(R.string.codex_economy_global, codexEconomyText(activity, settings.codexEconomy)),
                checked = job == CodexEconomy.GLOBAL,
            ) { settings.setCodexEconomyOfJob(chatKey, CodexEconomy.GLOBAL) },
        )
        rows += CodexEconomy.GENERAL.map { value ->
            Sheet.Row(title = codexEconomyText(activity, value), checked = job == value) {
                settings.setCodexEconomyOfJob(chatKey, value)
            }
        }
        Sheet(activity)
            .title(getString(R.string.codex_economy_title))
            .message(getString(R.string.codex_economy_note))
            .rows(rows)
            .show()
    }

    /** Economia do Command Code deste trabalho (ver CommandCodeEconomy). */
    private fun commandCodeEconomyRow(): Sheet.Row {
        val job = settings.commandCodeEconomyOfJob(chatKey)
        val fromGeneral = job == CommandCodeEconomy.GLOBAL
        return Sheet.Row(
            title = getString(R.string.command_code_economy_title),
            description = if (fromGeneral) getString(R.string.command_code_economy_from_general) else null,
            value = commandCodeEconomyText(activity, if (fromGeneral) settings.commandCodeEconomy else job),
            icon = "💰",
        ) { chooseCommandCodeEconomy() }
    }

    /**
     * Escolha da economia do Command Code deste trabalho: o ajuste geral, desligada, ligada
     * (compactação em 256 mil tokens), ligada com modelo leve ou ligada com modelos `:free`.
     */
    private fun chooseCommandCodeEconomy() {
        val job = settings.commandCodeEconomyOfJob(chatKey)
        val rows = mutableListOf(
            Sheet.Row(
                title = getString(
                    R.string.command_code_economy_global,
                    commandCodeEconomyText(activity, settings.commandCodeEconomy),
                ),
                checked = job == CommandCodeEconomy.GLOBAL,
            ) { settings.setCommandCodeEconomyOfJob(chatKey, CommandCodeEconomy.GLOBAL) },
        )
        rows += CommandCodeEconomy.GENERAL.map { value ->
            Sheet.Row(title = commandCodeEconomyText(activity, value), checked = job == value) {
                settings.setCommandCodeEconomyOfJob(chatKey, value)
            }
        }
        Sheet(activity)
            .title(getString(R.string.command_code_economy_title))
            .message(getString(R.string.command_code_economy_note))
            .rows(rows)
            .show()
    }

    /** Conversa com mensagens: o Code Mode é fixo nela. Oferece uma conversa nova (como o ＋ do menu ⋮). */
    private fun showCodeModeFixed() {
        Sheet(activity)
            .title(getString(R.string.code_mode_title))
            .message(getString(R.string.code_mode_fixed_message))
            .rows(
                listOf(
                    Sheet.Row(title = getString(R.string.chat_new), icon = "＋") {
                        if (!activity.busyBlocks(R.string.chat_new_wait)) activity.newConversation()
                    },
                    Sheet.Row(title = getString(R.string.code_mode_later)) {},
                ),
            )
            .show()
    }

    /**
     * Dispara uma revisão independente com outro agente (papel revisor via `--agent auto`),
     * levando um recorte curto das últimas mensagens da conversa como contexto.
     */
    private fun startJudgeWithAnotherAgent() {
        val recent = engine?.items?.toList().orEmpty()
            .filter {
                (it is ChatItem.User && !it.dropped && !it.auto && it.text.isNotBlank()) ||
                    (it is ChatItem.Assistant && it.text.isNotBlank())
            }
            .takeLast(4)
        val prompt = buildString {
            append(getString(R.string.chat_judge_prompt_header))
            if (recent.isNotEmpty()) {
                append("\n\nRecent conversation context (inspect the project files and git diff directly to verify):\n")
                for (item in recent) {
                    val label = if (item is ChatItem.User) "User" else agentName
                    val raw = when (item) {
                        is ChatItem.User -> item.text
                        is ChatItem.Assistant -> item.text
                        else -> ""
                    }.trim()
                    val snippet = if (raw.length > 700) raw.take(700) + "…" else raw
                    if (length + snippet.length + label.length + 6 > 3500) break
                    append(label).append(": ").append(snippet).append("\n\n")
                }
            }
        }.trim()
        val started = service?.judgeWithAnotherAgent(agentId, folder, prompt) == true
        if (!started) {
            Toast.makeText(activity, R.string.chat_judge_busy, Toast.LENGTH_SHORT).show()
        }
    }

    private fun modelLabel(alias: String) = ClaudeModels.label(alias) { getString(it) }

    fun effortLabel(value: String) = getString(
        when (value) {
            "low" -> R.string.effort_low
            "medium" -> R.string.effort_medium
            "high" -> R.string.effort_high
            "xhigh" -> R.string.effort_xhigh
            "max" -> R.string.effort_max
            else -> R.string.chat_effort_default
        },
    )
}
