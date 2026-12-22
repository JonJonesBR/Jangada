package io.github.jonjonesbr.jangada

import android.app.ActivityManager
import android.app.AlertDialog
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
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import io.github.jonjonesbr.jangada.chat.AgentRoles
import io.github.jonjonesbr.jangada.chat.AgyEconomy
import io.github.jonjonesbr.jangada.chat.AutoCompact
import io.github.jonjonesbr.jangada.chat.CodeMode
import io.github.jonjonesbr.jangada.chat.Conciseness
import io.github.jonjonesbr.jangada.chat.OpenCodeEconomy
import io.github.jonjonesbr.jangada.chat.autoCompactText
import io.github.jonjonesbr.jangada.chat.codeModeText
import io.github.jonjonesbr.jangada.chat.concisenessText
import io.github.jonjonesbr.jangada.chat.openCodeEconomyText
import io.github.jonjonesbr.jangada.chat.agyEconomyText
import io.github.jonjonesbr.jangada.linux.Fs
import io.github.jonjonesbr.jangada.linux.HeadlessAgent
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Setup
import io.github.jonjonesbr.jangada.terminal.TerminalThemes
import io.github.jonjonesbr.jangada.ui.ServiceBind
import io.github.jonjonesbr.jangada.ui.Sheet
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.concurrent.thread

