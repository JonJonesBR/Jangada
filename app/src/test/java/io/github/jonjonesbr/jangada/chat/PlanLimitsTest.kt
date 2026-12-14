package io.github.jonjonesbr.jangada.chat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.time.Instant

class PlanLimitsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val agora = 1793800000000L

    /** Exemplo real do rate_limit_event do Claude Code. */
    private val exemploClaude = """
        {"status":"allowed_warning","resetsAt":1793862000,"rateLimitType":"seven_day","utilization":0.88,
         "overageStatus":"rejected","isUsingOverage":false,"surpassedThreshold":0.75,
         "unifiedWindows":{"five_hour":{"utilization":0.44,"resetsAt":1793841000,"status":"allowed"},
         "seven_day":{"utilization":0.88,"resetsAt":1793862000,"status":"allowed_warning","surpassedThreshold":0.75}},
         "overageEnabled":true}
    """.trimIndent()

    /** Formato do opencode (packages/schema/src/usage-limits.ts); sem login no console, data é null (conferido na 2.2.7). */
    @Test
    fun limitesDoOpenCodeGo() {
        val now = 1_700_000_000_000L
        val json = """bash: no job control in this shell
{"location":{"directory":"/root"},"data":{"workspace":{"id":"wrk_1","usageURL":"https://opencode.ai/wrk_1/activity/overview"},
"go":{"rolling":{"percent":42.4,"limited":false,"resetsAt":1700003600000},
"weekly":{"percent":80,"limited":false,"resetsAt":1700500000000},
"monthly":{"percent":10,"limited":true,"resetsAt":1702000000000}},"budgets":[]}}"""
        val limits = PlanLimitsParser.fromOpenCodeUsage(json, now)!!
        assertEquals(
            listOf(
                LimitWindow(LimitWindow.Kind.FIVE_HOUR, 42, 1700003600000L),
                LimitWindow(LimitWindow.Kind.WEEKLY, 80, 1700500000000L),
                // Limitado conta como cheio.
                LimitWindow(LimitWindow.Kind.MONTHLY, 100, 1702000000000L),
            ),
            limits.windows,
        )
        assertEquals(now, limits.updatedAtMs)
        assertNull(PlanLimitsParser.fromOpenCodeUsage("""{"location":{"directory":"/tmp"},"data":null}""", now))
        assertNull(PlanLimitsParser.fromOpenCodeUsage("""{"location":{},"data":{"workspace":{"id":"w"},"budgets":[]}}""", now))
        assertNull(PlanLimitsParser.fromOpenCodeUsage("{}", now))
        assertNull(PlanLimitsParser.fromOpenCodeUsage("erro", now))
        assertNull(PlanLimitsParser.fromOpenCodeUsage("{quebrado", now))
    }

    /**
     * Resposta da API do Go (`GET https://opencode.ai/zen/go/v1/usage`, com a chave Go do opencode):
     * `percent`, `status` e `resetsAt` em ISO.
     */
    @Test
    fun openCodeGoDireto() {
        val texto = """curl: (0) ""
{"usage":{"rolling":{"status":"ok","percent":9,"resetsAt":"2026-11-24T14:00:00Z"},
"weekly":{"status":"ok","percent":9,"resetsAt":"2026-11-30T00:00:00Z"},
"monthly":{"status":"rate-limited","percent":80,"resetsAt":"2026-12-01T00:00:00Z"}}}"""
        val limits = PlanLimitsParser.fromOpenCodeGoUsage(texto, agora)!!
        assertEquals(agora, limits.updatedAtMs)
        assertEquals(
            listOf(
                LimitWindow(LimitWindow.Kind.FIVE_HOUR, 9, Instant.parse("2026-11-24T14:00:00Z").toEpochMilli()),
                LimitWindow(LimitWindow.Kind.WEEKLY, 9, Instant.parse("2026-11-30T00:00:00Z").toEpochMilli()),
                // "rate-limited" conta como cheio, mesmo com percent menor.
                LimitWindow(LimitWindow.Kind.MONTHLY, 100, Instant.parse("2026-12-01T00:00:00Z").toEpochMilli()),
            ),
            limits.windows,
        )
        // Lixo antes do JSON (curl/bash) é aceito; sem `usage` ou JSON quebrado: null.
        assertEquals(3, PlanLimitsParser.fromOpenCodeGoUsage("bash: no job control\n$texto", agora)!!.windows.size)
        assertNull(PlanLimitsParser.fromOpenCodeGoUsage("", agora))
        assertNull(PlanLimitsParser.fromOpenCodeGoUsage("erro de rede", agora))
        assertNull(PlanLimitsParser.fromOpenCodeGoUsage("""{"usage":null}""", agora))
        assertNull(PlanLimitsParser.fromOpenCodeGoUsage("""{"usage":{}}""", agora))
    }

    /** Resposta real de `GET https://api.commandcode.ai/alpha/billing/credits` (29/11/2026). */
    @Test
    fun commandCodeLeCotaDoPlano() {
        val texto = """curl: (0) ""
{"credits":{"belowThreshold":false,"creditThreshold":0,"monthlyCredits":9.917396032,"purchasedCredits":0,
"freeCredits":0},"windowLimits":{"limited":true,"exceeded":null,
"fiveHour":{"used":0.082603968,"cap":3,"exceeded":false,"resetAt":1795991488728},
"weekly":{"used":0.082603968,"cap":6,"exceeded":false,"resetAt":1796578288728}},
"sandboxAccess":false,"sandboxMinutes":null}"""
        val limits = PlanLimitsParser.fromCommandCodeCredits(texto, agora)!!
        assertEquals(agora, limits.updatedAtMs)
        assertEquals(
            listOf(
                LimitWindow(LimitWindow.Kind.FIVE_HOUR, 3, 1795991488728L),
                LimitWindow(LimitWindow.Kind.WEEKLY, 1, 1796578288728L),
            ),
            limits.windows,
        )
        // Lixo antes do JSON (curl/bash) é aceito; sem windowLimits ou JSON quebrado: null.
        assertNull(PlanLimitsParser.fromCommandCodeCredits("", agora))
        assertNull(PlanLimitsParser.fromCommandCodeCredits("erro de rede", agora))
        assertNull(PlanLimitsParser.fromCommandCodeCredits("""{"credits":{"monthlyCredits":5}}""", agora))
        assertNull(PlanLimitsParser.fromCommandCodeCredits("""{"windowLimits":{}}""", agora))
    }

    /** Janelas folgadas, mas saldo de créditos quase zerado (resposta real de 14/12/2026): a API recusa. */
    @Test
    fun commandCodeSemCreditosApareceCheio() {
        val texto = """{"credits":{"belowThreshold":false,"creditThreshold":0,"monthlyCredits":0.0987,"purchasedCredits":0,"freeCredits":0},
"windowLimits":{"fiveHour":{"used":1.2,"cap":3,"exceeded":false,"resetAt":1797272059660},
"weekly":{"used":1.2,"cap":6,"exceeded":false,"resetAt":1797858859660}}}"""
        val limits = PlanLimitsParser.fromCommandCodeCredits(texto, agora)!!
        assertEquals(LimitWindow(LimitWindow.Kind.OTHER, 100, null, "créditos"), limits.windows.last())
        assertEquals(3, limits.windows.size)
    }

    @Test
    fun commandCodeExceededContaComoCheioESemHorario() {
        val texto = """{"windowLimits":{"fiveHour":{"used":3,"cap":3,"exceeded":true}}}"""
        val limits = PlanLimitsParser.fromCommandCodeCredits(texto, agora)!!
        assertEquals(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 100, null), limits.windows.single())
        // cap ausente ou zero não gera janela.
        assertNull(
            PlanLimitsParser.fromCommandCodeCredits("""{"windowLimits":{"fiveHour":{"used":1,"cap":0}}}""", agora),
        )
    }

    /** Sem `resetsAt` (campo ausente), a janela vale sem horário de renovação. */
    @Test
    fun openCodeGoSemHorarioDeRenovacao() {
        val limits = PlanLimitsParser.fromOpenCodeGoUsage("""{"usage":{"rolling":{"status":"ok","percent":5}}}""", agora)!!
        assertEquals(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 5, null), limits.windows.single())
    }

    /** Budget do console (gasto mensal do Zen): vira a janela mensal "Zen", com o maior percentual gasto. */
    @Test
    fun openCodeBudgetDoConsole() {
        val json = """{"location":{},"data":{"budgets":[
            {"limit":10,"spent":8.5,"resetsAt":1702000000000},
            {"limit":0,"spent":5,"resetsAt":1702000000000},
            {"limit":20,"spent":2,"resetsAt":1703000000000}]}}"""
        val limits = PlanLimitsParser.fromOpenCodeUsage(json, agora)!!
        assertEquals(listOf(LimitWindow(LimitWindow.Kind.MONTHLY, 85, 1702000000000L, "Zen")), limits.windows)
        // Budget sem limite válido não gera janela.
        assertNull(
            PlanLimitsParser.fromOpenCodeUsage(
                """{"data":{"budgets":[{"limit":0,"spent":5,"resetsAt":1702000000000}]}}""",
                agora,
            ),
        )
        assertNull(PlanLimitsParser.fromOpenCodeUsage("""{"data":{"budgets":[{"spent":5}]}}""", agora))
    }

    @Test
    fun claudeExemploReal() {
        val limits = PlanLimitsParser.fromClaude(JSONObject(exemploClaude), agora)!!
        assertEquals(agora, limits.updatedAtMs)
        assertEquals(2, limits.windows.size)
        val cinco = limits.windows[0]
        assertEquals(LimitWindow.Kind.FIVE_HOUR, cinco.kind)
        assertEquals(44, cinco.usedPercent)
        assertEquals(1793841000000L, cinco.resetsAtMs)
        val semanal = limits.windows[1]
        assertEquals(LimitWindow.Kind.WEEKLY, semanal.kind)
        assertEquals(88, semanal.usedPercent)
        assertEquals(1793862000000L, semanal.resetsAtMs)
    }

    @Test
    fun claudeSemUnifiedWindowsUsaOTopo() {
        val info = JSONObject("""{"rateLimitType":"five_hour","utilization":0.3,"resetsAt":1793841000}""")
        val limits = PlanLimitsParser.fromClaude(info, agora)!!
        assertEquals(1, limits.windows.size)
        assertEquals(LimitWindow.Kind.FIVE_HOUR, limits.windows[0].kind)
        assertEquals(30, limits.windows[0].usedPercent)
        assertEquals(1793841000000L, limits.windows[0].resetsAtMs)
    }

    @Test
    fun claudeChaveExtraVaiParaOutras() {
        val info = JSONObject(
            """{"unifiedWindows":{"seven_day_opus":{"utilization":0.5,"resetsAt":1793862000},
               "five_hour":{"utilization":0.1,"resetsAt":1793841000}}}""",
        )
        val limits = PlanLimitsParser.fromClaude(info, agora)!!
        assertEquals(listOf(LimitWindow.Kind.FIVE_HOUR, LimitWindow.Kind.OTHER), limits.windows.map { it.kind })
        assertEquals("seven_day_opus", limits.windows[1].label)
        assertEquals(50, limits.windows[1].usedPercent)
    }

    @Test
    fun semDadosViraNull() {
        assertNull(PlanLimitsParser.fromClaude(JSONObject("{}"), agora))
        assertNull(PlanLimitsParser.fromCodexLine("isto não é json rate_limits", agora))
        assertNull(PlanLimitsParser.fromCodexLine("""{"payload":{"rate_limits":null}}""", agora))
        assertNull(PlanLimitsParser.fromJson("{não é json"))
        assertNull(PlanLimitsParser.fromJson(null))
    }

    @Test
    fun codexComResetsAt() {
        val line = """{"timestamp":"2026-11-04T21:10:00.000Z","type":"event_msg","payload":{"type":"token_count",
            "info":{"total_token_usage":{}},"rate_limits":{"primary":{"used_percent":12.0,"window_minutes":300,
            "resets_at":1793841000},"secondary":{"used_percent":40.5,"window_minutes":10080,"resets_at":1793862000}}}}"""
        val limits = PlanLimitsParser.fromCodexLine(line, agora)!!
        assertEquals(listOf(LimitWindow.Kind.FIVE_HOUR, LimitWindow.Kind.WEEKLY), limits.windows.map { it.kind })
        assertEquals(12, limits.windows[0].usedPercent)
        assertEquals(1793841000000L, limits.windows[0].resetsAtMs)
        assertEquals(41, limits.windows[1].usedPercent)
        assertEquals(1793862000000L, limits.windows[1].resetsAtMs)
    }

    @Test
    fun codexComResetsInSecondsRelativoAoTimestamp() {
        val line = """{"timestamp":"2026-11-04T21:10:00.000Z","payload":{"rate_limits":{"primary":{"used_percent":5.0,
            "window_minutes":300,"resets_in_seconds":3600}}}}"""
        val limits = PlanLimitsParser.fromCodexLine(line, agora)!!
        val linhaMs = Instant.parse("2026-11-04T21:10:00.000Z").toEpochMilli()
        assertEquals(linhaMs + 3_600_000L, limits.windows[0].resetsAtMs)
    }

    @Test
    fun codexClassificaJanelasNasBordas() {
        val line = """{"payload":{"rate_limits":{"primary":{"used_percent":1.0,"window_minutes":299},
            "secondary":{"used_percent":2.0,"window_minutes":10079}}}}"""
        val limits = PlanLimitsParser.fromCodexLine(line, agora)!!
        assertEquals(LimitWindow.Kind.FIVE_HOUR, limits.windows[0].kind)
        assertEquals(LimitWindow.Kind.WEEKLY, limits.windows[1].kind)
    }

    @Test
    fun codexOutraJanelaGuardaOsMinutos() {
        val line = """{"payload":{"rate_limits":{"primary":{"used_percent":7.0,"window_minutes":2880}}}}"""
        val limits = PlanLimitsParser.fromCodexLine(line, agora)!!
        assertEquals(LimitWindow.Kind.OTHER, limits.windows[0].kind)
        assertEquals("2880 min", limits.windows[0].label)
    }

    /*
     * Formato real que o Codex grava nos rollouts (~/.codex/sessions/AAAA/MM/DD/rollout-*.jsonl),
     * conferido no código-fonte do openai/codex:
     * - codex-rs/protocol/src/protocol.rs: TokenCountEvent, RateLimitSnapshot, RateLimitWindow, CreditsSnapshot;
     * - codex-rs/history/src/rollout_payload.rs: a linha é {"timestamp", "type": "event_msg", "payload": EventMsg};
     * - codex-rs/rollout/src/policy.rs: EventMsg::TokenCount é gravado.
     * "normal_model_slug" fica de fora porque é omitido quando None (como o próprio Codex faz).
     */
    @Test
    fun codexFormatoRealComDuasJanelas() {
        val line = linhaCodexReal(
            primary = """{"used_percent":37.5,"window_minutes":300,"resets_at":1793841000}""",
            secondary = """{"used_percent":12.0,"window_minutes":10080,"resets_at":1793862000}""",
        )
        val limits = PlanLimitsParser.fromCodexLine(line, agora)!!
        assertEquals(Instant.parse("2026-11-04T21:10:00.000Z").toEpochMilli(), limits.updatedAtMs)
        assertEquals(listOf(LimitWindow.Kind.FIVE_HOUR, LimitWindow.Kind.WEEKLY), limits.windows.map { it.kind })
        assertEquals(38, limits.windows[0].usedPercent)
        assertEquals(1793841000000L, limits.windows[0].resetsAtMs)
        assertEquals(12, limits.windows[1].usedPercent)
        assertEquals(1793862000000L, limits.windows[1].resetsAtMs)
    }

    @Test
    fun codexFormatoRealSemResetsAtFicaSemHorario() {
        val line = linhaCodexReal(
            primary = """{"used_percent":37.5,"window_minutes":300,"resets_at":null}""",
            secondary = "null",
        )
        val limits = PlanLimitsParser.fromCodexLine(line, agora)!!
        assertEquals(1, limits.windows.size)
        assertEquals(LimitWindow.Kind.FIVE_HOUR, limits.windows[0].kind)
        assertEquals(38, limits.windows[0].usedPercent)
        assertNull(limits.windows[0].resetsAtMs)
    }

    @Test
    fun codexFormatoRealJanelaSemMinutosEIgnorada() {
        val line = linhaCodexReal(
            primary = """{"used_percent":37.5,"window_minutes":null,"resets_at":1793841000}""",
            secondary = """{"used_percent":12.0,"window_minutes":10080,"resets_at":1793862000}""",
        )
        val limits = PlanLimitsParser.fromCodexLine(line, agora)!!
        assertEquals(listOf(LimitWindow.Kind.WEEKLY), limits.windows.map { it.kind })
        assertEquals(12, limits.windows[0].usedPercent)
    }

    @Test
    fun codexFormatoRealSemJanelasViraNull() {
        assertNull(PlanLimitsParser.fromCodexLine(linhaCodexReal(primary = "null", secondary = "null"), agora))
    }

    @Test
    fun codexFormatoRealLimiteAtingidoDa100Porcento() {
        val line = linhaCodexReal(
            primary = """{"used_percent":100.0,"window_minutes":300,"resets_at":1793841000}""",
            secondary = "null",
            reached = "\"rate_limit_reached\"",
        )
        val limits = PlanLimitsParser.fromCodexLine(line, agora)!!
        assertEquals(LimitWindow.Kind.FIVE_HOUR, limits.windows[0].kind)
        assertEquals(100, limits.windows[0].usedPercent)
    }

    @Test
    fun currentZeraJanelaVencida() {
        val limits = PlanLimits(
            listOf(
                LimitWindow(LimitWindow.Kind.FIVE_HOUR, 70, agora - 1),
                LimitWindow(LimitWindow.Kind.WEEKLY, 50, agora + 1000),
            ),
            agora - 5000,
        )
        val atual = PlanLimitsParser.current(limits, agora)
        assertEquals(0, atual.windows[0].usedPercent)
        assertNull(atual.windows[0].resetsAtMs)
        assertEquals(50, atual.windows[1].usedPercent)
        assertEquals(agora + 1000, atual.windows[1].resetsAtMs)
    }

    @Test
    fun mergeMantemJanelaQueONovoNaoTraz() {
        val velho = PlanLimits(
            listOf(
                LimitWindow(LimitWindow.Kind.FIVE_HOUR, 10, 1L),
                LimitWindow(LimitWindow.Kind.WEEKLY, 60, 2L),
            ),
            agora - 5000,
        )
        val novo = PlanLimits(listOf(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 30, 3L)), agora)
        val junto = PlanLimitsParser.merge(velho, novo)
        assertEquals(agora, junto.updatedAtMs)
        assertEquals(
            listOf(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 30, 3L), LimitWindow(LimitWindow.Kind.WEEKLY, 60, 2L)),
            junto.windows,
        )
    }

    @Test
    fun codexAtualizadoEOHorarioDaLinha() {
        val limits = PlanLimitsParser.fromCodexLine(linhaCodex(5.0), agora)!!
        assertEquals(Instant.parse("2026-11-04T21:10:00.000Z").toEpochMilli(), limits.updatedAtMs)
    }

    @Test
    fun jsonIdaEVolta() {
        val limits = PlanLimits(
            listOf(
                LimitWindow(LimitWindow.Kind.FIVE_HOUR, 44, 1793841000000L),
                LimitWindow(LimitWindow.Kind.OTHER, 3, null, "seven_day_opus"),
            ),
            agora,
        )
        assertEquals(limits, PlanLimitsParser.fromJson(PlanLimitsParser.toJson(limits)))
    }

    @Test
    fun jsonIdaEVoltaComConsumoLocal() {
        val usage = LocalUsage(zenCost = 1.5, freeTokens = 123_456, days = 7, updatedAtMs = agora - 1000)
        val limits = PlanLimits(listOf(LimitWindow(LimitWindow.Kind.MONTHLY, 85, null, "Zen")), agora, usage)
        assertEquals(limits, PlanLimitsParser.fromJson(PlanLimitsParser.toJson(limits)))
        // Só o consumo local (sem janelas) também volta: é o que o chip mostra sem cota publicada.
        val soUso = PlanLimits(emptyList(), agora, usage)
        assertEquals(soUso, PlanLimitsParser.fromJson(PlanLimitsParser.toJson(soUso)))
        // Sem janelas e sem consumo não há o que mostrar.
        assertNull(PlanLimitsParser.fromJson("""{"updatedAtMs":1,"windows":[]}"""))
        assertNull(PlanLimitsParser.fromJson("""{"updatedAtMs":1,"windows":[],"usage":{"updatedAtMs":0}}"""))
        // JSON antigo/corrompido sem "days" usa o padrão de 7 dias.
        val semDias = PlanLimitsParser.fromJson(
            """{"updatedAtMs":1,"windows":[],"usage":{"zenCost":1.0,"freeTokens":0,"updatedAtMs":5}}""",
        )!!
        assertEquals(OpenCodeStats.DAYS, semDias.usage!!.days)
    }

    @Test
    fun mergeMantemConsumoQuandoONovoNaoTraz() {
        val usage = LocalUsage(zenCost = 0.5, freeTokens = 10, days = 7, updatedAtMs = agora)
        val velho = PlanLimits(emptyList(), agora - 1000, usage)
        val novo = PlanLimits(listOf(LimitWindow(LimitWindow.Kind.WEEKLY, 10, null)), agora)
        assertEquals(usage, PlanLimitsParser.merge(velho, novo).usage)
        // Com consumo novo, vale o novo.
        val outro = usage.copy(zenCost = 2.0)
        assertEquals(outro, PlanLimitsParser.merge(velho, novo.copy(usage = outro)).usage)
    }

    @Test
    fun codexAchaORolloutMaisRecenteELaUltimaLinha() {
        val sessions = File(tmp.root, "sessions")
        val dia04 = File(sessions, "2026/11/04").apply { mkdirs() }
        val dia03 = File(sessions, "2026/11/03").apply { mkdirs() }
        File(dia03, "rollout-velho.jsonl").writeText(linhaCodex(12.0))
        File(dia04, "rollout-antigo.jsonl").writeText(linhaCodex(10.0))
        File(dia04, "rollout-novo.jsonl").writeText(
            linhaCodex(20.0) + "\n" + linhaCodex(33.0) + "\n" + """{"type":"event_msg","payload":{"type":"agent_message"}}""" + "\n",
        )
        File(dia04, "rollout-antigo.jsonl").setLastModified(agora - 10_000)
        File(dia04, "rollout-novo.jsonl").setLastModified(agora)

        val limits = CodexLimits.read(sessions, agora)!!
        assertEquals(33, limits.windows[0].usedPercent)
    }

    @Test
    fun codexIgnoraLinkSimbolico() {
        val sessions = File(tmp.root, "sessions")
        val real = File(tmp.root, "fora").apply { mkdirs() }
        File(real, "rollout-fora.jsonl").writeText(linhaCodex(90.0))
        File(sessions, "2026/11/04").apply { mkdirs() }.also {
            File(it, "rollout-ok.jsonl").writeText(linhaCodex(33.0))
        }
        try {
            // Dia mais novo é um link para outra pasta: não pode ser seguido.
            Files.createSymbolicLink(File(sessions, "2026/11/05").toPath(), real.toPath())
        } catch (e: Exception) {
            Assume.assumeNoException("o sistema não deixa criar link simbólico", e)
        }
        assertEquals(true, Files.isSymbolicLink(File(sessions, "2026/11/05").toPath()))

        val limits = CodexLimits.read(sessions, agora)!!
        assertEquals(33, limits.windows[0].usedPercent)
        assertEquals(
            true,
            Files.isRegularFile(File(sessions, "2026/11/04/rollout-ok.jsonl").toPath(), LinkOption.NOFOLLOW_LINKS),
        )
    }

    private fun limite(percent: Int, resets: Long? = 1793862000000L) =
        PlanLimits(listOf(LimitWindow(LimitWindow.Kind.FIVE_HOUR, percent, resets)), agora)

    @Test
    fun avisaQuandoSubiuDeAbaixoDe90() {
        val cruzou = crossedWindows(limite(85), limite(92))
        assertEquals(listOf(92), cruzou.map { it.usedPercent })
    }

    @Test
    fun naoAvisaDeNovoNoMesmoPeriodo() {
        assertEquals(emptyList<LimitWindow>(), crossedWindows(limite(93), limite(95)))
    }

    @Test
    fun avisaDeNovoQuandoRenovou() {
        val cruzou = crossedWindows(limite(95, 1793862000000L), limite(91, 1793880000000L))
        assertEquals(listOf(91), cruzou.map { it.usedPercent })
    }

    @Test
    fun naoAvisaDeNovoComHorarioQueVariaUnsSegundos() {
        // O Codex calcula a renovação a cada linha: o mesmo período chega com segundos de diferença.
        assertEquals(emptyList<LimitWindow>(), crossedWindows(limite(92, 1793862000000L), limite(93, 1793862001500L)))
    }

    @Test
    fun naoAvisaDeNovoSemHorarioDeRenovacao() {
        assertEquals(emptyList<LimitWindow>(), crossedWindows(limite(92, null), limite(95, 1793862000000L)))
    }

    @Test
    fun naoAvisaAbaixoDe90() {
        assertEquals(emptyList<LimitWindow>(), crossedWindows(limite(10), limite(89)))
    }

    @Test
    fun primeiraLeituraAcimaDe90Avisa() {
        assertEquals(listOf(90), crossedWindows(null, limite(90)).map { it.usedPercent })
    }

    /** Saída real do `agy -p /usage` (24/11/2026), com TAB entre as colunas. */
    private val saidaAgy = "Gemini Models\tWeekly Limit Remaining\t76%\t2026-12-01T00:19:22Z\n" +
        "Gemini Models\tFive Hour Limit Remaining\t51%\t2026-11-24T14:17:03Z\n" +
        "Claude and GPT models\tWeekly Limit Remaining\t0%\t2026-11-29T16:29:40Z\n" +
        "Claude and GPT models\tFive Hour Limit Remaining\tdisabled\n"

    private fun ms(iso: String): Long = Instant.parse(iso).toEpochMilli()

    @Test
    fun agyLeSaidaRealSemDuplicarOChip() {
        val limits = PlanLimitsParser.fromAgyUsage(saidaAgy, agora)!!
        assertEquals(agora, limits.updatedAtMs)
        assertEquals(
            listOf(
                LimitWindow(LimitWindow.Kind.FIVE_HOUR, 49, ms("2026-11-24T14:17:03Z")),
                LimitWindow(LimitWindow.Kind.WEEKLY, 24, ms("2026-12-01T00:19:22Z")),
                LimitWindow(LimitWindow.Kind.OTHER, 100, ms("2026-11-29T16:29:40Z"), "Claude/GPT 7d"),
            ),
            limits.windows,
        )
        // Só o grupo Gemini vira chip (o Claude/GPT fica só no painel).
        assertEquals(2, shownLimitWindows(limits).size)
    }

    @Test
    fun agyDisabledNaoGeraJanela() {
        val limits = PlanLimitsParser.fromAgyUsage("Claude and GPT models\tFive Hour Limit Remaining\tdisabled\n", agora)
        assertNull(limits)
    }

    @Test
    fun agyTextoVazioSemTabOuSemLoginViraNull() {
        assertNull(PlanLimitsParser.fromAgyUsage("", agora))
        assertNull(PlanLimitsParser.fromAgyUsage("Gemini Models Weekly Limit Remaining 76%", agora))
        assertNull(PlanLimitsParser.fromAgyUsage("Please log in to Antigravity first.", agora))
        assertNull(PlanLimitsParser.fromAgyUsage("Gemini Models\tWeekly Limit Remaining\tabc%\n", agora))
    }

    @Test
    fun agyAceitaRetornoDeCarroEEspacosExtras() {
        val texto = "  Gemini Models \t Five Hour Limit Remaining  \t 51% \t 2026-11-24T14:17:03Z \r\n" +
            "Gemini Models\tWeekly Limit Remaining\t76%\t2026-12-01T00:19:22Z\r\n"
        val limits = PlanLimitsParser.fromAgyUsage(texto, agora)!!
        assertEquals(listOf(49, 24), limits.windows.map { it.usedPercent })
        assertEquals(ms("2026-11-24T14:17:03Z"), limits.windows[0].resetsAtMs)
    }

    @Test
    fun agyLinhaSemHorarioFicaSemRenovacao() {
        val limits = PlanLimitsParser.fromAgyUsage("Gemini Models\tFive Hour Limit Remaining\t30%\n", agora)!!
        assertEquals(LimitWindow(LimitWindow.Kind.FIVE_HOUR, 70, null), limits.windows.single())
    }

    @Test
    fun agyPercentualForaDe0A100Clampa() {
        // Restante acima de 100 = nada usado; restante negativo = tudo usado.
        val limits = PlanLimitsParser.fromAgyUsage(
            "Gemini Models\tFive Hour Limit Remaining\t150%\nGemini Models\tWeekly Limit Remaining\t-20%\n",
            agora,
        )!!
        assertEquals(listOf(0, 100), limits.windows.map { it.usedPercent })
    }

    @Test
    fun agyZeroRestanteEhCemUsado() {
        val limits = PlanLimitsParser.fromAgyUsage("Claude and GPT models\tWeekly Limit Remaining\t0%\n", agora)!!
        assertEquals(100, limits.windows.single().usedPercent)
        assertEquals("Claude/GPT 7d", limits.windows.single().label)
    }

    @Test
    fun agyOutroGrupoSemClaudeUsaNomeAbreviado() {
        val limits = PlanLimitsParser.fromAgyUsage("Imagen\tFive Hour Limit Remaining\t80%\n", agora)!!
        assertEquals("Imagen 5h", limits.windows.single().label)
        assertEquals(LimitWindow.Kind.OTHER, limits.windows.single().kind)
    }

    @Test
    fun agyAvisoIgnoraJanelaOtherSoNoAgy() {
        val antes = PlanLimits(listOf(LimitWindow(LimitWindow.Kind.OTHER, 50, null, "Claude/GPT 7d")), agora)
        val depois = PlanLimitsParser.fromAgyUsage("Claude and GPT models\tWeekly Limit Remaining\t0%\n", agora)!!
        assertEquals(1, windowsToWarn(antes, depois, agora, dropOther = false).size)
        assertEquals(emptyList<LimitWindow>(), windowsToWarn(antes, depois, agora, dropOther = true))
    }

    @Test
    fun agyAvisoMantemJanelaGeminiMesmoComOtherFora() {
        // Gemini de 5 horas a 95% e Claude/GPT a 100%: só o Gemini avisa no agy.
        val texto = "Gemini Models\tFive Hour Limit Remaining\t5%\t2026-11-24T14:17:03Z\n" +
            "Claude and GPT models\tWeekly Limit Remaining\t0%\t2026-11-29T16:29:40Z\n"
        val depois = PlanLimitsParser.fromAgyUsage(texto, agora)!!
        val avisos = windowsToWarn(null, depois, agora, dropOther = true)
        assertEquals(listOf(LimitWindow.Kind.FIVE_HOUR), avisos.map { it.kind })
    }

    /** Linha de token_count do Codex com todos os campos (ver o comentário acima dos testes "codexFormatoReal"). */
    private fun linhaCodexReal(primary: String, secondary: String, reached: String = "null"): String =
        """{"timestamp":"2026-11-04T21:10:00.000Z","type":"event_msg","payload":{"type":"token_count",""" +
            """"info":{"total_token_usage":{"input_tokens":1200,"cached_input_tokens":300,"output_tokens":450,""" +
            """"reasoning_output_tokens":0,"total_tokens":1650},"last_token_usage":{"input_tokens":400,""" +
            """"cached_input_tokens":100,"output_tokens":150,"reasoning_output_tokens":0,"total_tokens":550},""" +
            """"model_context_window":258400},""" +
            """"rate_limits":{"limit_id":"codex","limit_name":null,"primary":$primary,"secondary":$secondary,""" +
            """"credits":{"has_credits":true,"unlimited":false,"balance":"10"},"individual_limit":null,""" +
            """"spend_control_reached":null,"plan_type":"plus","rate_limit_reached_type":$reached}}}"""

    private fun linhaCodex(usado: Double): String =
        """{"timestamp":"2026-11-04T21:10:00.000Z","payload":{"rate_limits":{"primary":{"used_percent":$usado,"window_minutes":300,"resets_at":1793841000}}}}"""
}
