package io.github.jonjonesbr.jangada

import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.chat.AcpChat
import io.github.jonjonesbr.jangada.chat.AgentEcosystem
import io.github.jonjonesbr.jangada.chat.AgentRoles
import io.github.jonjonesbr.jangada.chat.AgyEconomy
import io.github.jonjonesbr.jangada.chat.AutoCompact
import io.github.jonjonesbr.jangada.chat.CallStats
import io.github.jonjonesbr.jangada.chat.CallStatsStore
import io.github.jonjonesbr.jangada.chat.ClaudeEconomy
import io.github.jonjonesbr.jangada.chat.ClaudeModels
import io.github.jonjonesbr.jangada.chat.claudeEconomyText
import io.github.jonjonesbr.jangada.chat.CodeMode
import io.github.jonjonesbr.jangada.chat.CodexEconomy
import io.github.jonjonesbr.jangada.chat.CommandCodeEconomy
import io.github.jonjonesbr.jangada.chat.Conciseness
import io.github.jonjonesbr.jangada.chat.OpenCodeEconomy
import io.github.jonjonesbr.jangada.chat.autoCompactText
import io.github.jonjonesbr.jangada.chat.codeModeText
import io.github.jonjonesbr.jangada.chat.codexEconomyText
import io.github.jonjonesbr.jangada.chat.commandCodeEconomyText
import io.github.jonjonesbr.jangada.chat.concisenessText
import io.github.jonjonesbr.jangada.chat.openCodeEconomyText
import io.github.jonjonesbr.jangada.chat.agyEconomyText
import io.github.jonjonesbr.jangada.linux.CommandCodeSettingsPreset
import io.github.jonjonesbr.jangada.linux.HeadlessAgent
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.OpenCodeAuth
import io.github.jonjonesbr.jangada.terminal.TerminalThemes
import io.github.jonjonesbr.jangada.ui.ServiceBind
import io.github.jonjonesbr.jangada.ui.Sheet
import kotlin.concurrent.thread

/** Configurações: modo Simples/Pro, Enter envia e permissões do chat. */
class SettingsActivity : JangadaActivity() {

    private val storageFlow = SettingsStorageFlow(this)
    private val processLimitCard = ProcessLimitCard(this)
    private val backupFlow = SettingsBackupFlow(this) { storageFlow.showLinuxSize() }
    private val autoBackupFlow = AutoBackupFlow(this)

    /** No Modo Simples, o usuário pediu para ver também os ajustes avançados. */
    private var showAllSettings = false
    /** Seções de economia de agentes que não estão instalados neste aparelho. */
    private var unavailableSections: Set<String> = emptySet()
    /** Refaz a lista com a busca de agora (o modo ou o "Mostrar todos" mudou). */
    private var refreshSections: () -> Unit = {}

