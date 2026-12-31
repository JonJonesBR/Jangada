package io.github.jonjonesbr.jangada.service

import android.content.Context
import android.os.Handler
import android.util.Log
import io.github.jonjonesbr.jangada.AgentPrefs
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.CallServerLifecycle
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.chat.AcpChat
import io.github.jonjonesbr.jangada.chat.AgentChat
import io.github.jonjonesbr.jangada.chat.AgentEcosystem
import io.github.jonjonesbr.jangada.chat.AgentRoles
import io.github.jonjonesbr.jangada.chat.AgyEconomy
import io.github.jonjonesbr.jangada.chat.CallCooldownTracker
import io.github.jonjonesbr.jangada.chat.CallStatsStore
import io.github.jonjonesbr.jangada.chat.ChatItem
import io.github.jonjonesbr.jangada.chat.CommandCodeEconomy
import io.github.jonjonesbr.jangada.chat.OpenCodeEconomy
import io.github.jonjonesbr.jangada.chat.PlanLimitsStore
import io.github.jonjonesbr.jangada.linux.CallServer
import io.github.jonjonesbr.jangada.linux.CallTexts
import io.github.jonjonesbr.jangada.linux.HeadlessAgent
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.linux.of
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import io.github.jonjonesbr.jangada.AppExecutors
import kotlin.concurrent.thread

/**
 * Gerencia o servidor local de chamadas entre agentes (`jangada-call`), seu ciclo de vida
 * durante reinícios do Linux e o despacho/roteamento por cota de cada chamada.
 */
