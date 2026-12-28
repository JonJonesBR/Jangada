package io.github.jonjonesbr.jangada

import io.github.jonjonesbr.jangada.chat.AgyEconomy
import io.github.jonjonesbr.jangada.chat.AutoCompact
import io.github.jonjonesbr.jangada.chat.ClaudeEconomy
import io.github.jonjonesbr.jangada.chat.CodeMode
import io.github.jonjonesbr.jangada.chat.CodexEconomy
import io.github.jonjonesbr.jangada.chat.CommandCodeEconomy
import io.github.jonjonesbr.jangada.chat.Conciseness
import io.github.jonjonesbr.jangada.chat.OpenCodeEconomy
import io.github.jonjonesbr.jangada.service.ScheduledTask
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek

/** Os ajustes que vão no backup com senha e voltam em outro aparelho (ou depois de reinstalar). */
class AppSettingsBackupTest {

    /** Os ajustes de [from] como ficam em [to] depois de passar pelo arquivo de backup. */
    private fun restore(from: AppSettings, to: AppSettings) {
        val payload = EncryptedBackup.Payload(from.exportPreferences(), emptyMap())
        to.importPreferences(EncryptedBackup.fromJson(EncryptedBackup.toJson(payload)).settings)
    }

    @Test
    fun ajustesDeTodosOsTiposVoltamIguais() {
        val old = AppSettings(FakePrefsContext()).apply {
            simpleMode = false
            enterSends = true
            maxAgents = 3
            chatStallSeconds = 300
            chatEffort = "xhigh"
            setClaudeWindow("opus", 200_000L)
            lastAutoCleanAt = 1_797_994_641_584L
            setDirectFolder("demo", true)
        }
        for (scale in AppSettings.CHAT_TEXT_SCALES) {
            old.chatTextScale = scale
            val new = AppSettings(FakePrefsContext())
            restore(old, new)
            assertEquals(scale, new.chatTextScale)
            assertEquals(false, new.simpleMode)
            assertEquals(true, new.enterSends)
            assertEquals(3, new.maxAgents)
            assertEquals(300, new.chatStallSeconds)
            assertEquals("xhigh", new.chatEffort)
            assertEquals(200_000L, new.claudeWindow("opus"))
            assertEquals(1_797_994_641_584L, new.lastAutoCleanAt)
            assertEquals(true, new.directFolder("demo"))
        }
    }

    /** Os ajustes de cada projeto ficam em arquivos próprios. */
    private fun AppSettings.setAllOfJob(key: String) {
        setAutoCompactOfJob(key, AutoCompact.JOB.last())
        setCodeModeOfJob(key, CodeMode.ON)
        setConcisenessOfJob(key, Conciseness.JOB.last())
        setOpenCodeEconomyOfJob(key, OpenCodeEconomy.FREE)
        setAgyEconomyOfJob(key, AgyEconomy.JOB.last())
        setCodexEconomyOfJob(key, CodexEconomy.JOB.last())
        setCommandCodeEconomyOfJob(key, CommandCodeEconomy.FREE)
        setClaudeEconomyOfJob(key, ClaudeEconomy.ON)
    }

    private fun AppSettings.allOfJob(key: String) = listOf(
        autoCompactOfJob(key), codeModeOfJob(key), concisenessOfJob(key),
        openCodeEconomyOfJob(key), agyEconomyOfJob(key), codexEconomyOfJob(key),
        commandCodeEconomyOfJob(key), claudeEconomyOfJob(key),
    )

    @Test
    fun ajustesDeCadaProjetoVaoNoBackup() {
        val old = AppSettings(FakePrefsContext()).apply { setAllOfJob("claude-code|demo") }
        val new = AppSettings(FakePrefsContext())
        val untouched = new.allOfJob("claude-code|demo")
        restore(old, new)
        assertEquals(old.allOfJob("claude-code|demo"), new.allOfJob("claude-code|demo"))
        assertEquals("algum ajuste não foi", 0, untouched.zip(new.allOfJob("claude-code|demo")).count { it.first == it.second })
    }

    @Test
    fun voltarAoPadraoEsqueceOsAjustesDeCadaProjeto() {
        val context = FakePrefsContext()
        val fresh = AppSettings(FakePrefsContext()).allOfJob("claude-code|demo")
        AppSettings(context).setAllOfJob("claude-code|demo")
        AppSettings.reset(context)
        assertEquals(fresh, AppSettings(context).allOfJob("claude-code|demo"))
    }

