package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.IdentityHashMap

class ChatUiStateTest {

    private fun seenSet(): MutableSet<ChatItem> = Collections.newSetFromMap(IdentityHashMap())

    private fun permission(id: Int = 1, answered: Boolean = false) =
        ChatItem.Permission(id, "Executar", "rm -rf /tmp/x", emptyList()).apply {
            if (answered) chosen = PermissionOption("allow", "", PermissionOption.Kind.ALLOW_ONCE)
        }

    @Test
    fun claudeLaunchScriptEnvolveComCodeModeQuandoLigado() {
        val base = "cd /root/projetos && claude"
        assertEquals(
            "export CLAUDE_CODE_EXPERIMENTAL_CODE_MODE=1; $base; unset CLAUDE_CODE_EXPERIMENTAL_CODE_MODE",
            claudeLaunchScript(base, withCodeMode = true),
        )
        assertEquals(base, claudeLaunchScript(base, withCodeMode = false))
    }

    @Test
    fun resolveClaudeCodeModeRespeitaLoginESessaoConhecida() {
        // Sem Code Mode (ex.: login) sempre desliga.
        assertFalse(resolveClaudeCodeMode(withCodeMode = false, hasSession = true, codeModeKnown = true, codeModeActive = true, settingCodeMode = true))
        // Sessão com modo conhecido vence o ajuste.
        assertTrue(resolveClaudeCodeMode(withCodeMode = true, hasSession = true, codeModeKnown = true, codeModeActive = true, settingCodeMode = false))
        assertFalse(resolveClaudeCodeMode(withCodeMode = true, hasSession = true, codeModeKnown = true, codeModeActive = false, settingCodeMode = true))
        // Sem sessão ou modo desconhecido segue o ajuste do trabalho.
        assertTrue(resolveClaudeCodeMode(withCodeMode = true, hasSession = false, codeModeKnown = true, codeModeActive = false, settingCodeMode = true))
        assertFalse(resolveClaudeCodeMode(withCodeMode = true, hasSession = true, codeModeKnown = false, codeModeActive = true, settingCodeMode = false))
    }

    @Test
    fun toolMarkCobreTodosOsEstados() {
        assertEquals("…", toolMark(ToolState.PENDING))
        assertEquals("…", toolMark(ToolState.RUNNING))
        assertEquals("✓", toolMark(ToolState.DONE))
        assertEquals("✕", toolMark(ToolState.FAILED))
        assertEquals("–", toolMark(ToolState.CANCELLED))
        assertEquals("–", toolMark(ToolState.REJECTED))

        // Respeita o sinalizador done explícito quando passado pela tela.
        assertEquals("✓", toolMark(ToolState.PENDING, done = true))
        assertEquals("…", toolMark(ToolState.DONE, done = false))
    }

    @Test
    fun shouldConfirmHighRiskExigeMesmoIdDentroDaJanela() {
        // Primeiro toque ou id diferente: não confirma ainda.
        assertFalse(shouldConfirmHighRisk(lastId = null, lastAtMs = 1000L, targetId = "p1", nowMs = 2000L, windowMs = 10_000L))
        assertFalse(shouldConfirmHighRisk(lastId = "p1", lastAtMs = 1000L, targetId = "p2", nowMs = 2000L, windowMs = 10_000L))

        // Segundo toque no mesmo pedido dentro da janela (inclusive em t=0 ou t=lastAtMs): confirma.
        assertTrue(shouldConfirmHighRisk(lastId = "p1", lastAtMs = 0L, targetId = "p1", nowMs = 0L, windowMs = 10_000L))
        assertTrue(shouldConfirmHighRisk(lastId = "p1", lastAtMs = 1000L, targetId = "p1", nowMs = 10_999L, windowMs = 10_000L))

        // No limite exato ou depois dele, ou com janela/tempo inválidos: não confirma.
        assertFalse(shouldConfirmHighRisk(lastId = "p1", lastAtMs = 1000L, targetId = "p1", nowMs = 11_000L, windowMs = 10_000L))
        assertFalse(shouldConfirmHighRisk(lastId = "p1", lastAtMs = 1000L, targetId = "p1", nowMs = 15_000L, windowMs = 10_000L))
        assertFalse(shouldConfirmHighRisk(lastId = "p1", lastAtMs = 2000L, targetId = "p1", nowMs = 1000L, windowMs = 10_000L))
        assertFalse(shouldConfirmHighRisk(lastId = "p1", lastAtMs = -1L, targetId = "p1", nowMs = 1000L, windowMs = 10_000L))
        assertFalse(shouldConfirmHighRisk(lastId = "p1", lastAtMs = 1000L, targetId = "p1", nowMs = 2000L, windowMs = 0L))
    }

