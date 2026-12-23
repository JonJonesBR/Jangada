package io.github.jonjonesbr.jangada.lan

import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.FakePrefsContext
import io.github.jonjonesbr.jangada.SecretStore
import io.github.jonjonesbr.jangada.TerminalService
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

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
    fun todoEsforcoDoAppValeNoPainel() {
        for (effort in listOf("low", "medium", "high", "xhigh", "max", "")) {
            val answer = handler.updateSettings(JSONObject().put("chatEffort", effort))
            assertEquals(effort, settings.chatEffort)
            assertEquals(effort, answer.getString("chatEffort"))
        }
    }

    @Test
    fun esforcoDesconhecidoNaoMudaOAjuste() {
        settings.chatEffort = "xhigh"
        handler.updateSettings(JSONObject().put("chatEffort", "turbo"))
        assertEquals("xhigh", settings.chatEffort)
    }
}
