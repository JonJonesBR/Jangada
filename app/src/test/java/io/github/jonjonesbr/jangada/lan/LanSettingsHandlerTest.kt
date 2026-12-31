package io.github.jonjonesbr.jangada.lan

import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.FakePrefsContext
import io.github.jonjonesbr.jangada.SecretStore
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.terminal.TerminalThemes
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Ajustes que o painel do computador manda para o app. */
class LanSettingsHandlerTest {
    private val context = FakePrefsContext()
    private val settings = AppSettings(context)
    private val handler = LanSettingsHandler(
        service = TerminalService(),
        mainDispatcher = MainThreadDispatcher(postMain = { it.run() }, isMainThread = { true }),
        settings = settings,
        secretStore = SecretStore(context),
        agentNames = { emptyMap() },
        listProjects = { JSONArray() },
    )

    @Test
    fun todoEsforcoPadraoDoAppValeNoPainel() {
        val options = handler.updateSettings(JSONObject()).getJSONArray("chatEffortOptions")
        val values = (0 until options.length()).map { options.getString(it) }
        assertEquals(listOf("", "low", "medium", "high"), values)
        for (effort in values) {
            val answer = handler.updateSettings(JSONObject().put("chatEffort", effort))
            assertEquals(effort, settings.chatEffort)
            assertEquals(effort, answer.getString("chatEffort"))
        }
    }

    /** Extra alto e Máximo valem só na conversa: como padrão, seriam rebaixados na conversa nova seguinte. */
    @Test
    fun esforcoExtremoNaoViraPadraoPeloPainel() {
        settings.chatEffort = "high"
        for (effort in listOf("xhigh", "max")) {
            handler.updateSettings(JSONObject().put("chatEffort", effort))
            assertEquals("high", settings.chatEffort)
        }
    }

    @Test
    fun todoModeloOferecidoValeNoPainel() {
        val options = handler.updateSettings(JSONObject()).getJSONArray("chatModelOptions")
        val values = (0 until options.length()).map { options.getString(it) }
        assertTrue(
            values.toString(),
            values.containsAll(listOf("", "fable", "opusplan", "claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5")),
        )
        for (value in values) {
            assertEquals(value, handler.updateSettings(JSONObject().put("chatModel", value)).getString("chatModel"))
        }
    }

    @Test
    fun esforcoDesconhecidoNaoMudaOAjuste() {
        settings.chatEffort = "high"
        handler.updateSettings(JSONObject().put("chatEffort", "turbo"))
        assertEquals("high", settings.chatEffort)
    }

    /** O painel monta a lista com o que o app aceita: toda opção enviada precisa valer de volta. */
    @Test
    fun todaCompactacaoOferecidaValeNoPainel() {
        val options = handler.updateSettings(JSONObject()).getJSONArray("autoCompactOptions")
        val values = (0 until options.length()).map { options.getString(it) }
        assertTrue(values.toString(), values.containsAll(listOf("default", "off", "150k", "200k", "300k", "50")))
        for (value in values) {
            assertEquals(value, handler.updateSettings(JSONObject().put("autoCompact", value)).getString("autoCompact"))
        }
    }

    @Test
    fun economiaDoCodexValeNoPainel() {
        for (value in listOf("off", "on", "light")) {
            val answer = handler.updateSettings(JSONObject().put("codexEconomy", value))
            assertEquals(value, settings.codexEconomy)
            assertEquals(value, answer.getString("codexEconomy"))
        }
    }

    @Test
    fun economiaDoOpenCodeValeNoPainel() {
        for (value in listOf("off", "on", "free")) {
            val answer = handler.updateSettings(JSONObject().put("openCodeEconomy", value))
            assertEquals(value, settings.openCodeEconomy)
            assertEquals(value, answer.getString("openCodeEconomy"))
        }
    }