    @Test
    fun planAnnouncementsPrimeESegundoPlanoMarcamItensSemAnunciar() {
        val seenPerm = seenSet()
        val seenErr = seenSet()
        val p1 = permission(1)
        val e1 = ChatItem.Info("falhou", isError = true)

        // Primeira leitura (primed = false): não anuncia, mas marca existentes como vistos.
        val first = planAnnouncements(
            lastBusy = true,
            busy = false,
            primed = false,
            resumed = true,
            turnSilenced = false,
            items = listOf(p1, e1),
            seenPermissions = seenPerm,
            seenErrors = seenErr,
        )
        assertFalse(first.nextBusy)
        assertTrue(first.nextPrimed)
        assertFalse(first.announceFinished)
        assertNull(first.error)
        assertNull(first.permission)

        // Em segundo plano (resumed = false): novos itens também são marcados como vistos e não anunciados.
        val p2 = permission(2)
        val e2 = ChatItem.Info("outro erro", isError = true)
        val bg = planAnnouncements(
            lastBusy = true,
            busy = false,
            primed = true,
            resumed = false,
            turnSilenced = false,
            items = listOf(p1, e1, p2, e2),
            seenPermissions = seenPerm,
            seenErrors = seenErr,
        )
        assertFalse(bg.announceFinished)
        assertNull(bg.error)
        assertNull(bg.permission)

        // Ao voltar ao primeiro plano com os mesmos itens, nada antigo é reanunciado.
        val fg = planAnnouncements(
            lastBusy = false,
            busy = false,
            primed = true,
            resumed = true,
            turnSilenced = false,
            items = listOf(p1, e1, p2, e2),
            seenPermissions = seenPerm,
            seenErrors = seenErr,
        )
        assertFalse(fg.announceFinished)
        assertNull(fg.error)
        assertNull(fg.permission)
    }

    @Test
    fun planAnnouncementsSuprimeFimEmErroLoginOuSilenciado() {
        val errorLast = ChatItem.Info("erro", isError = true)
        val loginLast = ChatItem.Login(emptyList())
        val okLast = ChatItem.Assistant("Pronto", streaming = false)

        val comErro = planAnnouncements(
            lastBusy = true, busy = false, primed = true, resumed = true, turnSilenced = false,
            items = listOf(errorLast), seenPermissions = seenSet(), seenErrors = seenSet(),
        )
        assertFalse(comErro.announceFinished)
        assertSame(errorLast, comErro.error)

        val comLogin = planAnnouncements(
            lastBusy = true, busy = false, primed = true, resumed = true, turnSilenced = false,
            items = listOf(loginLast), seenPermissions = seenSet(), seenErrors = seenSet(),
        )
        assertFalse(comLogin.announceFinished)

        val silenciado = planAnnouncements(
            lastBusy = true, busy = false, primed = true, resumed = true, turnSilenced = true,
            items = listOf(okLast), seenPermissions = seenSet(), seenErrors = seenSet(),
        )
        assertFalse(silenciado.announceFinished)

        val normal = planAnnouncements(
            lastBusy = true, busy = false, primed = true, resumed = true, turnSilenced = false,
            items = listOf(ChatItem.Info("aviso", isError = false), okLast),
            seenPermissions = seenSet(), seenErrors = seenSet(),
        )
        assertTrue(normal.announceFinished)
        assertNull(normal.error)
        assertNull(normal.permission)
    }

    @Test
    fun planAnnouncementsEscolhePrimeiroNaoVistoEMarcaTodos() {
        val seenPerm = seenSet()
        val seenErr = seenSet()
        val respondida = permission(1, answered = true)
        val p1 = permission(2)
        val p2 = permission(3)
        val infoNormal = ChatItem.Info("info", isError = false)
        val e1 = ChatItem.Info("erro 1", isError = true)
        val e2 = ChatItem.Info("erro 2", isError = true)

        val plan1 = planAnnouncements(
            lastBusy = false, busy = true, primed = true, resumed = true, turnSilenced = false,
            items = listOf(respondida, p1, p2, infoNormal, e1, e2),
            seenPermissions = seenPerm, seenErrors = seenErr,
        )
        assertTrue(plan1.nextBusy)
        assertFalse(plan1.announceFinished)
        assertSame(p1, plan1.permission)
        assertSame(e1, plan1.error)

        // Segunda chamada sem itens novos não anuncia p2 nem e2.
        val plan2 = planAnnouncements(
            lastBusy = true, busy = true, primed = true, resumed = true, turnSilenced = false,
            items = listOf(respondida, p1, p2, infoNormal, e1, e2),
            seenPermissions = seenPerm, seenErrors = seenErr,
        )
        assertNull(plan2.permission)
        assertNull(plan2.error)
    }

