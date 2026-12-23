package io.github.jonjonesbr.jangada

import android.content.Context
import android.content.SharedPreferences
import io.github.jonjonesbr.jangada.chat.AgentRoles
import io.github.jonjonesbr.jangada.chat.AgyEconomy
import io.github.jonjonesbr.jangada.chat.AutoCompact
import io.github.jonjonesbr.jangada.chat.ClaudeEconomy
import io.github.jonjonesbr.jangada.chat.CodeMode
import io.github.jonjonesbr.jangada.chat.Conciseness
import io.github.jonjonesbr.jangada.chat.McpServer
import io.github.jonjonesbr.jangada.chat.McpServers
import io.github.jonjonesbr.jangada.chat.OpenCodeEconomy
import io.github.jonjonesbr.jangada.service.ScheduledTask
import io.github.jonjonesbr.jangada.service.Schedules
import io.github.jonjonesbr.jangada.linux.ProjectOps

/** Preferências do usuário (tela de configurações). */
class AppSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
    /** Compactação automática por trabalho: chave = TerminalService.chatKey; ausente = segue o geral. */
    private val jobPrefs = context.applicationContext.getSharedPreferences("auto_compact", Context.MODE_PRIVATE)
    /** Code Mode por trabalho (arquivo próprio, para não misturar com a compactação): chave = TerminalService.chatKey. */
    private val codeModePrefs = context.applicationContext.getSharedPreferences("code_mode", Context.MODE_PRIVATE)
    /** Concisão das respostas por trabalho (arquivo próprio): chave = TerminalService.chatKey. */
    private val concisionPrefs = context.applicationContext.getSharedPreferences("conciseness", Context.MODE_PRIVATE)
    /** Economia do OpenCode por trabalho (arquivo próprio): chave = TerminalService.chatKey. */
    private val openCodeEconomyPrefs =
        context.applicationContext.getSharedPreferences("open_code_economy", Context.MODE_PRIVATE)
    /** Economia do agy por trabalho (arquivo próprio): chave = TerminalService.chatKey. */
    private val agyEconomyPrefs =
        context.applicationContext.getSharedPreferences("agy_economy", Context.MODE_PRIVATE)
    /** Economia do Claude por trabalho (arquivo próprio): chave = TerminalService.chatKey. */
    private val claudeEconomyPrefs =
        context.applicationContext.getSharedPreferences("claude_economy", Context.MODE_PRIVATE)

    /** Modo Simples: chat e caixa de texto por padrão. Modo Pro: terminal primeiro. */
    var simpleMode: Boolean
        get() = prefs.getString(KEY_MODE, MODE_SIMPLE) == MODE_SIMPLE
        set(value) = prefs.edit().putString(KEY_MODE, if (value) MODE_SIMPLE else MODE_PRO).apply()

    /** Enter do teclado envia a mensagem (em vez de pular linha). */
    var enterSends: Boolean
        get() = prefs.getBoolean(KEY_ENTER_SENDS, false)
        set(value) = prefs.edit().putBoolean(KEY_ENTER_SENDS, value).apply()

    /** No chat, perguntar antes de cada ação do agente (true) ou deixar o agente decidir (false). */
    var askPermissions: Boolean
        get() = prefs.getBoolean(KEY_ASK_PERMISSIONS, true)
        set(value) = prefs.edit().putBoolean(KEY_ASK_PERMISSIONS, value).apply()

    /** Modo de permissão do Claude que o usuário escolheu da última vez (lembrado nos chats novos); null = nunca escolheu. */
    var claudeMode: String?
        get() = prefs.getString(KEY_CLAUDE_MODE, null)
        set(value) = prefs.edit().putString(KEY_CLAUDE_MODE, value).apply()

    /**
     * Lembrar o "Aprovar tudo" entre chats (por agente). Desligado por padrão: o "Aprovar tudo" é arriscado, então
     * só passa aos chats seguintes se o usuário pedir. Desligar apaga o que estava lembrado.
     */
    var rememberApproveAll: Boolean
        get() = prefs.getBoolean(KEY_REMEMBER_APPROVE_ALL, false)
        set(value) {
            val edit = prefs.edit().putBoolean(KEY_REMEMBER_APPROVE_ALL, value)
            if (!value) edit.remove(KEY_APPROVE_ALL_AGENTS)
            edit.apply()
        }

    /** O último estado do "Aprovar tudo" deste agente era ligado (e a opção de lembrar está ativa). */
    fun approveAllFor(agentId: String): Boolean =
        rememberApproveAll && agentId in (prefs.getStringSet(KEY_APPROVE_ALL_AGENTS, emptySet()) ?: emptySet())

    /** Guarda o estado do "Aprovar tudo" do agente; sem efeito com a opção de lembrar desligada. */
    fun setApproveAllFor(agentId: String, on: Boolean) {
        if (!rememberApproveAll) return
        // Copia: o conjunto devolvido pelo SharedPreferences não pode ser alterado.
        val agents = (prefs.getStringSet(KEY_APPROVE_ALL_AGENTS, emptySet()) ?: emptySet()).toMutableSet()
        if (on) agents += agentId else agents -= agentId
        prefs.edit().putStringSet(KEY_APPROVE_ALL_AGENTS, agents).apply()
    }

    /** Janela de contexto que o Claude informou para o modelo ([model] como no init), ou 0 se nunca informou. */
    fun claudeWindow(model: String): Long = prefs.longOf("$KEY_CLAUDE_WINDOW$model", 0L)

    fun setClaudeWindow(model: String, size: Long) = prefs.edit().putLong("$KEY_CLAUDE_WINDOW$model", size).apply()

    /** Modelo do chat: "" = padrão da conta, ou "opus", "sonnet", "haiku". */
    var chatModel: String
        get() = prefs.getString(KEY_CHAT_MODEL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CHAT_MODEL, value).apply()

    /** Padrão lembrado de um agente ACP (categoria "model" ou "thought_level"): id e nome, ou null. */
    fun acpDefault(agentId: String, category: String): Pair<String, String>? {
        val raw = prefs.getString("$KEY_ACP_DEFAULT$agentId|$category", null) ?: return null
        val id = raw.substringBefore('\n')
        return if (id.isEmpty()) null else id to raw.substringAfter('\n', id)
    }

    fun setAcpDefault(agentId: String, category: String, id: String, name: String) =
        prefs.edit().putString("$KEY_ACP_DEFAULT$agentId|$category", "$id\n$name").apply()

    /** Agentes que têm padrão lembrado, com os padrões (categoria, id, nome). */
    fun acpDefaults(): Map<String, List<Triple<String, String, String>>> =
        prefs.all.keys.filter { it.startsWith(KEY_ACP_DEFAULT) }.mapNotNull { key ->
            val (agent, category) = key.removePrefix(KEY_ACP_DEFAULT).split('|', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
            acpDefault(agent, category)?.let { agent to Triple(category, it.first, it.second) }
        }.groupBy({ it.first }, { it.second })

    fun clearAcpDefaults(agentId: String) {
        val edit = prefs.edit()
        prefs.all.keys.filter { it.startsWith("$KEY_ACP_DEFAULT$agentId|") }.forEach { edit.remove(it) }
        edit.apply()
    }

    /** Esforço do Claude no chat: um de [CHAT_EFFORTS]. */
    var chatEffort: String
        get() = prefs.getString(KEY_CHAT_EFFORT, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CHAT_EFFORT, value).apply()

    /** Última pasta de trabalho usada no chat, subpasta de ~/projetos ("" = a raiz). Abre o trabalho dessa pasta quando a tela não diz outra. */
    var chatFolder: String
        get() = prefs.getString(KEY_CHAT_FOLDER, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CHAT_FOLDER, value).apply()

    /** Já houve conversa ou escolha de pasta (ver FirstProject). */
    val chatFolderChosen: Boolean get() = prefs.contains(KEY_CHAT_FOLDER)

    /** Agente escolhido no primeiro uso guiado ("" = nenhum; ver HomeGuideFlow). */
    var guideAgent: String
        get() = prefs.getString(KEY_GUIDE_AGENT, "") ?: ""
        set(value) = prefs.edit().putString(KEY_GUIDE_AGENT, value).apply()

    /** Visualização do chat (ver ChatView): VIEW_DETAILED, VIEW_NORMAL ou VIEW_SUMMARY. */
    var chatView: String
        get() = prefs.getString(KEY_CHAT_VIEW, VIEW_NORMAL) ?: VIEW_NORMAL
        set(value) = prefs.edit().putString(KEY_CHAT_VIEW, value).apply()

    /** Segura o processador acordado enquanto há sessões (agentes não param com a tela apagada). */
    var keepCpuAwake: Boolean
        get() = prefs.getBoolean(KEY_CPU_AWAKE, true)
        set(value) = prefs.edit().putBoolean(KEY_CPU_AWAKE, value).apply()

    /**
     * Avisa quando o ajuste de manter o processador acordado muda. Devolve o ouvinte, que deve
     * ser desligado com [unwatchCpuAwake] (o serviço faz isso no onDestroy).
     */
    fun watchCpuAwake(onChange: () -> Unit): SharedPreferences.OnSharedPreferenceChangeListener {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_CPU_AWAKE) onChange()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return listener
    }

    fun unwatchCpuAwake(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    /** Tela do terminal não apaga sozinha (desligado por padrão para poupar bateria). */
    var keepScreenOn: Boolean
        get() = prefs.getBoolean(KEY_SCREEN_ON, false)
        set(value) = prefs.edit().putBoolean(KEY_SCREEN_ON, value).apply()

    /** Barra de teclas extras do terminal (dá para esconder com teclado físico). */
    var showExtraKeys: Boolean
        get() = prefs.getBoolean(KEY_EXTRA_KEYS, true)
        set(value) = prefs.edit().putBoolean(KEY_EXTRA_KEYS, value).apply()

    /** Tema das telas do app: "system", "light" ou "dark". */
    var appTheme: String
        get() = prefs.getString(KEY_APP_THEME, THEME_SYSTEM) ?: THEME_SYSTEM
        set(value) = prefs.edit().putString(KEY_APP_THEME, value).apply()

    /** Idioma do app: "" (sistema), "pt-BR" ou "en". */
    var appLanguage: String
        get() = prefs.getString(KEY_APP_LANGUAGE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_APP_LANGUAGE, value).apply()

    /** Pedidos com hora marcada (ver [Schedules]). Quem muda chama ScheduleHost.arm. */
    var scheduledTasks: List<ScheduledTask>
        get() = Schedules.fromJson(prefs.getString(KEY_SCHEDULED_TASKS, "") ?: "")
        set(value) = prefs.edit().putString(KEY_SCHEDULED_TASKS, Schedules.toJson(value)).apply()

    /** Servidores MCP ligados aos chats (ver [McpServers]); os segredos ficam no [SecretStore], citados pelo nome. */
    var mcpServers: List<McpServer>
        get() = McpServers.fromJson(prefs.getString(KEY_MCP_SERVERS, "") ?: "")
        set(value) = prefs.edit().putString(KEY_MCP_SERVERS, McpServers.toJson(value)).apply()

    /** Exporta ajustes simples para o backup cifrado "novo aparelho". */
    fun exportPreferences(): Map<String, Any?> = LinkedHashMap<String, Any?>().apply {
        for ((k, v) in prefs.all) {
            if (isUpdateState(k)) continue
            when (v) {
                is Boolean, is Int, is Long, is Float, is String -> put(k, v)
                is Set<*> -> put(k, v.filterIsInstance<String>().toSet())
            }
        }
    }

    /** O estado das atualizações do app é deste aparelho: não entra no backup, nem volta dos backups antigos que o têm. */
    private fun isUpdateState(key: String): Boolean =
        key == KEY_LAST_INSTALLED_UPDATE || key == KEY_PENDING_UPDATE_STAMP || key == KEY_PENDING_UPDATE_BASE_TIME_MS ||
            key.startsWith(KEY_UPDATE_ETAG) || key.startsWith(KEY_UPDATE_JSON)

    /** Restaura ajustes importados do backup cifrado "novo aparelho". */
    fun importPreferences(values: Map<String, Any?>) {
        val editor = prefs.edit()
        for ((k, v) in values) {
            if (isUpdateState(k)) continue
            when (v) {
                is Boolean -> editor.putBoolean(k, v)
                is Int -> editor.putInt(k, v)
                is Long -> editor.putLong(k, v)
                is Float -> editor.putFloat(k, v)
                is Number -> editor.putFloat(k, v.toFloat())
                is String -> editor.putString(k, v)
                is Collection<*> -> editor.putStringSet(k, v.filterIsInstance<String>().toSet())
            }
        }
        editor.apply()
    }

    /** Agentes de chat rodando ao mesmo tempo: 1..AgentLimit.MAX, ou 0 = automático (ver AgentLimit). */
    var maxAgents: Int
        get() = prefs.getInt(KEY_MAX_AGENTS, 0)
        set(value) = prefs.edit().putInt(KEY_MAX_AGENTS, value).apply()

    /** Esquema de cores do terminal (ver TerminalThemes). */
    var terminalTheme: String
        get() = prefs.getString(KEY_TERMINAL_THEME, "default") ?: "default"
        set(value) = prefs.edit().putString(KEY_TERMINAL_THEME, value).apply()

    /** Cartão de boas-vindas da tela inicial já foi dispensado ("Entendi"). */
    var welcomeDismissed: Boolean
        get() = prefs.getBoolean(KEY_WELCOME_DISMISSED, false)
        set(value) = prefs.edit().putBoolean(KEY_WELCOME_DISMISSED, value).apply()

    /** Tamanho da fonte do terminal, em pixels; 0 = nunca escolhido (usa o padrão da tela). */
    var fontSizePx: Int
        get() = prefs.getInt(KEY_FONT_SIZE, 0)
        set(value) = prefs.edit().putInt(KEY_FONT_SIZE, value).apply()

    /** Caixa de texto do terminal visível. Sem escolha salva, segue o modo (Simples mostra). */
    var composeVisible: Boolean
        get() = prefs.getBoolean(KEY_COMPOSE_VISIBLE, simpleMode)
        set(value) = prefs.edit().putBoolean(KEY_COMPOSE_VISIBLE, value).apply()

    /** Guarda os arquivos do projeto antes de cada mensagem do chat (ver Checkpoints). */
    var savePoints: Boolean
        get() = prefs.getBoolean(KEY_SAVE_POINTS, true)
        set(value) = prefs.edit().putBoolean(KEY_SAVE_POINTS, value).apply()

    /** Vibra quando a resposta do chat fica pronta (só com o chat aberto; ver ChatActivity). */
    var hapticOnFinish: Boolean
        get() = prefs.getBoolean(KEY_HAPTIC_FINISH, false)
        set(value) = prefs.edit().putBoolean(KEY_HAPTIC_FINISH, value).apply()

    /** Orienta os agentes sobre a memória do celular: um bloco nas instruções globais de cada um (ver AgentInstructions). */
    var agentMemoryTips: Boolean
        get() = prefs.getBoolean(KEY_AGENT_MEMORY_TIPS, true)
        set(value) = prefs.edit().putBoolean(KEY_AGENT_MEMORY_TIPS, value).apply()

    /**
     * Minutos parados (sem turno) até o agente dormir para liberar memória; 0 = nunca.
     * Um de [SLEEP_AFTER_MINUTES]; outro valor guardado volta ao padrão (30). Ver MemoryWatch.
     */
    var sleepAfterMinutes: Int
        get() = prefs.getInt(KEY_SLEEP_AFTER, 30).takeIf { it in SLEEP_AFTER_MINUTES } ?: 30
        set(value) = prefs.edit().putInt(KEY_SLEEP_AFTER, value).apply()

    /** Compactação automática da conversa, ajuste geral (ver AutoCompact). */
    var autoCompact: String
        get() = AutoCompact.normalizeGeneral(prefs.getString(KEY_AUTO_COMPACT, AutoCompact.DEFAULT))
        set(value) = prefs.edit().putString(KEY_AUTO_COMPACT, value).apply()

    /** Code Mode do Claude (experimental), ajuste geral: "on" ou "off" (ver CodeMode). Vale para conversas novas. */
    var codeMode: String
        get() = CodeMode.normalizeGeneral(prefs.getString(KEY_CODE_MODE, CodeMode.OFF))
        set(value) = prefs.edit().putString(KEY_CODE_MODE, CodeMode.normalizeGeneral(value)).apply()

    /** Code Mode de um trabalho ([key] = TerminalService.chatKey): um de CodeMode.JOB; "global" segue o geral. */
    fun codeModeOfJob(key: String): String = CodeMode.normalizeJob(codeModePrefs.getString(key, null))

    /** Guarda o Code Mode de um trabalho; "global" tira a chave (o trabalho volta a seguir o geral). */
    fun setCodeModeOfJob(key: String, value: String) {
        if (value == CodeMode.GLOBAL) codeModePrefs.edit().remove(key).apply()
        else codeModePrefs.edit().putString(key, CodeMode.normalizeJob(value)).apply()
    }

    /** Se o Code Mode vale para o trabalho [key]: o dele, ou o geral (ver CodeMode.effective). */
    fun codeModeFor(key: String): Boolean = CodeMode.effective(codeMode, codeModePrefs.getString(key, null))

    /** Concisão das respostas, ajuste geral (ver Conciseness); entra no bloco de instruções de todos os agentes. */
    var conciseness: String
        get() = Conciseness.normalizeGeneral(prefs.getString(KEY_CONCISENESS, Conciseness.NORMAL))
        set(value) = prefs.edit().putString(KEY_CONCISENESS, Conciseness.normalizeGeneral(value)).apply()

    /** Concisão de um trabalho ([key] = TerminalService.chatKey): um de Conciseness.JOB; "global" segue o geral. */
    fun concisenessOfJob(key: String): String = Conciseness.normalizeJob(concisionPrefs.getString(key, null))

    /** Guarda a concisão de um trabalho; "global" tira a chave (o trabalho volta a seguir o geral). */
    fun setConcisenessOfJob(key: String, value: String) {
        if (value == Conciseness.GLOBAL) concisionPrefs.edit().remove(key).apply()
        else concisionPrefs.edit().putString(key, Conciseness.normalizeJob(value)).apply()
    }

    /** O nível que vale para o trabalho [key]: o dele, ou o geral (ver Conciseness.effective). */
    fun concisenessFor(key: String): String = Conciseness.effective(conciseness, concisionPrefs.getString(key, null))

    /** Preset de economia do OpenCode, ajuste geral (ver OpenCodeEconomy): "on" ou "off". */
    var openCodeEconomy: String
        get() = OpenCodeEconomy.normalizeGeneral(prefs.getString(KEY_OPEN_CODE_ECONOMY, OpenCodeEconomy.OFF))
        set(value) = prefs.edit().putString(KEY_OPEN_CODE_ECONOMY, OpenCodeEconomy.normalizeGeneral(value)).apply()

    /** Economia do OpenCode de um trabalho ([key] = TerminalService.chatKey); "global" segue o geral. */
    fun openCodeEconomyOfJob(key: String): String =
        OpenCodeEconomy.normalizeJob(openCodeEconomyPrefs.getString(key, null))

    /** Guarda a economia do OpenCode de um trabalho; "global" tira a chave (o trabalho volta a seguir o geral). */
    fun setOpenCodeEconomyOfJob(key: String, value: String) {
        if (value == OpenCodeEconomy.GLOBAL) openCodeEconomyPrefs.edit().remove(key).apply()
        else openCodeEconomyPrefs.edit().putString(key, OpenCodeEconomy.normalizeJob(value)).apply()
    }

    /** Se o preset de economia vale para o trabalho [key]: o dele, ou o geral (ver OpenCodeEconomy.effective). */
    fun openCodeEconomyFor(key: String): Boolean =
        OpenCodeEconomy.effective(openCodeEconomy, openCodeEconomyPrefs.getString(key, null))

    /** Preset de economia do agy, ajuste geral (ver AgyEconomy): um de AgyEconomy.GENERAL. */
    var agyEconomy: String
        get() = AgyEconomy.normalizeGeneral(prefs.getString(KEY_AGY_ECONOMY, AgyEconomy.DEFAULT))
        set(value) = prefs.edit().putString(KEY_AGY_ECONOMY, AgyEconomy.normalizeGeneral(value)).apply()

    /** Economia do agy de um trabalho ([key] = TerminalService.chatKey); "global" segue o geral. */
    fun agyEconomyOfJob(key: String): String =
        AgyEconomy.normalizeJob(agyEconomyPrefs.getString(key, null))

    /** Guarda a economia do agy de um trabalho; "global" tira a chave (o trabalho volta a seguir o geral). */
    fun setAgyEconomyOfJob(key: String, value: String) {
        if (value == AgyEconomy.GLOBAL) agyEconomyPrefs.edit().remove(key).apply()
        else agyEconomyPrefs.edit().putString(key, AgyEconomy.normalizeJob(value)).apply()
    }

    /** Se o preset de economia vale para o trabalho [key]: o dele, ou o geral (ver AgyEconomy.effective). */
    fun agyEconomyFor(key: String): Boolean =
        AgyEconomy.effective(agyEconomy, agyEconomyPrefs.getString(key, null))

    /** Se a conversa nova do trabalho [key] começa no modelo leve do agy (ver AgyEconomy.startsLight). */
    fun agyLightModelFor(key: String): Boolean =
        AgyEconomy.startsLight(agyEconomy, agyEconomyPrefs.getString(key, null))

    /** Economia do Claude, ajuste geral (ver ClaudeEconomy): "on" ou "off". */
    var claudeEconomy: String
        get() = ClaudeEconomy.normalizeGeneral(prefs.getString(KEY_CLAUDE_ECONOMY, ClaudeEconomy.OFF))
        set(value) = prefs.edit().putString(KEY_CLAUDE_ECONOMY, ClaudeEconomy.normalizeGeneral(value)).apply()

    /** Economia do Claude de um trabalho ([key] = TerminalService.chatKey); "global" segue o geral. */
    fun claudeEconomyOfJob(key: String): String =
        ClaudeEconomy.normalizeJob(claudeEconomyPrefs.getString(key, null))

    /** Guarda a economia do Claude de um trabalho; "global" tira a chave (o trabalho volta a seguir o geral). */
    fun setClaudeEconomyOfJob(key: String, value: String) {
        if (value == ClaudeEconomy.GLOBAL) claudeEconomyPrefs.edit().remove(key).apply()
        else claudeEconomyPrefs.edit().putString(key, ClaudeEconomy.normalizeJob(value)).apply()
    }

    /** Se a economia do Claude vale para o trabalho [key] (ver ClaudeEconomy.effective). */
    fun claudeEconomyFor(key: String): Boolean =
        ClaudeEconomy.effective(claudeEconomy, claudeEconomyPrefs.getString(key, null))

    /** Deixa um agente chamar outro pelo `jangada-call` (chat e terminal). Desligado por padrão. */
    var agentCalls: Boolean
        get() = prefs.getBoolean(KEY_AGENT_CALLS, false)
        set(value) = prefs.edit().putBoolean(KEY_AGENT_CALLS, value).apply()

    /** Papel fixo de um agente chamado ("" = o chamador decide; ver AgentRoles). */
    fun callRole(agentId: String): String =
        prefs.getString("$KEY_CALL_ROLE$agentId", null)?.takeIf { AgentRoles.byId(it) != null } ?: ""

    /** Guarda o papel fixo de um agente chamado; id desconhecido volta a "" (automático). */
    fun setCallRole(agentId: String, roleId: String) =
        prefs.edit().putString("$KEY_CALL_ROLE$agentId", if (AgentRoles.byId(roleId) == null) "" else roleId).apply()

    /** Compactação automática de um trabalho ([key] = TerminalService.chatKey): um de AutoCompact.JOB; "global" segue o geral. */
    fun autoCompactOfJob(key: String): String = AutoCompact.normalizeJob(jobPrefs.getString(key, null))

    /** Guarda a compactação de um trabalho; "global" tira a chave (o trabalho volta a seguir o geral). */
    fun setAutoCompactOfJob(key: String, value: String) {
        if (value == AutoCompact.GLOBAL) jobPrefs.edit().remove(key).apply()
        else jobPrefs.edit().putString(key, AutoCompact.normalizeJob(value)).apply()
    }

    /** O valor que vale para o trabalho [key]: o dele, ou o geral (ver AutoCompact.effectiveAutoCompact). */
    fun autoCompactFor(key: String): String =
        AutoCompact.effectiveAutoCompact(autoCompact, jobPrefs.getString(key, null))

    /**
     * Projeto excluído: tira a compactação dos trabalhos da pasta [folder] e, se ela era a última
     * pasta usada no chat, volta à raiz.
     */
    fun forgetFolder(folder: String) {
        val editor = jobPrefs.edit()
        jobPrefs.all.keys.filter { ProjectOps.isKeyOf(it, folder) }.forEach { editor.remove(it) }
        editor.apply()
        val codeEditor = codeModePrefs.edit()
        codeModePrefs.all.keys.filter { ProjectOps.isKeyOf(it, folder) }.forEach { codeEditor.remove(it) }
        codeEditor.apply()
        val concisionEditor = concisionPrefs.edit()
        concisionPrefs.all.keys.filter { ProjectOps.isKeyOf(it, folder) }.forEach { concisionEditor.remove(it) }
        concisionEditor.apply()
        val economyEditor = openCodeEconomyPrefs.edit()
        openCodeEconomyPrefs.all.keys.filter { ProjectOps.isKeyOf(it, folder) }.forEach { economyEditor.remove(it) }
        economyEditor.apply()
        val agyEconomyEditor = agyEconomyPrefs.edit()
        agyEconomyPrefs.all.keys.filter { ProjectOps.isKeyOf(it, folder) }.forEach { agyEconomyEditor.remove(it) }
        agyEconomyEditor.apply()
        val claudeEconomyEditor = claudeEconomyPrefs.edit()
        claudeEconomyPrefs.all.keys.filter { ProjectOps.isKeyOf(it, folder) }.forEach { claudeEconomyEditor.remove(it) }
        claudeEconomyEditor.apply()
        // A pasta não existe mais: a preferência de abrir direto nela também some.
        setDirectFolder(folder, false)
        if (chatFolder == folder) chatFolder = ""
    }

    /** Projeto renomeado: os ajustes dos trabalhos e a última pasta usada passam de [old] para [new]. */
    fun moveFolder(old: String, new: String) {
        val editor = jobPrefs.edit()
        for ((key, value) in jobPrefs.all) {
            val moved = ProjectOps.movedKey(key, old, new) ?: continue
            if (value is String) editor.putString(moved, value)
            editor.remove(key)
        }
        editor.apply()
        val codeEditor = codeModePrefs.edit()
        for ((key, value) in codeModePrefs.all) {
            val moved = ProjectOps.movedKey(key, old, new) ?: continue
            if (value is String) codeEditor.putString(moved, value)
            codeEditor.remove(key)
        }
        codeEditor.apply()
        val concisionEditor = concisionPrefs.edit()
        for ((key, value) in concisionPrefs.all) {
            val moved = ProjectOps.movedKey(key, old, new) ?: continue
            if (value is String) concisionEditor.putString(moved, value)
            concisionEditor.remove(key)
        }
        concisionEditor.apply()
        val economyEditor = openCodeEconomyPrefs.edit()
        for ((key, value) in openCodeEconomyPrefs.all) {
            val moved = ProjectOps.movedKey(key, old, new) ?: continue
            if (value is String) economyEditor.putString(moved, value)
            economyEditor.remove(key)
        }
        economyEditor.apply()
        val agyEconomyEditor = agyEconomyPrefs.edit()
        for ((key, value) in agyEconomyPrefs.all) {
            val moved = ProjectOps.movedKey(key, old, new) ?: continue
            if (value is String) agyEconomyEditor.putString(moved, value)
            agyEconomyEditor.remove(key)
        }
        agyEconomyEditor.apply()
        val claudeEconomyEditor = claudeEconomyPrefs.edit()
        for ((key, value) in claudeEconomyPrefs.all) {
            val moved = ProjectOps.movedKey(key, old, new) ?: continue
            if (value is String) claudeEconomyEditor.putString(moved, value)
            claudeEconomyEditor.remove(key)
        }
        claudeEconomyEditor.apply()
        // A preferência de abrir direto acompanha o novo nome (sem cópia: putStringSet guarda o conjunto).
        val folders = directFolders()
        if (old != new && old in folders) {
            prefs.edit().putStringSet(KEY_DIRECT_FOLDERS, DirectFolders.renamed(folders, old, new)).apply()
        }
        if (chatFolder == old) chatFolder = new
    }

    /**
     * A pasta [folder] foi marcada com "Sempre direto": o chat abre sem perguntar como trabalhar.
     * A cópia isolada continua acessível pelo menu ⋮ do chat.
     */
    fun directFolder(folder: String): Boolean =
        folder.isNotEmpty() && folder in directFolders()

    /** Liga ou desliga o "Sempre direto" da pasta [folder]. */
    fun setDirectFolder(folder: String, on: Boolean) {
        if (folder.isEmpty()) return
        prefs.edit().putStringSet(KEY_DIRECT_FOLDERS, DirectFolders.with(directFolders(), folder, on)).apply()
    }

    /** As pastas com "Sempre direto". Só para leitura: alterar exige o conjunto novo (ver DirectFolders). */
    private fun directFolders(): Set<String> =
        prefs.getStringSet(KEY_DIRECT_FOLDERS, emptySet()) ?: emptySet()

    /** Limpeza automática dos caches (uma vez por dia, ver TerminalService.maybeAutoClean). */
    var autoClean: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CLEAN, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CLEAN, value).apply()

    /** Quando a última limpeza automática começou (millis; 0 = nunca). */
    var lastAutoCleanAt: Long
        get() = prefs.longOf(KEY_LAST_AUTO_CLEAN, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_AUTO_CLEAN, value).apply()

    var attachmentRetentionDays: Int
        get() = retentionDays(KEY_ATTACHMENT_RETENTION_DAYS)
        set(value) = setRetentionDays(KEY_ATTACHMENT_RETENTION_DAYS, value)

    var claudeRetentionDays: Int
        get() = retentionDays(KEY_CLAUDE_RETENTION_DAYS)
        set(value) = setRetentionDays(KEY_CLAUDE_RETENTION_DAYS, value)

    var lastAutoRetentionAt: Long
        get() = prefs.longOf(KEY_LAST_AUTO_RETENTION, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_AUTO_RETENTION, value).apply()

    private fun retentionDays(key: String): Int =
        prefs.getInt(key, 0).takeIf { it in RETENTION_DAYS } ?: 0

    private fun setRetentionDays(key: String, days: Int) {
        require(days in RETENTION_DAYS)
        if (days != retentionDays(key)) {
            prefs.edit().putInt(key, days).remove(KEY_LAST_AUTO_RETENTION).apply()
        }
    }

    /** Tamanho do texto do chat: um de [CHAT_TEXT_SCALES]; outro valor guardado volta a 1f. */
    var chatTextScale: Float
        get() = prefs.floatOf(KEY_CHAT_TEXT_SCALE, 1f).takeIf { it in CHAT_TEXT_SCALES } ?: 1f
        set(value) = prefs.edit().putFloat(KEY_CHAT_TEXT_SCALE, value).apply()

    /**
     * Segundos sem nenhuma mensagem do agente a partir dos quais a faixa do chat avisa possível
     * travamento (ver AgentStatus). O ajuste usa [CHAT_STALL_OPTIONS]; fora de 30 s a 15 min, o valor
     * guardado é limitado a essa faixa.
     */
    var chatStallSeconds: Int
        get() = prefs.getInt(KEY_CHAT_STALL, 120).coerceIn(30, 900)
        set(value) = prefs.edit().putInt(KEY_CHAT_STALL, value).apply()

    /** Criptografa o acesso pela rede local com HTTPS (certificado autoassinado). */
    var lanTls: Boolean
        get() = prefs.getBoolean(KEY_LAN_TLS, false)
        set(value) = prefs.edit().putBoolean(KEY_LAN_TLS, value).apply()

    /** Verifica novas versões do app automaticamente ao abrir a tela inicial. */
    var updateCheckOnOpen: Boolean
        get() = prefs.getBoolean(KEY_UPDATE_CHECK_ON_OPEN, true)
        set(value) = prefs.edit().putBoolean(KEY_UPDATE_CHECK_ON_OPEN, value).apply()

    /** Canal de atualização do app: [UPDATE_CHANNEL_STABLE] (tags v*) ou [UPDATE_CHANNEL_NIGHTLY] (versões de teste e tags v*). */
    var updateChannel: String
        get() = validUpdateChannel(prefs.getString(KEY_UPDATE_CHANNEL, UPDATE_CHANNEL_STABLE) ?: "")
        set(value) = prefs.edit().putString(KEY_UPDATE_CHANNEL, validUpdateChannel(value)).apply()

    /** Baixa o APK automaticamente em segundo plano quando encontra uma versão nova ao abrir o app. */
    var updateAutoDownload: Boolean
        get() = prefs.getBoolean(KEY_UPDATE_AUTO_DOWNLOAD, false)
        set(value) = prefs.edit().putBoolean(KEY_UPDATE_AUTO_DOWNLOAD, value).apply()

    /** Restringe o download automático de atualizações a redes sem medição (Wi-Fi). */
    var updateWifiOnly: Boolean
        get() = prefs.getBoolean(KEY_UPDATE_WIFI_ONLY, true)
        set(value) = prefs.edit().putBoolean(KEY_UPDATE_WIFI_ONLY, value).apply()

    /** Identificador da última atualização efetivamente instalada pelo app (evita repetir nightly já instalada). */
    var lastInstalledUpdateStamp: String
        get() = prefs.getString(KEY_LAST_INSTALLED_UPDATE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_INSTALLED_UPDATE, value).apply()

    /** Stamp da atualização cujo instalador foi aberto e aguarda confirmação de instalação efetiva. */
    var pendingUpdateStamp: String
        get() = prefs.getString(KEY_PENDING_UPDATE_STAMP, "") ?: ""
        set(value) = prefs.edit().putString(KEY_PENDING_UPDATE_STAMP, value).apply()

    /** `lastUpdateTime` do pacote no momento em que o instalador foi aberto para [pendingUpdateStamp]. */
    var pendingUpdateBaseTimeMs: Long
        get() = prefs.longOf(KEY_PENDING_UPDATE_BASE_TIME_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_PENDING_UPDATE_BASE_TIME_MS, value).apply()

    /** ETag HTTP em cache para o canal de atualização [channel] (usado em `If-None-Match`). */
    fun updateCheckEtag(channel: String): String =
        prefs.getString("$KEY_UPDATE_ETAG${validUpdateChannel(channel)}", "") ?: ""

    /** JSON da última resposta de release em cache para o canal [channel] (reutilizado em `304`). */
    fun updateCachedJson(channel: String): String =
        prefs.getString("$KEY_UPDATE_JSON${validUpdateChannel(channel)}", "") ?: ""

    /** Salva ETag e JSON de release em cache para o canal [channel]. */
    fun setUpdateHttpCache(channel: String, etag: String, json: String) {
        val valid = validUpdateChannel(channel)
        prefs.edit()
            .putString("$KEY_UPDATE_ETAG$valid", etag)
            .putString("$KEY_UPDATE_JSON$valid", json)
            .apply()
    }

    private fun validUpdateChannel(channel: String): String =
        if (channel == UPDATE_CHANNEL_NIGHTLY) UPDATE_CHANNEL_NIGHTLY else UPDATE_CHANNEL_STABLE

    companion object {
        private val FILES = listOf("settings", "auto_compact", "code_mode", "conciseness", "open_code_economy", "agy_economy")

        /** Volta tudo ao padrão, sem ler nada antes: serve para quando um valor guardado derruba o app. */
        fun reset(context: Context) {
            for (name in FILES) context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }

        /** Níveis de esforço do Claude, no app e no painel do computador ("" = padrão). */
        val CHAT_EFFORTS = listOf("", "low", "medium", "high", "xhigh", "max")
        /** Escolhas do tamanho do texto do chat (multiplicam o tamanho padrão). */
        val CHAT_TEXT_SCALES = listOf(0.85f, 1f, 1.15f, 1.3f, 1.5f)
        /** Escolhas de [chatStallSeconds], em segundos (1, 2, 5 e 10 minutos). */
        val CHAT_STALL_OPTIONS = listOf(60, 120, 300, 600)
        /** Prazos de validade em dias (0 = desligada). */
        internal val RETENTION_DAYS = listOf(0, 7, 14, 30, 90, 180)
        /** Escolhas de [sleepAfterMinutes] (0 = nunca). */
        val SLEEP_AFTER_MINUTES = listOf(0, 15, 30, 60, 120)
        const val THEME_SYSTEM = "system"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"
        const val VIEW_DETAILED = "detailed"
        const val VIEW_NORMAL = "normal"
        const val VIEW_SUMMARY = "summary"
        const val UPDATE_CHANNEL_STABLE = "stable"
        const val UPDATE_CHANNEL_NIGHTLY = "nightly"
        private const val KEY_CHAT_VIEW = "chat_view"
        private const val KEY_CHAT_FOLDER = "chat_folder"
        private const val KEY_APP_THEME = "app_theme"
        private const val KEY_TERMINAL_THEME = "terminal_theme"
        private const val KEY_CPU_AWAKE = "keep_cpu_awake"
        private const val KEY_SCREEN_ON = "keep_screen_on"
        private const val KEY_EXTRA_KEYS = "show_extra_keys"
        private const val KEY_CHAT_EFFORT = "chat_effort"
        private const val KEY_CHAT_MODEL = "chat_model"
        private const val KEY_ACP_DEFAULT = "acp_default|"
        private const val KEY_REMEMBER_APPROVE_ALL = "remember_approve_all"
        private const val KEY_APPROVE_ALL_AGENTS = "approve_all_agents"
        private const val KEY_CLAUDE_MODE = "claude_mode"
        private const val KEY_CLAUDE_WINDOW = "claude_window|"
        private const val KEY_MODE = "mode"
        private const val MODE_SIMPLE = "simple"
        private const val MODE_PRO = "pro"
        private const val KEY_ENTER_SENDS = "enter_sends"
        private const val KEY_ASK_PERMISSIONS = "ask_permissions"
        private const val KEY_WELCOME_DISMISSED = "welcome_dismissed"
        private const val KEY_GUIDE_AGENT = "guide_agent"
        private const val KEY_FONT_SIZE = "font_size_px"
        private const val KEY_COMPOSE_VISIBLE = "compose_visible"
        private const val KEY_HAPTIC_FINISH = "haptic_on_finish"
        private const val KEY_CHAT_TEXT_SCALE = "chat_text_scale"
        const val KEY_CHAT_STALL = "chat_stall_seconds"
        private const val KEY_AGENT_MEMORY_TIPS = "agent_memory_tips"
        private const val KEY_MAX_AGENTS = "max_agents"
        private const val KEY_SLEEP_AFTER = "sleep_after_minutes"
        private const val KEY_AUTO_COMPACT = "auto_compact"
        private const val KEY_CODE_MODE = "code_mode"
        private const val KEY_SAVE_POINTS = "save_points"
        private const val KEY_SCHEDULED_TASKS = "scheduled_tasks"
        private const val KEY_MCP_SERVERS = "mcp_servers"
        private const val KEY_CONCISENESS = "conciseness"
        private const val KEY_OPEN_CODE_ECONOMY = "open_code_economy"
        private const val KEY_AGY_ECONOMY = "agy_economy"
        private const val KEY_CLAUDE_ECONOMY = "claude_economy"
        private const val KEY_AGENT_CALLS = "agent_calls"
        private const val KEY_CALL_ROLE = "call_role|"
        private const val KEY_AUTO_CLEAN = "auto_clean"
        private const val KEY_LAST_AUTO_CLEAN = "last_auto_clean_at"
        private const val KEY_ATTACHMENT_RETENTION_DAYS = "attachment_retention_days"
        private const val KEY_CLAUDE_RETENTION_DAYS = "claude_retention_days"
        private const val KEY_LAST_AUTO_RETENTION = "last_auto_retention_at"
        /** Pastas marcadas com "Sempre direto" no painel do novo trabalho (ver directFolder). */
        private const val KEY_DIRECT_FOLDERS = "direct_folders"
        private const val KEY_APP_LANGUAGE = "app_language"
        private const val KEY_LAN_TLS = "lan_tls"
        private const val KEY_UPDATE_CHECK_ON_OPEN = "update_check_on_open"
        private const val KEY_UPDATE_CHANNEL = "update_channel"
        private const val KEY_UPDATE_AUTO_DOWNLOAD = "update_auto_download"
        private const val KEY_UPDATE_WIFI_ONLY = "update_wifi_only"
        private const val KEY_LAST_INSTALLED_UPDATE = "last_installed_update"
        private const val KEY_PENDING_UPDATE_STAMP = "pending_update_stamp"
        private const val KEY_PENDING_UPDATE_BASE_TIME_MS = "pending_update_base_time_ms"
        private const val KEY_UPDATE_ETAG = "update_etag|"
        private const val KEY_UPDATE_JSON = "update_json|"
    }
}

