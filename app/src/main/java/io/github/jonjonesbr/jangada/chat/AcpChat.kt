package io.github.jonjonesbr.jangada.chat

import android.os.SystemClock
import android.util.Log
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.OpenCodePreset
import org.json.JSONArray
import org.json.JSONObject
import java.util.EnumMap
import java.util.IdentityHashMap
import kotlin.concurrent.thread

/**
 * Adaptador Android/[ProcessChat] para agentes que falam o Agent Client Protocol (ACP):
 * OpenCode, Codex (via codex-acp), Antigravity (agy), Command Code...
 *
 * Toda a máquina de estados e protocolo JSON-RPC ficam em [AcpStateMachine] e [AcpCatchUpState]
 * (camada JVM pura); esta classe executa os efeitos na thread principal, gerencia o processo
 * Linux, os temporizadores via `Handler`, as preferências e a leitura dos limites do plano.
 */
class AcpChat(
    linux: LinuxEnv,
    /** Comando que inicia o agente em modo ACP (ex.: "opencode acp"). */
    private val command: String,
    private val appVersion: String,
    /**
     * Comando base para o login no terminal. Pelo protocolo ACP, é o próprio [command]
     * (ex.: `agy acp` + `["--login"]` → `agy acp --login`); só muda quando o agente anuncia
     * argumentos relativos a outro comando (ver `AcpSpec.loginCommand`, como no Command Code).
     */
    private val loginCommand: String = command,
    /** Pasta de trabalho (caminho dentro do Debian). */
    override val cwd: String,
    /** Id do agente na receita (ex.: "codex"); só alguns mostram limites do plano. */
    private val agentId: String = "",
    /** Compactação automática deste trabalho (ver AutoCompact), lida a cada fim de turno. */
    private val autoCompact: () -> String = { AutoCompact.DEFAULT },
    /** Instrução de concisão a prefixar na primeira mensagem de uma conversa nova (ver Conciseness). */
    private val concisionPrefix: () -> String = { "" },
    /** Preset de economia deste trabalho, lido na subida do agente (ver OpenCodeEconomy/OpenCodePreset). */
    private val openCodeEconomyMode: () -> String = { OpenCodeEconomy.OFF },
    /** Preset de economia do agy deste trabalho, lido na subida do agente (ver AgyEconomy). */
    private val agyEconomy: () -> Boolean = { false },
    /** Conversa nova do agy começa no modelo leve? (ver AgyEconomy.LIGHT) */
    private val agyLightModel: () -> Boolean = { false },
    /** Preset de economia do Codex deste trabalho, lido na subida do agente (ver CodexEconomy). */
    private val codexEconomy: () -> Boolean = { false },
    /** Conversa nova do Codex começa no modelo leve? (ver CodexEconomy.LIGHT) */
    private val codexLightModel: () -> Boolean = { false },
    /** Economia do Command Code deste trabalho (ver CommandCodeEconomy). */
    private val commandCodeEconomyMode: () -> String = { CommandCodeEconomy.OFF },
    /** Trabalho deste chat (ver TerminalService.chatKey): vai no ambiente para o `jangada-call`. */
    private val callerKey: String = "",
    /** Servidores MCP do app no formato do ACP; recebe se o agente aceita os remotos (HTTP e SSE). */
    private val mcpServers: (http: Boolean, sse: Boolean) -> JSONArray = { _, _ -> JSONArray() },
) : ProcessChat(linux, TAG) {

    private val limitsStore by lazy { PlanLimitsStore(context) }
    private val appSettings by lazy { AppSettings(context) }
    private val timerCallbacks = EnumMap<AcpTimerKind, Runnable>(AcpTimerKind::class.java)

    private val strings = object : AcpStrings {
        override val initTimeout get() = context.getString(R.string.chat_acp_init_timeout)
        override val chatTrimmed get() = context.getString(R.string.chat_trimmed)
        override fun initFailed(message: String) = context.getString(R.string.chat_acp_no_init, message)
        override val loginTimeout get() = context.getString(R.string.chat_login_timeout)
        override val sessionTimeout get() = context.getString(R.string.chat_acp_session_timeout)
        override fun reopenFailed(message: String) = context.getString(R.string.chat_acp_reopen_failed, message)
        override val newContext get() = context.getString(R.string.chat_acp_new_context)
        override val forkedConversation get() = context.getString(R.string.chat_forked)
        override val interrupted get() = context.getString(R.string.chat_interrupted)
        override val refused get() = context.getString(R.string.chat_acp_refused)
        override val danglingRetry get() = context.getString(R.string.chat_dangling_retry)
        override fun autoCompacting(usedPercent: Int) = context.getString(R.string.chat_auto_compacting, usedPercent)
        override val permissionAgentStopped get() = context.getString(R.string.chat_permission_agent_stopped)
        override fun optionFailed(optionName: String, message: String) =
            context.getString(R.string.chat_acp_option_failed, optionName, message)
        override fun modelFailed(message: String) = context.getString(R.string.chat_acp_model_failed, message)
        override val agentStopped get() = context.getString(R.string.chat_acp_agent_stopped)
        override fun stuckAuto(what: String) = context.getString(R.string.chat_stuck_auto, what)
        override fun stuckWaiting(what: String) = context.getString(R.string.chat_stuck_waiting, what)
        override val continuePrompt get() = context.getString(R.string.chat_continue_prompt)
        override val defaultActionTitle get() = context.getString(R.string.chat_action)
        override fun autoApproved(title: String) = context.getString(R.string.chat_auto_approved, title)
        override fun contextHighTokens(usedK: Int) = context.getString(R.string.chat_context_high_tokens, usedK)
        override fun effortLowered(from: String, to: String) = context.getString(R.string.chat_effort_lowered, from, to)
        override fun effortExtremeWarning(current: String) = context.getString(R.string.chat_effort_extreme_warning, current)
        override val circuitBreaker get() = context.getString(R.string.chat_circuit_breaker)
        override fun usageLimitText(limit: AcpParse.UsageLimit) = context.getString(
            when (limit) {
                AcpParse.UsageLimit.GO -> R.string.chat_acp_go_limit
                AcpParse.UsageLimit.QUOTA -> R.string.chat_acp_quota_limit
                else -> R.string.chat_acp_free_limit
            },
        )
        override val goLinkLabel get() = context.getString(R.string.chat_acp_go_link)
        override val loginHint get() = context.getString(R.string.chat_acp_login_hint)
        override val genericErrorWithHint get() = context.getString(R.string.chat_acp_error) + "\n" + context.getString(R.string.chat_error_hint)
        override val genericError get() = context.getString(R.string.chat_acp_error)
        override val settingModel get() = context.getString(R.string.chat_setting_model)
        override val settingMode get() = context.getString(R.string.chat_setting_mode)
        override fun exitMidTurn(canResume: Boolean) = midTurnMessage()
        override fun exitCode(code: Int, canResume: Boolean) = exitMessage(code)
    }

    private val stateMachine = AcpStateMachine(
        cwd = cwd,
        appVersion = appVersion,
        agentId = agentId,
        items = items,
        queue = queue,
        strings = strings,
        sessionTimeoutMs = { SESSION_TIMEOUT_MS },
        autoCompactSetting = autoCompact,
        concisionPrefix = concisionPrefix,
        openCodeEconomyMode = { runCatching { openCodeEconomyMode() }.getOrDefault(OpenCodeEconomy.OFF) },
        agyEconomy = { runCatching { agyEconomy() }.getOrDefault(false) },
        agyLightModel = { runCatching { agyLightModel() }.getOrDefault(false) },
        codexEconomy = { runCatching { codexEconomy() }.getOrDefault(false) },
        codexLightModel = { runCatching { codexLightModel() }.getOrDefault(false) },
        commandCodeEconomyMode = { runCatching { commandCodeEconomyMode() }.getOrDefault(CommandCodeEconomy.OFF) },
        autoApprove = { autoApprove },
        savedOptionDefault = { id, category -> appSettings.acpDefault(id, category)?.first },
        // Erros e avisos do ACP passam pela máquina de estados (não por [ProcessChat.add]).
        onItemAdded = { item -> if (item is ChatItem.Info && item.isError) onNotice?.invoke(item) },
        deferDraftFlush = true,
        mcpServers = { http, sse -> runCatching { mcpServers(http, sse) }.getOrDefault(JSONArray()) },
    )

    override fun flushPendingText() {
        stateMachine.flushPendingText()
    }

    override val sessionId: String? get() = stateMachine.sessionId
    /** Só retoma se o agente sabe recarregar a sessão (loadSession); senão, a mensagem abre outra conversa. */
    override val canResume: Boolean get() = stateMachine.canResume
    /** Nome do modelo atual (quando o agente informa); senão, o nome do agente. */
    override val model: String?
        get() = configOptions.firstOrNull { it.category == "model" }?.currentName ?: stateMachine.agentTitle
    override val supportsHistory: Boolean get() = stateMachine.canList
    override val supportsFork: Boolean get() = stateMachine.canFork
    internal val forking: Boolean get() = stateMachine.forking
    internal val restoringConfig: Boolean get() = stateMachine.restoring > 0
    internal val sessionReady: Boolean get() = stateMachine.ready

    /**
     * Ajuste da conversa que o agente oferece (modelo, nível de raciocínio,
     * modo...). Vem do "configOptions" do ACP ou, em agentes mais antigos,
     * de "models" e "modes".
     */
    class ConfigOption(
        val id: String,
        val name: String,
        val category: String,
        var current: String,
        val choices: List<Pair<String, String>>,
        val source: Source,
    ) {
        enum class Source { CONFIG, MODEL, MODE }
        val currentName get() = choices.firstOrNull { it.first == current }?.second ?: current
    }

    @Volatile var configOptions: List<ConfigOption> = emptyList()
        private set

    private val modeOption: ConfigOption?
        get() = configOptions.firstOrNull { it.source == ConfigOption.Source.MODE || it.category == "mode" }
    override val modeChoices: List<Pair<String, String>> get() = modeOption?.choices.orEmpty()
    override val currentMode: String? get() = modeOption?.current
    override fun setMode(id: String) {
        val option = modeOption ?: return
        if (option.choices.any { it.first == id }) setOption(option, id)
    }

    internal val localHistoryDeletion: LocalAcpHistory?
        get() = when {
            stateMachine.canDelete -> null
            agentId == "antigravity" -> LocalAcpHistory.ANTIGRAVITY
            agentId == "command-code" -> LocalAcpHistory.COMMAND_CODE
            else -> null
        }

    internal fun canDeleteSession(id: String): Boolean =
        stateMachine.canDelete || localHistoryDeletion?.canDelete(id) == true
    internal val canLoadHistory: Boolean get() = stateMachine.canLoad

    /** Comandos "/" que o agente anunciou (podem mudar durante a conversa). */
    override val commands: List<SlashCommand> get() = stateMachine.commands

    override val reloading: Boolean get() = stateMachine.loadingHistory
    override val watching: Boolean get() = stateMachine.watching

    /** Subagentes da conversa (cartões próprios), na faixa de status e no estado do chat. */
    override val childAgents: ChildSummary?
        get() = ChildAgents.summary(items.toList().filterIsInstance<ChatItem.Child>())

    /**
     * Inicia o agente; com [resume], recarrega essa conversa (se o agente suportar). [previous] é o
     * chat anterior do mesmo par: se era a mesma conversa, os itens dele voltam para a tela na hora.
     */
    fun start(resume: String? = null, previous: AgentChat? = null) {
        if (running) return
        val previousItems = if (resume != null && items.isEmpty() && previous != null && previous.sessionId == resume) {
            previous.items.toList()
        } else {
            emptyList()
        }
        applyEffects(stateMachine.prepareStart(resume, previousItems))
        launchAgent(refreshIntegration = true)
        applyEffects(stateMachine.sendInitialize(resume))
    }

    /** Abre só a conexão ACP, sem registrar um trabalho nem pedir session/new. */
    internal fun startHistory(initialized: (Boolean) -> Unit) {
        applyEffects(stateMachine.prepareStart())
        launchAgent(refreshIntegration = false)
        applyEffects(stateMachine.sendInitialize(historyOnly = initialized))
    }

    internal fun readHistory(id: String, callback: (List<ChatItem>?) -> Unit) {
        applyEffects(stateMachine.readSession(id, callback))
    }

    private fun launchAgent(refreshIntegration: Boolean) {
        launch(agentId, interactive = true) {
            if (refreshIntegration) {
                runCatching { linux.refreshIntegration(trustFolder = cwd) }.onFailure { Log.w(TAG, "integração", it) }
            }
            val env = buildLaunchEnv()
            val caller = if (callerKey.isNotEmpty()) "export JANGADA_CHAT=${AgentRecipe.q(callerKey)}; " else ""
            "$caller$env${AgentRecipe.enterDir(cwd)} && exec ${AgentRecipe.wrap(launchCommand(command, agentId, autoApprove), jobId)}"
        }
    }

    private fun buildLaunchEnv(): String = when (agentId) {
        OPENCODE_ID -> {
            val mode = runCatching { openCodeEconomyMode() }.getOrDefault(OpenCodeEconomy.OFF)
            if (mode != OpenCodeEconomy.OFF) {
                val limits = limitsStore.load(OPENCODE_ID)
                val exhausted = OpenCodeEconomy.isGoExhausted(limits)
                val saved = appSettings.acpDefault(OPENCODE_ID, "model")?.first
                val goAvailable = OpenCodeEconomy.isGoAvailable(appSettings.openCodeGoConnected, limits, saved)
                val availableFree = appSettings.openCodeFreeModels
                val autoCompactSetting = runCatching { autoCompact() }.getOrDefault(AutoCompact.DEFAULT)
                val presetModel = OpenCodeEconomy.modelFor(exhausted, saved, goAvailable, mode, availableFree)
                val chatModel = OpenCodeEconomy.chatModel(exhausted, saved, goAvailable, mode, availableFree)
                val helperModel = OpenCodeEconomy.helperModelFor(exhausted, saved, goAvailable, mode, availableFree)
                val planModel = OpenCodeEconomy.planModelFor(mode, availableFree)
                val buildModel = OpenCodeEconomy.buildModelFor(mode, availableFree)
                runCatching {
                    OpenCodePreset.ensure(
                        linux = linux,
                        model = presetModel,
                        chatModel = chatModel,
                        autoCompactSetting = autoCompactSetting,
                        helperModel = helperModel,
                        planModel = planModel,
                        buildModel = buildModel,
                    )
                }
                    .onFailure { Log.w(TAG, "preset de economia", it) }
                    .getOrNull()
                    ?.let { "export OPENCODE_CONFIG=${AgentRecipe.q(it)}; " }
                    .orEmpty()
            } else {
                ""
            }
        }
        AGY_ID -> AgyEconomy.sessionEnv(
            economyOn = runCatching { agyEconomy() }.getOrDefault(false),
            autoCompactSetting = runCatching { autoCompact() }.getOrDefault(AutoCompact.DEFAULT),
        )
        CODEX_ID -> "for _c in \"\$(command -v codex 2>/dev/null)\" \"\$HOME/.local/bin/codex\"; do " +
            "if [ -n \"\$_c\" ] && [ -x \"\$_c\" ]; then export CODEX_PATH=\"\$_c\"; break; fi; done; " +
            CodexEconomy.sessionEnv(
                economyOn = runCatching { codexEconomy() }.getOrDefault(false),
                autoCompactSetting = runCatching { autoCompact() }.getOrDefault(AutoCompact.DEFAULT),
            )
        else -> ""
    }

    /** Login pedido pelo app ao agente (ele abre o navegador; o app abre o link). */
    fun login(card: ChatItem.Login, option: AuthOption) = applyEffects(stateMachine.login(card, option))

    /** Cancela o login em andamento (botão Cancelar): o cartão volta a esperar. */
    fun cancelLogin(card: ChatItem.Login) = applyEffects(stateMachine.cancelLogin(card))

    /** Comando para entrar pela tela de terminal (método "terminal" do agente). */
    fun terminalLoginScript(option: AuthOption): String =
        terminalLoginScript(cwd, loginCommand, option)

    // ---- Limites do plano (I/O fora da thread principal) ----

    private var limitsReading = false
    private var limitsAgain = false
    private var limitsAgainForce = false
    private var scriptLimitsAt = 0L
    private var scriptLimitsNoLogin = false
    private var openCodeUsageAt = 0L

    /** Codex, OpenCode, agy e Command Code sabem reler os limites sem esperar uma mensagem. */
    override val canRefreshLimits: Boolean
        get() = agentId == CODEX_ID || agentId == OPENCODE_ID || agentId == AGY_ID || agentId == COMMAND_CODE_ID

    /** Pedido explícito no painel dos limites: lê de novo agora, sem esperar o intervalo normal. */
    override fun refreshLimitsNow(): Boolean {
        if (!canRefreshLimits) return false
        refreshLimits(force = true)
        return true
    }

    private fun refreshLimits(delayMs: Long = 0L, force: Boolean = false) {
        if (agentId == OPENCODE_ID) return refreshOpenCodeLimits(delayMs, force)
        if (agentId == AGY_ID) return refreshScriptLimits(AGY_LIMITS_SCRIPT, PlanLimitsParser::fromAgyUsage, force)
        if (agentId == COMMAND_CODE_ID) {
            return refreshScriptLimits(COMMAND_CODE_LIMITS_SCRIPT, PlanLimitsParser::fromCommandCodeCredits, force)
        }
        if (agentId != CODEX_ID) return
        if (limitsReading) {
            limitsAgain = true
            return
        }
        limitsReading = true
        val started = runCatching {
            thread(name = "jangada-limites") {
                var limits: PlanLimits? = null
                try {
                    if (delayMs > 0) Thread.sleep(delayMs)
                    limits = CheapLimits.codex(linux)
                } catch (e: Exception) {
                    Log.w(TAG, "limites do Codex", e)
                } finally {
                    val found = limits
                    main.post {
                        limitsReading = false
                        if (found != null) {
                            val now = System.currentTimeMillis()
                            val old = limitsStore.load(agentId)
                            limitsStore.save(agentId, found)
                            if (running) {
                                warnLimits(crossedWindows(old, found).filter { it.resetsAtMs == null || it.resetsAtMs > now })
                                changed()
                            }
                        }
                        if (limitsAgain) {
                            val retryForce = limitsAgainForce
                            limitsAgain = false
                            limitsAgainForce = false
                            if (running) refreshLimits(force = retryForce)
                        }
                    }
                }
            }
        }
        if (started.isFailure) limitsReading = false
    }

    private fun refreshScriptLimits(script: String, parse: (String, Long) -> PlanLimits?, force: Boolean = false) {
        val now = System.currentTimeMillis()
        val first = scriptLimitsAt == 0L
        if (limitsReading || (!force && !first && (scriptLimitsNoLogin || now - scriptLimitsAt < LIMITS_EVERY_MS))) return
        limitsReading = true
        scriptLimitsAt = now
        val started = runCatching {
            thread(name = "jangada-limites-$agentId") {
                var limits: PlanLimits? = null
                var answered = false
                try {
                    val out = StringBuilder()
                    val code = linux.runBash(script) { out.append(it).append('\n') }
                    answered = code == 0
                    if (answered) limits = parse(out.toString(), System.currentTimeMillis())
                } catch (e: Exception) {
                    Log.w(TAG, "limites de $agentId", e)
                } finally {
                    val found = limits
                    val noLogin = answered && found == null
                    main.post {
                        limitsReading = false
                        scriptLimitsNoLogin = noLogin
                        if (found != null) {
                            val old = limitsStore.load(agentId)
                            limitsStore.save(agentId, found)
                            if (running) {
                                val at = System.currentTimeMillis()
                                val dropOther = agentId == AGY_ID || (
                                    agentId == COMMAND_CODE_ID &&
                                        CommandCodeEconomy.shouldDropCreditsWarning(
                                            currentModel = configOptions.firstOrNull { it.category == "model" }?.current,
                                            mode = runCatching { commandCodeEconomyMode() }.getOrDefault(CommandCodeEconomy.OFF),
                                        )
                                    )
                                warnLimits(windowsToWarn(old, found, at, dropOther = dropOther))
                                changed()
                            }
                        }
                    }
                }
            }
        }
        if (started.isFailure) limitsReading = false
    }

    private fun refreshOpenCodeLimits(delayMs: Long = 0L, force: Boolean = false) {
        val now = System.currentTimeMillis()
        val first = scriptLimitsAt == 0L
        if (limitsReading) {
            limitsAgain = true
            if (force) limitsAgainForce = true
            return
        }
        if (!force && !first && now - scriptLimitsAt < LIMITS_EVERY_MS) return
        limitsReading = true
        scriptLimitsAt = now
        val skipApi = scriptLimitsNoLogin && !force
        val usageDue = force || openCodeUsageAt == 0L || now - openCodeUsageAt >= OPENCODE_USAGE_EVERY_MS
        val started = runCatching {
            thread(name = "jangada-limites-$agentId") {
                var limits: PlanLimits? = null
                var usageRead = false
                var apiNoLogin = skipApi
                try {
                    if (delayMs > 0) Thread.sleep(delayMs)
                    val api = if (skipApi) {
                        null
                    } else {
                        val apiOut = StringBuilder()
                        val apiOk = linux.runBash(OPENCODE_LIMITS_SCRIPT) { apiOut.append(it).append('\n') } == 0
                        val parsed = if (apiOk) {
                            PlanLimitsParser.fromOpenCodeUsage(apiOut.toString(), System.currentTimeMillis())
                        } else {
                            null
                        }
                        apiNoLogin = apiOk && parsed == null
                        parsed
                    }
                    val go = CheapLimits.openCodeGo(linux)
                    limits = when {
                        api != null && go != null -> PlanLimitsParser.merge(api, go)
                        else -> go ?: api
                    }
                    if (usageDue) {
                        val statsOut = StringBuilder()
                        val statsOk = linux.runBash(OpenCodeStats.SCRIPT) { statsOut.append(it).append('\n') } == 0
                        val usage = if (statsOk) {
                            OpenCodeStats.parse(statsOut.toString())?.let { OpenCodeStats.localUsage(it, System.currentTimeMillis()) }
                        } else {
                            null
                        }
                        usageRead = usage != null
                        if (usage != null) {
                            limits = limits?.copy(usage = usage)
                                ?: if (usage.zenCost > 0 || usage.freeTokens > 0) {
                                    PlanLimits(emptyList(), System.currentTimeMillis(), usage)
                                } else {
                                    null
                                }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "limites de $agentId", e)
                } finally {
                    val found = limits
                    val readUsage = usageRead
                    val noLogin = apiNoLogin
                    main.post {
                        limitsReading = false
                        scriptLimitsNoLogin = noLogin
                        if (readUsage) openCodeUsageAt = System.currentTimeMillis()
                        if (found != null) {
                            val old = limitsStore.load(agentId)
                            val previous = old?.usage
                            val saved = if (found.usage == null && previous != null) found.copy(usage = previous) else found
                            limitsStore.save(agentId, saved)
                            if (running) {
                                val at = System.currentTimeMillis()
                                warnLimits(windowsToWarn(old, saved, at, dropOther = false))
                                changed()
                            }
                        }
                        if (limitsAgain) {
                            val retryForce = limitsAgainForce
                            limitsAgain = false
                            limitsAgainForce = false
                            if (running) refreshLimits(force = retryForce)
                        }
                    }
                }
            }
        }
        if (started.isFailure) limitsReading = false
    }

    // ---- Ações do usuário e protocolo ----

    override fun sendMessage(text: String, attachments: List<Attachment>) {
        if (!running) start(resume = sessionId)
        applyEffects(stateMachine.sendMessage(text, attachments, System.currentTimeMillis()))
    }

    override fun interrupt() {
        if (sessionId != null && stateMachine.ready && forceStopIfStuck()) return
        applyEffects(stateMachine.interrupt(SystemClock.elapsedRealtime()))
    }

    override fun answer(item: ChatItem.Permission, option: PermissionOption) {
        applyEffects(stateMachine.answer(item, option))
    }

    /** Muda um ajuste da conversa (modelo, raciocínio, modo...). [remember]: guarda como padrão do agente. */
    fun setOption(option: ConfigOption, value: String, remember: Boolean = true) {
        val pure = stateMachine.configOptions.firstOrNull {
            it.id == option.id && it.source.name == option.source.name
        } ?: option.toPure()
        applyEffects(stateMachine.setOption(pure, value, remember))
    }

    /** Conversas anteriores na pasta de projetos (se o agente oferecer). */
    fun listSessions(callback: (List<ChatHistory.Conversation>?) -> Unit) {
        applyEffects(stateMachine.listSessions(callback))
    }

    /** Bifurca a conversa atual via `session/fork`; [callback] recebe null no sucesso ou o motivo da falha. */
    fun forkSession(callback: (error: String?) -> Unit) {
        applyEffects(stateMachine.forkSession(callback))
    }

    /** [callback] recebe null se a conversa foi apagada; senão, o motivo da falha. */
    fun deleteSession(id: String, callback: (error: String?) -> Unit) {
        val deletion = localHistoryDeletion
        if (deletion == null) {
            applyEffects(stateMachine.deleteSession(id, callback))
            return
        }
        thread(name = "local-acp-delete-history") {
            val error = if (id in deletion.delete(linux, cwd, listOf(id))) null else strings.genericError
            main.post { callback(error) }
        }
    }

    override fun continueStuck() {
        applyEffects(stateMachine.continueStuck(System.currentTimeMillis()))
    }

    override fun onStopped() {
        applyEffects(stateMachine.onStopped())
    }

    override fun onExited(code: Int, stderr: String, midTurn: Boolean) {
        applyEffects(stateMachine.onExited(code, stderr, midTurn))
    }

    override fun handle(json: JSONObject) {
        applyEffects(stateMachine.handle(json, SystemClock.elapsedRealtime(), System.currentTimeMillis()))
    }

    override fun onHandleFailure(json: JSONObject) {
        applyEffects(stateMachine.onHandleFailure(json))
    }

    // ---- Execução dos efeitos na thread principal ----

    private fun applyEffects(effects: List<AcpEffect>) {
        for (effect in effects) {
            when (effect) {
                is AcpEffect.SendJson -> send(effect.json)
                is AcpEffect.NotifyChanged -> changed(effect.throttle)
                is AcpEffect.Attention -> attention(effect.kind)
                is AcpEffect.ScheduleTimer -> scheduleTimer(effect.token, effect.delayMs)
                is AcpEffect.CancelTimer -> cancelTimer(effect.kind)
                AcpEffect.CancelAllTimers -> cancelAllTimers()
                is AcpEffect.SetBusy -> syncBusy(effect.busy)
                is AcpEffect.SetSilentTurn -> silentTurn = effect.silent
                is AcpEffect.SetCancelling -> cancelling = effect.cancelling
                AcpEffect.RestartTurnClock -> restartTurnClock()
                is AcpEffect.SetInterrupted -> interrupted = effect.interrupted
                is AcpEffect.SetContextUsage -> contextUsage = effect.usage
                is AcpEffect.SetKeepAwakeUntil -> keepAwakeUntilMs = effect.untilMs
                AcpEffect.SyncConfigOptions -> syncConfigOptions()
                AcpEffect.StopAgent -> stop()
                AcpEffect.PutToSleep -> putToSleep()
                is AcpEffect.RefreshLimits -> refreshLimits(effect.delayMs)
                is AcpEffect.SaveOptionDefault ->
                    appSettings.setAcpDefault(effect.agentId, effect.category, effect.value, effect.name)
                is AcpEffect.LogInfo -> Log.i(TAG, effect.message)
                is AcpEffect.LogWarn -> Log.w(TAG, effect.message)
            }
        }
    }

    /** Sincroniza [ProcessChat.busy] explicitamente sem disparar `turnEnded()` duplicado. */
    private fun syncBusy(value: Boolean) {
        if (busy != value) {
            busy = value
        } else if (value) {
            // Mantém a semântica de ProcessChat: iniciar/enfileirar com busy=true limpa silentTurn.
            silentTurn = false
        }
    }

    private fun syncConfigOptions() {
        configOptions = stateMachine.configOptions.map { it.toChatOption() }
        if (agentId == OPENCODE_ID) {
            val choices = configOptions.firstOrNull { it.category == "model" }?.choices
            if (!choices.isNullOrEmpty()) {
                val hasGo = choices.any { OpenCodeEconomy.isGoModel(it.first) }
                if (appSettings.openCodeGoConnected != hasGo) appSettings.openCodeGoConnected = hasGo
                val freeIds = choices.mapNotNullTo(LinkedHashSet()) { it.first.takeIf(OpenCodeEconomy::isFreeModel) }
                if (freeIds.isNotEmpty() && appSettings.openCodeFreeModels != freeIds) {
                    appSettings.openCodeFreeModels = freeIds
                }
            }
        }
        if (agentId == COMMAND_CODE_ID) {
            val choices = configOptions.firstOrNull { it.category == "model" }?.choices
            if (!choices.isNullOrEmpty()) {
                val freeIds = choices.mapNotNullTo(LinkedHashSet()) { it.first.takeIf(CommandCodeEconomy::isFreeModel) }
                if (freeIds.isNotEmpty() && appSettings.commandCodeFreeModels != freeIds) {
                    appSettings.commandCodeFreeModels = freeIds
                }
            }
        }
    }

    private fun scheduleTimer(token: AcpTimerToken, delayMs: Long) {
        timerCallbacks.remove(token.kind)?.let { main.removeCallbacks(it) }
        lateinit var runnable: Runnable
        runnable = Runnable {
            if (timerCallbacks[token.kind] === runnable) timerCallbacks.remove(token.kind)
            applyEffects(stateMachine.onTimer(token, SystemClock.elapsedRealtime(), System.currentTimeMillis()))
        }
        timerCallbacks[token.kind] = runnable
        main.postDelayed(runnable, delayMs)
    }

    private fun cancelTimer(kind: AcpTimerKind) {
        timerCallbacks.remove(kind)?.let { main.removeCallbacks(it) }
    }

    private fun cancelAllTimers() {
        for (runnable in timerCallbacks.values) main.removeCallbacks(runnable)
        timerCallbacks.clear()
    }

    private fun ConfigOption.toPure(): AcpConfigOption = AcpConfigOption(
        id = id,
        name = name,
        category = category,
        current = current,
        choices = choices,
        source = when (source) {
            ConfigOption.Source.CONFIG -> AcpConfigOption.Source.CONFIG
            ConfigOption.Source.MODEL -> AcpConfigOption.Source.MODEL
            ConfigOption.Source.MODE -> AcpConfigOption.Source.MODE
        },
    )

    private fun AcpConfigOption.toChatOption(): ConfigOption = ConfigOption(
        id = id,
        name = name,
        category = category,
        current = current,
        choices = choices,
        source = when (source) {
            AcpConfigOption.Source.CONFIG -> ConfigOption.Source.CONFIG
            AcpConfigOption.Source.MODEL -> ConfigOption.Source.MODEL
            AcpConfigOption.Source.MODE -> ConfigOption.Source.MODE
        },
    )

    internal companion object {
        const val AGY_SKIP_PERMISSIONS = AcpStateMachine.AGY_SKIP_PERMISSIONS

        /** Nome de variável aceito pelo bash; o resto é descartado antes de montar o `export`. */
        fun validEnvName(name: String): Boolean = ENV_NAME.matches(name)

        private val ENV_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")

        fun launchCommand(command: String, agentId: String, autoApprove: Boolean): String =
            AcpStateMachine.launchCommand(command, agentId, autoApprove)

        /**
         * Monta o comando de login no terminal para um método `type: "terminal"`.
         * Se [option.args] já começa repetindo os subcomandos de [loginCommand]
         * (ex.: `loginCommand = "agy acp"` e `args = ["acp", "--login"]`), remove a repetição.
         */
        fun terminalLoginScript(cwd: String, loginCommand: String, option: AuthOption): String {
            // Nome de variável vindo do agente não pode sair da atribuição e virar comando.
            val exports = option.env.entries
                .filter { validEnvName(it.key) }
                .joinToString("") { (k, v) -> "export $k=${AgentRecipe.q(v)}; " }
            val subcommands = loginCommand.trim().split(Regex("\\s+")).drop(1)
            val effectiveArgs = if (
                subcommands.isNotEmpty() &&
                option.args.size >= subcommands.size &&
                option.args.subList(0, subcommands.size) == subcommands
            ) {
                option.args.drop(subcommands.size)
            } else {
                option.args
            }
            val args = effectiveArgs.joinToString(" ") { AgentRecipe.q(it) }
            val cmd = if (args.isEmpty()) loginCommand else "$loginCommand $args"
            return "${AgentRecipe.enterDir(cwd)} && $exports$cmd"
        }

        const val TAG = "JangadaAcp"
        val REMEMBERED = AcpStateMachine.REMEMBERED

        fun nextRestores(
            options: List<ConfigOption>,
            restored: MutableSet<String>,
            agentId: String,
            restoringModel: Boolean,
            savedValue: (category: String) -> String?,
        ): List<Pair<ConfigOption, String>> {
            val byPure = IdentityHashMap<AcpConfigOption, ConfigOption>()
            val pureOptions = options.map { opt ->
                AcpConfigOption(
                    id = opt.id,
                    name = opt.name,
                    category = opt.category,
                    current = opt.current,
                    choices = opt.choices,
                    source = when (opt.source) {
                        ConfigOption.Source.CONFIG -> AcpConfigOption.Source.CONFIG
                        ConfigOption.Source.MODEL -> AcpConfigOption.Source.MODEL
                        ConfigOption.Source.MODE -> AcpConfigOption.Source.MODE
                    },
                ).also { byPure[it] = opt }
            }
            return AcpStateMachine.nextRestores(pureOptions, restored, agentId, restoringModel, savedValue)
                .map { (pure, value) -> byPure.getValue(pure) to value }
        }

        const val OPENCODE_GO_URL = AcpStateMachine.OPENCODE_GO_URL
        val REPLAYED = AcpStateMachine.REPLAYED
        const val CODEX_ID = AcpStateMachine.CODEX_ID
        const val STUCK_ROUNDS = AcpStateMachine.STUCK_ROUNDS
        const val OPENCODE_ID = AcpStateMachine.OPENCODE_ID
        const val AGY_ID = AcpStateMachine.AGY_ID
        const val COMMAND_CODE_ID = AcpStateMachine.COMMAND_CODE_ID
        const val WATCH_WINDOW_MS = AcpStateMachine.WATCH_WINDOW_MS
        const val WEAK_WINDOW_MS = AcpStateMachine.WEAK_WINDOW_MS
        const val WAIT_ASYNC_KEY = AcpStateMachine.WAIT_ASYNC_KEY
        const val WATCH_FAST_MS = AcpStateMachine.WATCH_FAST_MS
        const val WATCH_FAST_INTERVAL_MS = AcpStateMachine.WATCH_FAST_INTERVAL_MS
        const val WATCH_SLOW_INTERVAL_MS = AcpStateMachine.WATCH_SLOW_INTERVAL_MS
        const val CATCH_UP_TIMEOUT_MS = AcpStateMachine.CATCH_UP_TIMEOUT_MS
        const val CATCH_UP_SETTLE_MS = AcpStateMachine.CATCH_UP_SETTLE_MS
        const val CATCH_UP_SETTLE_MAX_MS = AcpStateMachine.CATCH_UP_SETTLE_MAX_MS
        const val RESTORE_TIMEOUT_MS = AcpStateMachine.RESTORE_TIMEOUT_MS
        const val CATCH_UP_LIMIT_MS = AcpStateMachine.CATCH_UP_LIMIT_MS
        const val QUIET_ROUNDS = AcpStateMachine.QUIET_ROUNDS
        val SUBAGENT_TOOLS = AcpStateMachine.SUBAGENT_TOOLS
        const val SCHEDULE_MARGIN_MS = AcpStateMachine.SCHEDULE_MARGIN_MS
        const val LIMITS_EVERY_MS = 10 * 60_000L
        const val OPENCODE_USAGE_EVERY_MS = 30 * 60_000L
        const val OPENCODE_LIMITS_SCRIPT = "timeout 40 opencode api experimental.usage.limits --standalone </dev/null 2>/dev/null"
        const val AGY_LIMITS_SCRIPT = "timeout 40 agy -p /usage --print-timeout 30s </dev/null 2>/dev/null"
        val COMMAND_CODE_LIMITS_SCRIPT = """
            set +x
            AUTH="${'$'}HOME/.commandcode/auth.json"
            [ -f "${'$'}AUTH" ] || exit 1
            KEY=${'$'}(sed -n 's/.*"apiKey"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "${'$'}AUTH" | head -1)
            [ -n "${'$'}KEY" ] || exit 0
            printf 'Authorization: Bearer %s\n' "${'$'}KEY" | curl -s -m 20 -H @- -H 'Accept: application/json' https://api.commandcode.ai/alpha/billing/credits
            unset KEY
        """.trimIndent()
        const val COMPACT_NAME = AcpStateMachine.COMPACT_NAME
        const val COMPACT_TEXT = AcpStateMachine.COMPACT_TEXT
        const val LIMITS_DELAY_MS = AcpStateMachine.LIMITS_DELAY_MS
        const val LOGIN_TIMEOUT_MS = AcpStateMachine.LOGIN_TIMEOUT_MS
        const val INIT_TIMEOUT_MS = AcpStateMachine.INIT_TIMEOUT_MS
        @Volatile internal var SESSION_TIMEOUT_MS = AcpStateMachine.SESSION_TIMEOUT_MS
        const val STOPPED = AcpStateMachine.STOPPED
    }
}