    @Test
    fun resolveModelChipClaudeEAcp() {
        // Claude sem modelo/esforço definidos usa padrão sem separador.
        val claudePadrao = resolveModelChip(
            isClaude = true,
            claudeModel = null,
            claudeEffortLabel = null,
            acpModel = null,
            acpConfigOptions = emptyList(),
            defaultModelLabel = "Modelo padrão",
        )
        assertTrue(claudePadrao.visible)
        assertEquals("Modelo padrão", claudePadrao.text)
        assertEquals("Modelo padrão", claudePadrao.modelLabel)
        assertNull(claudePadrao.effortLabel)

        // Claude com modelo conhecido e esforço formata com " · ".
        val claudeCustom = resolveModelChip(
            isClaude = true,
            claudeModel = "claude-sonnet-4-5",
            claudeEffortLabel = "Alto",
            acpModel = null,
            acpConfigOptions = emptyList(),
            defaultModelLabel = "Modelo padrão",
        )
        assertTrue(claudeCustom.visible)
        assertEquals("Sonnet 4.5 · Alto", claudeCustom.text)
        assertEquals("Sonnet 4.5", claudeCustom.modelLabel)
        assertEquals("Alto", claudeCustom.effortLabel)

        // ACP sem opções esconde o chip.
        val acpSemOpcoes = resolveModelChip(
            isClaude = false,
            claudeModel = null,
            claudeEffortLabel = null,
            acpModel = "gpt-5",
            acpConfigOptions = emptyList(),
            defaultModelLabel = "Modelo padrão",
        )
        assertFalse(acpSemOpcoes.visible)

        // ACP com opções e thought_level mostra modelo + nível.
        val modelOpt = AcpChat.ConfigOption(
            id = "model",
            name = "Modelo",
            category = "model",
            current = "m1",
            choices = listOf("m1" to "Model 1"),
            source = AcpChat.ConfigOption.Source.MODEL,
        )
        val thoughtOpt = AcpChat.ConfigOption(
            id = "thought",
            name = "Raciocínio",
            category = "thought_level",
            current = "high",
            choices = listOf("high" to "High"),
            source = AcpChat.ConfigOption.Source.CONFIG,
        )
        val acpComThought = resolveModelChip(
            isClaude = false,
            claudeModel = null,
            claudeEffortLabel = null,
            acpModel = "Gemini 2.5",
            acpConfigOptions = listOf(modelOpt, thoughtOpt),
            defaultModelLabel = "Modelo padrão",
        )
        assertTrue(acpComThought.visible)
        assertEquals("Gemini 2.5 · High", acpComThought.text)
        assertEquals("Gemini 2.5", acpComThought.modelLabel)
        assertEquals("High", acpComThought.effortLabel)

        // ACP sem thought_level e com modelo nulo usa rótulo padrão sem esforço.
        val acpSemThought = resolveModelChip(
            isClaude = false,
            claudeModel = null,
            claudeEffortLabel = null,
            acpModel = null,
            acpConfigOptions = listOf(modelOpt),
            defaultModelLabel = "Modelo padrão",
        )
        assertTrue(acpSemThought.visible)
        assertEquals("Modelo padrão", acpSemThought.text)
        assertNull(acpSemThought.effortLabel)
        assertFalse(acpSemThought.fastMode)

        // ACP com modo Fast ligado (categoria "speed", valor "on") marca o chip.
        val fastOnOpt = AcpChat.ConfigOption(
            id = "fast-mode",
            name = "Fast mode",
            category = "speed",
            current = "on",
            choices = listOf("off" to "Off", "on" to "On"),
            source = AcpChat.ConfigOption.Source.CONFIG,
        )
        val fastOffOpt = AcpChat.ConfigOption(
            id = "fast-mode",
            name = "Fast mode",
            category = "speed",
            current = "off",
            choices = listOf("off" to "Off", "on" to "On"),
            source = AcpChat.ConfigOption.Source.CONFIG,
        )
        val comFast = resolveModelChip(
            isClaude = false,
            claudeModel = null,
            claudeEffortLabel = null,
            acpModel = "GPT-6.3 Astra",
            acpConfigOptions = listOf(modelOpt, thoughtOpt, fastOnOpt),
            defaultModelLabel = "Modelo padrão",
        )
        assertTrue(comFast.fastMode)
        assertEquals("GPT-6.3 Astra · High · ⚡", comFast.text)

        val semFast = resolveModelChip(
            isClaude = false,
            claudeModel = null,
            claudeEffortLabel = null,
            acpModel = "GPT-6.3 Astra",
            acpConfigOptions = listOf(modelOpt, thoughtOpt, fastOffOpt),
            defaultModelLabel = "Modelo padrão",
        )
        assertFalse(semFast.fastMode)
        assertEquals("GPT-6.3 Astra · High", semFast.text)
    }
}