    @Test
    fun economiaDoCommandCodeValeNoPainel() {
        for (value in listOf("off", "on", "light", "free")) {
            val answer = handler.updateSettings(JSONObject().put("commandCodeEconomy", value))
            assertEquals(value, settings.commandCodeEconomy)
            assertEquals(value, answer.getString("commandCodeEconomy"))
        }
        val invalid = handler.updateSettings(JSONObject().put("commandCodeEconomy", "desconhecido"))
        assertEquals("off", settings.commandCodeEconomy)
        assertEquals("off", invalid.getString("commandCodeEconomy"))
    }

    @Test
    fun temaDesconhecidoNaoMudaOAjuste() {
        settings.appTheme = AppSettings.THEME_DARK
        settings.terminalTheme = "dracula"
        val invalid = handler.updateSettings(
            JSONObject().put("appTheme", "neon").put("terminalTheme", "neon"),
        )
        assertEquals(AppSettings.THEME_DARK, settings.appTheme)
        assertEquals("dracula", settings.terminalTheme)
        assertEquals(AppSettings.THEME_DARK, invalid.getString("appTheme"))
        assertEquals("dracula", invalid.getString("terminalTheme"))

        for (theme in listOf(AppSettings.THEME_SYSTEM, AppSettings.THEME_LIGHT, AppSettings.THEME_DARK)) {
            val answer = handler.updateSettings(JSONObject().put("appTheme", theme))
            assertEquals(theme, settings.appTheme)
            assertEquals(theme, answer.getString("appTheme"))
        }
        for (theme in TerminalThemes.names.keys) {
            val answer = handler.updateSettings(JSONObject().put("terminalTheme", theme))
            assertEquals(theme, settings.terminalTheme)
            assertEquals(theme, answer.getString("terminalTheme"))
        }
    }

    @Test
    fun ecossistemaDeAgentesValeNoPainel() {
        val patch = JSONObject()
            .put("callProfile", "economy")
            .put("callRoleAgents", JSONObject().put("auxiliar", "opencode").put("revisor", "codex"))
            .put(
                "callAgents",
                JSONObject().put(
                    "opencode",
                    JSONObject()
                        .put("enabled", false)
                        .put("quotaCap", 70)
                        .put("lightModel", "opencode/beam-free")
                        .put("criticalModel", "opencode-go/deepseek-v4-pro"),
                ),
            )
        val answer = handler.updateSettings(patch)
        assertEquals("economy", settings.callProfile)
        assertEquals("economy", answer.getString("callProfile"))
        assertEquals("opencode", settings.callRoleAgent("auxiliar"))
        assertEquals("codex", settings.callRoleAgent("revisor"))
        assertEquals(false, settings.callAgentEnabled("opencode"))
        assertEquals(70, settings.callQuotaCap("opencode"))
        assertEquals("opencode/beam-free", settings.callModel("opencode", "light"))
        assertEquals("opencode-go/deepseek-v4-pro", settings.callModel("opencode", "critical"))
    }

    @Test
    fun dicasDeMemoriaPeloPainelRefazemIntegracaoDosAgentes() {
        val refreshed = CountDownLatch(1)
        val count = AtomicInteger(0)
        val observedTips = BooleanArray(1)
        val handlerWithHook = LanSettingsHandler(
            service = TerminalService(),
            mainDispatcher = MainThreadDispatcher(postMain = { it.run() }, isMainThread = { true }),
            settings = settings,
            secretStore = SecretStore(context),
            agentNames = { emptyMap() },
            listProjects = { JSONArray() },
            onRefreshIntegration = {
                observedTips[0] = settings.agentMemoryTips
                count.incrementAndGet()
                refreshed.countDown()
            },
        )
        settings.agentMemoryTips = true
        handlerWithHook.updateSettings(JSONObject().put("keepScreenOn", true))
        assertEquals(0, count.get())

        val answer = handlerWithHook.updateSettings(JSONObject().put("agentMemoryTips", false))
        assertFalse(settings.agentMemoryTips)
        assertFalse(answer.getBoolean("agentMemoryTips"))
        assertTrue("refreshIntegration deveria ser chamado ao mudar agentMemoryTips", refreshed.await(5, TimeUnit.SECONDS))
        assertFalse("refreshIntegration deveria ler o novo valor de agentMemoryTips", observedTips[0])
    }
}