    @Test
    fun voltarAoPadraoNaoLiberaAsChavesParaTodosOsAgentes() {
        val context = FakePrefsContext()
        AppSettings(context).apply {
            setKeyAgents("CHAVE", setOf("claude-code"))
            chatModel = "opus"
        }
        AppSettings.reset(context)
        assertEquals("", AppSettings(context).chatModel)
        assertEquals(setOf("claude-code"), AppSettings(context).keyAgents("CHAVE"))
        assertEquals("chave sem escolha continua sem", null, AppSettings(context).keyAgents("OUTRA"))
    }

    @Test
    fun ajustesETarefasSeguemOProjeto() {
        fun task(id: String, folder: String) = ScheduledTask(
            id, "claude-code", "Claude Code", folder, "testes", minuteOfDay = 60, days = setOf(DayOfWeek.MONDAY), nextRunMs = 5L,
        )
        val settings = AppSettings(FakePrefsContext()).apply {
            setAllOfJob("claude-code|demo")
            scheduledTasks = listOf(task("a", "demo"), task("b", "outro"), task("c", ""))
        }
        val before = settings.allOfJob("claude-code|demo")
        settings.moveFolder("demo", "novo")
        assertEquals(before, settings.allOfJob("claude-code|novo"))
        assertEquals(listOf("novo", "outro", ""), settings.scheduledTasks.map { it.folder })
        settings.forgetFolder("novo")
        // Fica na lista, desligada, para a pessoa escolher outra pasta ou apagar.
        assertEquals(listOf(false, true, true), settings.scheduledTasks.map { it.enabled })
        assertEquals(listOf(0L, 5L, 5L), settings.scheduledTasks.map { it.nextRunMs })
    }

    /** Depois de atualizar pelo app, o horário pendente fica 0: era o que fechava o Jangada ao abrir. */
    @Test
    fun atualizacaoDoAppNaoVaiParaOOutroAparelho() {
        val old = AppSettings(FakePrefsContext()).apply {
            pendingUpdateStamp = "v1.54.1"
            pendingUpdateBaseTimeMs = 0L
            setUpdateHttpCache("etag", "{}")
            openCodeGoConnected = true
            openCodeFreeModels = setOf(OpenCodeEconomy.FREE_BUILD_MODEL)
            commandCodeFreeModels = setOf("recursive/flint-v1.1:free")
        }
        val new = AppSettings(FakePrefsContext())
        restore(old, new)
        assertEquals(0L, new.pendingUpdateBaseTimeMs)
        assertEquals("", new.pendingUpdateStamp)
        assertEquals("", new.updateCheckEtag)
        assertEquals("", new.updateCachedJson)
        assertEquals(null, new.openCodeGoConnected)
        assertEquals(emptySet<String>(), new.openCodeFreeModels)
        assertEquals(emptySet<String>(), new.commandCodeFreeModels)
    }

    /** O arquivo feito até a 1.54.0 não diz o tipo dos números. */
    @Test
    fun backupAntigoRestaura() {
        val json = """
            {"version":1,"secrets":{},"settings":{"mode":"pro","max_agents":2,"chat_text_scale":1,
            "claude_window|opus":200000,"pending_update_base_time_ms":0,"pending_update_stamp":"v1.54.0"}}
        """.trimIndent()
        val new = AppSettings(FakePrefsContext())
        new.importPreferences(EncryptedBackup.fromJson(json.toByteArray()).settings)
        assertEquals(false, new.simpleMode)
        assertEquals(2, new.maxAgents)
        assertEquals(1f, new.chatTextScale)
        assertEquals(200_000L, new.claudeWindow("opus"))
        assertEquals(0L, new.pendingUpdateBaseTimeMs)
        assertEquals("", new.pendingUpdateStamp)
    }

    /** Quem restaurou na 1.54.0 já tem os números guardados com o tipo errado. */
    @Test
    fun quemJaRestaurouVoltaAAbrir() {
        val context = FakePrefsContext()
        context.getSharedPreferences("settings", 0).edit()
            .putInt("chat_text_scale", 1)
            .putInt("claude_window|opus", 200_000)
            .putInt("pending_update_base_time_ms", 0)
            .putInt("last_auto_clean_at", 0)
            .putInt("last_auto_retention_at", 0)
            .apply()
        val settings = AppSettings(context)
        assertEquals(1f, settings.chatTextScale)
        assertEquals(200_000L, settings.claudeWindow("opus"))
        assertEquals(0L, settings.pendingUpdateBaseTimeMs)
        assertEquals(0L, settings.lastAutoCleanAt)
        assertEquals(0L, settings.lastAutoRetentionAt)
        settings.pendingUpdateBaseTimeMs = 5L
        assertEquals(5L, settings.pendingUpdateBaseTimeMs)
    }
}