/** Configurações: modo Simples/Pro, Enter envia e permissões do chat. */
class SettingsActivity : JangadaActivity() {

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
            getString(R.string.settings_opencode_economy),
            getString(R.string.settings_agy_economy),
            getString(R.string.settings_advanced),
            getString(R.string.settings_linux),
            getString(R.string.settings_backup),
        )
        val needle = query.trim()
        var shown = 0
        val children = (0 until content.childCount).map { content.getChildAt(it) }
        val sections = SettingsSearch.sections(children, titles) { (it as? TextView)?.text?.toString() }
        for (group in sections) {
            val matches = SettingsSearch.matches(group.map { viewText(it) }, needle)
            for (view in group) view.visibility = if (matches) View.VISIBLE else View.GONE
            if (matches) shown++
        }
        empty.visibility = if (needle.isNotEmpty() && shown == 0) View.VISIBLE else View.GONE
    }

    /** Todo texto visível de um controle (inclusive as opções de um RadioGroup). */
    private fun viewText(view: View): String = when (view) {
        is TextView -> view.text?.toString().orEmpty()
        is android.view.ViewGroup -> (0 until view.childCount).joinToString(" ") { viewText(view.getChildAt(it)) }
        else -> ""
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A escolha do backup sobrevive se o Android recriar a tela enquanto o seletor de arquivos está aberto.
        backupEverything = savedInstanceState?.getBoolean(STATE_BACKUP_EVERYTHING) ?: false
        setContentView(R.layout.activity_settings)
        setupSearch()
        val settings = AppSettings(this)

        findViewById<View>(R.id.settings_back).setOnClickListener { finish() }

        val mode = findViewById<RadioGroup>(R.id.settings_mode)
        mode.check(if (settings.simpleMode) R.id.mode_simple else R.id.mode_pro)
        mode.setOnCheckedChangeListener { _, id -> settings.simpleMode = id == R.id.mode_simple }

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
            R.id.model_default to "", R.id.model_opus to "opus",
            R.id.model_sonnet to "sonnet", R.id.model_haiku to "haiku",
        )
        val model = findViewById<RadioGroup>(R.id.settings_model_group)
        model.check(models.entries.firstOrNull { it.value == settings.chatModel }?.key ?: R.id.model_default)
        model.setOnCheckedChangeListener { _, id -> settings.chatModel = models[id] ?: "" }

        val efforts = mapOf(
            R.id.effort_default to "", R.id.effort_low to "low", R.id.effort_medium to "medium",
            R.id.effort_high to "high", R.id.effort_xhigh to "xhigh", R.id.effort_max to "max",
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
                AgentRoles.REVISOR -> R.string.call_role_revisor
                AgentRoles.PLANEJADOR -> R.string.call_role_planejador
                AgentRoles.IMPLEMENTADOR -> R.string.call_role_implementador
                AgentRoles.ORQUESTRADOR -> R.string.call_role_orquestrador
                else -> R.string.call_role_auto
            },
        )
        val recipes = io.github.jonjonesbr.jangada.agents.AgentCatalog.load(this).associateBy { it.id }
        callRoles.text = getString(R.string.settings_call_roles)
        callRoles.setOnClickListener {
            val agents = HeadlessAgent.AGENTS.mapNotNull { recipes[it] }
            Sheet(this)
                .title(getString(R.string.settings_call_roles))
                .rows(
                    agents.map { recipe ->
                        Sheet.Row(
                            title = recipe.name,
                            value = roleText(settings.callRole(recipe.id)),
                            icon = "🤝",
                        ) {
                            val current = settings.callRole(recipe.id)
                            Sheet(this)
                                .title(recipe.name)
                                .rows(
                                    listOf(
                                        Sheet.Row(title = roleText(""), checked = current.isEmpty()) {
                                            settings.setCallRole(recipe.id, "")
                                        },
                                    ) + AgentRoles.IDS.map { id ->
                                        Sheet.Row(title = roleText(id), checked = current == id) {
                                            settings.setCallRole(recipe.id, id)
                                        }
                                    },
                                )
                                .show()
                        }
                    },
                )
                .show()
        }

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
        val updateChannelGroup = findViewById<RadioGroup>(R.id.settings_update_channel)
        updateChannelGroup.check(
            if (settings.updateChannel == AppSettings.UPDATE_CHANNEL_NIGHTLY) {
                R.id.update_channel_nightly
            } else {
                R.id.update_channel_stable
            },
        )
        updateChannelGroup.setOnCheckedChangeListener { _, id ->
            settings.updateChannel = if (id == R.id.update_channel_nightly) {
                AppSettings.UPDATE_CHANNEL_NIGHTLY
            } else {
                AppSettings.UPDATE_CHANNEL_STABLE
            }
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
            val channel = settings.updateChannel
            val (currentVersion, installedAtMs) = AppUpdater.installedInfo(this)
            val (resolvedStamp, promoted) = AppUpdater.resolveInstalledStamp(
                currentInstalledAtMs = installedAtMs,
                lastInstalledStamp = settings.lastInstalledUpdateStamp,
                pendingStamp = settings.pendingUpdateStamp,
                pendingBaseTimeMs = settings.pendingUpdateBaseTimeMs,
            )
            if (promoted) {
                settings.lastInstalledUpdateStamp = resolvedStamp
                settings.pendingUpdateStamp = ""
                settings.pendingUpdateBaseTimeMs = 0L
            }
            val cachedEtag = settings.updateCheckEtag(channel)
            val cachedJson = settings.updateCachedJson(channel)
            AppExecutors.network.execute {
                if (promoted) AppUpdater.clearCachedApk(this)
                val result = AppUpdater.check(
                    channel = channel,
                    currentVersion = currentVersion,
                    installedAtMs = installedAtMs,
                    lastInstalledStamp = resolvedStamp,
                    cachedEtag = cachedEtag,
                    cachedJson = cachedJson,
                    onHttpCacheUpdate = { etag, json -> settings.setUpdateHttpCache(channel, etag, json) },
                )
                if (!promoted && result is AppUpdater.CheckResult.UpToDate) {
                    AppUpdater.clearCachedApk(this)
                }
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    checkNowButton.isEnabled = true
                    checkNowButton.setText(R.string.settings_update_check_now)
                    when (result) {
                        is AppUpdater.CheckResult.Available -> {
                            val label = if (result.release.channel == AppSettings.UPDATE_CHANNEL_NIGHTLY) {
                                getString(R.string.app_update_channel_nightly_short)
                            } else {
                                result.release.tag
                            }
                            Toast.makeText(
                                this,
                                getString(R.string.settings_update_found_opening_home, label),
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
        findViewById<View>(R.id.settings_backup_export).setOnClickListener { chooseBackup() }
        findViewById<View>(R.id.settings_backup_import).setOnClickListener { pickBackup() }
        findViewById<View>(R.id.settings_device_backup_export).setOnClickListener { startDeviceBackupExport() }
        findViewById<View>(R.id.settings_device_backup_import).setOnClickListener { startDeviceBackupImport() }
        findViewById<View>(R.id.settings_language).setOnClickListener { chooseLanguage(settings) }
        findViewById<View>(R.id.settings_env_repair).setOnClickListener { showEnvRepair() }
        findViewById<View>(R.id.settings_diagnostics).setOnClickListener { showDiagnostics() }
        findViewById<View>(R.id.settings_about).setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }

        // ---- Avançado (Pro) ----
        bindSwitch(R.id.settings_cpu_awake, settings.keepCpuAwake) { settings.keepCpuAwake = it }
        findViewById<View>(R.id.settings_battery_open).setOnClickListener { openBatterySettings() }
        bindSwitch(R.id.settings_screen_on, settings.keepScreenOn) { settings.keepScreenOn = it }
        bindSwitch(R.id.settings_extra_keys, settings.showExtraKeys) { settings.showExtraKeys = it }
        findViewById<View>(R.id.settings_api_keys).setOnClickListener {
            startActivity(Intent(this, ApiKeysActivity::class.java))
        }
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
        findViewById<View>(R.id.settings_cleanup).setOnClickListener { freeSpace() }
        findViewById<View>(R.id.settings_repair).setOnClickListener { repairLinux() }
        findViewById<View>(R.id.settings_reinstall).setOnClickListener { confirmReinstall() }
        showLinuxSize()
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

    /** Último tamanho do Linux conhecido (null até a varredura terminar). Liberar espaço subtrai dele, sem nova varredura. */
    private var lastLinuxBytes: Long? = null

    /** Tamanho do Linux (calculado em segundo plano, sem seguir links). */
    private fun showLinuxSize() {
        val label = findViewById<TextView>(R.id.settings_linux_size)
        thread(name = "linux-size") {
            val bytes = linuxBytes()
            runOnUiThread {
                if (!isDestroyed) {
                    lastLinuxBytes = bytes
                    label.text = getString(R.string.settings_linux_size, (bytes / 1_048_576).toString())
                }
            }
        }
    }

    private fun linuxBytes(): Long = runCatching {
        var total = 0L
        Files.walkFileTree(LinuxEnv(this).linuxDir.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                total += attrs.size()
                return FileVisitResult.CONTINUE
            }
            override fun visitFileFailed(file: Path, exc: java.io.IOException) = FileVisitResult.CONTINUE
        })
        total
    }.getOrDefault(0L)

    /** Libera espaço pela mesma limpeza da tela inicial (no serviço) e mostra quanto liberou. Sem varredura. */
    private fun freeSpace() {
        val progress = AlertDialog.Builder(this).setMessage(R.string.settings_cleaning).setCancelable(false).show()
        CacheCleaner(progress).start()
    }

    /**
     * Liga-se ao serviço e pede a limpeza. O bind dura até a limpeza acabar (senão o serviço
     * pode parar no meio). Se o serviço recusar (tarefa de agente ou outra limpeza), mostra
     * [R.string.storage_clean_busy]. Ao acabar, o que liberou vem do próprio script.
     */
    private inner class CacheCleaner(private val progress: AlertDialog) {
        private var finished = false
        private val link = ServiceBind(
            applicationContext,
            onConnected = { binder ->
                val service = (binder as? TerminalService.LocalBinder)?.service
                val started = service?.cleanCaches { freedKb -> finish(busy = false, freedKb = freedKb) } == true
                if (!started) finish(busy = true)
            },
            onDisconnected = { finish(busy = true) },
        )

        fun start() {
            if (!link.bind(Intent(applicationContext, TerminalService::class.java))) finish(busy = true)
        }

        private fun finish(busy: Boolean, freedKb: Long = 0L) {
            if (finished) return
            finished = true
            link.unbind()
            runCatching { progress.dismiss() }
            if (isDestroyed) return
            if (busy) {
                Toast.makeText(this@SettingsActivity, R.string.storage_clean_busy, Toast.LENGTH_SHORT).show()
                return
            }
            val freed = freedKb.coerceAtLeast(0L) * 1024
            val message = if (freed < 1_048_576) getString(R.string.settings_nothing_to_clean)
            else getString(R.string.settings_cleaned, (freed / 1_048_576).toString())
            AlertDialog.Builder(this@SettingsActivity)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            // O tamanho mostrado sai do último valor medido, menos o que o script liberou (sem nova varredura).
            lastLinuxBytes?.let { before ->
                val left = (before - freed).coerceAtLeast(0L)
                lastLinuxBytes = left
                findViewById<TextView>(R.id.settings_linux_size).text =
                    getString(R.string.settings_linux_size, (left / 1_048_576).toString())
            }
        }
    }

    // ---- Backup ----

    private var backupEverything = false

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_BACKUP_EVERYTHING, backupEverything)
    }

    private fun chooseBackup() {
        // Escolha entre só os projetos ou tudo: abre num painel, como as outras escolhas da tela.
        fun startExport(everything: Boolean) {
            backupEverything = everything
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date())
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/gzip")
                .putExtra(Intent.EXTRA_TITLE, "jangada-backup-$stamp.tar.gz")
            runCatching { startActivityForResult(intent, REQUEST_EXPORT) }
        }
        Sheet(this)
            .title(getString(R.string.backup_choose_title))
            .rows(
                listOf(
                    Sheet.Row(title = getString(R.string.backup_projects)) { startExport(false) },
                    Sheet.Row(title = getString(R.string.backup_everything)) { startExport(true) },
                ),
            )
            .show()
    }

    private var pendingDeviceBackupPassword: String? = null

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

    private fun askBackupPassword(titleRes: Int, requireMinLen: Boolean, onPassword: (String) -> Unit) {
        val field = EditText(this).apply {
            hint = getString(R.string.device_backup_password_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle(titleRes)
            .setView(field)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val pwd = field.text?.toString().orEmpty()
                if (requireMinLen && pwd.length < EncryptedBackup.MIN_PASSWORD_LENGTH) {
                    Toast.makeText(this, R.string.device_backup_password_short, Toast.LENGTH_LONG).show()
                } else if (pwd.isNotEmpty()) {
                    onPassword(pwd)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun startDeviceBackupExport() {
        askBackupPassword(R.string.device_backup_export, requireMinLen = true) { pwd ->
            pendingDeviceBackupPassword = pwd
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date())
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream")
                .putExtra(Intent.EXTRA_TITLE, "jangada-device-$stamp.jgbk")
            runCatching { startActivityForResult(intent, REQUEST_DEVICE_EXPORT) }
        }
    }

    private fun startDeviceBackupImport() {
        askBackupPassword(R.string.device_backup_import, requireMinLen = false) { pwd ->
            pendingDeviceBackupPassword = pwd
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            runCatching { startActivityForResult(intent, REQUEST_DEVICE_IMPORT) }
        }
    }

    private fun pickBackup() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        runCatching { startActivityForResult(intent, REQUEST_IMPORT) }
    }

    @Deprecated("Resposta do seletor de arquivos do Android.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val pwd = if (requestCode == REQUEST_DEVICE_EXPORT || requestCode == REQUEST_DEVICE_IMPORT) {
            pendingDeviceBackupPassword.also { pendingDeviceBackupPassword = null }
        } else {
            null
        }
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQUEST_EXPORT -> runBackupTask(R.string.backup_working, {
                val bytes = Backup.export(this, uri, backupEverything)
                getString(R.string.backup_done, String.format(java.util.Locale.getDefault(), "%.1f", bytes / 1_048_576.0)) +
                    if (backupEverything) "\n\n" + getString(R.string.backup_logins_warning) else ""
            })
            REQUEST_DEVICE_EXPORT -> {
                if (pwd == null) return
                AppExecutors.io.execute {
                    val ok = runCatching {
                        val store = SecretStore(this)
                        val secrets = store.names().mapNotNull { n -> store.get(n)?.let { n to it } }.toMap()
                        val bytes = EncryptedBackup.encrypt(
                            EncryptedBackup.Payload(AppSettings(this).exportPreferences(), secrets),
                            pwd,
                        )
                        contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("stream")
                    }.isSuccess
                    runOnUiThread {
                        if (!isDestroyed && !isFinishing) Toast.makeText(this, if (ok) R.string.device_backup_exported else R.string.device_backup_failed, Toast.LENGTH_LONG).show()
                    }
                }
            }
            REQUEST_DEVICE_IMPORT -> {
                if (pwd == null) return
                AppExecutors.io.execute {
                    val ok = runCatching {
                        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("stream")
                        val payload = EncryptedBackup.decrypt(bytes, pwd)
                        AppSettings(this).importPreferences(payload.settings)
                        val store = SecretStore(this)
                        for ((k, v) in payload.secrets) store.put(k, v)
                    }.isSuccess
                    runOnUiThread {
                        if (!isDestroyed && !isFinishing) {
                            Toast.makeText(this, if (ok) R.string.device_backup_imported else R.string.device_backup_failed, Toast.LENGTH_LONG).show()
                            if (ok) recreate()
                        }
                    }
                }
            }
            REQUEST_IMPORT -> AlertDialog.Builder(this)
                .setTitle(R.string.backup_restore_title)
                .setMessage(R.string.backup_restore_message)
                .setPositiveButton(R.string.backup_import) { _, _ ->
                    // Confere o arquivo antes de fechar o serviço: backup inválido não derruba chats nem terminais.
                    val checking = AlertDialog.Builder(this).setMessage(R.string.backup_validating).setCancelable(false).show()
                    thread(name = "backup-check") {
                        val error = runCatching { Backup.validate(this, uri) }.exceptionOrNull()
                        runOnUiThread {
                            runCatching { checking.dismiss() }
                            if (isDestroyed || isFinishing) return@runOnUiThread
                            if (error != null) {
                                AlertDialog.Builder(this)
                                    .setMessage(getString(R.string.backup_failed, error.message ?: error.javaClass.simpleName))
                                    .setPositiveButton(android.R.string.ok, null).show()
                                return@runOnUiThread
                            }
                            val progress = AlertDialog.Builder(this).setMessage(R.string.backup_restoring).setCancelable(false).show()
                            ServiceCloser { resetService, resetToken ->
                                runCatching { progress.dismiss() }
                                runBackupTask(R.string.backup_restoring, {
                                    try {
                                        Backup.restore(this, uri)
                                    } finally {
                                        if (resetService != null) resetService.resumeCallServerAfterReset(resetToken)
                                    }
                                    getString(R.string.backup_restored)
                                })
                            }.start()
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    /**
     * Roda backup/restauração em segundo plano com um aviso de progresso (se a tela ainda existir).
     * Enquanto roda, o serviço fica em primeiro plano ([ForegroundHold]): sair do app não mata o tar no meio.
     */
    private fun runBackupTask(workingText: Int, work: () -> String) {
        val progress = if (isDestroyed || isFinishing) null else AlertDialog.Builder(this).setMessage(workingText).setCancelable(false).show()
        ForegroundHold { release ->
            thread(name = "backup") {
                val message = runCatching(work).getOrElse { getString(R.string.backup_failed, it.message ?: it.javaClass.simpleName) }
                runOnUiThread {
                    // Solta o serviço mesmo com a tela destruída (runOnUiThread roda assim mesmo).
                    release()
                    progress?.let { runCatching { it.dismiss() } }
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    AlertDialog.Builder(this).setMessage(message).setPositiveButton(android.R.string.ok, null).show()
                    showLinuxSize()
                }
            }
        }.start()
    }

    /**
     * Liga-se ao serviço (pelo contexto do app, para o bind sobreviver à tela) e o segura em primeiro plano
     * ([TerminalService.holdForeground]) antes de chamar [then], na thread principal. [then] recebe a função
     * que solta o serviço e desfaz o bind (uma vez só). Sem serviço, [then] roda assim mesmo, sem primeiro plano.
     */
    private inner class ForegroundHold(private val then: (release: () -> Unit) -> Unit) {
        private var started = false
        private var service: TerminalService? = null
        private var held = false
        private var released = false
        private val link = ServiceBind(
            applicationContext,
            onConnected = { binder ->
                service = (binder as? TerminalService.LocalBinder)?.service
                held = service?.holdForeground() == true
                begin()
            },
            // O processo do serviço caiu: a tarefa segue (ou já caiu junto); só não há o que soltar.
            onDisconnected = {
                service = null
                held = false
                begin()
            },
        )

        fun start() {
            if (!link.bind(Intent(applicationContext, TerminalService::class.java))) begin()
        }

        private fun begin() {
            if (started) return
            started = true
            then(::release)
        }

        private fun release() {
            if (released) return
            released = true
            if (held) service?.releaseForeground()
            held = false
            link.unbind()
        }
    }

    /** Reinstala só as ferramentas básicas, pela tela de preparação. */
    private fun repairLinux() {
        LinuxEnv(this).clearBaseMarker()
        Setup.reset()
        startActivity(Intent(this, SetupActivity::class.java))
        finish()
    }

    private fun confirmReinstall() {
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_reinstall_title)
            .setMessage(R.string.settings_reinstall_message)
            .setPositiveButton(R.string.settings_reinstall_confirm) { _, _ -> reinstallLinux() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Fecha tudo, apaga o Linux e volta para a tela de preparação. */
    private fun reinstallLinux() {
        val progress = AlertDialog.Builder(this).setMessage(R.string.settings_erasing).setCancelable(false).show()
        ServiceCloser { resetService, resetToken ->
            val linux = LinuxEnv(this)
            thread(name = "linux-erase") {
                linux.clearMarkers()
                runCatching { Fs.deleteTree(linux.linuxDir.toPath()) }
                runOnUiThread {
                    runCatching { progress.dismiss() }
                    Setup.reset()
                    if (resetService != null) resetService.resumeCallServerAfterReset(resetToken)
                    if (!isDestroyed) {
                        startActivity(Intent(this, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
                        finish()
                    }
                }
            }
        }.start()
    }

    /**
     * Liga-se ao serviço, manda encerrar tudo (sessões, chat, instalações) e só
     * então chama [then], na thread principal. O bind é desfeito uma vez só.
     * [then] roda mesmo se a tela já tiver sido destruída: quem usa a tela checa isDestroyed.
     */
    private inner class ServiceCloser(private val then: (TerminalService?, Long) -> Unit) {
        private var finished = false
        private var resetService: TerminalService? = null
        private var resetToken = 0L
        private val link = ServiceBind(
            applicationContext,
            onConnected = { binder ->
                val service = (binder as? TerminalService.LocalBinder)?.service
                if (service == null) done() else {
                    resetService = service
                    service.closeEverything { token ->
                        resetToken = token
                        done()
                    }
                }
            },
            onDisconnected = { done() },
        )

        fun start() {
            // Pelo contexto do app: o bind sobrevive à tela e é desfeito pelo mesmo contexto em done().
            if (!link.bind(Intent(applicationContext, TerminalService::class.java))) done()
        }

        private fun done() {
            if (finished) return
            finished = true
            link.unbind()
            then(resetService, resetToken)
        }
    }

    private companion object {
        const val REQUEST_EXPORT = 21
        const val REQUEST_IMPORT = 22
        const val REQUEST_DEVICE_EXPORT = 23
        const val REQUEST_DEVICE_IMPORT = 24
        const val STATE_BACKUP_EVERYTHING = "backup_everything"
        /** Nome de cada escolha do tamanho do chat, na mesma ordem de [AppSettings.CHAT_TEXT_SCALES]. */
        val CHAT_TEXT_NAMES = listOf(
            R.string.settings_chat_text_small, R.string.settings_chat_text_normal, R.string.settings_chat_text_large,
            R.string.settings_chat_text_larger, R.string.settings_chat_text_huge,
        )
    }
}
