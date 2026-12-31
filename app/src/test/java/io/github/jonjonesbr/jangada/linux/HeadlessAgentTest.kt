package io.github.jonjonesbr.jangada.linux

import io.github.jonjonesbr.jangada.chat.AgentEcosystem
import io.github.jonjonesbr.jangada.chat.AgentRoles
import io.github.jonjonesbr.jangada.chat.AgyEconomy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class HeadlessAgentTest {

    private fun role(id: String) = AgentRoles.byId(id)!!

    @After
    fun tearDown() {
        HeadlessAgent.stopAll()
    }

    @Test
    fun claudeDeLeituraNaoplanejaEscrita() {
        val read = HeadlessAgent.command("claude-code", role(AgentRoles.REVISOR), "revise isto", null)!!
        assertTrue(read.contains("claude -p"))
        assertTrue(read.contains("--permission-mode plan"))
        assertTrue(read.contains("--output-format text"))
        assertTrue(read.contains("--append-system-prompt"))
        assertTrue(read.contains("--model 'sonnet' --effort 'medium'"))
        val write = HeadlessAgent.command("claude-code", role(AgentRoles.IMPLEMENTADOR), "faça isto", null)!!
        assertTrue(write.contains("env IS_SANDBOX=1 claude -p"))
        assertTrue(write.contains("--dangerously-skip-permissions"))
        assertTrue(write.contains("--model 'sonnet' --effort 'low'"))
    }

    @Test
    fun opencodeUsaConfigDeLeituraSoNosPapeisDeLeituraEPapeisNoPrompt() {
        val planner = role(AgentRoles.PLANEJADOR)
        val read = HeadlessAgent.command(
            "opencode", planner, "planeje", "/root/.config/opencode/jangada-leitura.json",
        )!!
        assertTrue(read.contains("OPENCODE_CONFIG='/root/.config/opencode/jangada-leitura.json'"))
        assertTrue(read.contains("opencode run --standalone"))
        assertTrue(read.contains("--format json"))
        assertTrue(!read.contains("--auto"))
        assertTrue(read.contains(planner.prompt))
        assertTrue(read.contains("planeje"))
        val impl = role(AgentRoles.IMPLEMENTADOR)
        val write = HeadlessAgent.command("opencode", impl, "faça", null)!!
        assertTrue(write.contains("--auto"))
        assertTrue(!write.contains("OPENCODE_CONFIG"))
        assertTrue(write.contains("--model 'opencode-go/deepseek-v4.1-flash'"))
        assertTrue(write.contains(impl.prompt))
        assertTrue(write.contains("faça"))
        val freeRead = HeadlessAgent.command(
            "opencode", role(AgentRoles.REVISOR), "revise", "/root/.config/opencode/jangada-leitura.json",
            openCodeModel = "opencode/beam-free",
        )!!
        assertTrue(freeRead.contains("--model 'opencode/beam-free'"))
    }

    @Test
    fun agyUsaOModoDoPapelEInstrucaoDoPapel() {
        val reviewer = role(AgentRoles.REVISOR)
        val read = HeadlessAgent.command("antigravity", reviewer, "revise", null)!!
        assertTrue(read.startsWith("timeout -k 5 300 agy --mode plan --model 'gemini-4-neon-high' -p "))
        assertTrue(read.contains(reviewer.prompt))
        assertTrue(read.contains("revise"))
        val impl = role(AgentRoles.IMPLEMENTADOR)
        val writeImpl = HeadlessAgent.command("antigravity", impl, "implemente", null)!!
        assertTrue(writeImpl.contains("agy --mode auto --dangerously-skip-permissions --model 'gemini-4-hydrogen-low' -p "))
        val orch = role(AgentRoles.ORQUESTRADOR)
        val write = HeadlessAgent.command("antigravity", orch, "faça", null)!!
        assertTrue(write.contains("agy --mode auto --dangerously-skip-permissions --model 'gemini-4-neon-medium' -p "))
        assertTrue(write.contains(orch.prompt))
        assertTrue(write.contains("faça"))
    }

    @Test
    fun agyComEconomiaMantemOEsforcoDoPapelEUsaVariaveisDeCorte() {
        val reviewer = role(AgentRoles.REVISOR)
        val read = HeadlessAgent.command("antigravity", reviewer, "revise", null, agyEconomy = true)!!
        assertTrue(read.startsWith(AgyEconomy.envPrefix()))
        assertTrue(read.contains("timeout -k 5 300 agy --mode plan --model 'gemini-4-neon-high' -p "))
        assertTrue(read.contains(reviewer.prompt))
        assertTrue(read.contains("revise"))
        val impl = role(AgentRoles.IMPLEMENTADOR)
        val write = HeadlessAgent.command("antigravity", impl, "implemente", null, agyEconomy = true)!!
        assertTrue(write.startsWith(AgyEconomy.envPrefix()))
        assertTrue(write.contains("agy --mode auto --dangerously-skip-permissions --model 'gemini-4-hydrogen-low' -p "))
        val plain = HeadlessAgent.command("antigravity", reviewer, "revise", null)!!
        assertTrue(!plain.contains("AGY_CLI_AUTO_COMPACT_OVERRIDE"))
    }

    @Test
    fun agenteDesconhecidoNaoTemChamada() {
        assertNull(HeadlessAgent.command("freebuff", role(AgentRoles.REVISOR), "x", null))
    }

    @Test
    fun commandCodeUsaModoLeituraYoloLimiteDeTurnosEOverrideDeModelo() {
        assertTrue("command-code" in HeadlessAgent.AGENTS)
        val reviewer = role(AgentRoles.REVISOR)
        val read = HeadlessAgent.command("command-code", reviewer, "revise isto", null)!!
        assertTrue(read.contains("cmd -p"))
        assertTrue(read.contains("--output-format text"))
        assertTrue(read.contains("--no-session"))
        assertTrue(read.contains("--skip-onboarding"))
        assertTrue(read.contains("--max-turns 25"))
        assertTrue(read.contains("--permission-mode plan"))
        assertFalse(read.contains("--yolo"))
        assertTrue(read.contains("--model 'deepseek/deepseek-v4-pro'"))
        assertFalse(read.contains("--effort"))
        assertTrue(read.contains(reviewer.prompt))
        assertTrue(read.contains("revise isto"))

        val impl = role(AgentRoles.IMPLEMENTADOR)
        val write = HeadlessAgent.command("command-code", impl, "faça isto", null)!!
        assertTrue(write.contains("--yolo"))
        assertFalse(write.contains("--permission-mode plan"))
        assertTrue(write.contains("--model 'deepseek/deepseek-v4.1-flash'"))
        assertTrue(write.contains("--effort 'low'"))

        val freeOverride = HeadlessAgent.command(
            "command-code", impl, "faça isto", null,
            commandCodeModel = "recursive/flint-v1.1:free",
        )!!
        assertTrue(freeOverride.contains("--model 'recursive/flint-v1.1:free'"))
        assertFalse(freeOverride.contains("--effort"))
    }

    @Test
    fun codexUsaModeloEsforcoESandboxDoPapel() {
        for (readRole in listOf(AgentRoles.REVISOR, AgentRoles.PLANEJADOR)) {
            val read = HeadlessAgent.command("codex", role(readRole), "revise", null)!!
            assertTrue(read.contains("codex sandbox -c 'sandbox_mode=\"read-only\"'"))
            assertTrue(read.contains("codex exec --json --ephemeral --skip-git-repo-check --no-subagents --disable fast_mode --verbosity low --reasoning-summary none --sandbox read-only"))
            assertTrue(read.contains("--sandbox read-only --ignore-user-config"))
            assertTrue(read.contains("--model 'gpt-6.2-sol' --effort 'medium'"))
            assertTrue(read.contains(role(readRole).prompt))
        }
        val write = HeadlessAgent.command("codex", role(AgentRoles.IMPLEMENTADOR), "faça", null)!!
        assertTrue(write.contains("codex sandbox -c 'sandbox_mode=\"workspace-write\"'"))
        assertTrue(write.contains("--sandbox workspace-write -c 'approval_policy=\"never\"'"))
        assertTrue(write.contains("--model 'gpt-6.2-sol' --effort 'medium'"))
        val orch = HeadlessAgent.command("codex", role(AgentRoles.ORQUESTRADOR), "coordene", null)!!
        assertTrue(orch.contains("--model 'gpt-6.3-astra' --effort 'medium'"))
        assertTrue(orch.contains("--no-subagents --disable fast_mode --verbosity low --reasoning-summary none"))
    }

    @Test
    fun codexIgnoraProgressoEDevolveUltimaMensagem() {
        val collector = HeadlessAgent.OutputCollector("codex", limit = 12)
        collector.accept("loading")
        collector.accept("""{"type":"item.completed","item":{"type":"agent_message","text":"${"x".repeat(20)}"}}""")
        collector.accept("""{"type":"item.completed","item":{"type":"command_execution","aggregated_output":"ignored"}}""")
        collector.accept("""{"type":"item.completed","item":{"type":"agent_message","text":"final"}}""")
        collector.accept("""{"type":"turn.completed","usage":{"input_tokens":60}}""")
        assertEquals("final", collector.finish())
    }

    @Test
    fun codexNaoReportaSucessoAposFalha() {
        val result = HeadlessAgent.runWith(
            agentId = "codex",
            role = role(AgentRoles.REVISOR),
            cwd = "/root/projetos",
            prompt = "revise",
            texts = { _, _ -> "erro" },
            readOnlyConfig = { null },
        ) { _, _, onLine ->
            onLine("""{"type":"item.completed","item":{"type":"agent_message","text":"analisando"}}""")
            onLine("""{"type":"turn.failed","error":{"message":"modelo indisponível"}}""")
            1
        }
        assertFalse(result.ok)
        assertEquals("modelo indisponível", result.text)
    }

    @Test
    fun textoDoOpenCodeJuntSoAsPartesDeTexto() {
        val raw = """
            {"type":"step_start","part":{"type":"step-start"}}
            {"type":"text","part":{"type":"text","text":"primeira"}}
            {"type":"tool","part":{"type":"tool"}}
            {"type":"text","part":{"type":"text","text":" segunda"}}
        """.trimIndent()
        assertEquals("primeira segunda", HeadlessAgent.openCodeText(raw))
    }

    @Test
    fun opencodeExtraiTextoMesmoDepoisDeMaisDe64KbDeEventos() {
        val bigToolLine = """{"type":"tool","part":{"type":"tool","output":"${"x".repeat(600)}"}}"""
        val result = HeadlessAgent.runWith(
            agentId = "opencode",
            role = role(AgentRoles.REVISOR),
            cwd = "/root/projetos",
            prompt = "revise",
            texts = { _, _ -> "erro" },
            readOnlyConfig = { "/root/.config/opencode/jangada-leitura.json" },
        ) { _, _, onLine ->
            repeat(200) { onLine(bigToolLine) }
            onLine("""{"type":"text","part":{"type":"text","text":"resposta final"}}""")
            0
        }
        assertTrue(result.ok)
        assertEquals("resposta final", result.text)
    }

    @Test
    fun saidaDeTextoAcimaDoLimiteECortadaEm64Kb() {
        val line = "a".repeat(5_000)
        val result = HeadlessAgent.runWith(
            agentId = "claude-code",
            role = role(AgentRoles.REVISOR),
            cwd = "/root/projetos",
            prompt = "revise",
            texts = { _, _ -> "erro" },
            readOnlyConfig = { null },
        ) { _, _, onLine ->
            repeat(20) { onLine(line) }
            0
        }
        assertTrue(result.ok)
        assertEquals(HeadlessAgent.MAX_OUTPUT, result.text.length)
    }

    @Test
    fun stopAllEncerraProcessoRegistrado() {
        assumeTrue(File("/bin/sh").canExecute())
        val started = CountDownLatch(1)
        val done = CountDownLatch(1)
        var startedProcess: Process? = null
        var callbackProcess: Process? = null

        val worker = thread(isDaemon = true) {
            HeadlessAgent.runWith(
                agentId = "claude-code",
                role = role(AgentRoles.REVISOR),
                cwd = "/root/projetos",
                prompt = "revise",
                onStart = { callbackProcess = it },
                texts = { _, _ -> "erro" },
                readOnlyConfig = { null },
            ) { _, onStart, _ ->
                val proc = ProcessBuilder("/bin/sh", "-c", "sleep 30").start()
                startedProcess = proc
                onStart(proc)
                started.countDown()
                proc.waitFor()
            }
            done.countDown()
        }

        assertTrue(started.await(5, TimeUnit.SECONDS))
        assertTrue(callbackProcess === startedProcess)
        HeadlessAgent.stopAll()
        assertTrue("processo não encerrou com stopAll", startedProcess!!.waitFor(5, TimeUnit.SECONDS))
        assertFalse(startedProcess!!.isAlive)
        assertTrue(done.await(5, TimeUnit.SECONDS))
        worker.join(2_000)
    }

    @Test
    fun overrideDeModeloDoUsuarioVenceEOmiteEsforco() {
        val aux = role(AgentRoles.AUXILIAR)
        val defaultCmd = HeadlessAgent.command("claude-code", aux, "resuma logs", null)!!
        assertTrue(defaultCmd.contains("--permission-mode plan"))
        assertTrue(defaultCmd.contains("--model 'haiku' --effort 'low'"))

        val overrideClaude = HeadlessAgent.command("claude-code", aux, "resuma logs", null, modelOverride = "opus")!!
        assertTrue(overrideClaude.contains("--model 'opus'"))
        assertFalse(overrideClaude.contains("--effort"))

        val overrideCodex = HeadlessAgent.command("codex", role(AgentRoles.REVISOR), "revise", null, modelOverride = "gpt-6.3-astra")!!
        assertTrue(overrideCodex.contains("--model 'gpt-6.3-astra'"))
        assertFalse(overrideCodex.contains("--effort"))

        val overrideAgy = HeadlessAgent.command("antigravity", role(AgentRoles.REVISOR), "revise", null, modelOverride = "gemini-4-hydrogen-low")!!
        assertTrue(overrideAgy.contains("--model 'gemini-4-hydrogen-low'"))

        assertEquals("custom/m", HeadlessAgent.resolveModel("opencode", aux, openCodeModel = "opencode/beam-free", modelOverride = "custom/m"))
    }

    @Test
    fun claudeAgyECommandCodeFalhamQuandoCodigoNaoEZeroMesmoComTexto() {
        val cases = listOf(
            "claude-code" to "Error: HTTP 429 rate limit exceeded",
            "antigravity" to "Individual quota reached (RESOURCE_EXHAUSTED)",
            "command-code" to "Error: insufficient credits for model",
        )
        for ((agentId, errorLine) in cases) {
            val result = HeadlessAgent.runWith(
                agentId = agentId,
                role = role(AgentRoles.REVISOR),
                cwd = "/root/projetos",
                prompt = "revise",
                texts = { _, _ -> "erro generico" },
                readOnlyConfig = { null },
            ) { _, _, onLine ->
                onLine(errorLine)
                1
            }
            assertFalse("$agentId deveria falhar com código != 0", result.ok)
            assertEquals(errorLine, result.text)
            assertTrue("$agentId deveria disparar detecção de cota", AgentEcosystem.isRateLimitFailure(result.text))
        }
    }

    @Test
    fun opencodeCapturaErroJsonEStderrQuandoFalha() {
        val jsonError = HeadlessAgent.runWith(
            agentId = "opencode",
            role = role(AgentRoles.REVISOR),
            cwd = "/root/projetos",
            prompt = "revise",
            texts = { _, _ -> "erro generico" },
            readOnlyConfig = { "/root/.config/opencode/jangada-leitura.json" },
        ) { _, _, onLine ->
            onLine("""{"type":"text","part":{"type":"text","text":"parcial"}}""")
            onLine("""{"type":"error","error":{"name":"provider.free-limit","data":{"message":"Free usage limit reached"}}}""")
            1
        }
        assertFalse(jsonError.ok)
        assertEquals("Free usage limit reached", jsonError.text)
        assertTrue(AgentEcosystem.isRateLimitFailure(jsonError.text))

        val zeroExitJsonError = HeadlessAgent.runWith(
            agentId = "opencode",
            role = role(AgentRoles.REVISOR),
            cwd = "/root/projetos",
            prompt = "revise",
            texts = { _, _ -> "erro generico" },
            readOnlyConfig = { "/root/.config/opencode/jangada-leitura.json" },
        ) { _, _, onLine ->
            onLine("""{"type":"error","error":{"message":"Quota exceeded"}}""")
            0
        }
        assertFalse(zeroExitJsonError.ok)
        assertEquals("Quota exceeded", zeroExitJsonError.text)
        assertTrue(AgentEcosystem.isRateLimitFailure(zeroExitJsonError.text))

        val stderrError = HeadlessAgent.runWith(
            agentId = "opencode",
            role = role(AgentRoles.REVISOR),
            cwd = "/root/projetos",
            prompt = "revise",
            texts = { _, _ -> "erro generico" },
            readOnlyConfig = { "/root/.config/opencode/jangada-leitura.json" },
        ) { _, _, onLine ->
            onLine("Error: 429 Too Many Requests")
            1
        }
        assertFalse(stderrError.ok)
        assertEquals("Error: 429 Too Many Requests", stderrError.text)
        assertTrue(AgentEcosystem.isRateLimitFailure(stderrError.text))
    }

    @Test
    fun codexCapturaStderrQuandoFalhaSemEventoJson() {
        val result = HeadlessAgent.runWith(
            agentId = "codex",
            role = role(AgentRoles.REVISOR),
            cwd = "/root/projetos",
            prompt = "revise",
            texts = { _, _ -> "erro generico" },
            readOnlyConfig = { null },
        ) { _, _, onLine ->
            onLine("Error: insufficient_quota")
            1
        }
        assertFalse(result.ok)
        assertEquals("Error: insufficient_quota", result.text)
        assertTrue(AgentEcosystem.isRateLimitFailure(result.text))
    }

    @Test
    fun preservaErroNoFinalDeStderrESaidaLonga() {
        val opencodeTail = HeadlessAgent.runWith(
            agentId = "opencode",
            role = role(AgentRoles.REVISOR),
            cwd = "/root/projetos",
            prompt = "revise",
            texts = { _, _ -> "erro generico" },
            readOnlyConfig = { "/root/.config/opencode/jangada-leitura.json" },
        ) { _, _, onLine ->
            repeat(80) { onLine("warn: " + "w".repeat(100)) }
            onLine("Error: HTTP 429 Too Many Requests")
            1
        }
        assertFalse(opencodeTail.ok)
        assertTrue(opencodeTail.text.endsWith("Error: HTTP 429 Too Many Requests"))
        assertTrue(AgentEcosystem.isRateLimitFailure(opencodeTail.text))

        val claudeTail = HeadlessAgent.runWith(
            agentId = "claude-code",
            role = role(AgentRoles.REVISOR),
            cwd = "/root/projetos",
            prompt = "revise",
            texts = { _, _ -> "erro generico" },
            readOnlyConfig = { null },
        ) { _, _, onLine ->
            repeat(20) { onLine("a".repeat(5_000)) }
            onLine("Error: credit balance is too low")
            1
        }
        assertFalse(claudeTail.ok)
        assertTrue(claudeTail.text.endsWith("Error: credit balance is too low"))
        assertTrue(AgentEcosystem.isRateLimitFailure(claudeTail.text))
    }

    @Test
    fun scriptAplicaPrioridadeOomEProfundidade() {
        var capturedScript = ""
        val result = HeadlessAgent.runWith(
            agentId = "claude-code",
            role = role(AgentRoles.AUXILIAR),
            cwd = "/root/projetos/app",
            prompt = "resuma",
            texts = { _, _ -> "erro" },
            readOnlyConfig = { null },
        ) { script, _, onLine ->
            capturedScript = script
            onLine("ok")
            0
        }
        assertTrue(result.ok)
        assertTrue(capturedScript.contains("echo 1000 > /proc/self/oom_score_adj"))
        assertTrue(capturedScript.contains("export JANGADA_CALL_DEPTH=1"))
    }

    @Test
    fun limpaCodigosAnsi() {
        assertEquals("ok", HeadlessAgent.clean("\u001B[0m\nok\n"))
    }
}