/**
 * Como getLong e getFloat, mas aceita o número guardado com outro tipo. Restaurar um backup na 1.54.0 ou antes
 * guardava 1.0 e 200000L como Int, e a leitura do Android lança ClassCastException.
 */
private fun SharedPreferences.longOf(key: String, default: Long): Long =
    try {
        getLong(key, default)
    } catch (_: ClassCastException) {
        (all[key] as? Number)?.toLong() ?: default
    }

private fun SharedPreferences.floatOf(key: String, default: Float): Float =
    try {
        getFloat(key, default)
    } catch (_: ClassCastException) {
        (all[key] as? Number)?.toFloat() ?: default
    }

/**
 * Regras puras das pastas com "Sempre direto" (ver AppSettings.directFolder). Nunca alteram o conjunto
 * recebido, que o SharedPreferences não permite mudar: quando mudam algo, devolvem uma cópia.
 */
internal object DirectFolders {

    /** O conjunto com [folder] ligada ([on] true) ou desligada. Pasta vazia não entra. */
    fun with(folders: Set<String>, folder: String, on: Boolean): Set<String> {
        if (folder.isEmpty()) return folders
        val out = folders.toMutableSet()
        if (on) out += folder else out -= folder
        return out
    }

    /** O conjunto com [old] trocada por [new]: o nome novo herda a preferência do antigo. */
    fun renamed(folders: Set<String>, old: String, new: String): Set<String> {
        if (old == new || old !in folders || new.isEmpty()) return folders
        val out = folders.toMutableSet()
        out -= old
        out += new
        return out
    }
}
