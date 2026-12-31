package io.github.jonjonesbr.jangada.service

import android.os.Handler
import android.os.Looper
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.FakePrefsContext
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.chat.AgentChat
import io.github.jonjonesbr.jangada.chat.AgentEcosystem
import io.github.jonjonesbr.jangada.chat.AgentRoles
import io.github.jonjonesbr.jangada.chat.Attachment
import io.github.jonjonesbr.jangada.chat.CallStatsStore
import io.github.jonjonesbr.jangada.chat.ChatAttention
import io.github.jonjonesbr.jangada.chat.ChatItem
import io.github.jonjonesbr.jangada.chat.ContextUsage
import io.github.jonjonesbr.jangada.chat.PermissionOption
import io.github.jonjonesbr.jangada.linux.CallServer
import io.github.jonjonesbr.jangada.linux.CallTexts
import io.github.jonjonesbr.jangada.linux.HeadlessAgent
import io.github.jonjonesbr.jangada.linux.Workspace
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class AgentCallHostTest {

    private val context = FakePrefsContext()
    private val settings = AppSettings(context)
    private lateinit var root: Path
    private val chats = LinkedHashMap<String, TerminalService.ChatSlot>()
    private val clockMs = AtomicLong(10_000_000L)
    private var host: AgentCallHost? = null

    private val commandsByAgent = mapOf(
        "claude-code" to "claude",
        "opencode" to "opencode",
        "codex" to "codex",
        "antigravity" to "agy",
        "command-code" to "cmd",
    )

    private val texts = CallTexts { id, args ->
        if (args.isEmpty()) "res:$id" else "res:$id:${args.joinToString("|")}"
    }

    @Before
    fun setUp() {
        root = Files.createTempDirectory("jangada-call-host").resolve("rootfs")
        Files.createDirectories(root.resolve("root/projetos/app"))
        Files.createDirectories(root.resolve("root/projetos/outro"))
        Files.createDirectories(root.resolve("root/.config/jangada"))
        settings.agentCalls = true
    }

    @After
    fun tearDown() {
        host?.detach(permanent = true)?.stop()
        root.parent.toFile().deleteRecursively()
    }

    private fun createHost(
        linuxReady: Boolean = true,
        installedCommands: Set<String>? = commandsByAgent.values.toSet(),
        runHeadless: (AgentCallHost.RunRequest) -> HeadlessAgent.Result = { HeadlessAgent.Result(true, "ok") },
    ): AgentCallHost = AgentCallHost(
        context = context,
        main = Handler(Looper.getMainLooper()),
        chatsProvider = { chats },
        env = AgentCallHost.Env(
            texts = texts,
            postMain = { it.run() },
            linuxReady = { linuxReady },
            linuxRootfs = { root.toFile() },
            installedCommands = { installedCommands },
            agentCommands = { commandsByAgent },
            clock = { clockMs.get() },
            runHeadless = runHeadless,
        ),
    ).also { host = it }

    private fun registerCaller(
        agentId: String = "claude-code",
        folder: String = "app",
        autoApprove: Boolean = false,
        token: String = "tok-$agentId-$folder",
    ): Pair<TerminalService.ChatSlot, FakeChat> {
        val chat = FakeChat(cwd = Workspace.path(folder), autoApprove = autoApprove)
        val slot = TerminalService.ChatSlot(agentId = agentId, folder = folder, chat = chat, callToken = token)
        chats["$agentId|$folder"] = slot
        return slot to chat
    }

    @Test
    fun chamadasDesligadasRecusamStatusExecucaoERevisao() {
        settings.agentCalls = false
        val h = createHost()

        val status = h.handleStatus()
        assertEquals(403, status.code)
        assertEquals("res:${R.string.call_error_off}", status.text)

        val reply = h.handleAgentCall(
            CallServer.Call("codex", AgentRoles.REVISOR, Workspace.path("app"), "", "revise"),
        )
        assertEquals(403, reply.code)
        assertEquals("res:${R.string.call_error_off}", reply.text)
        assertFalse(h.runReviewCall("claude-code|app", "app", "tok", "revise"))
    }

    @Test
    fun validaAgentePapelPastaEAgenteDesabilitado() {
        val h = createHost()
        val unknown = h.handleAgentCall(CallServer.Call("inexistente", AgentRoles.REVISOR, Workspace.path("app"), "", "oi"))
        assertEquals(400, unknown.code)

        settings.setCallAgentEnabled("codex", false)
        val disabled = h.handleAgentCall(CallServer.Call("codex", AgentRoles.REVISOR, Workspace.path("app"), "", "oi"))
        assertEquals(403, disabled.code)
        assertEquals("res:${R.string.call_error_agent_disabled}:codex", disabled.text)

        val noRole = h.handleAgentCall(CallServer.Call("opencode", "", Workspace.path("app"), "", "oi"))
        assertEquals(400, noRole.code)
        assertEquals("res:${R.string.call_error_no_role}", noRole.text)

        val outside = h.handleAgentCall(CallServer.Call("opencode", AgentRoles.REVISOR, "/etc", "", "oi"))
        assertEquals(400, outside.code)
    }

    @Test
    fun papelDeEscritaExigeAprovarTudoEPastaDoChamador() {
        val (slotNoApprove, _) = registerCaller(agentId = "claude-code", folder = "app", autoApprove = false, token = "tok-no")
        val h = createHost()

        val deniedTerminal = h.handleAgentCall(
            CallServer.Call("codex", AgentRoles.IMPLEMENTADOR, Workspace.path("app"), "", "implemente"),
        )
        assertEquals(403, deniedTerminal.code)
        assertEquals("res:${R.string.call_error_write}", deniedTerminal.text)

        val deniedNoApprove = h.handleAgentCall(
            CallServer.Call("codex", AgentRoles.IMPLEMENTADOR, Workspace.path("app"), slotNoApprove.callToken, "implemente"),
        )
        assertEquals(403, deniedNoApprove.code)
        assertEquals("res:${R.string.call_error_write}", deniedNoApprove.text)

        val (slotApprove, chatApprove) = registerCaller(agentId = "claude-code", folder = "app", autoApprove = true, token = "tok-ok")
        val deniedOutside = h.handleAgentCall(
            CallServer.Call("codex", AgentRoles.IMPLEMENTADOR, Workspace.path("outro"), slotApprove.callToken, "implemente"),
        )
        assertEquals(403, deniedOutside.code)
        assertEquals("res:${R.string.call_error_outside}:${Workspace.path("outro")}", deniedOutside.text)

        val allowed = h.handleAgentCall(
            CallServer.Call("codex", AgentRoles.IMPLEMENTADOR, Workspace.path("app"), slotApprove.callToken, "implemente"),
        )
        assertEquals(200, allowed.code)
        assertEquals("ok", allowed.text)
        assertEquals(1, CallStatsStore(context).snapshot().byAgent["codex"])
        val infos = chatApprove.items.filterIsInstance<ChatItem.Info>()
        assertEquals(2, infos.size)
        assertFalse(infos[0].cancelCall)
        assertFalse(infos[1].isError)
    }

    @Test
    fun autoFazFallbackEmErroDeCotaEMarcaCooldown() {
        val (slot, chat) = registerCaller(agentId = "claude-code", folder = "app", token = "tok-caller")
        val tried = CopyOnWriteArrayList<String>()
        val h = createHost(installedCommands = setOf("opencode", "codex")) { req ->
            tried.add(req.agentId)
            if (tried.size == 1) HeadlessAgent.Result(false, "HTTP 429 Too Many Requests")
            else HeadlessAgent.Result(true, "revisao concluida")
        }

        val first = h.handleAgentCall(
            CallServer.Call(AgentEcosystem.AUTO_AGENT, AgentRoles.REVISOR, Workspace.path("app"), slot.callToken, "revise"),
        )
        assertEquals(200, first.code)
        assertEquals("revisao concluida", first.text)
        assertEquals(2, tried.size)
        val limitedAgent = tried[0]
        val fallbackAgent = tried[1]
        assertTrue("segundo agente deve ser diferente", limitedAgent != fallbackAgent)
        assertTrue(chat.items.filterIsInstance<ChatItem.Info>().any { it.text == "res:${R.string.call_retrying}:$limitedAgent" })

        // Próxima chamada dentro da janela de cooldown pula o agente limitado.
        val second = h.handleAgentCall(
            CallServer.Call(AgentEcosystem.AUTO_AGENT, AgentRoles.REVISOR, Workspace.path("app"), slot.callToken, "revise de novo"),
        )
        assertEquals(200, second.code)
        assertEquals(fallbackAgent, tried.last())
    }

    @Test
    fun erroComumNaoDisparaRetryNemCooldown() {
        val tried = CopyOnWriteArrayList<String>()
        val h = createHost(installedCommands = setOf("opencode", "codex")) { req ->
            tried.add(req.agentId)
            HeadlessAgent.Result(false, "Syntax error in prompt")
        }

        val reply = h.handleAgentCall(
            CallServer.Call(AgentEcosystem.AUTO_AGENT, AgentRoles.REVISOR, Workspace.path("app"), "", "revise"),
        )
        assertEquals(500, reply.code)
        assertEquals("Syntax error in prompt", reply.text)
        assertEquals(1, tried.size)

        // Sem cooldown, o mesmo candidato continua elegível.
        val status = h.handleStatus()
        assertEquals(200, status.code)
        assertFalse(status.text.contains("status=cooldown"))
    }

    @Test
    fun erroDeCotaEmEscritaMarcaCooldownMasNaoRepeteEmOutroAgente() {
        val (slot, _) = registerCaller(agentId = "claude-code", folder = "app", autoApprove = true, token = "tok-w")
        val tried = CopyOnWriteArrayList<String>()
        val h = createHost(installedCommands = setOf("opencode", "codex")) { req ->
            tried.add(req.agentId)
            HeadlessAgent.Result(false, "HTTP 429 Too Many Requests")
        }

        val reply = h.handleAgentCall(
            CallServer.Call(AgentEcosystem.AUTO_AGENT, AgentRoles.IMPLEMENTADOR, Workspace.path("app"), slot.callToken, "implemente"),
        )
        assertEquals(500, reply.code)
        assertEquals(1, tried.size)
        assertTrue(h.handleStatus().text.contains("${tried[0]}: status=cooldown"))
    }

    @Test
    fun citacaoAntigaDeRateLimitEmSaidaParcialNaoDisparaCooldown() {
        val tried = CopyOnWriteArrayList<String>()
        val h = createHost(installedCommands = setOf("opencode", "codex")) { req ->
            tried.add(req.agentId)
            HeadlessAgent.Result(false, "Analisei o codigo de HTTP 429 rate limit.\n" + "x".repeat(2_000) + "\nErro de compilacao")
        }

        val reply = h.handleAgentCall(
            CallServer.Call(AgentEcosystem.AUTO_AGENT, AgentRoles.REVISOR, Workspace.path("app"), "", "revise"),
        )
        assertEquals(500, reply.code)
        assertEquals(1, tried.size)
        assertFalse(h.handleStatus().text.contains("status=cooldown"))
    }

    @Test
    fun runReviewCallExecutaComOutroAgenteECancelActiveCallCancela() {
        val (slot, chat) = registerCaller(agentId = "claude-code", folder = "app", token = "tok-rev")
        val entered = CountDownLatch(1)
        val neverReleased = CountDownLatch(1)
        val doneCard = CountDownLatch(1)
        val called = CopyOnWriteArrayList<String>()
        chat.onInfoAdded = { info ->
            if (info.text.startsWith("res:${R.string.call_cancelled}:") || info.text.startsWith("res:${R.string.call_done}:")) {
                doneCard.countDown()
            }
        }
        val h = createHost(installedCommands = setOf("claude", "codex")) { req ->
            called.add(req.agentId)
            entered.countDown()
            runCatching { neverReleased.await(5, TimeUnit.SECONDS) }
            HeadlessAgent.Result(false, "interrompido")
        }

        assertTrue(h.runReviewCall("claude-code|app", "app", slot.callToken, "revise o diff"))
        assertTrue("chamada de revisão não iniciou", entered.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("codex"), called)
        assertTrue(h.hasActiveCall)
        assertFalse("não deve iniciar segunda revisão enquanto há chamada ativa", h.runReviewCall("claude-code|app", "app", slot.callToken, "outra"))
        assertTrue(h.cancelActiveCall())
        assertTrue("aviso de cancelamento não chegou no chat", doneCard.await(5, TimeUnit.SECONDS))
        val infos = chat.items.filterIsInstance<ChatItem.Info>()
        assertTrue(infos.any { it.text.startsWith("res:${R.string.call_cancelled}:") })
        assertFalse(infos.first().cancelCall)
    }

    private class FakeChat(
        override val cwd: String,
        override val autoApprove: Boolean = false,
    ) : AgentChat {
        override val items: MutableList<ChatItem> = CopyOnWriteArrayList()
        override val sessionId: String? = null
        override val model: String? = null
        override val busy: Boolean = false
        override val running: Boolean = false
        override val interrupted: Boolean = false
        override val contextUsage: ContextUsage? = null
        override val supportsHistory: Boolean = false
        override var onChanged: (() -> Unit)? = null
        override var onAttention: ((ChatAttention) -> Unit)? = null
        var onInfoAdded: ((ChatItem.Info) -> Unit)? = null

        override fun addInfo(item: ChatItem.Info) {
            items.add(item)
            onInfoAdded?.invoke(item)
        }

        override fun addInfo(text: String, isError: Boolean) {
            addInfo(ChatItem.Info(text, isError = isError))
        }

        override fun sendMessage(text: String, attachments: List<Attachment>) {}
        override fun interrupt() {}
        override fun answer(item: ChatItem.Permission, option: PermissionOption) {}
        override fun stop(then: (() -> Unit)?) { then?.invoke() }
    }
}
