package io.github.jonjonesbr.jangada.chat

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes unitários JVM puros para [AcpStateMachine] e [AcpCatchUpState] (sem Android SDK/Robolectric).
 */
class AcpStateMachineTest {

    // ---- Helpers de fixture JSON-RPC ----

    private fun sentJsons(effects: List<AcpEffect>): List<JSONObject> =
        effects.filterIsInstance<AcpEffect.SendJson>().map { it.json }

    private fun sentByMethod(effects: List<AcpEffect>, method: String): List<JSONObject> =
        sentJsons(effects).filter { it.optString("method") == method }

    private fun scheduledTimers(effects: List<AcpEffect>): List<AcpEffect.ScheduleTimer> =
        effects.filterIsInstance<AcpEffect.ScheduleTimer>()

    private fun timerToken(effects: List<AcpEffect>, kind: AcpTimerKind): AcpTimerToken =
        scheduledTimers(effects).last { it.token.kind == kind }.token

    private fun rpcResult(id: Int, result: JSONObject = JSONObject()): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)

    private fun rpcError(id: Int, code: Int, message: String, data: JSONObject? = null): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put(
            "error",
            JSONObject().put("code", code).put("message", message).apply {
                if (data != null) put("data", data)
            },
        )

    private fun sessionUpdate(update: JSONObject): JSONObject =
        JSONObject()
            .put("jsonrpc", "2.0")
            .put("method", "session/update")
            .put("params", JSONObject().put("update", update))

    private fun chunk(kind: String, text: String, messageId: String? = null): JSONObject =
        JSONObject()
            .put("sessionUpdate", kind)
            .put("content", JSONObject().put("type", "text").put("text", text))
            .apply { if (messageId != null) put("messageId", messageId) }

    private fun initResult(
        loadSession: Boolean = true,
        list: Boolean = true,
        delete: Boolean = false,
        fork: Boolean = false,
        image: Boolean = false,
        authMethods: JSONArray = JSONArray(),
    ): JSONObject = JSONObject()
        .put(
            "agentCapabilities",
            JSONObject()
                .put("loadSession", loadSession)
                .put("promptCapabilities", JSONObject().put("image", image))
                .put(
                    "sessionCapabilities",
                    JSONObject().apply {
                        if (list) put("list", JSONObject())
                        if (delete) put("delete", JSONObject())
                        if (fork) put("fork", JSONObject())
                    },
                ),
        )
        .put("agentInfo", JSONObject().put("title", "Agente Teste").put("version", "1.0"))
        .put("authMethods", authMethods)

    private fun configOptionJson(
        id: String,
        category: String,
        current: String,
        choices: List<String>,
    ): JSONObject = JSONObject()
        .put("id", id)
        .put("name", category)
        .put("category", category)
        .put("type", "select")
        .put("currentValue", current)
        .put(
            "options",
            JSONArray().apply {
                for (c in choices) put(JSONObject().put("value", c).put("name", c))
            },
        )

    private fun handshakeReady(
        sm: AcpStateMachine,
        resume: String? = null,
        loadSession: Boolean = true,
        fork: Boolean = false,
        sessionResult: JSONObject = JSONObject().put("sessionId", resume ?: "sess-1"),
    ): List<AcpEffect> {
        val startEffects = sm.start(resume = resume)
        val initId = sentByMethod(startEffects, "initialize").single().getInt("id")
        val afterInit = sm.handle(rpcResult(initId, initResult(loadSession = loadSession, fork = fork)))
        val expectedMethod = if (resume != null && loadSession) "session/load" else "session/new"
        val sessionId = sentByMethod(afterInit, expectedMethod).single().getInt("id")
        return sm.handle(rpcResult(sessionId, sessionResult))
    }

    @Test
    fun listaConversasAteUltimaPaginaSemRepetirSessoes() {
        val sm = AcpStateMachine(cwd = "/projeto", appVersion = "1.0")
        handshakeReady(sm)
        var received: List<ChatHistory.Conversation>? = null
        val first = sentByMethod(sm.listSessions { received = it }, "session/list").single()
        val firstPage = JSONObject()
            .put("sessions", JSONArray().put(JSONObject().put("sessionId", "a")))
            .put("nextCursor", "pagina-2")
        val next = sentByMethod(sm.handle(rpcResult(first.getInt("id"), firstPage)), "session/list").single()
        assertNull(received)
        assertEquals("/projeto", next.getJSONObject("params").getString("cwd"))
        assertEquals("pagina-2", next.getJSONObject("params").getString("cursor"))

        val second = JSONObject().put("sessions", JSONArray()
            .put(JSONObject().put("sessionId", "a"))
            .put(JSONObject().put("sessionId", "b")))
        sm.handle(rpcResult(next.getInt("id"), second))
        assertEquals(listOf("a", "b"), received?.map { it.id })
    }

    @Test
    fun sessaoRecebeOsServidoresMcpQueOAgenteAceita() {
        val sm = AcpStateMachine(
            cwd = "/projeto", appVersion = "1.0",
            mcpServers = { http, sse -> JSONArray().put("http=$http").put("sse=$sse") },
        )
        val initId = sentByMethod(sm.start(), "initialize").single().getInt("id")
        val capabilities = JSONObject().put("mcpCapabilities", JSONObject().put("http", true))
        val session = sentByMethod(
            sm.handle(rpcResult(initId, JSONObject().put("agentCapabilities", capabilities))), "session/new",
        ).single()
        assertEquals("""["http=true","sse=false"]""", session.getJSONObject("params").getJSONArray("mcpServers").toString())
    }

    @Test
    fun historicoListaConversasSemCriarSessao() {
        val sm = AcpStateMachine(cwd = "/projeto", appVersion = "1.0")
        sm.prepareStart()
        var listed: List<ChatHistory.Conversation>? = null
        val init = sm.sendInitialize(historyOnly = { ok ->
            assertTrue(ok)
            sm.listSessions { listed = it }
        })
        val initId = sentByMethod(init, "initialize").single().getInt("id")
        val list = sentJsons(sm.handle(rpcResult(initId, initResult()))).single()
        assertEquals("session/list", list.getString("method"))
        assertEquals("/projeto", list.getJSONObject("params").getString("cwd"))
        val sessions = JSONArray()
            .put(JSONObject().put("sessionId", "saved").put("cwd", "/projeto"))
            .put(JSONObject().put("sessionId", "other").put("cwd", "/outro-projeto"))
        sm.handle(rpcResult(list.getInt("id"), JSONObject().put("sessions", sessions)))
        assertEquals(listOf("saved"), listed?.map { it.id })
        assertNull(sm.sessionId)
    }

    @Test
    fun historicoLeConversaExistenteSemCriarOutraSeFalhar() {
        for (success in listOf(true, false)) {
            val sm = AcpStateMachine(cwd = "/projeto", appVersion = "1.0")
            sm.prepareStart()
            val init = sm.sendInitialize(historyOnly = { ok -> assertTrue(ok) })
            val initId = sentByMethod(init, "initialize").single().getInt("id")
            assertTrue(sentJsons(sm.handle(rpcResult(initId, initResult()))).isEmpty())
            var called = false
            var read: List<ChatItem>? = null
            val load = sentByMethod(sm.readSession("saved") {
                called = true
                read = it
            }, "session/load").single()
            val loadId = load.getInt("id")
            assertEquals("saved", load.getJSONObject("params").getString("sessionId"))
            if (success) {
                sm.handle(sessionUpdate(chunk("user_message_chunk", "Mensagem salva")))
                sm.handle(sessionUpdate(chunk("agent_message_chunk", "Resposta salva")))
            }
            val result = if (success) rpcResult(loadId) else rpcError(loadId, -32603, "load failed")
            assertTrue(sentJsons(sm.handle(result)).isEmpty())
            assertTrue(called)
            if (success) {
                assertEquals("Mensagem salva", read?.filterIsInstance<ChatItem.User>()?.single()?.text)
                assertEquals("Resposta salva", read?.filterIsInstance<ChatItem.Assistant>()?.single()?.text)
            } else {
                assertNull(read)
            }
        }
    }

    // ---- Cenário 1: Handshake, timeouts e tokens de timer ----

    @Test
    fun handshakeLoadCalculaInterruptedIgnorandoThinkingEEnfileirados() {
        val sm = AcpStateMachine(cwd = "/projeto", appVersion = "1.0")
        val prevItems = listOf(
            ChatItem.User("oi"),
            ChatItem.Tool("t1", "Bash", "ls"),
            ChatItem.Thinking("pensando..."),
            ChatItem.User("na fila").apply { queued = true },
        )
        val startEffects = sm.start(resume = "s-old", previousSameSessionItems = prevItems)
        val initId = sentByMethod(startEffects, "initialize").single().getInt("id")
        val initDone = sm.handle(rpcResult(initId, initResult(loadSession = true)))
        val loadId = sentByMethod(initDone, "session/load").single().getInt("id")

        val readyEffects = sm.handle(rpcResult(loadId, JSONObject()))
        assertTrue(sm.ready)
        assertTrue(sm.interrupted)
        assertTrue(readyEffects.contains(AcpEffect.SetInterrupted(true)))
        assertTrue(sm.skipReplay)
    }

    @Test
    fun loadErroDeAuthAbreLoginECancelamentoETimeoutFuncionam() {
        val sm = AcpStateMachine(cwd = "/projeto", appVersion = "1.0")
        val authMethods = JSONArray().put(
            JSONObject().put("id", "oauth").put("name", "Navegador").put("type", "agent"),
        )
        val startEffects = sm.start(resume = "s-auth")
        val initId = sentByMethod(startEffects, "initialize").single().getInt("id")
        val initDone = sm.handle(rpcResult(initId, initResult(loadSession = true, authMethods = authMethods)))
        val loadId = sentByMethod(initDone, "session/load").single().getInt("id")

        val authErrEffects = sm.handle(rpcError(loadId, -32000, "Authentication required"))
        assertTrue(authErrEffects.any { it is AcpEffect.CancelTimer && it.kind == AcpTimerKind.SESSION })
        assertTrue(authErrEffects.contains(AcpEffect.Attention(ChatAttention.LOGIN)))
        val card = sm.items.filterIsInstance<ChatItem.Login>().single()
        assertEquals(ChatItem.Login.State.WAITING, card.state)

        // Inicia login e cancela antes do timeout
        val loginEffects = sm.login(card, card.options.single())
        assertEquals(ChatItem.Login.State.WORKING, card.state)
        val loginToken1 = timerToken(loginEffects, AcpTimerKind.LOGIN)
        sm.cancelLogin(card)
        assertEquals(ChatItem.Login.State.WAITING, card.state)
        // Token cancelado não deve afetar o cartão
        assertTrue(sm.onTimer(loginToken1).isEmpty())
        assertEquals(ChatItem.Login.State.WAITING, card.state)

        // Inicia login de novo e deixa expirar
        val loginEffects2 = sm.login(card, card.options.single())
        val loginToken2 = timerToken(loginEffects2, AcpTimerKind.LOGIN)
        sm.onTimer(loginToken2)
        assertEquals(ChatItem.Login.State.FAILED, card.state)
        assertEquals("login_timeout", card.message)
    }

    @Test
    fun loadErroComumFazFallbackParaSessionNewComForgot() {
        val sm = AcpStateMachine(cwd = "/projeto", appVersion = "1.0")
        val startEffects = sm.start(resume = "s-quebrada")
        val initId = sentByMethod(startEffects, "initialize").single().getInt("id")
        val initDone = sm.handle(rpcResult(initId, initResult(loadSession = true)))
        val loadId = sentByMethod(initDone, "session/load").single().getInt("id")

        val loadFailed = sm.handle(rpcError(loadId, -32602, "session not found"))
        val newReq = sentByMethod(loadFailed, "session/new").single()
        val newEffects = sm.handle(rpcResult(newReq.getInt("id"), JSONObject().put("sessionId", "s-nova")))

        assertEquals("s-nova", sm.sessionId)
        assertTrue(sm.ready)
        val infos = sm.items.filterIsInstance<ChatItem.Info>()
        assertTrue(infos.any { it.isError && it.text.contains("session not found") })
        assertTrue(infos.any { !it.isError && it.text == "new_context" })
        assertTrue(newEffects.contains(AcpEffect.RefreshLimits()))
    }

    @Test
    fun initESessionTimeoutsDisparamStopEDescartamTokensObsoletos() {
        val sm = AcpStateMachine(cwd = "/projeto", appVersion = "1.0")
        val start1 = sm.start()
        val initToken1 = timerToken(start1, AcpTimerKind.INIT)

        // Para e reinicia: token antigo precisa ser descartado
        sm.onStopped()
        assertTrue(sm.onTimer(initToken1).isEmpty())

        val start2 = sm.start()
        val initToken2 = timerToken(start2, AcpTimerKind.INIT)
        val timedOutInit = sm.onTimer(initToken2)
        assertTrue(timedOutInit.contains(AcpEffect.StopAgent))
        assertTrue(timedOutInit.contains(AcpEffect.Attention(ChatAttention.FAILED)))
        assertTrue(sm.items.filterIsInstance<ChatItem.Info>().last().text == "init_timeout")

        // Novo ciclo até openSession para testar SESSION timeout
        sm.onStopped()
        val start3 = sm.start()
        val initId = sentByMethod(start3, "initialize").single().getInt("id")
        val afterInit = sm.handle(rpcResult(initId, initResult(loadSession = false)))
        val sessionToken = timerToken(afterInit, AcpTimerKind.SESSION)

        val sessionTimeoutEffects = sm.onTimer(sessionToken)
        assertTrue(sessionTimeoutEffects.contains(AcpEffect.StopAgent))
        assertTrue(sessionTimeoutEffects.contains(AcpEffect.Attention(ChatAttention.FAILED)))
        assertEquals("session_timeout", sm.items.filterIsInstance<ChatItem.Info>().last().text)
    }

    // ---- Cenário 2: Fila, restoring, restoreTimeout e nextRestores ----

    @Test
    fun filaEsperaRestoringDoModeloEDepoisDemaisOpcoes() {
        val saved = mapOf(
            "model" to "neon",
            "thought_level" to "high",
            "mode" to "auto",
        )
        val sm = AcpStateMachine(
            cwd = "/projeto",
            appVersion = "1.0",
            agentId = AcpStateMachine.AGY_ID,
            savedOptionDefault = { _, cat -> saved[cat] },
        )
        val startupConfig = JSONObject()
            .put("sessionId", "s1")
            .put(
                "configOptions",
                JSONArray()
                    .put(configOptionJson("model", "model", "hydrogen", listOf("hydrogen", "neon")))
                    .put(configOptionJson("thought", "thought_level", "low", listOf("low", "high")))
                    .put(configOptionJson("mode", "mode", "default", listOf("default", "auto"))),
            )
        val startEffects = sm.start()
        val initId = sentByMethod(startEffects, "initialize").single().getInt("id")
        val initDone = sm.handle(rpcResult(initId, initResult(loadSession = false)))
        val newId = sentByMethod(initDone, "session/new").single().getInt("id")
        val readyEffects = sm.handle(rpcResult(newId, startupConfig))

        // Só o modelo sai primeiro
        val setModelReqs = sentByMethod(readyEffects, "session/set_config_option")
        assertEquals(1, setModelReqs.size)
        assertEquals("neon", setModelReqs.single().getJSONObject("params").getString("value"))
        assertEquals(1, sm.restoring)
        assertTrue(sm.restoringModel)

        // Mensagem enviada enquanto restaura fica na fila
        val sendEffects = sm.sendMessage("olá", nowEpochMs = 100L)
        assertTrue(sentByMethod(sendEffects, "session/prompt").isEmpty())
        assertEquals(1, sm.queue.size)
        assertTrue(sm.busy)

        // Resposta do modelo dispara thought_level e mode; fila ainda espera
        val afterModelConfig = JSONObject().put(
            "configOptions",
            JSONArray()
                .put(configOptionJson("model", "model", "neon", listOf("hydrogen", "neon")))
                .put(configOptionJson("thought", "thought_level", "low", listOf("low", "high")))
                .put(configOptionJson("mode", "mode", "default", listOf("default", "auto"))),
        )
        val afterModelEffects = sm.handle(rpcResult(setModelReqs.single().getInt("id"), afterModelConfig))
        val otherReqs = sentByMethod(afterModelEffects, "session/set_config_option")
        assertEquals(2, otherReqs.size)
        assertEquals(2, sm.restoring)
        assertFalse(sm.restoringModel)
        assertTrue(sentByMethod(afterModelEffects, "session/prompt").isEmpty())

        // Primeiro ajuste volta (ainda falta 1)
        val firstDone = sm.handle(rpcResult(otherReqs[0].getInt("id"), JSONObject()))
        assertEquals(1, sm.restoring)
        assertTrue(sentByMethod(firstDone, "session/prompt").isEmpty())

        // Último ajuste volta: restoring chega a 0 e libera sendNext()
        val secondDone = sm.handle(rpcResult(otherReqs[1].getInt("id"), JSONObject()))
        assertEquals(0, sm.restoring)
        assertTrue(sm.queue.isEmpty())
        val promptReq = sentByMethod(secondDone, "session/prompt").single()
        assertEquals("olá", promptReq.getJSONObject("params").getJSONArray("prompt").getJSONObject(0).getString("text"))
    }

    @Test
    fun restoreTimeoutLiberaAFilaQuandoAgenteNaoRespondeAoAjuste() {
        val saved = mapOf("model" to "neon")
        val sm = AcpStateMachine(
            cwd = "/projeto",
            appVersion = "1.0",
            agentId = AcpStateMachine.AGY_ID,
            savedOptionDefault = { _, cat -> saved[cat] },
        )
        val startupConfig = JSONObject()
            .put("sessionId", "s1")
            .put("configOptions", JSONArray().put(configOptionJson("model", "model", "hydrogen", listOf("hydrogen", "neon"))))

        val readyEffects = handshakeReady(sm, loadSession = false, sessionResult = startupConfig)
        val restoreToken = timerToken(readyEffects, AcpTimerKind.RESTORE)

        sm.sendMessage("esperando")
        assertEquals(1, sm.queue.size)

        val timeoutEffects = sm.onTimer(restoreToken)
        assertEquals(0, sm.restoring)
        assertFalse(sm.restoringModel)
        assertTrue(sm.queue.isEmpty())
        assertEquals(1, sentByMethod(timeoutEffects, "session/prompt").size)
    }

    // ---- Cenário 3: Fim de turno (session/prompt) ----

    @Test
    fun fimDeTurnoTrataCancelamentoRecusaCotaLimitesEAuth() {
        // 1) Cancelled mantém nova mensagem enfileirada após Parar
        val smCancel = AcpStateMachine(cwd = "/p", appVersion = "1.0")
        handshakeReady(smCancel, loadSession = false)
        val p1Effects = smCancel.sendMessage("lento")
        val p1Id = sentByMethod(p1Effects, "session/prompt").single().getInt("id")
        smCancel.interrupt(nowElapsedMs = 1_000L)
        smCancel.sendMessage("proxima")
        val afterCancel = smCancel.handle(rpcResult(p1Id, JSONObject().put("stopReason", "cancelled")))
        assertTrue(smCancel.items.any { it is ChatItem.Info && it.text == "interrupted" })
        assertEquals(1, sentByMethod(afterCancel, "session/prompt").size)

        // 2) Refusal descarta a fila
        val smRefuse = AcpStateMachine(cwd = "/p", appVersion = "1.0")
        handshakeReady(smRefuse, loadSession = false)
        val r1Id = sentByMethod(smRefuse.sendMessage("oi"), "session/prompt").single().getInt("id")
        smRefuse.sendMessage("na fila")
        val afterRefuse = smRefuse.handle(rpcResult(r1Id, JSONObject().put("stopReason", "refusal")))
        assertTrue(smRefuse.queue.isEmpty())
        assertTrue((smRefuse.items.filterIsInstance<ChatItem.User>().last()).dropped)
        assertTrue(smRefuse.items.any { it is ChatItem.Info && it.isError && it.text == "refused" })
        assertTrue(afterRefuse.contains(AcpEffect.SetBusy(false)))

        // 3) quotaInReply na resposta atual gera cartão de cota
        val smQuota = AcpStateMachine(cwd = "/p", appVersion = "1.0")
        handshakeReady(smQuota, loadSession = false)
        val qId = sentByMethod(smQuota.sendMessage("oi"), "session/prompt").single().getInt("id")
        smQuota.handle(sessionUpdate(chunk("agent_message_chunk", "Error: RESOURCE_EXHAUSTED")))
        smQuota.handle(rpcResult(qId, JSONObject()))
        val quotaInfo = smQuota.items.filterIsInstance<ChatItem.Info>().last()
        assertEquals("usage_limit:QUOTA", quotaInfo.text)
        assertTrue(quotaInfo.changeModel && quotaInfo.handoff)

        // 4) usageLimit FREE vs GO vs QUOTA e authError
        val smLimits = AcpStateMachine(cwd = "/p", appVersion = "1.0")
        handshakeReady(smLimits, loadSession = false)
        val freeId = sentByMethod(smLimits.sendMessage("1"), "session/prompt").single().getInt("id")
        smLimits.handle(rpcError(freeId, -32000, "Free limit", JSONObject().put("errorName", "provider.free-limit")))
        val freeInfo = smLimits.items.filterIsInstance<ChatItem.Info>().last()
        assertEquals("usage_limit:FREE", freeInfo.text)
        assertEquals(AcpStateMachine.OPENCODE_GO_URL, freeInfo.url)

        val goId = sentByMethod(smLimits.sendMessage("2"), "session/prompt").single().getInt("id")
        smLimits.handle(rpcError(goId, -32000, "Go limit", JSONObject().put("errorName", "provider.go-limit")))
        val goInfo = smLimits.items.filterIsInstance<ChatItem.Info>().last()
        assertEquals("usage_limit:GO", goInfo.text)
        assertNull(goInfo.url)

        // 5) cota do Codex (sem errorName): aviso de cota com "Continuar com outro agente", sem contar falha
        val codexId = sentByMethod(smLimits.sendMessage("4"), "session/prompt").single().getInt("id")
        smLimits.handle(rpcError(codexId, -32603, "You've hit your usage limit. Upgrade to Pro or try again in 3 hours."))
        val codexInfo = smLimits.items.filterIsInstance<ChatItem.Info>().last()
        assertEquals("usage_limit:QUOTA", codexInfo.text)
        assertTrue(codexInfo.handoff)

        val authId = sentByMethod(smLimits.sendMessage("3"), "session/prompt").single().getInt("id")
        smLimits.handle(rpcError(authId, -32000, "Login needed"))
        assertTrue(smLimits.items.last() is ChatItem.Login)
    }

    @Test
    fun retryDanglingSoValeParaCommandCodeComFilaVaziaEAteMaxRetries() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.COMMAND_CODE_ID)
        handshakeReady(sm, loadSession = false)

        // Turno 1 promete sem chamar ferramenta -> cutuca #1
        val p1 = sentByMethod(sm.sendMessage("faça"), "session/prompt").single().getInt("id")
        sm.handle(sessionUpdate(chunk("agent_message_chunk", "Vou verificar o arquivo agora.")))
        val after1 = sm.handle(rpcResult(p1, JSONObject()))
        assertEquals(1, sm.danglingRetries)
        val retry1 = sentByMethod(after1, "session/prompt").single().getInt("id")
        assertTrue(sm.items.filterIsInstance<ChatItem.User>().any { it.auto })

        // Turno 2 promete de novo -> cutuca #2 (MAX_RETRIES = 2)
        sm.handle(sessionUpdate(chunk("agent_message_chunk", "Agora vou rodar os testes.")))
        val after2 = sm.handle(rpcResult(retry1, JSONObject()))
        assertEquals(2, sm.danglingRetries)
        val retry2 = sentByMethod(after2, "session/prompt").single().getInt("id")

        // Turno 3 promete mais uma vez -> não cutuca mais
        sm.handle(sessionUpdate(chunk("agent_message_chunk", "Vou conferir novamente.")))
        val after3 = sm.handle(rpcResult(retry2, JSONObject()))
        assertEquals(2, sm.danglingRetries)
        assertTrue(sentByMethod(after3, "session/prompt").isEmpty())
        assertFalse(sm.busy)

        // Outro agente (ex.: opencode) não cutuca
        val other = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.OPENCODE_ID)
        handshakeReady(other, loadSession = false)
        val op1 = sentByMethod(other.sendMessage("faça"), "session/prompt").single().getInt("id")
        other.handle(sessionUpdate(chunk("agent_message_chunk", "Vou verificar agora.")))
        val otherAfter = other.handle(rpcResult(op1, JSONObject()))
        assertTrue(sentByMethod(otherAfter, "session/prompt").isEmpty())
    }

    @Test
    fun autoCompactRespeitaPercentualETeto120KDoAgyEconomyERearma() {
        var setting = "80"
        var economy = true
        val sm = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.AGY_ID,
            autoCompactSetting = { setting },
            agyEconomy = { economy },
        )
        handshakeReady(sm, loadSession = false)
        // Anuncia /compact
        sm.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "available_commands_update")
                    .put("availableCommands", JSONArray().put(JSONObject().put("name", "compact").put("description", "Compactar"))),
            ),
        )

        // Em janela de 1M, 12% = 120K: dispara pelo teto do AgyEconomy mesmo abaixo de 80%
        val p1 = sentByMethod(sm.sendMessage("oi"), "session/prompt").single().getInt("id")
        sm.handle(sessionUpdate(JSONObject().put("sessionUpdate", "usage_update").put("used", 120_000L).put("size", 1_000_000L)))
        val after1 = sm.handle(rpcResult(p1, JSONObject()))
        assertFalse(sm.autoCompactArmed)
        val compactPrompt = sentByMethod(after1, "session/prompt").single()
        assertEquals("/compact", compactPrompt.getJSONObject("params").getJSONArray("prompt").getJSONObject(0).getString("text"))

        // Responde o /compact ainda em 120K: não re-dispara nem rearma
        val afterCompact = sm.handle(rpcResult(compactPrompt.getInt("id"), JSONObject()))
        assertTrue(sentByMethod(afterCompact, "session/prompt").isEmpty())
        assertFalse(sm.autoCompactArmed)

        // Uso cai para 50K (< 120K e < 80%): rearma!
        val p2 = sentByMethod(sm.sendMessage("depois"), "session/prompt").single().getInt("id")
        sm.handle(sessionUpdate(JSONObject().put("sessionUpdate", "usage_update").put("used", 50_000L).put("size", 1_000_000L)))
        sm.handle(rpcResult(p2, JSONObject()))
        assertTrue(sm.autoCompactArmed)

        // Sem economia, 120K (12% < 80%) não dispara
        economy = false
        setting = "80"
        val p3 = sentByMethod(sm.sendMessage("terceira"), "session/prompt").single().getInt("id")
        sm.handle(sessionUpdate(JSONObject().put("sessionUpdate", "usage_update").put("used", 120_000L).put("size", 1_000_000L)))
        val after3 = sm.handle(rpcResult(p3, JSONObject()))
        assertTrue(sentByMethod(after3, "session/prompt").isEmpty())

        // Tamanho escolhido em tokens: dispara ao chegar nele, sem depender do percentual
        setting = "200k"
        val p4 = sentByMethod(sm.sendMessage("quarta"), "session/prompt").single().getInt("id")
        sm.handle(sessionUpdate(JSONObject().put("sessionUpdate", "usage_update").put("used", 199_000L).put("size", 1_000_000L)))
        assertTrue(sentByMethod(sm.handle(rpcResult(p4, JSONObject())), "session/prompt").isEmpty())
        val p5 = sentByMethod(sm.sendMessage("quinta"), "session/prompt").single().getInt("id")
        sm.handle(sessionUpdate(JSONObject().put("sessionUpdate", "usage_update").put("used", 200_000L).put("size", 1_000_000L)))
        val compact = sentByMethod(sm.handle(rpcResult(p5, JSONObject())), "session/prompt").single()
        assertEquals("/compact", compact.getJSONObject("params").getJSONArray("prompt").getJSONObject(0).getString("text"))
    }

    /** A economia ligada de fábrica não troca o modelo nem o esforço que o Google escolheu. */
    @Test
    fun economiaDoAgyNaoTrocaOModeloSozinha() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.AGY_ID, agyEconomy = { true })
        val session = JSONObject().put("sessionId", "sess-1").put(
            "configOptions",
            JSONArray()
                .put(configOptionJson("model", "model", "gemini-4-neon-high", listOf("gemini-4-neon-high", "gemini-4-hydrogen-medium")))
                .put(configOptionJson("effort", "thought_level", "high", listOf("medium", "high"))),
        )
        val effects = handshakeReady(sm, loadSession = false, sessionResult = session)
        assertTrue(sentByMethod(effects, "session/set_config_option").isEmpty())

        // Com o modelo leve escolhido, sim.
        val light = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.AGY_ID,
            agyEconomy = { true },
            agyLightModel = { true },
        )
        val sent = sentByMethod(handshakeReady(light, loadSession = false, sessionResult = session), "session/set_config_option")
        assertEquals("gemini-4-hydrogen-medium", sent.single().getJSONObject("params").getString("value"))
    }

    @Test
    fun economiaDoCodexCompactaEm180kERespeitaModeloLeve() {
        var setting = AutoCompact.DEFAULT
        val sm = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.CODEX_ID,
            autoCompactSetting = { setting },
            codexEconomy = { true },
        )
        val session = JSONObject().put("sessionId", "sess-codex").put(
            "configOptions",
            JSONArray()
                .put(configOptionJson("model", "model", "gpt-6.3-astra", listOf("gpt-6.3-astra", "gpt-6.2-sol")))
                .put(configOptionJson("reasoning_effort", "thought_level", "low", listOf("low", "medium", "high"))),
        )
        // Economia ON não troca o modelo principal do Codex.
        val initEffects = handshakeReady(sm, loadSession = false, sessionResult = session)
        assertTrue(sentByMethod(initEffects, "session/set_config_option").isEmpty())

        // Anuncia /compact e verifica disparo em 180K (mesmo em janela de 272K).
        sm.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "available_commands_update")
                    .put("availableCommands", JSONArray().put(JSONObject().put("name", "compact").put("description", "Compactar"))),
            ),
        )
        val p1 = sentByMethod(sm.sendMessage("oi"), "session/prompt").single().getInt("id")
        sm.handle(sessionUpdate(JSONObject().put("sessionUpdate", "usage_update").put("used", 180_000L).put("size", 272_000L)))
        val compact = sentByMethod(sm.handle(rpcResult(p1, JSONObject())), "session/prompt").single()
        assertEquals("/compact", compact.getJSONObject("params").getJSONArray("prompt").getJSONObject(0).getString("text"))

        // Com AutoCompact em 150k (mais apertado que 180k), respeita 150k; com OFF, não compacta.
        setting = "150k"
        val smTight = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.CODEX_ID,
            autoCompactSetting = { setting },
            codexEconomy = { true },
        )
        handshakeReady(smTight, loadSession = false, sessionResult = session)
        smTight.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "available_commands_update")
                    .put("availableCommands", JSONArray().put(JSONObject().put("name", "compact").put("description", "Compactar"))),
            ),
        )
        val pTight = sentByMethod(smTight.sendMessage("oi"), "session/prompt").single().getInt("id")
        smTight.handle(sessionUpdate(JSONObject().put("sessionUpdate", "usage_update").put("used", 150_000L).put("size", 272_000L)))
        val compactTight = sentByMethod(smTight.handle(rpcResult(pTight, JSONObject())), "session/prompt").single()
        assertEquals("/compact", compactTight.getJSONObject("params").getJSONArray("prompt").getJSONObject(0).getString("text"))

        // Com modelo leve escolhido, inicia no gpt-6.2-sol.
        val light = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.CODEX_ID,
            codexEconomy = { true },
            codexLightModel = { true },
        )
        val sent = sentByMethod(handshakeReady(light, loadSession = false, sessionResult = session), "session/set_config_option")
        assertEquals("gpt-6.2-sol", sent.single().getJSONObject("params").getString("value"))
    }

    @Test
    fun economiaDoOpenCodeEscolheModeloGratisEContornaRotacao() {
        val onlyFree = JSONObject().put("sessionId", "sess-oc-free").put(
            "configOptions",
            JSONArray().put(
                configOptionJson(
                    "model",
                    "model",
                    "opencode/mimo-v2.6-flash-free",
                    listOf(
                        "opencode/mimo-v2.6-flash-free",
                        "opencode/deepseek-v4.1-flash-free",
                        "opencode/flint-v1.1-free",
                        "opencode/hy4-flash-free",
                    ),
                ),
            ),
        )
        val withGo = JSONObject().put("sessionId", "sess-oc-go").put(
            "configOptions",
            JSONArray().put(
                configOptionJson(
                    "model",
                    "model",
                    "opencode-go/deepseek-v4-pro",
                    listOf(
                        "opencode-go/deepseek-v4-pro",
                        "opencode/deepseek-v4.1-flash-free",
                        "opencode/flint-v1.1-free",
                        "opencode/hy4-flash-free",
                    ),
                ),
            ),
        )

        // ON sem Go cai no grátis seguro (deepseek-v4.1-flash-free).
        val onWithoutGo = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.OPENCODE_ID,
            openCodeEconomyMode = { OpenCodeEconomy.ON },
        )
        val onFreeSent = sentByMethod(
            handshakeReady(onWithoutGo, loadSession = false, sessionResult = onlyFree),
            "session/set_config_option",
        )
        assertEquals("opencode/deepseek-v4.1-flash-free", onFreeSent.single().getJSONObject("params").getString("value"))

        // ON com Go presente não força modelo grátis.
        val onWithGo = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.OPENCODE_ID,
            openCodeEconomyMode = { OpenCodeEconomy.ON },
        )
        assertTrue(
            sentByMethod(
                handshakeReady(onWithGo, loadSession = false, sessionResult = withGo),
                "session/set_config_option",
            ).isEmpty(),
        )

        // FREE ignora modelo Go salvo e sobe no principal do catálogo grátis completo (flint-v1.1-free).
        val freeIgnoringGo = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.OPENCODE_ID,
            savedOptionDefault = { _, cat -> if (cat == "model") "opencode-go/deepseek-v4-pro" else null },
            openCodeEconomyMode = { OpenCodeEconomy.FREE },
        )
        val freeSent = sentByMethod(
            handshakeReady(freeIgnoringGo, loadSession = false, sessionResult = withGo),
            "session/set_config_option",
        )
        assertEquals("opencode/flint-v1.1-free", freeSent.single().getJSONObject("params").getString("value"))

        // FREE preserva escolha grátis salva enquanto ela ainda existe no catálogo.
        val freeSaved = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.OPENCODE_ID,
            savedOptionDefault = { _, cat -> if (cat == "model") "opencode/hy4-flash-free" else null },
            openCodeEconomyMode = { OpenCodeEconomy.FREE },
        )
        val savedSent = sentByMethod(
            handshakeReady(freeSaved, loadSession = false, sessionResult = withGo),
            "session/set_config_option",
        )
        assertEquals("opencode/hy4-flash-free", savedSent.single().getJSONObject("params").getString("value"))

        // FREE cai para a lista de preferência quando o modelo salvo saiu do catálogo.
        val freeRotated = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.OPENCODE_ID,
            savedOptionDefault = { _, cat -> if (cat == "model") "opencode/antigo-free" else null },
            openCodeEconomyMode = { OpenCodeEconomy.FREE },
        )
        val rotatedSent = sentByMethod(
            handshakeReady(freeRotated, loadSession = false, sessionResult = onlyFree),
            "session/set_config_option",
        )
        assertEquals("opencode/flint-v1.1-free", rotatedSent.single().getJSONObject("params").getString("value"))
    }

    @Test
    fun economiaDoCommandCodeCompactaEm256kEAplicaModosLeveEGratis() {
        val session = JSONObject().put("sessionId", "sess-cmd").put(
            "configOptions",
            JSONArray()
                .put(
                    configOptionJson(
                        "model",
                        "model",
                        "deepseek/deepseek-v4-pro",
                        listOf(
                            "deepseek/deepseek-v4-pro",
                            "deepseek/deepseek-v4.1-flash",
                            "recursive/flint-v1.1:free",
                            "stealth/crux-alpha:free",
                        ),
                    ),
                )
                .put(configOptionJson("reasoning_effort", "thought_level", "high", listOf("off", "low", "high", "max"))),
        )

        // ON não troca o modelo principal, mas dispara /compact em 256K numa janela de 1M.
        var setting = AutoCompact.DEFAULT
        val onSm = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.COMMAND_CODE_ID,
            autoCompactSetting = { setting },
            commandCodeEconomyMode = { CommandCodeEconomy.ON },
        )
        assertTrue(sentByMethod(handshakeReady(onSm, loadSession = false, sessionResult = session), "session/set_config_option").isEmpty())
        onSm.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "available_commands_update")
                    .put("availableCommands", JSONArray().put(JSONObject().put("name", "compact").put("description", "Compactar"))),
            ),
        )
        val p1 = sentByMethod(onSm.sendMessage("oi"), "session/prompt").single().getInt("id")
        onSm.handle(sessionUpdate(JSONObject().put("sessionUpdate", "usage_update").put("used", 256_000L).put("size", 1_000_000L)))
        val compact = sentByMethod(onSm.handle(rpcResult(p1, JSONObject())), "session/prompt").single()
        assertEquals("/compact", compact.getJSONObject("params").getJSONArray("prompt").getJSONObject(0).getString("text"))

        // Com AutoCompact desligado, respeita o desligamento e não compacta.
        setting = AutoCompact.OFF
        val offCompact = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.COMMAND_CODE_ID,
            autoCompactSetting = { setting },
            commandCodeEconomyMode = { CommandCodeEconomy.ON },
        )
        handshakeReady(offCompact, loadSession = false, sessionResult = session)
        offCompact.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "available_commands_update")
                    .put("availableCommands", JSONArray().put(JSONObject().put("name", "compact").put("description", "Compactar"))),
            ),
        )
        val pOff = sentByMethod(offCompact.sendMessage("oi"), "session/prompt").single().getInt("id")
        offCompact.handle(sessionUpdate(JSONObject().put("sessionUpdate", "usage_update").put("used", 300_000L).put("size", 1_000_000L)))
        assertTrue(sentByMethod(offCompact.handle(rpcResult(pOff, JSONObject())), "session/prompt").isEmpty())

        // LIGHT inicia no modelo leve (deepseek-v4.1-flash) e, após o retorno do modelo, aplica esforço low.
        val lightSm = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.COMMAND_CODE_ID,
            commandCodeEconomyMode = { CommandCodeEconomy.LIGHT },
        )
        val modelReq = sentByMethod(
            handshakeReady(lightSm, loadSession = false, sessionResult = session),
            "session/set_config_option",
        ).single()
        assertEquals("model", modelReq.getJSONObject("params").getString("configId"))
        assertEquals("deepseek/deepseek-v4.1-flash", modelReq.getJSONObject("params").getString("value"))
        val afterModel = sentByMethod(
            lightSm.handle(rpcResult(modelReq.getInt("id"), JSONObject())),
            "session/set_config_option",
        ).single()
        assertEquals("reasoning_effort", afterModel.getJSONObject("params").getString("configId"))
        assertEquals("low", afterModel.getJSONObject("params").getString("value"))

        // FREE ignora modelo pago salvo e inicia no :free preferido (recursive/flint-v1.1:free).
        val freeIgnoringPaid = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.COMMAND_CODE_ID,
            savedOptionDefault = { _, cat -> if (cat == "model") "deepseek/deepseek-v4-pro" else null },
            commandCodeEconomyMode = { CommandCodeEconomy.FREE },
        )
        val freeSent = sentByMethod(
            handshakeReady(freeIgnoringPaid, loadSession = false, sessionResult = session),
            "session/set_config_option",
        )
        assertEquals("recursive/flint-v1.1:free", freeSent.single().getJSONObject("params").getString("value"))

        // FREE preserva modelo :free salvo enquanto existe no catálogo.
        val freeSaved = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.COMMAND_CODE_ID,
            savedOptionDefault = { _, cat -> if (cat == "model") "stealth/crux-alpha:free" else null },
            commandCodeEconomyMode = { CommandCodeEconomy.FREE },
        )
        val savedSent = sentByMethod(
            handshakeReady(freeSaved, loadSession = false, sessionResult = session),
            "session/set_config_option",
        )
        assertEquals("stealth/crux-alpha:free", savedSent.single().getJSONObject("params").getString("value"))
    }

    // ---- Cenário 4: Permissões, deduplicação, subagente e interrupt() ----

    @Test
    fun permissoesDeduplicamAutoAprovamComExcecoesECarregamSubagente() {
        var approve = false
        val sm = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            autoApprove = { approve },
        )
        handshakeReady(sm, loadSession = false)
        sm.sendMessage("trabalha")

        // Tool original do subagente registrado sem prefixo
        sm.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "tool_call")
                    .put("toolCallId", "call-1")
                    .put("name", "shell")
                    .put("title", "Rodar shell")
                    .put("status", "in_progress")
                    .put("rawInput", JSONObject().put("command", "echo oi")),
            ),
        )

        val options = JSONArray()
            .put(JSONObject().put("optionId", "once").put("name", "Permitir").put("kind", "allow_once"))
            .put(JSONObject().put("optionId", "no").put("name", "Recusar").put("kind", "reject_once"))

        fun permReq(reqId: Any, toolName: String, title: String, toolCallId: String = "c1:call-1", withChild: Boolean = false): JSONObject =
            JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", reqId)
                .put("method", "session/request_permission")
                .put(
                    "params",
                    JSONObject()
                        .put("options", options)
                        .put(
                            "toolCall",
                            JSONObject()
                                .put("toolCallId", toolCallId)
                                .put("name", toolName)
                                .put("title", title)
                                .apply {
                                    if (withChild) {
                                        put("_meta", JSONObject().put(ChildAgents.CHILD_META, JSONObject().put("id", "c1").put("title", "Explorer")))
                                    }
                                },
                        ),
                )

        // Pedido com prefixo de subagente e repetição com mesmo id
        sm.handle(permReq(10, "shell", "Explorer: Executar comando", withChild = true))
        sm.handle(permReq(10, "shell", "Explorer: Executar comando", withChild = true))
        val perms = sm.items.filterIsInstance<ChatItem.Permission>()
        assertEquals(1, perms.size)
        assertEquals("Executar comando", perms.single().title)
        assertEquals("echo oi", perms.single().summary)
        assertEquals("c1", perms.single().childSessionId)
        assertEquals("Explorer", perms.single().childTitle)

        // Com autoApprove=true: ferramenta comum aprova uma vez e deduplica repetição
        approve = true
        val auto1 = sm.handle(permReq(11, "shell", "Rodar"))
        val resp11 = sentJsons(auto1).single()
        assertEquals(11, resp11.getInt("id"))
        assertEquals("once", resp11.getJSONObject("result").getJSONObject("outcome").getString("optionId"))
        assertTrue(sm.handle(permReq(11, "shell", "Rodar")).isEmpty())

        // AskUserQuestion e ExitPlanMode nunca são auto-aprovadas
        sm.handle(permReq(12, ChatEngine.QUESTION_TOOL, "Pergunta"))
        sm.handle(permReq(13, ChatEngine.PLAN_TOOL, "Plano"))
        assertEquals(3, sm.items.filterIsInstance<ChatItem.Permission>().size)
    }

    @Test
    fun interruptCancelaPermissoesToolsRodandoEEnfileirados() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0")
        handshakeReady(sm, loadSession = false)
        sm.sendMessage("lento")
        sm.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "tool_call")
                    .put("toolCallId", "t-run")
                    .put("title", "Build")
                    .put("status", "in_progress"),
            ),
        )
        sm.handle(
            JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", 77)
                .put("method", "session/request_permission")
                .put(
                    "params",
                    JSONObject()
                        .put("options", JSONArray().put(JSONObject().put("optionId", "once").put("name", "Ok").put("kind", "allow_once")))
                        .put("toolCall", JSONObject().put("toolCallId", "t-run").put("name", "shell").put("title", "Rodar")),
                ),
        )
        sm.sendMessage("depois")

        val effects = sm.interrupt(nowElapsedMs = 5_000L)
        assertTrue(sm.cancelling)
        assertTrue(sm.silentTurn)
        assertTrue(sm.queue.isEmpty())
        assertTrue(sm.items.filterIsInstance<ChatItem.User>().last().dropped)
        assertEquals(ToolState.CANCELLED, sm.items.filterIsInstance<ChatItem.Tool>().single().state)
        assertNotNull(sm.items.filterIsInstance<ChatItem.Permission>().single().chosen)

        val cancelNotif = sentByMethod(effects, "session/cancel").single()
        assertEquals("sess-1", cancelNotif.getJSONObject("params").getString("sessionId"))
        val permResp = sentJsons(effects).first { it.optInt("id", -1) == 77 }
        assertEquals("cancelled", permResp.getJSONObject("result").getJSONObject("outcome").getString("outcome"))
    }

    // ---- Cenário 5: Vigia e catch-up do agy ----

    @Test
    fun vigiaCatchUpBufferSettleStaleLimitStuckESchedule() {
        var autoApprove = false
        val sm = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.AGY_ID,
            autoApprove = { autoApprove },
        )
        handshakeReady(sm, loadSession = true, sessionResult = JSONObject())

        val p1 = sentByMethod(sm.sendMessage("roda em bg"), "session/prompt").single().getInt("id")
        // Agendamento `schedule` de 30s
        sm.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "tool_call")
                    .put("toolCallId", "t-sched")
                    .put("name", "schedule")
                    .put("title", "Agendar")
                    .put("status", "completed")
                    .put("rawInput", JSONObject().put("DurationSeconds", 30)),
            ),
            nowElapsedMs = 1_000L,
        )
        val expectedScheduleKeep = 1_000L + 30_000L + AcpStateMachine.SCHEDULE_MARGIN_MS
        assertEquals(expectedScheduleKeep, sm.catchUp.scheduleKeepUntilMs)

        // Comando pendente arma vigia STRONG
        sm.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "tool_call")
                    .put("toolCallId", "t-cmd")
                    .put("name", "run_command")
                    .put("title", "Testes")
                    .put("status", "pending"),
            ),
            nowElapsedMs = 1_000L,
        )
        val afterTurn = sm.handle(rpcResult(p1, JSONObject()), nowElapsedMs = 1_000L)
        assertTrue(sm.watching)
        assertEquals(AcpCatchUp.Level.STRONG, sm.catchUp.watchLevel)
        val watchToken = timerToken(afterTurn, AcpTimerKind.WATCH)

        // Dispara watch -> inicia catch-up
        val watchFired = sm.onTimer(watchToken, nowElapsedMs = 16_000L)
        assertTrue(sm.catchUp.catchUpActive)
        assertFalse(sm.ready)
        val catchUpLoadId = sentByMethod(watchFired, "session/load").single().getInt("id")
        val timeoutToken = timerToken(watchFired, AcpTimerKind.CATCH_UP_TIMEOUT)

        // Update REPLAYED durante catchUpActive vai para o buffer (não entra na tela ainda).
        // Reenvia primeiro a ação conhecida `t-cmd` para marcar o ponto de corte do replay.
        val sizeBeforeBuffer = sm.items.size
        sm.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "tool_call")
                    .put("toolCallId", "t-cmd")
                    .put("name", "run_command")
                    .put("title", "Testes")
                    .put("status", "pending"),
            ),
            nowElapsedMs = 16_500L,
        )
        sm.handle(sessionUpdate(chunk("agent_message_chunk", "Concluído!")), nowElapsedMs = 17_000L)
        assertEquals(sizeBeforeBuffer, sm.items.size)
        assertEquals(2, sm.catchUp.catchUpBuffer.size)

        // Load responde -> entra em catchUpSettling
        val loadedEffects = sm.handle(rpcResult(catchUpLoadId, JSONObject()), nowElapsedMs = 18_000L)
        assertTrue(sm.catchUp.catchUpSettling)
        val settleToken1 = timerToken(loadedEffects, AcpTimerKind.CATCH_UP_SETTLE)

        // Novo update durante settle adia o settle (token antigo fica inválido)
        val duringSettle = sm.handle(sessionUpdate(chunk("agent_message_chunk", " Tudo certo.")), nowElapsedMs = 18_200L)
        val settleToken2 = timerToken(duringSettle, AcpTimerKind.CATCH_UP_SETTLE)
        assertTrue(sm.onTimer(settleToken1, nowElapsedMs = 18_700L).isEmpty())

        // Settle final aplica o replay (e a vigia desarma porque houve mensagem nova e nenhuma tool forte aberta? t-cmd ainda está pending -> KEEP!)
        val settled = sm.onTimer(settleToken2, nowElapsedMs = 18_900L)
        assertFalse(sm.catchUp.catchUpActive)
        assertTrue(sm.ready)
        assertTrue(sm.items.filterIsInstance<ChatItem.Assistant>().any { it.text.contains("Concluído!") })

        // Segunda rodada com t-cmd ainda PENDING -> stuckNoticed sem autoApprove
        val watchToken2 = timerToken(settled, AcpTimerKind.WATCH)
        val watch2 = sm.onTimer(watchToken2, nowElapsedMs = 35_000L)
        val load2Id = sentByMethod(watch2, "session/load").single().getInt("id")
        val loaded2 = sm.handle(rpcResult(load2Id, JSONObject()), nowElapsedMs = 35_100L)
        val settle2 = timerToken(loaded2, AcpTimerKind.CATCH_UP_SETTLE)
        val stuckEffects = sm.onTimer(settle2, nowElapsedMs = 35_800L)
        assertTrue(sm.items.any { it is ChatItem.Info && it.continueAgent && it.text == "stuck_waiting:Testes" })
        assertTrue(stuckEffects.contains(AcpEffect.Attention(ChatAttention.PERMISSION)))

        // Testa timeout -> stale (descarta replay tardio) -> CATCH_UP_LIMIT (PutToSleep)
        val watchToken3 = timerToken(stuckEffects, AcpTimerKind.WATCH)
        val watch3 = sm.onTimer(watchToken3, nowElapsedMs = 52_000L)
        val timeoutToken3 = timerToken(watch3, AcpTimerKind.CATCH_UP_TIMEOUT)
        val staleEffects = sm.onTimer(timeoutToken3, nowElapsedMs = 112_000L)
        assertTrue(sm.catchUp.catchUpStale)
        assertFalse(sm.catchUp.catchUpActive)

        val countBeforeStale = sm.items.size
        sm.handle(sessionUpdate(chunk("agent_message_chunk", "Replay tardio descartado")), nowElapsedMs = 113_000L)
        assertEquals(countBeforeStale, sm.items.size)

        // Desarmar preserva scheduleKeepUntilMs
        sm.catchUp.disarm()
        assertEquals(expectedScheduleKeep, sm.catchUp.keepAwakeUntilMs)

        // Limite final acorda PutToSleep
        val limitToken = timerToken(staleEffects, AcpTimerKind.CATCH_UP_LIMIT)
        val limitEffects = sm.onTimer(limitToken, nowElapsedMs = 172_000L)
        assertFalse(sm.catchUp.catchUpStale)
        assertTrue(limitEffects.contains(AcpEffect.PutToSleep))

        // Verifica também que noteStuckTools com autoApprove=true agenda continueAfterCatchUp
        val smAuto = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.AGY_ID, autoApprove = { true })
        handshakeReady(smAuto, loadSession = true, sessionResult = JSONObject())
        val pAuto = sentByMethod(smAuto.sendMessage("go"), "session/prompt").single().getInt("id")
        smAuto.handle(sessionUpdate(JSONObject().put("sessionUpdate", "tool_call").put("toolCallId", "ta").put("name", "run_command").put("title", "Aprovar").put("status", "pending")))
        val armedAuto = smAuto.handle(rpcResult(pAuto, JSONObject()), nowElapsedMs = 100L)
        val wt = timerToken(armedAuto, AcpTimerKind.WATCH)
        val w = smAuto.onTimer(wt, nowElapsedMs = 20_000L)
        val lid = sentByMethod(w, "session/load").single().getInt("id")
        val le = smAuto.handle(rpcResult(lid, JSONObject()), nowElapsedMs = 20_100L)
        val end1 = smAuto.onTimer(timerToken(le, AcpTimerKind.CATCH_UP_SETTLE), nowElapsedMs = 20_800L)
        val wt2 = timerToken(end1, AcpTimerKind.WATCH)
        val w2 = smAuto.onTimer(wt2, nowElapsedMs = 40_000L)
        val lid2 = sentByMethod(w2, "session/load").single().getInt("id")
        val le2 = smAuto.handle(rpcResult(lid2, JSONObject()), nowElapsedMs = 40_100L)
        val end2 = smAuto.onTimer(timerToken(le2, AcpTimerKind.CATCH_UP_SETTLE), nowElapsedMs = 40_800L)
        assertTrue(smAuto.items.any { it is ChatItem.Info && it.text == "stuck_auto:Aprovar" })
        assertTrue(sentByMethod(end2, "session/prompt").any {
            it.getJSONObject("params").getJSONArray("prompt").getJSONObject(0).getString("text") == "continue_prompt"
        })
        assertFalse(timeoutToken.generation == -1L)
    }

    @Test
    fun vigiaFracaSobeParaForteUsaIntervaloLentoEAutoCompactaAoDesarmar() {
        val sm = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.AGY_ID,
            autoCompactSetting = { "50" },
        )
        handshakeReady(sm, loadSession = true, sessionResult = JSONObject())
        sm.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "available_commands_update")
                    .put("availableCommands", JSONArray().put(JSONObject().put("name", "compact").put("description", "Compact"))),
            ),
        )
        // Comando concluído no turno arma vigia WEAK (watching == false)
        val p1 = sentByMethod(sm.sendMessage("ls"), "session/prompt").single().getInt("id")
        sm.handle(sessionUpdate(JSONObject().put("sessionUpdate", "tool_call").put("toolCallId", "t1").put("name", "run_command").put("title", "ls").put("status", "completed")), nowElapsedMs = 1_000L)
        val afterWeak = sm.handle(rpcResult(p1, JSONObject()), nowElapsedMs = 1_000L)
        assertFalse(sm.watching)
        assertEquals(AcpCatchUp.Level.WEAK, sm.catchUp.watchLevel)
        assertEquals(AcpStateMachine.WATCH_FAST_INTERVAL_MS, scheduledTimers(afterWeak).last { it.token.kind == AcpTimerKind.WATCH }.delayMs)

        // Sobe para STRONG e testa intervalo lento (45s) após WATCH_FAST_MS (5 min)
        val smStrong = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.AGY_ID)
        handshakeReady(smStrong, loadSession = true, sessionResult = JSONObject())
        val pWeak = sentByMethod(smStrong.sendMessage("a"), "session/prompt").single().getInt("id")
        smStrong.handle(sessionUpdate(JSONObject().put("sessionUpdate", "tool_call").put("toolCallId", "tw").put("name", "run_command").put("title", "ls").put("status", "completed")), nowElapsedMs = 1_000L)
        val armedWeak = smStrong.handle(rpcResult(pWeak, JSONObject()), nowElapsedMs = 1_000L)
        assertEquals(AcpCatchUp.Level.WEAK, smStrong.catchUp.watchLevel)

        // Atualiza para STRONG manualmente via armWatch e dispara um ciclo após 5 min
        smStrong.catchUp.armWatch(nowElapsedMs = 2_000L, level = AcpCatchUp.Level.STRONG)
        assertTrue(smStrong.watching)
        assertEquals(AcpCatchUp.Level.STRONG, smStrong.catchUp.watchLevel)
        val slowStart = 2_000L + AcpStateMachine.WATCH_FAST_MS
        val tickSlow = smStrong.onTimer(timerToken(armedWeak, AcpTimerKind.WATCH), nowElapsedMs = slowStart)
        val loadSlowId = sentByMethod(tickSlow, "session/load").single().getInt("id")
        val loadedSlow = smStrong.handle(rpcResult(loadSlowId, JSONObject()), nowElapsedMs = slowStart + 100L)
        val afterSlow = smStrong.onTimer(timerToken(loadedSlow, AcpTimerKind.CATCH_UP_SETTLE), nowElapsedMs = slowStart + 800L)
        assertEquals(
            AcpStateMachine.WATCH_SLOW_INTERVAL_MS,
            scheduledTimers(afterSlow).last { it.token.kind == AcpTimerKind.WATCH }.delayMs,
        )
        // Quando vigia forte conclui após catch-up com mensagem nova, desarma e dispara /compact em resumeAfterCatchUp
        val sm2 = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = AcpStateMachine.AGY_ID,
            autoCompactSetting = { "50" },
        )
        handshakeReady(sm2, loadSession = true, sessionResult = JSONObject())
        sm2.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "available_commands_update")
                    .put("availableCommands", JSONArray().put(JSONObject().put("name", "compact").put("description", "Compact"))),
            ),
        )
        val pTurn = sentByMethod(sm2.sendMessage("oi"), "session/prompt").single().getInt("id")
        sm2.handle(sessionUpdate(JSONObject().put("sessionUpdate", "tool_call").put("toolCallId", "t-bg").put("name", "run_command").put("title", "bg").put("status", "pending")), nowElapsedMs = 1_000L)
        val armed = sm2.handle(rpcResult(pTurn, JSONObject()), nowElapsedMs = 1_000L)
        val w1 = sm2.onTimer(timerToken(armed, AcpTimerKind.WATCH), nowElapsedMs = 16_000L)
        val loadId = sentByMethod(w1, "session/load").single().getInt("id")
        sm2.handle(sessionUpdate(JSONObject().put("sessionUpdate", "tool_call_update").put("toolCallId", "t-bg").put("status", "completed")), nowElapsedMs = 17_000L)
        sm2.handle(sessionUpdate(chunk("agent_message_chunk", "Acabou!")), nowElapsedMs = 17_100L)
        sm2.handle(sessionUpdate(JSONObject().put("sessionUpdate", "usage_update").put("used", 60_000L).put("size", 100_000L)), nowElapsedMs = 17_200L)
        val loaded = sm2.handle(rpcResult(loadId, JSONObject()), nowElapsedMs = 17_300L)
        val finished = sm2.onTimer(timerToken(loaded, AcpTimerKind.CATCH_UP_SETTLE), nowElapsedMs = 18_100L)
        assertFalse(sm2.watching)
        assertTrue(sentByMethod(finished, "session/prompt").any {
            it.getJSONObject("params").getJSONArray("prompt").getJSONObject(0).getString("text") == "/compact"
        })
    }

    // ---- Cenário 6: Streaming, skipReplay, usage_update, child_update e onStopped ----

    @Test
    fun skipReplayDescartaMensagensMasMantemComandosEUsage() {
        val prev = listOf(ChatItem.User("anterior"), ChatItem.Assistant("resposta", streaming = false))
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0")
        val startEffects = sm.start(resume = "s-skip", previousSameSessionItems = prev)
        assertTrue(sm.skipReplay)
        val initId = sentByMethod(startEffects, "initialize").single().getInt("id")
        val initDone = sm.handle(rpcResult(initId, initResult(loadSession = true)))
        val loadId = sentByMethod(initDone, "session/load").single().getInt("id")

        // Durante loadingHistory + skipReplay: replay é descartado, comandos/usage são aplicados
        sm.handle(sessionUpdate(chunk("agent_message_chunk", "duplicada")))
        sm.handle(
            JSONObject()
                .put("jsonrpc", "2.0")
                .put("method", ChildAgents.METHOD)
                .put("params", JSONObject().put("childSessionId", "c1").put("type", "text").put("text", "ignorado")),
        )
        sm.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "available_commands_update")
                    .put("availableCommands", JSONArray().put(JSONObject().put("name", "/review").put("description", "Revisar"))),
            ),
        )
        sm.handle(sessionUpdate(JSONObject().put("sessionUpdate", "usage_update").put("used", 190_000L).put("size", 200_000L)))

        assertEquals(2, sm.items.size)
        assertEquals(listOf("review"), sm.commands.map { it.name })
        assertEquals(190_000L, sm.contextUsage?.used)
        // Alerta de contexto alto NÃO dispara durante loadingHistory
        assertFalse(sm.highContextWarned)

        sm.handle(rpcResult(loadId, JSONObject()))
        assertTrue(sm.ready)
    }

    @Test
    fun streamingMesclaThinkingNoMesmoMessageIdEvitaEcoUserEAvisaContextoAltoUmaVez() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.COMMAND_CODE_ID)
        handshakeReady(sm, loadSession = false)

        sm.sendMessage("oi")
        // Eco igual à última mensagem do usuário é ignorado
        sm.handle(sessionUpdate(chunk("user_message_chunk", "oi")))
        assertEquals(1, sm.items.filterIsInstance<ChatItem.User>().size)

        // Thinking intermediário no mesmo messageId não divide a bolha do Assistant
        sm.handle(sessionUpdate(chunk("agent_message_chunk", "Parte 1 ", messageId = "m1")))
        sm.handle(sessionUpdate(chunk("agent_thought_chunk", "raciocinio")))
        sm.handle(sessionUpdate(chunk("agent_message_chunk", "Parte 2", messageId = "m1")))
        val assistants = sm.items.filterIsInstance<ChatItem.Assistant>()
        assertEquals(1, assistants.size)
        assertEquals("Parte 1 Parte 2", assistants.single().text)

        // Alerta único de 180K+
        sm.handle(sessionUpdate(JSONObject().put("sessionUpdate", "usage_update").put("used", 185_000L).put("size", 200_000L)))
        sm.handle(sessionUpdate(JSONObject().put("sessionUpdate", "usage_update").put("used", 190_000L).put("size", 200_000L)))
        assertEquals(1, sm.items.count { it is ChatItem.Info && it.freshHandoff })

        // Child update ao vivo cria cartão
        sm.handle(
            JSONObject()
                .put("jsonrpc", "2.0")
                .put("method", ChildAgents.METHOD)
                .put("params", JSONObject().put("childSessionId", "child-1").put("type", "text").put("text", "analisando")),
            nowElapsedMs = 1_000L,
        )
        assertEquals(1, sm.items.filterIsInstance<ChatItem.Child>().size)
    }

    @Test
    fun onStoppedFalhaPendentesELoginWorkingEOnExitedTrataAuthESaida() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0")
        val auth = JSONArray().put(JSONObject().put("id", "oauth").put("name", "Web").put("type", "agent"))
        val startEffects = sm.start()
        val initId = sentByMethod(startEffects, "initialize").single().getInt("id")
        val initDone = sm.handle(rpcResult(initId, initResult(loadSession = false, delete = true, authMethods = auth)))
        val newId = sentByMethod(initDone, "session/new").single().getInt("id")
        sm.handle(rpcError(newId, -32000, "auth required"))

        val card = sm.items.filterIsInstance<ChatItem.Login>().single()
        sm.login(card, card.options.single())
        assertEquals(ChatItem.Login.State.WORKING, card.state)

        var deleteErr: String? = null
        sm.deleteSession("s-del") { deleteErr = it }
        sm.onStopped()

        assertEquals(ChatItem.Login.State.FAILED, card.state)
        assertEquals("agent_stopped", card.message)
        assertEquals("agent_stopped", deleteErr)
        assertFalse(sm.running)
        assertFalse(sm.ready)

        // Replay do Command Code marca cutucada conhecida como auto=true
        val smReplay = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.COMMAND_CODE_ID)
        val sRep = smReplay.start(resume = "s-rep")
        val iRep = sentByMethod(sRep, "initialize").single().getInt("id")
        val dRep = smReplay.handle(rpcResult(iRep, initResult(loadSession = true)))
        val lRep = sentByMethod(dRep, "session/load").single().getInt("id")
        smReplay.handle(sessionUpdate(chunk("user_message_chunk", DanglingIntent.INTENT_PROMPT)))
        smReplay.handle(rpcResult(lRep, JSONObject()))
        assertTrue(smReplay.items.filterIsInstance<ChatItem.User>().single().auto)

        // onExited antes de ready com erro de auth no stderr abre cartão de login
        val smExit = AcpStateMachine(cwd = "/p", appVersion = "1.0")
        smExit.start()
        val exitEffects = smExit.onExited(code = 1, stderr = "Error: login required", midTurn = false)
        assertTrue(smExit.items.last() is ChatItem.Login)
        assertTrue(exitEffects.contains(AcpEffect.Attention(ChatAttention.LOGIN)))
    }

    @Test
    fun ignoraTasteLearningFailedDoCommandCodeENaoTravaStreamingForaDeTurno() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.COMMAND_CODE_ID)
        handshakeReady(sm, loadSession = false)

        // Turno normal encerra normalmente
        val promptId = sentByMethod(sm.sendMessage("oi"), "session/prompt").single().getInt("id")
        sm.handle(sessionUpdate(chunk("agent_message_chunk", "Resposta ok")))
        assertTrue(sm.items.filterIsInstance<ChatItem.Assistant>().single().streaming)
        // Aviso de taste learning no meio do turno não polui a resposta
        sm.handle(sessionUpdate(chunk("agent_message_chunk", "\ntaste learning failed: Bad Request\n")))
        sm.handle(rpcResult(promptId, JSONObject()))
        assertEquals("Resposta ok", sm.items.filterIsInstance<ChatItem.Assistant>().single().text)
        assertFalse(sm.items.filterIsInstance<ChatItem.Assistant>().single().streaming)

        // Aviso assíncrono de taste learning fora do turno é descartado
        sm.handle(sessionUpdate(chunk("agent_message_chunk", "\ntaste learning failed: Bad Request\n")))
        assertEquals(1, sm.items.filterIsInstance<ChatItem.Assistant>().size)

        // Outro chunk fora do turno (não taste) aparece, mas sem ficar travado em streaming = true
        sm.handle(sessionUpdate(chunk("agent_message_chunk", "\nAviso qualquer\n")), nowEpochMs = 5_000L)
        val extra = sm.items.filterIsInstance<ChatItem.Assistant>().last()
        assertEquals("\nAviso qualquer\n", extra.text)
        assertFalse(extra.streaming)
        assertEquals(5_000L, extra.timestampMs)

        // Em outro agente, o texto "taste learning failed:" não é filtrado
        val other = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.AGY_ID)
        handshakeReady(other, loadSession = false)
        other.handle(sessionUpdate(chunk("agent_message_chunk", "taste learning failed: Bad Request")))
        val otherReply = other.items.filterIsInstance<ChatItem.Assistant>().single()
        assertEquals("taste learning failed: Bad Request", otherReply.text)
        assertFalse(otherReply.streaming)
    }

    @Test
    fun codexAnunciaNoticesENoticeSeparaDaRespostaDoAssistente() {
        val codex = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.CODEX_ID)
        val initReq = sentByMethod(codex.start(), "initialize").single()
        val caps = initReq.getJSONObject("params").getJSONObject("clientCapabilities")
        assertNotNull(caps.optJSONObject("session")?.optJSONObject("notices"))

        val other = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.AGY_ID)
        val otherCaps = sentByMethod(other.start(), "initialize").single()
            .getJSONObject("params").getJSONObject("clientCapabilities")
        assertNull(otherCaps.optJSONObject("session"))

        val initId = initReq.getInt("id")
        val afterInit = codex.handle(rpcResult(initId, initResult(loadSession = false)))
        val newId = sentByMethod(afterInit, "session/new").single().getInt("id")
        codex.handle(rpcResult(newId, JSONObject().put("sessionId", "s-codex")))

        codex.sendMessage("oi")
        codex.handle(sessionUpdate(chunk("agent_message_chunk", "Antes do aviso.")), nowEpochMs = 1_000L)
        codex.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "notice")
                    .put("severity", "warning")
                    .put("title", "Falling back from WebSockets to HTTPS transport."),
            ),
            nowEpochMs = 2_000L,
        )
        codex.handle(sessionUpdate(chunk("agent_message_chunk", "Depois do aviso.")), nowEpochMs = 3_000L)

        val assistants = codex.items.filterIsInstance<ChatItem.Assistant>()
        assertEquals(2, assistants.size)
        assertEquals("Antes do aviso.", assistants[0].text)
        assertFalse(assistants[0].streaming)
        assertEquals("Depois do aviso.", assistants[1].text)

        val info = codex.items.filterIsInstance<ChatItem.Info>().single()
        assertEquals("Falling back from WebSockets to HTTPS transport.", info.text)
        assertFalse(info.isError)
    }

    @Test
    fun podaMapaDeFerramentasEmSessaoLonga() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.AGY_ID)
        handshakeReady(sm, loadSession = false, sessionResult = JSONObject().put("sessionId", "s-prune"))
        for (i in 1..(AcpStateMachine.MAX_TRACKED_TOOLS + 50)) {
            sm.handle(
                sessionUpdate(
                    JSONObject()
                        .put("sessionUpdate", "tool_call")
                        .put("toolCallId", "t-$i")
                        .put("name", "read_file")
                        .put("title", "Read $i")
                        .put("status", "completed"),
                ),
            )
        }
        assertTrue(
            "mapa de ferramentas deve ficar limitado a ${AcpStateMachine.MAX_TRACKED_TOOLS}, mas tinha ${sm.trackedToolCount()}",
            sm.trackedToolCount() <= AcpStateMachine.MAX_TRACKED_TOOLS,
        )
    }

    @Test
    fun podaMemoriaAtivaEmSessaoLonga() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.AGY_ID)
        handshakeReady(sm, loadSession = false, sessionResult = JSONObject().put("sessionId", "s-trim"))
        for (i in 1..(ChatMemory.TRIM_ABOVE_ACTIVE + 50)) {
            sm.handle(
                sessionUpdate(
                    JSONObject()
                        .put("sessionUpdate", "tool_call")
                        .put("toolCallId", "tm-$i")
                        .put("name", "read_file")
                        .put("title", "Read $i")
                        .put("status", "completed"),
                ),
            )
        }
        assertTrue(
            "itens ativos devem ser podados abaixo de ${ChatMemory.TRIM_ABOVE_ACTIVE}, mas havia ${sm.items.size}",
            sm.items.size <= ChatMemory.TRIM_ABOVE_ACTIVE,
        )
    }

    @Test
    fun interruptCancelaFerramentaPendenteEOnHandleFailureDestravaTurno() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.AGY_ID)
        handshakeReady(sm, loadSession = false, sessionResult = JSONObject().put("sessionId", "s-bloco4"))
        sm.sendMessage("oi")
        sm.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "tool_call")
                    .put("toolCallId", "tp-1")
                    .put("name", "bash")
                    .put("title", "Bash")
                    .put("status", "pending"),
            ),
        )
        val tool = sm.items.filterIsInstance<ChatItem.Tool>().single()
        assertEquals(ToolState.PENDING, tool.state)

        sm.interrupt(nowElapsedMs = 1_000L)
        assertEquals(ToolState.CANCELLED, tool.state)

        // Simula falha ao processar resposta de turno: onHandleFailure precisa destravar busy/cancelling.
        val effects = sm.onHandleFailure(JSONObject().put("jsonrpc", "2.0").put("id", 99).put("result", JSONObject()))
        assertFalse(sm.busy)
        assertTrue(effects.any { it is AcpEffect.SetBusy && !it.busy })
        assertTrue(effects.any { it is AcpEffect.SetCancelling && !it.cancelling })
    }

    @Test
    fun streamingAdiadoMaterializaNoFlushPendingText() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.AGY_ID, deferDraftFlush = true)
        handshakeReady(sm, loadSession = false, sessionResult = JSONObject().put("sessionId", "s-flush"))
        sm.sendMessage("oi")
        sm.handle(sessionUpdate(chunk("agent_message_chunk", "Olá, ")))
        sm.handle(sessionUpdate(chunk("agent_message_chunk", "mundo!")))
        val assistant = sm.items.filterIsInstance<ChatItem.Assistant>().single()
        assertEquals("", assistant.text)
        sm.flushPendingText()
        assertEquals("Olá, mundo!", assistant.text)
    }

    @Test
    fun mensagemGuardaOsArquivosParaReenviarSemAImagem() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0")
        sm.sendMessage("veja", listOf(Attachment("foto.jpg", "/root/projetos/anexos/foto.jpg", "image/jpeg", "BASE64")))
        val message = sm.items.filterIsInstance<ChatItem.User>().single()
        assertEquals(listOf("foto.jpg"), message.attachments)
        val file = message.files.single()
        assertEquals("/root/projetos/anexos/foto.jpg", file.guestPath)
        assertEquals("image/jpeg", file.mimeType)
        assertEquals("a imagem ocuparia memória a conversa toda", null, file.imageBase64)
    }

    @Test
    fun novaConversaRebaixaEsforcoXhighParaHighEAvisa() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.AGY_ID)
        val modelOption = configOptionJson(
            id = "model",
            category = "model",
            current = "gemini-4-neon-xhigh",
            choices = listOf("gemini-4-neon-medium", "gemini-4-neon-high", "gemini-4-neon-xhigh"),
        )
        val effects = handshakeReady(
            sm,
            loadSession = false,
            sessionResult = JSONObject()
                .put("sessionId", "s-guard")
                .put("configOptions", JSONArray().put(modelOption)),
        )
        val setCalls = sentByMethod(effects, "session/set_config_option")
        assertEquals(1, setCalls.size)
        assertEquals("gemini-4-neon-high", setCalls.single().getJSONObject("params").getString("value"))
        val info = sm.items.filterIsInstance<ChatItem.Info>().single()
        assertEquals("effort_lowered:gemini-4-neon-xhigh:gemini-4-neon-high", info.text)
        assertTrue(info.changeModel)
    }

    @Test
    fun novaConversaAvisaQuandoEsforcoExtremoNaoTemOpcaoMenor() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = "codex")
        val effortOption = configOptionJson(
            id = "effort",
            category = "thought_level",
            current = "xhigh",
            choices = listOf("xhigh", "max"),
        )
        val effects = handshakeReady(
            sm,
            loadSession = false,
            sessionResult = JSONObject()
                .put("sessionId", "s-warn")
                .put("configOptions", JSONArray().put(effortOption)),
        )
        assertTrue(sentByMethod(effects, "session/set_config_option").isEmpty())
        val info = sm.items.filterIsInstance<ChatItem.Info>().single()
        assertEquals("effort_extreme:xhigh", info.text)
        assertTrue(info.changeModel)
    }

    @Test
    fun modeloComMaxNoNomeNaoEhRebaixadoESeLembra() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = "codex")
        val choices = listOf("gpt-5.1-codex", "gpt-5.1-codex-max")
        val modelOption = configOptionJson(id = "model", category = "model", current = "gpt-5.1-codex-max", choices = choices)
        val effects = handshakeReady(
            sm,
            loadSession = false,
            sessionResult = JSONObject()
                .put("sessionId", "s-codex-max")
                .put("configOptions", JSONArray().put(modelOption)),
        )
        assertTrue(sentByMethod(effects, "session/set_config_option").isEmpty())
        assertTrue(sm.items.filterIsInstance<ChatItem.Info>().isEmpty())

        val chooseEffects = sm.setOption(sm.configOptions.single(), "gpt-5.1-codex-max")
        assertTrue(chooseEffects.any { it is AcpEffect.SaveOptionDefault })
    }

    @Test
    fun novaConversaIgnoraPadraoSalvoExtremo() {
        val sm = AcpStateMachine(
            cwd = "/p",
            appVersion = "1.0",
            agentId = "codex",
            savedOptionDefault = { _, cat -> if (cat == "thought_level") "xhigh" else null },
        )
        val effortOption = configOptionJson(
            id = "effort",
            category = "thought_level",
            current = "medium",
            choices = listOf("low", "medium", "high", "xhigh"),
        )
        val effects = handshakeReady(
            sm,
            loadSession = false,
            sessionResult = JSONObject()
                .put("sessionId", "s-saved")
                .put("configOptions", JSONArray().put(effortOption)),
        )
        assertTrue(sentByMethod(effects, "session/set_config_option").isEmpty())
        assertEquals("medium", sm.configOptions.single().current)
    }

    @Test
    fun escolhaManualDeXhighNaoSalvaPadraoNemReverteNaConversa() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = "codex")
        val effortOption = configOptionJson(
            id = "effort",
            category = "thought_level",
            current = "medium",
            choices = listOf("low", "medium", "high", "xhigh"),
        )
        handshakeReady(
            sm,
            loadSession = false,
            sessionResult = JSONObject()
                .put("sessionId", "s-manual")
                .put("configOptions", JSONArray().put(effortOption)),
        )
        val chooseEffects = sm.setOption(sm.configOptions.single(), "xhigh")
        assertTrue(chooseEffects.none { it is AcpEffect.SaveOptionDefault })
        val reqId = sentByMethod(chooseEffects, "session/set_config_option").single().getInt("id")
        val updatedOption = configOptionJson(
            id = "effort",
            category = "thought_level",
            current = "xhigh",
            choices = listOf("low", "medium", "high", "xhigh"),
        )
        val replyEffects = sm.handle(
            rpcResult(reqId, JSONObject().put("configOptions", JSONArray().put(updatedOption))),
        )
        assertTrue(replyEffects.none { it is AcpEffect.SaveOptionDefault })
        assertTrue(sentByMethod(replyEffects, "session/set_config_option").isEmpty())
        assertEquals("xhigh", sm.configOptions.single().current)
    }

    @Test
    fun retomarConversaPreservaEsforcoXhigh() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.AGY_ID)
        val modelOption = configOptionJson(
            id = "model",
            category = "model",
            current = "gemini-4-neon-xhigh",
            choices = listOf("gemini-4-neon-medium", "gemini-4-neon-high", "gemini-4-neon-xhigh"),
        )
        val effects = handshakeReady(
            sm,
            resume = "s-old",
            loadSession = true,
            sessionResult = JSONObject()
                .put("sessionId", "s-old")
                .put("configOptions", JSONArray().put(modelOption)),
        )
        assertTrue(sentByMethod(effects, "session/set_config_option").isEmpty())
        assertTrue(sm.items.filterIsInstance<ChatItem.Info>().isEmpty())
    }

    @Test
    fun falhasDepoisDoPararNaoDisparamCircuitBreaker() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.AGY_ID)
        handshakeReady(sm, loadSession = false, sessionResult = JSONObject().put("sessionId", "s-cb-stop"))
        sm.sendMessage("rode")
        sm.interrupt()
        for (i in 1..3) {
            sm.handle(
                sessionUpdate(
                    JSONObject()
                        .put("sessionUpdate", "tool_call")
                        .put("toolCallId", "p-$i")
                        .put("name", "bash")
                        .put("title", "Cmd $i")
                        .put("status", "failed"),
                ),
            )
        }
        assertTrue(sm.items.filterIsInstance<ChatItem.Info>().none { it.text == "circuit_breaker" })
    }

    @Test
    fun tresFalhasDeFerramentaNoMesmoTurnoDisparamCircuitBreakerUmaVez() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.AGY_ID)
        handshakeReady(sm, loadSession = false, sessionResult = JSONObject().put("sessionId", "s-cb1"))
        sm.sendMessage("rode")
        for (i in 1..4) {
            sm.handle(
                sessionUpdate(
                    JSONObject()
                        .put("sessionUpdate", "tool_call")
                        .put("toolCallId", "t-$i")
                        .put("name", "bash")
                        .put("title", "Cmd $i")
                        .put("status", "failed"),
                ),
            )
            // Atualização repetida do mesmo toolCallId já falho não deve contar dobrado.
            sm.handle(
                sessionUpdate(
                    JSONObject()
                        .put("sessionUpdate", "tool_call_update")
                        .put("toolCallId", "t-$i")
                        .put("status", "failed"),
                ),
            )
        }
        val cards = sm.items.filterIsInstance<ChatItem.Info>().filter { it.text == "circuit_breaker" }
        assertEquals(1, cards.size)
        val card = cards.single()
        assertTrue(card.stopTurn)
        assertTrue(card.freshHandoff)
        assertTrue(card.changeModel)
        // Falhas seguidas muitas vezes são a cota acabando: o cartão também oferece outro agente.
        assertTrue(card.handoff)
    }

    @Test
    fun falhasEmTurnosSeguidosDisparamCircuitBreakerESucessoZeraContador() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.AGY_ID)
        handshakeReady(sm, loadSession = false, sessionResult = JSONObject().put("sessionId", "s-cb2"))

        // Turno 1: 2 falhas de ferramenta e fim de turno (ainda não dispara).
        val p1 = sentByMethod(sm.sendMessage("t1"), "session/prompt").single().getInt("id")
        for (i in 1..2) {
            sm.handle(
                sessionUpdate(
                    JSONObject()
                        .put("sessionUpdate", "tool_call")
                        .put("toolCallId", "a-$i")
                        .put("name", "bash")
                        .put("status", "failed"),
                ),
            )
        }
        sm.handle(rpcResult(p1, JSONObject().put("stopReason", "end_turn")))
        assertEquals(0, sm.items.filterIsInstance<ChatItem.Info>().count { it.text == "circuit_breaker" })

        // Turno 2: 3ª falha seguida dispara o cartão.
        val p2 = sentByMethod(sm.sendMessage("t2"), "session/prompt").single().getInt("id")
        sm.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "tool_call")
                    .put("toolCallId", "b-1")
                    .put("name", "bash")
                    .put("status", "failed"),
            ),
        )
        assertEquals(1, sm.items.filterIsInstance<ChatItem.Info>().count { it.text == "circuit_breaker" })

        // Um sucesso zera o contador.
        sm.handle(
            sessionUpdate(
                JSONObject()
                    .put("sessionUpdate", "tool_call")
                    .put("toolCallId", "b-2")
                    .put("name", "bash")
                    .put("status", "completed"),
            ),
        )
        sm.handle(rpcResult(p2, JSONObject().put("stopReason", "end_turn")))

        // Turno 3: mais 2 falhas não disparam novamente (precisa de 3 novas).
        sm.sendMessage("t3")
        for (i in 1..2) {
            sm.handle(
                sessionUpdate(
                    JSONObject()
                        .put("sessionUpdate", "tool_call")
                        .put("toolCallId", "c-$i")
                        .put("name", "bash")
                        .put("status", "failed"),
                ),
            )
        }
        assertEquals(1, sm.items.filterIsInstance<ChatItem.Info>().count { it.text == "circuit_breaker" })
    }

    @Test
    fun replayDeHistoricoNaoDisparaCircuitBreaker() {
        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.AGY_ID)
        val startEffects = sm.start(resume = "s-hist")
        val initId = sentByMethod(startEffects, "initialize").single().getInt("id")
        val afterInit = sm.handle(rpcResult(initId, initResult(loadSession = true)))
        val loadId = sentByMethod(afterInit, "session/load").single().getInt("id")
        assertTrue(sm.loadingHistory)
        for (i in 1..4) {
            sm.handle(
                sessionUpdate(
                    JSONObject()
                        .put("sessionUpdate", "tool_call")
                        .put("toolCallId", "h-$i")
                        .put("name", "bash")
                        .put("status", "failed"),
                ),
            )
        }
        sm.handle(rpcResult(loadId, JSONObject().put("sessionId", "s-hist")))
        assertEquals(0, sm.items.filterIsInstance<ChatItem.Info>().count { it.text == "circuit_breaker" })
    }

    @Test
    fun forkSessionAbreNovaSessaoPreservandoHistoricoEEnviaProximoTurnoNela() {
        val sm = AcpStateMachine(
            cwd = "/projeto",
            appVersion = "1.0",
            agentId = AcpStateMachine.CODEX_ID,
            mcpServers = { _, _ -> JSONArray().put("srv-1") },
        )
        handshakeReady(sm, fork = true, sessionResult = JSONObject().put("sessionId", "s-orig"))
        assertTrue(sm.canFork)

        // Um turno completo antes da bifurcação.
        val firstPromptId = sentByMethod(sm.sendMessage("oi"), "session/prompt").single().getInt("id")
        sm.handle(sessionUpdate(chunk("agent_message_chunk", "olá")))
        sm.handle(rpcResult(firstPromptId, JSONObject().put("stopReason", "end_turn")))
        assertFalse(sm.busy)

        var forkResult: String? = "pendente"
        val forkEffects = sm.forkSession { forkResult = it }
        assertTrue(sm.forking)
        val forkReq = sentByMethod(forkEffects, "session/fork").single()
        val forkParams = forkReq.getJSONObject("params")
        assertEquals("s-orig", forkParams.getString("sessionId"))
        assertEquals("/projeto", forkParams.getString("cwd"))
        assertEquals("""["srv-1"]""", forkParams.getJSONArray("mcpServers").toString())

        // Replay durante o fork é descartado e mensagem digitada durante o fork entra na fila.
        sm.handle(sessionUpdate(chunk("user_message_chunk", "oi duplicado")))
        val queuedEffects = sm.sendMessage("depois do fork")
        assertTrue(sentByMethod(queuedEffects, "session/prompt").isEmpty())

        val forkResponse = JSONObject()
            .put("sessionId", "s-forked")
            .put(
                "configOptions",
                JSONArray().put(configOptionJson("effort", "thought_level", "xhigh", listOf("medium", "high", "xhigh"))),
            )
        val afterFork = sm.handle(rpcResult(forkReq.getInt("id"), forkResponse))

        assertNull(forkResult)
        assertFalse(sm.forking)
        assertEquals("s-forked", sm.sessionId)
        // Não rebaixa nem dispara set_config_option sobre a configuração herdada pelo fork.
        assertTrue(sentByMethod(afterFork, "session/set_config_option").isEmpty())
        assertEquals("xhigh", sm.configOptions.single().current)
        // Histórico preservado + aviso de bifurcação (sem o replay duplicado).
        assertEquals(listOf("oi", "depois do fork"), sm.items.filterIsInstance<ChatItem.User>().map { it.text })
        assertEquals(listOf("olá"), sm.items.filterIsInstance<ChatItem.Assistant>().map { it.text })
        assertEquals(1, sm.items.filterIsInstance<ChatItem.Info>().count { it.text == "forked_conversation" })
        // A mensagem enfileirada durante o fork sai já na nova sessão.
        val nextPrompt = sentByMethod(afterFork, "session/prompt").single()
        assertEquals("s-forked", nextPrompt.getJSONObject("params").getString("sessionId"))
    }

    @Test
    fun forkSessionRecusaSemCapabilityDuranteTurnoETrataErroOuParada() {
        val semFork = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.CODEX_ID)
        handshakeReady(semFork, fork = false)
        assertFalse(semFork.canFork)
        var errSemCap: String? = null
        val semCapEffects = semFork.forkSession { errSemCap = it }
        assertTrue(sentByMethod(semCapEffects, "session/fork").isEmpty())
        assertEquals("generic_error", errSemCap)

        val sm = AcpStateMachine(cwd = "/p", appVersion = "1.0", agentId = AcpStateMachine.CODEX_ID)
        handshakeReady(sm, fork = true, sessionResult = JSONObject().put("sessionId", "s-1"))

        // Durante turno em andamento, não dispara session/fork.
        val promptId = sentByMethod(sm.sendMessage("rodando"), "session/prompt").single().getInt("id")
        var errBusy: String? = null
        assertTrue(sentByMethod(sm.forkSession { errBusy = it }, "session/fork").isEmpty())
        assertEquals("generic_error", errBusy)
        sm.handle(rpcResult(promptId, JSONObject().put("stopReason", "end_turn")))

        // Erro JSON-RPC preserva a sessão original sem marcar como bifurcada.
        var errRpc: String? = null
        val rpcReq = sentByMethod(sm.forkSession { errRpc = it }, "session/fork").single()
        sm.handle(rpcError(rpcReq.getInt("id"), -32000, "thread não encontrada"))
        assertEquals("thread não encontrada", errRpc)
        assertFalse(sm.forking)
        assertEquals("s-1", sm.sessionId)
        assertEquals(0, sm.items.filterIsInstance<ChatItem.Info>().count { it.text == "forked_conversation" })

        // Parada do processo no meio do fork encerra com erro de agente parado.
        var errStop: String? = null
        sm.forkSession { errStop = it }
        assertTrue(sm.forking)
        sm.onStopped()
        assertFalse(sm.forking)
        assertEquals("agent_stopped", errStop)
    }
}
