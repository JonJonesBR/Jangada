package io.github.jonjonesbr.jangada.service

import android.content.Context
import android.os.Handler
import android.util.Log
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.CallServerLifecycle
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.chat.AcpChat
import io.github.jonjonesbr.jangada.chat.AgentChat
import io.github.jonjonesbr.jangada.chat.AgentRoles
import io.github.jonjonesbr.jangada.chat.AgyEconomy
import io.github.jonjonesbr.jangada.chat.CommandCodeEconomy
import io.github.jonjonesbr.jangada.chat.OpenCodeEconomy
import io.github.jonjonesbr.jangada.chat.PlanLimitsStore
import io.github.jonjonesbr.jangada.linux.CallServer
import io.github.jonjonesbr.jangada.linux.CallTexts
import io.github.jonjonesbr.jangada.linux.HeadlessAgent
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.linux.of
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Gerencia o servidor local de chamadas entre agentes (`jangada-call`), seu ciclo de vida
 * durante reinícios do Linux e o despacho/validação de cada chamada.
 */
internal class AgentCallHost(
    private val context: Context,
    private val main: Handler,
    private val chatsProvider: () -> Map<String, TerminalService.ChatSlot>,
) {
    @Volatile
    private var callServer: CallServer? = null
    private val lifecycle = CallServerLifecycle()
    private val texts = CallTexts { id, args -> context.getString(id, *args) }

    val hasActiveCall: Boolean get() = callServer?.hasActiveCall == true

    /** Sobe a ponte do `jangada-call` se o Debian está pronto e ela ainda não está no ar. */
    fun ensureStarted() {
        if (callServer?.isRunning == true) return
        val token = lifecycle.begin() ?: return
        var server: CallServer? = null
        var published = false
        try {
            // Another starter may have published after the optimistic check above and before begin().
            if (callServer?.isRunning == true) return
            val linux = LinuxEnv(context)
            if (!linux.isReady) return
            server = CallServer(texts) { call -> handleAgentCall(call) }
            if (!server.start(linux) { lifecycle.isCurrent(token) }) {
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
            thread(name = "jangada-calls") { ensureStarted() }
        }
    }

    /**
     * Atende um `jangada-call`: valida agente, papel, pasta e permissão de escrita, roda o agente
     * num turno só e devolve o texto. Papel que escreve depende do Aprovar tudo do chat chamador.
     */
    private fun handleAgentCall(call: CallServer.Call): CallServer.Reply {
        val settings = AppSettings(context)
        if (!settings.agentCalls) return CallServer.Reply(403, texts.of(R.string.call_error_off))
        if (call.agent !in HeadlessAgent.AGENTS) return CallServer.Reply(400, texts.of(R.string.call_error_agent, call.agent))
        // O papel fixo dos Ajustes vence o que o chamador pediu; sem ele, vale o pedido.
        val fixed = settings.callRole(call.agent)
        val role = AgentRoles.resolve(fixed, call.role)
            ?: return CallServer.Reply(
                400,
                if (call.role.isEmpty()) texts.of(R.string.call_error_no_role) else texts.of(R.string.call_error_role, call.role),
            )
        val linux = LinuxEnv(context)
        if (!linux.isReady) return CallServer.Reply(503, texts.of(R.string.call_error_linux))
        val cwd = call.cwd.ifBlank { Workspace.ROOT }
        val inside = cwd == Workspace.ROOT || cwd.startsWith(Workspace.ROOT + "/")
        // Por componente e sem link em nenhum trecho: um link no meio escaparia de ~/projetos.
        if (!inside || !Workspace.hostDirNoLinks(linux.rootfs, cwd)) {
            return CallServer.Reply(400, texts.of(R.string.call_error_folder, cwd))
        }
        // A lista de chats é da thread principal: identifica o chamador pelo token aleatório da sessão.
        var foundKey: String? = null
        var foundSlot: TerminalService.ChatSlot? = null
        val ready = CountDownLatch(1)
        main.post {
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
        if (role.scope == AgentRoles.Scope.WRITE) {
            if (callerSlot == null || caller?.autoApprove != true) {
                return CallServer.Reply(403, texts.of(R.string.call_error_write))
            }
            if (!Workspace.isInsideFolder(callerSlot.folder, cwd)) {
                return CallServer.Reply(403, texts.of(R.string.call_error_outside, cwd))
            }
        }
        val who = "${call.agent} (${role.id})"
        fun tell(text: String, isError: Boolean) {
            if (caller == null || callerKey == null) return
            main.post {
                val current: AgentChat? = chatsProvider()[callerKey]?.chat
                if (current === caller) caller.addInfo(text, isError)
            }
        }
        tell(context.getString(R.string.call_started, who), false)
        // Economia do agy no turno chamado: o ajuste do trabalho chamador ou, vindo do terminal, o geral.
        val agyEconomy = if (callerKey == null) settings.agyEconomy != AgyEconomy.OFF
        else settings.agyEconomyFor(callerKey)
        val openCodeModel = if (call.agent == AcpChat.OPENCODE_ID) {
            val limits = PlanLimitsStore(context).load(AcpChat.OPENCODE_ID)
            val savedModel = settings.acpDefault(AcpChat.OPENCODE_ID, "model")?.first
            val openCodeMode = if (callerKey == null) settings.openCodeEconomy
            else settings.openCodeEconomyModeFor(callerKey)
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
        val commandCodeModel = if (call.agent == AcpChat.COMMAND_CODE_ID) {
            val limits = PlanLimitsStore(context).load(AcpChat.COMMAND_CODE_ID)
            val commandCodeMode = if (callerKey == null) settings.commandCodeEconomy
            else settings.commandCodeEconomyModeFor(callerKey)
            CommandCodeEconomy.callModel(
                mode = commandCodeMode,
                roleId = role.id,
                creditsExhausted = CommandCodeEconomy.isCreditsExhausted(limits),
                availableFreeModels = settings.commandCodeFreeModels,
            )
        } else {
            null
        }
        val result = HeadlessAgent.run(
            linux, call.agent, role, cwd, call.prompt,
            onStart = { call.registerProcess(it) },
            agyEconomy = agyEconomy,
            openCodeModel = openCodeModel,
            commandCodeModel = commandCodeModel,
            texts = texts,
        )
        val text = if (result.text.length > CARD_TEXT_LIMIT) result.text.take(CARD_TEXT_LIMIT) + "…" else result.text
        tell(
            if (result.ok) context.getString(R.string.call_done, who, text)
            else context.getString(R.string.call_failed, who, text),
            !result.ok,
        )
        return if (result.ok) CallServer.Reply(200, result.text) else CallServer.Reply(500, result.text)
    }

    companion object {
        private const val TAG = "Jangada"
        /** Quanto da resposta de um agente chamado cabe no aviso do chat (o texto completo vai ao chamador). */
        private const val CARD_TEXT_LIMIT = 600
    }
}