internal class AgentCallHost(
    private val context: Context,
    main: Handler,
    private val chatsProvider: () -> Map<String, TerminalService.ChatSlot>,
    private val env: Env = defaultEnv(context, main),
) {
    /** Dependências externas isoladas para permitir testes unitários sem emulador. */
    internal class RunRequest(
        val agentId: String,
        val role: AgentRoles.Role,
        val cwd: String,
        val prompt: String,
        val onStart: (Process) -> Unit,
        val agyEconomy: Boolean,
        val openCodeModel: String?,
        val commandCodeModel: String?,
        val modelOverride: String?,
    )

    internal class Env(
        val texts: CallTexts,
        val postMain: (Runnable) -> Unit,
        val linuxReady: () -> Boolean,
        val linuxRootfs: () -> File,
        val installedCommands: () -> Set<String>?,
        val agentCommands: () -> Map<String, String>,
        val clock: () -> Long,
        val runHeadless: (RunRequest) -> HeadlessAgent.Result,
    )

    @Volatile
    private var callServer: CallServer? = null
    private val lifecycle = CallServerLifecycle()
    private val texts: CallTexts = env.texts
    private val cooldowns = CallCooldownTracker()
    private val cancelRequested = AtomicBoolean(false)

    val hasActiveCall: Boolean get() = callServer?.hasActiveCall == true

    /** Cancela a chamada entre agentes em andamento, se houver. */
    fun cancelActiveCall(): Boolean {
        val server = callServer ?: return false
        cancelRequested.set(true)
        val active = server.cancelActiveCall()
        if (!active) cancelRequested.set(false)
        return active
    }

    /**
     * Dispara uma revisão independente (`revisor`, com `--agent auto` preferindo outro agente)
     * em segundo plano para a conversa [chatKey]. Devolve false se já houver chamada ativa ou
     * se as chamadas entre agentes estiverem desligadas.
     */
    fun runReviewCall(chatKey: String, folder: String, callToken: String, prompt: String): Boolean {
        val settings = AppSettings(context)
        if (!settings.agentCalls || hasActiveCall) return false
        thread(name = "jangada-review-call", isDaemon = true) {
            ensureStarted()
            val server = callServer
            if (server == null) {
                env.postMain {
                    chatsProvider()[chatKey]?.chat?.addInfo(
                        ChatItem.Info(texts.of(R.string.call_error_linux), isError = true),
                    )
                }
                return@thread
            }
            val reply = server.executeLocal(
                agent = AgentEcosystem.AUTO_AGENT,
                role = AgentRoles.REVISOR,
                cwd = Workspace.path(folder),
                chat = callToken,
                prompt = prompt,
            )
            // Erros antes de rodar o agente (ex.: sem candidato disponível) ainda não postaram cartão no chat.
            if (reply.code != 200 && reply.code != 500 && reply.text != texts.of(R.string.call_error_cancelled)) {
                env.postMain {
                    chatsProvider()[chatKey]?.chat?.addInfo(ChatItem.Info(reply.text, isError = true))
                }
            }
        }
        return true
    }

    /** Sobe a ponte do `jangada-call` se o Debian está pronto e ela ainda não está no ar. */
    fun ensureStarted() {
        if (callServer?.isRunning == true) return
        val token = lifecycle.begin() ?: return
        var server: CallServer? = null
        var published = false
        try {
            // Another starter may have published after the optimistic check above and before begin().
            if (callServer?.isRunning == true) return
            if (!env.linuxReady()) return
            server = CallServer(
                texts = texts,
                statusProvider = { handleStatus() },
                queueWaitMs = QUEUE_WAIT_MS,
            ) { call -> handleAgentCall(call) }
            if (!server.start(env.linuxRootfs().toPath()) { lifecycle.isCurrent(token) }) {
                Log.w(TAG, "ponte de chamadas não subiu")
            } else {
                published = lifecycle.publish(token) { callServer = server }
            }
        } finally {
            try {
                if (!published) {
                    server?.let {
                        runCatching { it.stop(stopAllAgents = false) }
                        runCatching { it.awaitStopped(5_000) }
                    }
                }
            } finally {
                lifecycle.finishStart()
            }
        }
    }

    /** Invalida startups pendentes antes de retirar a ponte publicada. */
    fun detach(permanent: Boolean = false): CallServer? {
        lifecycle.invalidate(permanent)
        return callServer.also { callServer = null }
    }

    /** Invalida para reset do Linux e devolve o par (resetToken, servidor ativo). */
    fun invalidateForReset(): Pair<Long, CallServer?> {
        val resetToken = lifecycle.invalidate()
        val active = callServer.also { callServer = null }
        return resetToken to active
    }

    fun awaitStart() {
        lifecycle.awaitStart()
    }

    /** Chamado pelo fluxo de restauração depois que a extração do Linux terminou. */
    fun resumeAfterReset(resetToken: Long) {
        if (lifecycle.resume(resetToken)) {
            AppExecutors.io.execute { ensureStarted() }
        }
    }

    /** Resposta de `GET /status` (`jangada-call --status`): visão compacta dos agentes e cotas. */
    internal fun handleStatus(): CallServer.Reply {
        val settings = AppSettings(context)
        if (!settings.agentCalls) return CallServer.Reply(403, texts.of(R.string.call_error_off))
        val nowMs = env.clock()
        val candidates = buildCandidates(settings, callerKey = null, nowMs = nowMs)
        val rolePrefs = AgentRoles.IDS.associateWith { settings.callRoleAgent(it) }
        return CallServer.Reply(200, AgentEcosystem.formatStatus(settings.callProfile, candidates, rolePrefs, nowMs))
    }

    /** Monta a lista de candidatos para o roteador automático e para o `/status`. */
    private fun buildCandidates(settings: AppSettings, callerKey: String?, nowMs: Long): List<AgentEcosystem.Candidate> {
        val installedCommands = env.installedCommands()
        val commandsById = env.agentCommands()
        val limitsStore = PlanLimitsStore(context)
        val stats = CallStatsStore(context).snapshot()
        val openCodeMode = if (callerKey == null) settings.openCodeEconomy else settings.openCodeEconomyModeFor(callerKey)
        val commandCodeMode = if (callerKey == null) settings.commandCodeEconomy else settings.commandCodeEconomyModeFor(callerKey)
        return HeadlessAgent.AGENTS.map { id ->
            val command = commandsById[id]
            val installed = installedCommands == null || (command != null && command in installedCommands)
            val freeAllowed = when (id) {
                AcpChat.OPENCODE_ID -> openCodeMode == OpenCodeEconomy.FREE
                AcpChat.COMMAND_CODE_ID -> commandCodeMode == CommandCodeEconomy.FREE
                else -> false
            }
            AgentEcosystem.Candidate(
                agentId = id,
                installed = installed,
                enabled = settings.callAgentEnabled(id),
                quotaCap = settings.callQuotaCap(id),
                limits = limitsStore.load(id),
                cooldownUntilMs = cooldowns.untilMs(id, nowMs),
                freeFallbackAllowed = freeAllowed,
                recentCalls = stats.byAgent[id] ?: 0,
                lastCalledAtMs = stats.lastAtMs[id] ?: 0L,
                fixedRole = settings.callRole(id),
            )
        }
    }

    /**
     * Atende um `jangada-call`: valida agente (ou escolhe via `--agent auto`), papel, pasta e
     * permissão de escrita, roda o agente num turno só e devolve o texto. Papel que escreve
     * depende do Aprovar tudo do chat chamador.
     */
    internal fun handleAgentCall(call: CallServer.Call): CallServer.Reply {
        cancelRequested.set(false)
        val settings = AppSettings(context)
        if (!settings.agentCalls) return CallServer.Reply(403, texts.of(R.string.call_error_off))
        val isAuto = call.agent == AgentEcosystem.AUTO_AGENT
        if (!isAuto && call.agent !in HeadlessAgent.AGENTS) {
            return CallServer.Reply(400, texts.of(R.string.call_error_agent, call.agent))
        }
        if (!isAuto && !settings.callAgentEnabled(call.agent)) {
            return CallServer.Reply(403, texts.of(R.string.call_error_agent_disabled, call.agent))
        }
        val role = if (isAuto) {
            AgentRoles.byId(call.role) ?: return CallServer.Reply(
                400,
                if (call.role.isEmpty()) texts.of(R.string.call_error_no_role) else texts.of(R.string.call_error_role, call.role),
            )
        } else {
            // O papel fixo dos Ajustes vence o que o chamador pediu; sem ele, vale o pedido.
            AgentRoles.resolve(settings.callRole(call.agent), call.role) ?: return CallServer.Reply(
                400,
                if (call.role.isEmpty()) texts.of(R.string.call_error_no_role) else texts.of(R.string.call_error_role, call.role),
            )
        }
        if (!env.linuxReady()) return CallServer.Reply(503, texts.of(R.string.call_error_linux))
        val rootfs = env.linuxRootfs()
        val cwd = call.cwd.ifBlank { Workspace.ROOT }
        val inside = cwd == Workspace.ROOT || cwd.startsWith(Workspace.ROOT + "/")
        // Por componente e sem link em nenhum trecho: um link no meio escaparia de ~/projetos.
        if (!inside || !Workspace.hostDirNoLinks(rootfs, cwd)) {
            return CallServer.Reply(400, texts.of(R.string.call_error_folder, cwd))
        }
        // A lista de chats é da thread principal: identifica o chamador pelo token aleatório da sessão.
        var foundKey: String? = null
        var foundSlot: TerminalService.ChatSlot? = null
        val ready = CountDownLatch(1)
        env.postMain {
            if (call.chat.isNotEmpty()) {
                val match = chatsProvider().entries.firstOrNull {
                    MessageDigest.isEqual(
                        it.value.callToken.toByteArray(Charsets.UTF_8),
                        call.chat.toByteArray(Charsets.UTF_8),
                    )
                }
                foundKey = match?.key
                foundSlot = match?.value
            }
            ready.countDown()
        }
        ready.await(5, TimeUnit.SECONDS)
        val callerKey = foundKey
        val callerSlot = foundSlot
        val caller = callerSlot?.chat
        val callerAgentId = callerKey?.substringBefore('|')?.takeIf { it.isNotEmpty() }
        if (role.scope == AgentRoles.Scope.WRITE) {
            if (callerSlot == null || caller?.autoApprove != true) {
                return CallServer.Reply(403, texts.of(R.string.call_error_write))
            }
            if (!Workspace.isInsideFolder(callerSlot.folder, cwd)) {
                return CallServer.Reply(403, texts.of(R.string.call_error_outside, cwd))
            }
        }

        val excluded = LinkedHashSet<String>()
        var attempts = 0
        while (attempts < MAX_AUTO_ATTEMPTS) {
            attempts++
            val nowMs = env.clock()
            val decision: AgentEcosystem.Decision?
            val targetAgent: String
            if (isAuto) {
                val candidates = buildCandidates(settings, callerKey, nowMs)
                val routed = AgentEcosystem.CallRouter.pick(
                    role = role,
                    callerAgentId = callerAgentId,
                    candidates = candidates,
                    profile = settings.callProfile,
                    preferredAgentId = settings.callRoleAgent(role.id),
                    nowMs = nowMs,
                    excludeAgents = excluded,
                )
                decision = routed.decision
                if (decision == null) {
                    val reasonText = routeFailureText(routed.failure)
                    return CallServer.Reply(503, reasonText)
                }
                targetAgent = decision.agentId
            } else {
                decision = null
                targetAgent = call.agent
            }

            val modelOverride = settings.callModel(targetAgent, role.tier.id).takeIf { it.isNotEmpty() }
            val agyEconomy = if (callerKey == null) settings.agyEconomy != AgyEconomy.OFF
            else settings.agyEconomyFor(callerKey)
            val openCodeModel = if (targetAgent == AcpChat.OPENCODE_ID && modelOverride == null) {
                val limits = PlanLimitsStore(context).load(AcpChat.OPENCODE_ID)
                val savedModel = settings.acpDefault(AcpChat.OPENCODE_ID, "model")?.first
                val openCodeMode = when {
                    decision?.useFreeFallback == true -> OpenCodeEconomy.FREE
                    callerKey == null -> settings.openCodeEconomy
                    else -> settings.openCodeEconomyModeFor(callerKey)
                }
                val goAvailable = OpenCodeEconomy.isGoAvailable(settings.openCodeGoConnected, limits, savedModel)
                OpenCodeEconomy.callModel(
                    goExhausted = OpenCodeEconomy.isGoExhausted(limits),
                    savedModel = savedModel,
                    goAvailable = goAvailable,
                    mode = openCodeMode,
                    roleId = role.id,
                    availableFreeModels = settings.openCodeFreeModels,
                )
            } else {
                null
            }
            val commandCodeModel = if (targetAgent == AcpChat.COMMAND_CODE_ID && modelOverride == null) {
                val limits = PlanLimitsStore(context).load(AcpChat.COMMAND_CODE_ID)
                val commandCodeMode = when {
                    decision?.useFreeFallback == true -> CommandCodeEconomy.FREE
                    callerKey == null -> settings.commandCodeEconomy
                    else -> settings.commandCodeEconomyModeFor(callerKey)
                }
                CommandCodeEconomy.callModel(
                    mode = commandCodeMode,
                    roleId = role.id,
                    creditsExhausted = CommandCodeEconomy.isCreditsExhausted(limits),
                    availableFreeModels = settings.commandCodeFreeModels,
                )
            } else {
                null
            }

            val effectiveModel = HeadlessAgent.resolveModel(
                agentId = targetAgent,
                role = role,
                openCodeModel = openCodeModel,
                commandCodeModel = commandCodeModel,
                modelOverride = modelOverride,
            )
            val who = formatWho(targetAgent, role.id, effectiveModel, decision)
            val startCard = ChatItem.Info(
                text = texts.of(R.string.call_started, who),
                isError = false,
                cancelCall = true,
            )
            postToCaller(callerKey, caller) { it.addInfo(startCard) }

            val result = env.runHeadless(
                RunRequest(
                    agentId = targetAgent,
                    role = role,
                    cwd = cwd,
                    prompt = call.prompt,
                    onStart = { call.registerProcess(it) },
                    agyEconomy = agyEconomy,
                    openCodeModel = openCodeModel,
                    commandCodeModel = commandCodeModel,
                    modelOverride = modelOverride,
                ),
            )

            if (cancelRequested.getAndSet(false)) {
                postToCaller(callerKey, caller) {
                    startCard.cancelCall = false
                    it.addInfo(ChatItem.Info(texts.of(R.string.call_cancelled, who), isError = false))
                }
                return CallServer.Reply(503, texts.of(R.string.call_error_cancelled))
            }

            if (result.ok) {
                CallStatsStore(context).record(targetAgent)
                val truncated = result.text.length > CARD_TEXT_LIMIT
                val summary = if (truncated) result.text.take(CARD_TEXT_LIMIT) + "…" else result.text
                postToCaller(callerKey, caller) {
                    startCard.cancelCall = false
                    it.addInfo(
                        ChatItem.Info(
                            text = texts.of(R.string.call_done, who, summary),
                            isError = false,
                            details = result.text.takeIf { truncated },
                        ),
                    )
                }
                return CallServer.Reply(200, result.text)
            }

            // Examina só o final da saída: evita falso positivo quando o texto parcial apenas cita "429" ou "rate limit".
            val rateLimited = AgentEcosystem.isRateLimitFailure(result.text.takeLast(RATE_LIMIT_TAIL_CHARS))
            if (rateLimited) cooldowns.markLimited(targetAgent, env.clock())

            // Papel de escrita pode já ter tocado arquivos: marca cooldown mas não repete automaticamente em outro agente.
            val shouldRetry = isAuto && rateLimited && role.scope == AgentRoles.Scope.READ && attempts < MAX_AUTO_ATTEMPTS
            if (shouldRetry) {
                excluded.add(targetAgent)
                postToCaller(callerKey, caller) {
                    startCard.cancelCall = false
                    it.addInfo(ChatItem.Info(texts.of(R.string.call_retrying, targetAgent), isError = false))
                }
                continue
            }

            val truncated = result.text.length > CARD_TEXT_LIMIT
            val summary = if (truncated) result.text.take(CARD_TEXT_LIMIT) + "…" else result.text
            postToCaller(callerKey, caller) {
                startCard.cancelCall = false
                it.addInfo(
                    ChatItem.Info(
                        text = texts.of(R.string.call_failed, who, summary),
                        isError = true,
                        details = result.text.takeIf { truncated },
                    ),
                )
            }
            return CallServer.Reply(500, result.text)
        }
        return CallServer.Reply(503, texts.of(R.string.call_error_no_candidate_cooldown))
    }

    private fun postToCaller(callerKey: String?, caller: AgentChat?, action: (AgentChat) -> Unit) {
        if (caller == null || callerKey == null) return
        env.postMain {
            val current: AgentChat? = chatsProvider()[callerKey]?.chat
            if (current === caller) action(caller)
        }
    }

    private fun formatWho(
        agentId: String,
        roleId: String,
        model: String?,
        decision: AgentEcosystem.Decision?,
    ): String {
        val parts = ArrayList<String>(3)
        parts.add(roleId)
        if (!model.isNullOrBlank()) parts.add(model)
        if (decision != null) {
            val reasonLabel = when (decision.reason) {
                AgentEcosystem.Reason.FREE_FALLBACK -> texts.of(R.string.call_reason_free)
                AgentEcosystem.Reason.CROSS_REVIEW -> texts.of(R.string.call_reason_cross)
                AgentEcosystem.Reason.PREFERRED_ROLE -> texts.of(R.string.call_reason_preferred)
                AgentEcosystem.Reason.QUOTA_BALANCE -> decision.freeQuotaPercent?.let {
                    texts.of(R.string.call_reason_quota, it)
                }
            }
            if (!reasonLabel.isNullOrBlank()) parts.add(reasonLabel)
        }
        return "$agentId (${parts.joinToString(" · ")})"
    }

    private fun routeFailureText(failure: AgentEcosystem.Failure?): String = when (failure) {
        AgentEcosystem.Failure.ALL_DISABLED -> texts.of(R.string.call_error_no_candidate_disabled)
        AgentEcosystem.Failure.ALL_COOLING_DOWN -> texts.of(R.string.call_error_no_candidate_cooldown)
        AgentEcosystem.Failure.ALL_OVER_CAP -> texts.of(R.string.call_error_no_candidate_quota)
        else -> texts.of(R.string.call_error_no_candidate_installed)
    }

    companion object {
        private const val TAG = "Jangada"
        /** Quanto da resposta de um agente chamado cabe no aviso do chat (o texto completo vai ao chamador). */
        private const val CARD_TEXT_LIMIT = 600
        /** Espera curta na fila quando outra chamada está terminando (evita 429 em rajada curta). */
        private const val QUEUE_WAIT_MS = 15_000L
        /** Tentativas em `--agent auto` quando o primeiro escolhido devolve erro de limite/cota. */
        private const val MAX_AUTO_ATTEMPTS = 2
        /** Trecho final da saída de erro inspecionado para detectar limite/cota. */
        private const val RATE_LIMIT_TAIL_CHARS = 1_500

        private fun defaultEnv(context: Context, main: Handler): Env {
            val texts = CallTexts { id, args -> context.getString(id, *args) }
            return Env(
                texts = texts,
                postMain = { main.post(it) },
                linuxReady = { LinuxEnv(context).isReady },
                linuxRootfs = { LinuxEnv(context).rootfs },
                installedCommands = { AgentPrefs.installedCommands(context) },
                agentCommands = { AgentCatalog.load(context).associate { it.id to it.command } },
                clock = { System.currentTimeMillis() },
                runHeadless = { req ->
                    HeadlessAgent.run(
                        linux = LinuxEnv(context),
                        agentId = req.agentId,
                        role = req.role,
                        cwd = req.cwd,
                        prompt = req.prompt,
                        onStart = req.onStart,
                        agyEconomy = req.agyEconomy,
                        openCodeModel = req.openCodeModel,
                        commandCodeModel = req.commandCodeModel,
                        modelOverride = req.modelOverride,
                        texts = texts,
                    )
                },
            )
        }
    }
}