    /**
     * Busca nos ajustes: um campo fixo no topo esconde as seções que não contêm o texto (o título,
     * as opções e os botões contam). Cada seção vai de um título HomeSection até o próximo.
     */
    private fun setupSearch() {
        val root = findViewById<LinearLayout>(R.id.settings_root)
        val content = findViewById<LinearLayout>(R.id.settings_content)
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val search = EditText(this).apply {
            id = R.id.settings_search
            hint = getString(R.string.settings_search_hint)
            setSingleLine()
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val empty = TextView(this).apply {
            setText(R.string.settings_search_none)
            setTextColor(getColor(R.color.setup_muted_text))
            textSize = 14f
            setPadding(dp(20), 0, dp(20), dp(8))
            visibility = View.GONE
        }
        root.addView(
            search,
            1,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(dp(20), dp(8), dp(20), 0) },
        )
        root.addView(
            empty,
            2,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        refreshSections = { filterSections(content, search.text.toString(), empty) }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = filterSections(content, s?.toString().orEmpty(), empty)
        })
    }

    private fun filterSections(content: LinearLayout, query: String, empty: TextView) {
        val titles = setOf(
            getString(R.string.settings_mode),
            getString(R.string.settings_appearance),
            getString(R.string.settings_chat),
            getString(R.string.settings_model),
            getString(R.string.settings_effort),
            getString(R.string.settings_agent_defaults),
            getString(R.string.settings_memory),
            getString(R.string.settings_sleep_after),
            getString(R.string.auto_compact_title),
            getString(R.string.code_mode_title),
            getString(R.string.conciseness_title),
            getString(R.string.settings_claude_economy),
            getString(R.string.settings_opencode_economy),
            getString(R.string.settings_agy_economy),
            getString(R.string.settings_codex_economy),
            getString(R.string.settings_command_code_economy),
            getString(R.string.settings_advanced),
            getString(R.string.settings_linux),
            getString(R.string.settings_updates_section),
            getString(R.string.settings_backup),
        )
        val advanced = setOf(
            getString(R.string.settings_effort),
            getString(R.string.settings_agent_defaults),
            getString(R.string.settings_memory),
            getString(R.string.settings_sleep_after),
            getString(R.string.auto_compact_title),
            getString(R.string.code_mode_title),
            getString(R.string.conciseness_title),
            getString(R.string.settings_claude_economy),
            getString(R.string.settings_opencode_economy),
            getString(R.string.settings_agy_economy),
            getString(R.string.settings_codex_economy),
            getString(R.string.settings_command_code_economy),
        )
        val needle = query.trim()
        val hideAdvanced = SettingsSearch.hidesAdvanced(AppSettings(this).simpleMode, showAllSettings, needle)
        var shown = 0
        val children = (0 until content.childCount).map { content.getChildAt(it) }
        val sections = SettingsSearch.sections(children, titles) { (it as? TextView)?.text?.toString() }
        for (group in sections) {
            val title = viewText(group.first())
            val hidden = (hideAdvanced && title in advanced) || title in unavailableSections
            val matches = !hidden && SettingsSearch.matches(group.map { viewText(it) }, needle)
            for (view in group) {
                view.visibility = if (matches && !(hideAdvanced && view.id in ADVANCED_VIEWS)) View.VISIBLE else View.GONE
            }
            if (matches) shown++
        }
        empty.visibility = if (needle.isNotEmpty() && shown == 0) View.VISIBLE else View.GONE
        val showAll = findViewById<Button>(R.id.settings_show_all)
        showAll.visibility = if (AppSettings(this).simpleMode && needle.isEmpty()) View.VISIBLE else View.GONE
        showAll.setText(if (showAllSettings) R.string.settings_show_less else R.string.settings_show_all)
    }

    /** Todo texto visível de um controle (inclusive as opções de um RadioGroup). */
    private fun viewText(view: View): String = when (view) {
        is TextView -> view.text?.toString().orEmpty()
        is android.view.ViewGroup -> (0 until view.childCount).joinToString(" ") { viewText(view.getChildAt(it)) }
        else -> ""
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        backupFlow.restoreState(savedInstanceState)
        showAllSettings = savedInstanceState?.getBoolean(STATE_SHOW_ALL) == true
        setContentView(R.layout.activity_settings)
        setupSearch()
        val settings = AppSettings(this)
        val recipeCommands = AgentCatalog.load(this).associate { it.id to it.command }
        unavailableSections = SettingsSearch.missingAgentSections(
            AgentPrefs.installedCommands(this),
            listOf(
                TerminalService.CLAUDE to R.string.settings_claude_economy,
                OpenCodeAuth.AGENT_ID to R.string.settings_opencode_economy,
                AcpChat.AGY_ID to R.string.settings_agy_economy,
                AcpChat.CODEX_ID to R.string.settings_codex_economy,
                AcpChat.COMMAND_CODE_ID to R.string.settings_command_code_economy,
            ).mapNotNull { (id, title) -> recipeCommands[id]?.let { it to getString(title) } },
        )
        savedInstanceState?.getString(STATE_SEARCH)?.takeIf { it.isNotEmpty() }?.let { query ->
            findViewById<EditText>(R.id.settings_search).apply {
                setText(query)
                setSelection(text.length)
            }
        }

        findViewById<View>(R.id.settings_back).setOnClickListener { finish() }

        val mode = findViewById<RadioGroup>(R.id.settings_mode)
        mode.check(if (settings.simpleMode) R.id.mode_simple else R.id.mode_pro)
        mode.setOnCheckedChangeListener { _, id ->
            settings.simpleMode = id == R.id.mode_simple
            refreshSections()
        }
        findViewById<View>(R.id.settings_show_all).setOnClickListener {
            showAllSettings = !showAllSettings
            refreshSections()
        }

        val enter = findViewById<Switch>(R.id.settings_enter_sends)
        enter.isChecked = settings.enterSends
        enter.setOnCheckedChangeListener { _, checked -> settings.enterSends = checked }
        val rememberApprove = findViewById<Switch>(R.id.settings_remember_approve_all)
        rememberApprove.isChecked = settings.rememberApproveAll
        rememberApprove.setOnCheckedChangeListener { _, checked -> settings.rememberApproveAll = checked }

        val permissions = findViewById<RadioGroup>(R.id.settings_permissions)
        permissions.check(if (settings.askPermissions) R.id.permissions_ask else R.id.permissions_auto)
        permissions.setOnCheckedChangeListener { _, id -> settings.askPermissions = id == R.id.permissions_ask }

        val models = mapOf(
            R.id.model_default to "", R.id.model_fable to "fable", R.id.model_opus to "opus", R.id.model_opusplan to "opusplan",
            R.id.model_sonnet to "sonnet", R.id.model_haiku to "haiku",
        )
        val model = findViewById<RadioGroup>(R.id.settings_model_group)
        val modelSpecific = findViewById<Button>(R.id.settings_model_specific)
        var updatingModel = false
        // A versão específica escolhida fica no botão; fora das listas, o nome aparece no mesmo lugar.
        fun renderModel() {
            updatingModel = true
            val aliasKey = models.entries.firstOrNull { it.value == settings.chatModel }?.key
            if (aliasKey != null) model.check(aliasKey) else model.clearCheck()
            updatingModel = false
            modelSpecific.text = if (aliasKey == null && settings.chatModel.isNotEmpty()) {
                getString(
                    R.string.settings_model_specific_current,
                    ClaudeModels.label(settings.chatModel) { getString(it) },
                )
            } else {
                getString(R.string.settings_model_specific)
            }
        }
        renderModel()
        model.setOnCheckedChangeListener { _, id ->
            if (updatingModel || id == View.NO_ID) return@setOnCheckedChangeListener
            settings.chatModel = models[id] ?: ""
            renderModel()
        }
        modelSpecific.setOnClickListener {
            Sheet(this)
                .title(getString(R.string.settings_model_specific_title))
                .message(getString(R.string.settings_model_specific_note))
                .rows(
                    ClaudeModels.SPECIFIC.map { id ->
                        Sheet.Row(
                            title = ClaudeModels.label(id) { getString(it) },
                            description = ClaudeModels.noteRes(id)?.let { getString(it) },
                            checked = id == settings.chatModel,
                        ) {
                            settings.chatModel = id
                            renderModel()
                        }
                    },
                )
                .show()
        }

        val efforts = mapOf(
            R.id.effort_default to "", R.id.effort_low to "low", R.id.effort_medium to "medium",
            R.id.effort_high to "high",
        )
        val effort = findViewById<RadioGroup>(R.id.settings_effort_group)
        effort.check(efforts.entries.firstOrNull { it.value == settings.chatEffort }?.key ?: R.id.effort_default)
        effort.setOnCheckedChangeListener { _, id -> settings.chatEffort = efforts[id] ?: "" }

        // Modelo e raciocínio lembrados dos agentes ACP (agy, Codex, OpenCode...): ver ou limpar.
        val defaultsButton = findViewById<Button>(R.id.settings_agent_defaults)
        fun showAgentDefaults() {
            defaultsButton.text = getString(R.string.settings_agent_defaults_count, settings.acpDefaults().size)
        }
        showAgentDefaults()
        defaultsButton.setOnClickListener {
            val saved = settings.acpDefaults()
            if (saved.isEmpty()) return@setOnClickListener Toast.makeText(this, R.string.settings_agent_defaults_none, Toast.LENGTH_SHORT).show()
            val names = io.github.jonjonesbr.jangada.agents.AgentCatalog.load(this).associate { it.id to it.name }
            Sheet(this).title(getString(R.string.settings_agent_defaults)).rows(
                saved.map { (agent, list) ->
                    Sheet.Row(
                        title = names[agent] ?: agent,
                        value = list.joinToString(" · ") { it.third },
                        description = getString(R.string.settings_agent_defaults_clear),
                    ) {
                        settings.clearAcpDefaults(agent)
                        showAgentDefaults()
                    }
                },
            ).show()
        }

        // Agentes de chat ao mesmo tempo: Automático (pela RAM do aparelho) ou de 1 a AgentLimit.MAX.
        val maxAgents = findViewById<Button>(R.id.settings_max_agents)
        val autoAgents = AgentLimit.auto(totalMemBytes())
        fun showMaxAgents() {
            val value = if (settings.maxAgents in 1..AgentLimit.MAX) {
                settings.maxAgents.toString()
            } else {
                getString(R.string.settings_max_agents_auto, autoAgents)
            }
            maxAgents.text = getString(R.string.settings_max_agents, value)
        }
        showMaxAgents()
        maxAgents.setOnClickListener {
            val chosen = settings.maxAgents
            val rows = listOf(
                Sheet.Row(
                    title = getString(R.string.settings_max_agents_auto_device, autoAgents),
                    checked = chosen !in 1..AgentLimit.MAX,
                ) {
                    settings.maxAgents = 0
                    showMaxAgents()
                },
            ) + (1..AgentLimit.MAX).map { n ->
                Sheet.Row(title = n.toString(), checked = chosen == n) {
                    settings.maxAgents = n
                    showMaxAgents()
                }
            }
            Sheet(this).title(getString(R.string.settings_max_agents_title)).rows(rows).show()
        }

        // Dormir agentes parados: a escolha abre num painel, como a visualização do chat (ver MemoryWatch).
        val sleepButton = findViewById<Button>(R.id.settings_sleep_after)
        fun sleepLabel(minutes: Int): String = when {
            minutes == 0 -> getString(R.string.settings_sleep_after_never)
            minutes % 60 == 0 -> getString(R.string.settings_sleep_after_hours, minutes / 60)
            else -> getString(R.string.settings_sleep_after_minutes, minutes)
        }
        fun showSleepAfter() {
            sleepButton.text = sleepLabel(settings.sleepAfterMinutes)
        }
        showSleepAfter()
        sleepButton.setOnClickListener {
            Sheet(this)
                .title(getString(R.string.settings_sleep_after))
                .rows(
                    AppSettings.SLEEP_AFTER_MINUTES.map { minutes ->
                        Sheet.Row(title = sleepLabel(minutes), checked = minutes == settings.sleepAfterMinutes) {
                            settings.sleepAfterMinutes = minutes
                            showSleepAfter()
                        }
                    },
                )
                .show()
        }

        // Compactação automática da conversa (ajuste geral; cada trabalho pode ter o seu, ver AutoCompact).
        // Só vale quando o agente inicia de novo: não reinicia nada aqui.
        val autoButton = findViewById<Button>(R.id.settings_auto_compact)
        fun showAutoCompact() {
            val value = autoCompactText(this, settings.autoCompact)
            autoButton.text = value
            // O rótulo "Compactação automática" é o título da seção, acima do botão: o leitor precisa dele junto.
            autoButton.contentDescription = getString(R.string.settings_auto_compact_label, value)
        }
        showAutoCompact()
        autoButton.setOnClickListener {
            Sheet(this)
                .title(getString(R.string.auto_compact_title))
                .rows(
                    AutoCompact.GENERAL.map { value ->
                        Sheet.Row(title = autoCompactText(this, value), checked = value == settings.autoCompact) {
                            settings.autoCompact = value
                            showAutoCompact()
                        }
                    },
                )
                .show()
        }

        // Code Mode do Claude (experimental): ajuste geral; vale para conversas novas (cada conversa guarda o seu).
        // Só vale quando o Claude inicia de novo: não reinicia nada aqui.
        val codeButton = findViewById<Button>(R.id.settings_code_mode)
        fun showCodeMode() {
            val value = codeModeText(this, settings.codeMode)
            codeButton.text = value
            codeButton.contentDescription = getString(R.string.code_mode_settings_label, value)
        }
        showCodeMode()
        codeButton.setOnClickListener {
            Sheet(this)
                .title(getString(R.string.code_mode_title))
                .rows(
                    CodeMode.GENERAL.map { value ->
                        Sheet.Row(title = codeModeText(this, value), checked = value == settings.codeMode) {
                            settings.codeMode = value
                            showCodeMode()
                        }
                    },
                )
                .show()
        }

        // Vibração ao fim da resposta (só com o chat aberto; ver ChatActivity).
        bindSwitch(R.id.settings_save_points, settings.savePoints) { settings.savePoints = it }
        bindSwitch(R.id.settings_haptic, settings.hapticOnFinish) { settings.hapticOnFinish = it }

        // Orientação sobre a memória nas instruções globais dos agentes (ver AgentInstructions).
        // A integração é refeita já, em segundo plano, para o trecho entrar ou sair logo.
        val linuxForTips = LinuxEnv(this)
        bindSwitch(R.id.settings_agent_tips, settings.agentMemoryTips) {
            settings.agentMemoryTips = it
            thread(name = "agent-tips") { runCatching { linuxForTips.refreshIntegration() } }
        }

        // Agente chamando agente (jangada-call): desligado por padrão. O papel fixo vale no lugar do
        // que o chamador pediu; papel que escreve continua dependendo do Aprovar tudo do chat.
        bindSwitch(R.id.settings_agent_calls, settings.agentCalls) {
            settings.agentCalls = it
            thread(name = "agent-calls") { runCatching { linuxForTips.refreshIntegration() } }
        }
        val callRoles = findViewById<Button>(R.id.settings_call_roles)
        fun roleText(id: String): String = getString(
            when (id) {
                AgentRoles.AUXILIAR -> R.string.call_role_auxiliar
                AgentRoles.REVISOR -> R.string.call_role_revisor
                AgentRoles.PLANEJADOR -> R.string.call_role_planejador
                AgentRoles.IMPLEMENTADOR -> R.string.call_role_implementador
                AgentRoles.ORQUESTRADOR -> R.string.call_role_orquestrador
                else -> R.string.call_role_auto
            },
        )
        fun profileText(id: String): String = getString(
            when (id) {
                AgentEcosystem.PROFILE_ECONOMY -> R.string.call_profile_economy
                AgentEcosystem.PROFILE_QUALITY -> R.string.call_profile_quality
                else -> R.string.call_profile_balanced
            },
        )
        fun profileDesc(id: String): String = getString(
            when (id) {
                AgentEcosystem.PROFILE_ECONOMY -> R.string.call_profile_economy_desc
                AgentEcosystem.PROFILE_QUALITY -> R.string.call_profile_quality_desc
                else -> R.string.call_profile_balanced_desc
            },
        )
        fun quotaCapText(cap: Int): String =
            if (cap >= 100) getString(R.string.call_quota_cap_none) else getString(R.string.call_quota_cap_pct, cap)
        val recipes = AgentCatalog.load(this).associateBy { it.id }
        val agentNames = recipes.mapValues { it.value.name }
        callRoles.text = getString(R.string.settings_call_ecosystem)

        fun showModelPicker(recipe: io.github.jonjonesbr.jangada.agents.AgentRecipe, tier: String, titleRes: Int, onBack: () -> Unit) {
            val current = settings.callModel(recipe.id, tier)
            val freeModels = when (recipe.id) {
                AcpChat.OPENCODE_ID -> settings.openCodeFreeModels
                AcpChat.COMMAND_CODE_ID -> settings.commandCodeFreeModels
                else -> emptySet()
            }
            val suggestions = AgentEcosystem.suggestedModels(recipe.id, freeModels)
            val rows = mutableListOf<Sheet.Row>()
            rows += Sheet.Row(title = getString(R.string.call_model_default), checked = current.isEmpty()) {
                settings.setCallModel(recipe.id, tier, "")
                onBack()
            }
            if (current.isNotEmpty() && current !in suggestions) {
                rows += Sheet.Row(title = current, checked = true) { onBack() }
            }
            for (model in suggestions) {
                rows += Sheet.Row(title = model, checked = current == model) {
                    settings.setCallModel(recipe.id, tier, model)
                    onBack()
                }
            }
            rows += Sheet.Row(title = getString(R.string.call_model_custom)) {
                val input = EditText(this).apply {
                    setText(current)
                    hint = getString(R.string.call_model_custom_hint)
                    setSingleLine(true)
                }
                AlertDialog.Builder(this)
                    .setTitle(getString(titleRes))
                    .setView(input)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        settings.setCallModel(recipe.id, tier, input.text.toString())
                        onBack()
                    }
                    .setNegativeButton(android.R.string.cancel) { _, _ -> onBack() }
                    .show()
            }
            Sheet(this)
                .title("${recipe.name} · ${getString(titleRes)}")
                .rows(rows)
                .show()
        }

        fun showAgentEcosystemSheet(recipe: io.github.jonjonesbr.jangada.agents.AgentRecipe) {
            val enabled = settings.callAgentEnabled(recipe.id)
            val cap = settings.callQuotaCap(recipe.id)
            val light = settings.callModel(recipe.id, AgentRoles.TIER_LIGHT)
            val critical = settings.callModel(recipe.id, AgentRoles.TIER_CRITICAL)
            val fixedRole = settings.callRole(recipe.id)
            Sheet(this)
                .title(recipe.name)
                .row(
                    Sheet.Row(
                        title = getString(R.string.call_agent_enabled),
                        value = getString(if (enabled) R.string.call_agent_enabled_on else R.string.call_agent_enabled_off),
                        checked = enabled,
                    ) {
                        settings.setCallAgentEnabled(recipe.id, !enabled)
                        showAgentEcosystemSheet(recipe)
                    },
                )
                .row(
                    Sheet.Row(
                        title = getString(R.string.call_quota_cap),
                        description = getString(R.string.call_quota_cap_desc),
                        value = quotaCapText(cap),
                    ) {
                        Sheet(this)
                            .title("${recipe.name} · ${getString(R.string.call_quota_cap)}")
                            .rows(
                                AgentEcosystem.QUOTA_CAPS.map { option ->
                                    Sheet.Row(title = quotaCapText(option), checked = option == cap) {
                                        settings.setCallQuotaCap(recipe.id, option)
                                        showAgentEcosystemSheet(recipe)
                                    }
                                },
                            )
                            .show()
                    },
                )
                .row(
                    Sheet.Row(
                        title = getString(R.string.call_model_light),
                        value = light.ifEmpty { getString(R.string.call_model_default) },
                    ) {
                        showModelPicker(recipe, AgentRoles.TIER_LIGHT, R.string.call_model_light) {
                            showAgentEcosystemSheet(recipe)
                        }
                    },
                )
                .row(
                    Sheet.Row(
                        title = getString(R.string.call_model_critical),
                        value = critical.ifEmpty { getString(R.string.call_model_default) },
                    ) {
                        showModelPicker(recipe, AgentRoles.TIER_CRITICAL, R.string.call_model_critical) {
                            showAgentEcosystemSheet(recipe)
                        }
                    },
                )
                .row(
                    Sheet.Row(
                        title = getString(R.string.call_fixed_role),
                        value = roleText(fixedRole),
                    ) {
                        Sheet(this)
                            .title("${recipe.name} · ${getString(R.string.call_fixed_role)}")
                            .rows(
                                listOf(
                                    Sheet.Row(title = roleText(""), checked = fixedRole.isEmpty()) {
                                        settings.setCallRole(recipe.id, "")
                                        showAgentEcosystemSheet(recipe)
                                    },
                                ) + AgentRoles.IDS.map { id ->
                                    Sheet.Row(title = roleText(id), checked = fixedRole == id) {
                                        settings.setCallRole(recipe.id, id)
                                        showAgentEcosystemSheet(recipe)
                                    }
                                },
                            )
                            .show()
                    },
                )
                .show()
        }

        fun showEcosystemSheet() {
            val agents = HeadlessAgent.AGENTS.mapNotNull { recipes[it] }
            val statsText = CallStats.formatSummary(CallStatsStore(this).snapshot(), agentNames)
            val sheet = Sheet(this).title(getString(R.string.settings_call_ecosystem))
            if (statsText.isNotEmpty()) {
                sheet.message(getString(R.string.call_ecosystem_stats_today, statsText))
            }
            val currentProfile = settings.callProfile
            sheet.row(
                Sheet.Row(
                    title = getString(R.string.call_ecosystem_profile),
                    description = profileDesc(currentProfile),
                    value = profileText(currentProfile),
                    icon = "⚖",
                ) {
                    Sheet(this)
                        .title(getString(R.string.call_ecosystem_profile))
                        .rows(
                            AgentEcosystem.PROFILES.map { p ->
                                Sheet.Row(
                                    title = profileText(p),
                                    description = profileDesc(p),
                                    checked = p == currentProfile,
                                ) {
                                    settings.callProfile = p
                                    showEcosystemSheet()
                                }
                            },
                        )
                        .show()
                },
            )
            sheet.section(getString(R.string.call_ecosystem_section_roles))
            for (roleId in AgentRoles.IDS) {
                val chosen = settings.callRoleAgent(roleId)
                val value = agentNames[chosen] ?: getString(R.string.call_agent_auto_quota)
                sheet.row(
                    Sheet.Row(title = roleText(roleId), value = value, icon = "🎯") {
                        Sheet(this)
                            .title(roleText(roleId))
                            .rows(
                                listOf(
                                    Sheet.Row(
                                        title = getString(R.string.call_agent_auto_quota),
                                        checked = chosen.isEmpty(),
                                    ) {
                                        settings.setCallRoleAgent(roleId, "")
                                        showEcosystemSheet()
                                    },
                                ) + agents.map { recipe ->
                                    Sheet.Row(title = recipe.name, checked = chosen == recipe.id) {
                                        settings.setCallRoleAgent(roleId, recipe.id)
                                        showEcosystemSheet()
                                    }
                                },
                            )
                            .show()
                    },
                )
            }
            sheet.section(getString(R.string.call_ecosystem_section_agents))
            for (recipe in agents) {
                val enabled = settings.callAgentEnabled(recipe.id)
                val cap = settings.callQuotaCap(recipe.id)
                val value = if (enabled) {
                    getString(R.string.call_agent_summary, getString(R.string.call_agent_enabled_on), quotaCapText(cap))
                } else {
                    getString(R.string.call_agent_enabled_off)
                }
                val light = settings.callModel(recipe.id, AgentRoles.TIER_LIGHT)
                val critical = settings.callModel(recipe.id, AgentRoles.TIER_CRITICAL)
                val desc = listOfNotNull(
                    light.takeIf { it.isNotEmpty() },
                    critical.takeIf { it.isNotEmpty() },
                ).distinct().joinToString(" · ").ifEmpty { null }
                sheet.row(
                    Sheet.Row(
                        title = recipe.name,
                        description = desc,
                        value = value,
                        icon = "🤝",
                    ) {
                        showAgentEcosystemSheet(recipe)
                    },
                )
            }
            sheet.show()
        }
        callRoles.setOnClickListener { showEcosystemSheet() }

        // Concisão das respostas: ajuste geral, que entra no bloco de instruções de todos os agentes.
        // Não reinicia chat nenhum aqui; a integração é refeita já, em segundo plano, para a seção entrar ou sair.
        val concisionButton = findViewById<Button>(R.id.settings_conciseness)
        fun showConciseness() {
            val value = concisenessText(this, settings.conciseness)
            concisionButton.text = value
            concisionButton.contentDescription = getString(R.string.conciseness_settings_label, value)
        }
        showConciseness()
        concisionButton.setOnClickListener {
            Sheet(this)
                .title(getString(R.string.conciseness_title))
                .rows(
                    Conciseness.GENERAL.map { value ->
                        Sheet.Row(title = concisenessText(this, value), checked = value == settings.conciseness) {
                            settings.conciseness = value
                            showConciseness()
                            thread(name = "agent-concision") { runCatching { linuxForTips.refreshIntegration() } }
                        }
                    },
                )
                .show()
        }

        // Economia do Claude: desligada por padrão (ver ClaudeEconomy). Vale quando o agente inicia de novo.
        val claudeButton = findViewById<Button>(R.id.settings_claude_economy)
        fun showClaudeEconomy() {
            val value = claudeEconomyText(this, settings.claudeEconomy)
            claudeButton.text = value
            claudeButton.contentDescription = getString(R.string.settings_claude_economy_label, value)
        }
        showClaudeEconomy()
        claudeButton.setOnClickListener {
            Sheet(this)
                .title(getString(R.string.claude_economy_title))
                .message(getString(R.string.claude_economy_note))
                .rows(
                    ClaudeEconomy.GENERAL.map { value ->
                        Sheet.Row(title = claudeEconomyText(this, value), checked = value == settings.claudeEconomy) {
                            settings.claudeEconomy = value
                            showClaudeEconomy()
                        }
                    },
                )
                .show()
        }

        // Economia do OpenCode: preset próprio do app (ver OpenCodeEconomy), só nos chats do OpenCode.
        // Só vale quando o agente inicia de novo: não reinicia nada aqui.
        val economyButton = findViewById<Button>(R.id.settings_opencode_economy)
        fun showOpenCodeEconomy() {
            val value = openCodeEconomyText(this, settings.openCodeEconomy)
            economyButton.text = value
            economyButton.contentDescription = getString(R.string.settings_opencode_economy_label, value)
        }
        showOpenCodeEconomy()
        economyButton.setOnClickListener {
            Sheet(this)
                .title(getString(R.string.opencode_economy_title))
                .message(getString(R.string.opencode_economy_note))
                .rows(
                    OpenCodeEconomy.GENERAL.map { value ->
                        Sheet.Row(title = openCodeEconomyText(this, value), checked = value == settings.openCodeEconomy) {
                            settings.openCodeEconomy = value
                            showOpenCodeEconomy()
                        }
                    },
                )
                .show()
        }

        // Economia do agy (Antigravity): preset próprio do app (ver AgyEconomy), só nos chats do agy e no
        // terminal. Também só vale quando o agente inicia de novo.
        val agyButton = findViewById<Button>(R.id.settings_agy_economy)
        fun showAgyEconomy() {
            val value = agyEconomyText(this, settings.agyEconomy)
            agyButton.text = value
            agyButton.contentDescription = getString(R.string.settings_agy_economy_label, value)
        }
        showAgyEconomy()
        agyButton.setOnClickListener {
            Sheet(this)
                .title(getString(R.string.agy_economy_title))
                .message(getString(R.string.agy_economy_note))
                .rows(
                    AgyEconomy.GENERAL.map { value ->
                        Sheet.Row(title = agyEconomyText(this, value), checked = value == settings.agyEconomy) {
                            settings.agyEconomy = value
                            showAgyEconomy()
                            // O terminal lê as variáveis do /etc/profile.d: regrava agora.
                            thread(name = "agy-economy") { runCatching { linuxForTips.refreshIntegration() } }
                        }
                    },
                )
                .show()
        }

        // Economia do Codex: preset próprio do app (ver CodexEconomy), só nos chats do Codex.
        // Vale quando o agente inicia de novo: não reinicia nada aqui.
        val codexButton = findViewById<Button>(R.id.settings_codex_economy)
        fun showCodexEconomy() {
            val value = codexEconomyText(this, settings.codexEconomy)
            codexButton.text = value
            codexButton.contentDescription = getString(R.string.settings_codex_economy_label, value)
        }
        showCodexEconomy()
        codexButton.setOnClickListener {
            Sheet(this)
                .title(getString(R.string.codex_economy_title))
                .message(getString(R.string.codex_economy_note))
                .rows(
                    CodexEconomy.GENERAL.map { value ->
                        Sheet.Row(title = codexEconomyText(this, value), checked = value == settings.codexEconomy) {
                            settings.codexEconomy = value
                            showCodexEconomy()
                        }
                    },
                )
                .show()
        }

        // Economia do Command Code (ver CommandCodeEconomy): não altera settings.json em silêncio.
        val commandCodeButton = findViewById<Button>(R.id.settings_command_code_economy)
        fun showCommandCodeEconomy() {
            val value = commandCodeEconomyText(this, settings.commandCodeEconomy)
            commandCodeButton.text = value
            commandCodeButton.contentDescription = getString(R.string.settings_command_code_economy_label, value)
        }
        showCommandCodeEconomy()
        commandCodeButton.setOnClickListener {
            Sheet(this)
                .title(getString(R.string.command_code_economy_title))
                .message(getString(R.string.command_code_economy_note))
                .rows(
                    CommandCodeEconomy.GENERAL.map { value ->
                        Sheet.Row(
                            title = commandCodeEconomyText(this, value),
                            checked = value == settings.commandCodeEconomy,
                        ) {
                            settings.commandCodeEconomy = value
                            showCommandCodeEconomy()
                        }
                    },
                )
                .show()
        }

        // Preset opcional em ~/.commandcode/settings.json: só roda quando a pessoa confirma.
        val commandCodePresetButton = findViewById<Button>(R.id.settings_command_code_apply_preset)
        commandCodePresetButton.setOnClickListener {
            val helperModel = CommandCodeEconomy.helperModel(
                settings.commandCodeEconomy,
                settings.commandCodeFreeModels,
            )
            AlertDialog.Builder(this)
                .setTitle(R.string.command_code_preset_dialog_title)
                .setMessage(getString(R.string.command_code_preset_dialog_message, helperModel))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.command_code_preset_dialog_confirm) { _, _ ->
                    commandCodePresetButton.isEnabled = false
                    thread(name = "command-code-preset") {
                        val status = CommandCodeSettingsPreset.apply(linuxForTips, helperModel)
                        runOnUiThread {
                            if (isDestroyed || isFinishing) return@runOnUiThread
                            commandCodePresetButton.isEnabled = true
                            val messageRes = when (status) {
                                CommandCodeSettingsPreset.Status.APPLIED -> R.string.command_code_preset_applied
                                CommandCodeSettingsPreset.Status.ALREADY_CONFIGURED -> R.string.command_code_preset_already
                                CommandCodeSettingsPreset.Status.INVALID_JSON -> R.string.command_code_preset_invalid
                                CommandCodeSettingsPreset.Status.FAILED -> R.string.command_code_preset_failed
                            }
                            Toast.makeText(this, messageRes, Toast.LENGTH_LONG).show()
                        }
                    }
                }
                .show()
        }

        // ---- Aparência ----
        val themes = mapOf(
            R.id.theme_system to AppSettings.THEME_SYSTEM, R.id.theme_light to AppSettings.THEME_LIGHT,
            R.id.theme_dark to AppSettings.THEME_DARK,
        )
        val appTheme = findViewById<RadioGroup>(R.id.settings_app_theme)
        appTheme.check(themes.entries.firstOrNull { it.value == settings.appTheme }?.key ?: R.id.theme_system)
        appTheme.setOnCheckedChangeListener { _, id ->
            val chosen = themes[id] ?: AppSettings.THEME_SYSTEM
            if (chosen == settings.appTheme) return@setOnCheckedChangeListener
            settings.appTheme = chosen
            JangadaActivity.themeGeneration++
            recreate()
        }
        val terminalTheme = findViewById<Button>(R.id.settings_terminal_theme)
        fun showTerminalTheme() {
            val nameRes = TerminalThemes.names[settings.terminalTheme] ?: R.string.theme_default
            terminalTheme.text = getString(R.string.terminal_theme_button, getString(nameRes))
        }
        showTerminalTheme()
        terminalTheme.setOnClickListener {
            val ids = TerminalThemes.names.keys.toList()
            val labels = TerminalThemes.names.values.map { getString(it) }.toTypedArray()
            Sheet(this)
                .title(getString(R.string.terminal_theme_title))
                .rows(
                    ids.mapIndexed { index, id ->
                        Sheet.Row(title = labels[index], checked = id == settings.terminalTheme) {
                            settings.terminalTheme = id
                            showTerminalTheme()
                            if (id == "solarized_light") Toast.makeText(this, R.string.terminal_theme_note, Toast.LENGTH_LONG).show()
                        }
                    },
                )
                .show()
        }

        // Tamanho do texto do chat: a mesma escolha em diálogo que as cores do terminal.
        val chatText = findViewById<Button>(R.id.settings_chat_text)
        val scaleOptions = AppSettings.CHAT_TEXT_SCALES.zip(CHAT_TEXT_NAMES)
        fun showChatText() {
            val nameRes = scaleOptions.first { it.first == settings.chatTextScale }.second
            chatText.text = getString(R.string.settings_chat_text, getString(nameRes))
        }
        showChatText()
        chatText.setOnClickListener {
            Sheet(this)
                .title(getString(R.string.settings_chat_text_title))
                .rows(
                    scaleOptions.map { (scale, nameRes) ->
                        Sheet.Row(title = getString(nameRes), checked = scale == settings.chatTextScale) {
                            settings.chatTextScale = scale
                            showChatText()
                        }
                    },
                )
                .show()
        }

        // Possível travamento: quanto tempo sem mensagem do agente para a faixa do chat avisar (ver AgentStatus).
        val stallButton = findViewById<Button>(R.id.settings_chat_stall)
        fun stallLabel(seconds: Int): String = getString(R.string.settings_sleep_after_minutes, seconds / 60)
        fun showStall() {
            stallButton.text = getString(R.string.settings_chat_stall, stallLabel(settings.chatStallSeconds))
        }
        showStall()
        stallButton.setOnClickListener {
            val options = AppSettings.CHAT_STALL_OPTIONS
            Sheet(this)
                .title(getString(R.string.settings_chat_stall_title))
                .rows(
                    options.map { seconds ->
                        Sheet.Row(title = stallLabel(seconds), checked = seconds == settings.chatStallSeconds) {
                            settings.chatStallSeconds = seconds
                            showStall()
                        }
                    },
                )
                .show()
        }

        // ---- Atualizações do app ----
        bindSwitch(R.id.settings_update_check_on_open, settings.updateCheckOnOpen) {
            settings.updateCheckOnOpen = it
        }
        val wifiOnlySwitch = findViewById<Switch>(R.id.settings_update_wifi_only)
        wifiOnlySwitch.isChecked = settings.updateWifiOnly
        wifiOnlySwitch.isEnabled = settings.updateAutoDownload
        wifiOnlySwitch.setOnCheckedChangeListener { _, checked -> settings.updateWifiOnly = checked }
        bindSwitch(R.id.settings_update_auto_download, settings.updateAutoDownload) { enabled ->
            settings.updateAutoDownload = enabled
            wifiOnlySwitch.isEnabled = enabled
        }
        val checkNowButton = findViewById<Button>(R.id.settings_update_check_now)
        checkNowButton.setOnClickListener {
            checkNowButton.isEnabled = false
            checkNowButton.setText(R.string.app_update_checking)
            val (currentVersion, installedAtMs) = AppUpdater.installedInfo(this)
            val installed = AppUpdater.pendingInstalled(installedAtMs, settings.pendingUpdateStamp, settings.pendingUpdateBaseTimeMs)
            if (installed) {
                settings.pendingUpdateStamp = ""
                settings.pendingUpdateBaseTimeMs = 0L
            }
            val cachedEtag = settings.updateCheckEtag
            val cachedJson = settings.updateCachedJson
            AppExecutors.network.execute {
                if (installed) AppUpdater.clearCachedApk(this)
                val result = AppUpdater.check(
                    currentVersion = currentVersion,
                    cachedEtag = cachedEtag,
                    cachedJson = cachedJson,
                    onHttpCacheUpdate = settings::setUpdateHttpCache,
                )
                if (!installed && result is AppUpdater.CheckResult.UpToDate) {
                    AppUpdater.clearCachedApk(this)
                }
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    checkNowButton.isEnabled = true
                    checkNowButton.setText(R.string.settings_update_check_now)
                    when (result) {
                        is AppUpdater.CheckResult.Available -> {
                            Toast.makeText(
                                this,
                                getString(R.string.settings_update_found_opening_home, result.release.tag),
                                Toast.LENGTH_LONG,
                            ).show()
                            startActivity(
                                Intent(this, HomeActivity::class.java)
                                    .putExtra(HomeActivity.EXTRA_CHECK_UPDATE, true)
                                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                            )
                            finish()
                        }
                        is AppUpdater.CheckResult.UpToDate -> {
                            Toast.makeText(
                                this,
                                getString(R.string.app_update_up_to_date, result.currentVersion),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                        is AppUpdater.CheckResult.Error -> {
                            Toast.makeText(this, R.string.app_update_check_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }

        // ---- Backup e Sobre ----
        findViewById<View>(R.id.settings_backup_export).setOnClickListener { backupFlow.chooseBackup() }
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_BACKUP, false)) {
            findViewById<View>(R.id.settings_backup_export).post { if (!isFinishing) backupFlow.chooseBackup() }
        }
        findViewById<View>(R.id.settings_backup_import).setOnClickListener { backupFlow.pickBackup() }
        autoBackupFlow.render()
        findViewById<View>(R.id.settings_language).setOnClickListener { chooseLanguage(settings) }
        findViewById<View>(R.id.settings_env_repair).setOnClickListener { showEnvRepair() }
        findViewById<View>(R.id.settings_diagnostics).setOnClickListener { showDiagnostics() }
        findViewById<View>(R.id.settings_report).setOnClickListener { showDiagnostics(toIssue = true) }
        findViewById<View>(R.id.settings_about).setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }

        // ---- Avançado (Pro) ----
        bindSwitch(R.id.settings_cpu_awake, settings.keepCpuAwake) { settings.keepCpuAwake = it }
        findViewById<View>(R.id.settings_battery_open).setOnClickListener { openBatterySettings() }
        processLimitCard.bind()
        bindSwitch(R.id.settings_screen_on, settings.keepScreenOn) { settings.keepScreenOn = it }
        bindSwitch(R.id.settings_extra_keys, settings.showExtraKeys) { settings.showExtraKeys = it }
        findViewById<View>(R.id.settings_api_keys).setOnClickListener {
            startActivity(Intent(this, ApiKeysActivity::class.java))
        }
        findViewById<View>(R.id.settings_scheduled).setOnClickListener {
            startActivity(Intent(this, ScheduledTasksActivity::class.java))
        }
        findViewById<View>(R.id.settings_agent_tools).setOnClickListener { startActivity(AgentToolsActivity.intent(this)) }
        bindSwitch(R.id.settings_auto_clean, settings.autoClean) { settings.autoClean = it }
        bindRetention(
            R.id.settings_attachment_retention, R.string.settings_attachment_retention,
            R.string.settings_attachment_retention_hint,
            { settings.attachmentRetentionDays }, { settings.attachmentRetentionDays = it },
        )
        bindRetention(
            R.id.settings_claude_retention, R.string.settings_claude_retention,
            R.string.settings_claude_retention_hint,
            { settings.claudeRetentionDays }, { settings.claudeRetentionDays = it },
        )
        findViewById<View>(R.id.settings_cleanup).setOnClickListener { storageFlow.freeSpace() }
        findViewById<View>(R.id.settings_repair).setOnClickListener { storageFlow.repairLinux() }
        findViewById<View>(R.id.settings_reinstall).setOnClickListener { storageFlow.confirmReinstall() }
        storageFlow.showLinuxSize()
        refreshSections()
        val savedScroll = savedInstanceState?.getInt(STATE_SCROLL, 0) ?: 0
        if (savedScroll > 0) {
            val scroll = findViewById<ScrollView>(R.id.settings_scroll)
            scroll.post { scroll.scrollTo(0, savedScroll) }
        }
    }

    private fun bindRetention(id: Int, label: Int, hint: Int, read: () -> Int, save: (Int) -> Unit) {
        val button = findViewById<Button>(id)
        fun period(days: Int) = if (days == 0) getString(R.string.settings_retention_off)
        else getString(R.string.settings_retention_days, days)
        fun render() { button.text = getString(R.string.settings_retention_value, getString(label), period(read())) }
        render()
        button.setOnClickListener {
            Sheet(this)
                .title(getString(label))
                .message(getString(hint))
                .rows(AppSettings.RETENTION_DAYS.map { days ->
                    Sheet.Row(title = period(days), checked = days == read()) {
                        val previous = read()
                        save(days)
                        render()
                        if (days > 0 && days != previous) triggerRetention()
                    }
                })
                .show()
        }
    }

    /** Pede ao serviço para rodar a expiração logo que estiver ocioso, sem esperar o ciclo de 2 min. */
    private fun triggerRetention() {
        var link: ServiceBind? = null
        link = ServiceBind(
            applicationContext,
            onConnected = { binder ->
                (binder as? TerminalService.LocalBinder)?.service?.triggerDataExpiration()
                link?.unbind()
            },
            onDisconnected = { link?.unbind() },
        )
        if (!link.bind(Intent(applicationContext, TerminalService::class.java))) link.unbind()
    }

    private fun bindSwitch(id: Int, value: Boolean, save: (Boolean) -> Unit) {
        val switch = findViewById<Switch>(id)
        switch.isChecked = value
        switch.setOnCheckedChangeListener { _, checked -> save(checked) }
    }

    /** A isenção do Doze pode mudar fora do app: relê ao voltar para a tela. */
    override fun onResume() {
        super.onResume()
        showBatteryState()
        processLimitCard.refresh()
    }

    /** Diz no cartão se o Jangada já está isento da economia de bateria. */
    private fun showBatteryState() {
        val exempt = runCatching {
            getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        }.getOrDefault(false)
        findViewById<TextView>(R.id.settings_battery_state)
            .setText(if (exempt) R.string.settings_battery_state_exempt else R.string.settings_battery_state_restricted)
    }

    /** Pede a isenção do próprio app; só cai na lista geral (ou nos detalhes) se o Android recusar. */
    private fun openBatterySettings() {
        val exempt = runCatching {
            getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        }.getOrDefault(false)
        if (!exempt) {
            val request = Intent(
                android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                android.net.Uri.parse("package:$packageName"),
            )
            if (runCatching { startActivity(request) }.isSuccess) return
        }
        val listIntent = Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        if (runCatching { startActivity(listIntent) }.isSuccess) return
        val appIntent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName"))
        runCatching { startActivity(appIntent) }
    }

    /** Memória total do aparelho em bytes para o automático (0 se o Android não informar). */
    private fun totalMemBytes(): Long = runCatching {
        val info = ActivityManager.MemoryInfo()
        getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        info.totalMem
    }.getOrDefault(0L)

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        backupFlow.saveState(outState)
        outState.putBoolean(STATE_SHOW_ALL, showAllSettings)
        outState.putString(STATE_SEARCH, findViewById<EditText>(R.id.settings_search)?.text?.toString().orEmpty())
        outState.putInt(STATE_SCROLL, findViewById<ScrollView>(R.id.settings_scroll)?.scrollY ?: 0)
    }

    private fun chooseLanguage(settings: AppSettings) {
        val current = settings.appLanguage
        fun select(tag: String) {
            settings.appLanguage = tag
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                val list = if (tag.isEmpty()) android.os.LocaleList.getEmptyLocaleList() else android.os.LocaleList.forLanguageTags(tag)
                runCatching { getSystemService(android.app.LocaleManager::class.java)?.applicationLocales = list }
            }
            JangadaActivity.themeGeneration++
            recreate()
        }
        Sheet(this)
            .title(getString(R.string.settings_language))
            .rows(
                listOf(
                    Sheet.Row(title = getString(R.string.settings_language_system), checked = current.isEmpty()) { select("") },
                    Sheet.Row(title = getString(R.string.settings_language_pt), checked = current == "pt-BR") { select("pt-BR") },
                    Sheet.Row(title = getString(R.string.settings_language_en), checked = current == "en") { select("en") },
                ),
            )
            .show()
    }

    private fun showEnvRepair() {
        val linux = LinuxEnv(this)
        fun runInTerminal(titleRes: Int, script: String) {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_TITLE, getString(titleRes))
                    .putExtra(MainActivity.EXTRA_SCRIPT, script)
                    .putExtra(MainActivity.EXTRA_SECRETS, false),
            )
        }
        Sheet(this)
            .title(getString(R.string.settings_env_repair))
            .rows(
                listOf(
                    Sheet.Row(title = getString(R.string.env_repair_ssh_install)) {
                        runInTerminal(R.string.env_repair_ssh_install, io.github.jonjonesbr.jangada.linux.EnvRepair.installSshScript())
                    },
                    Sheet.Row(title = getString(R.string.env_repair_ssh_key)) {
                        runInTerminal(R.string.env_repair_ssh_key, io.github.jonjonesbr.jangada.linux.EnvRepair.createSshKeyScript())
                    },
                    Sheet.Row(title = getString(R.string.env_repair_ssh_copy)) {
                        AppExecutors.io.execute {
                            val key = io.github.jonjonesbr.jangada.linux.EnvRepair.readPublicKey(linux.rootfs)
                            runOnUiThread {
                                if (isDestroyed || isFinishing) return@runOnUiThread
                                if (key == null) {
                                    Toast.makeText(this, R.string.env_repair_ssh_missing, Toast.LENGTH_LONG).show()
                                } else {
                                    getSystemService(android.content.ClipboardManager::class.java)
                                        ?.setPrimaryClip(android.content.ClipData.newPlainText("SSH public key", key))
                                    Toast.makeText(this, R.string.setup_copied, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    },
                    Sheet.Row(title = getString(R.string.env_repair_debian_update)) {
                        runInTerminal(R.string.env_repair_debian_update, io.github.jonjonesbr.jangada.linux.EnvRepair.updateDebianScript())
                    },
                ),
            )
            .show()
    }

    companion object {
        private const val STATE_SHOW_ALL = "show_all_settings"
        private const val STATE_SEARCH = "settings_search"
        private const val STATE_SCROLL = "settings_scroll"
        private const val EXTRA_BACKUP = "backup"

        /** Abre os ajustes já com a escolha do backup. */
        internal fun backupIntent(context: Context): Intent =
            Intent(context, SettingsActivity::class.java).putExtra(EXTRA_BACKUP, true)

        /** Controles avançados dentro de seções que o Modo Simples mostra. */
        private val ADVANCED_VIEWS = setOf(
            R.id.settings_chat_stall, R.id.settings_cpu_awake, R.id.settings_extra_keys,
            R.id.settings_attachment_retention, R.id.settings_claude_retention, R.id.settings_reinstall,
        )

        /** Nome de cada escolha do tamanho do chat, na mesma ordem de [AppSettings.CHAT_TEXT_SCALES]. */
        private val CHAT_TEXT_NAMES = listOf(
            R.string.settings_chat_text_small, R.string.settings_chat_text_normal, R.string.settings_chat_text_large,
            R.string.settings_chat_text_larger, R.string.settings_chat_text_huge,
        )
    }
}
