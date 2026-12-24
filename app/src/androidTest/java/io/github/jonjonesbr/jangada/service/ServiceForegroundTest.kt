package io.github.jonjonesbr.jangada.service

import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.ServiceTestRule
import androidx.test.uiautomator.UiDevice
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.Backup
import io.github.jonjonesbr.jangada.MainActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.chat.ChatDrafts
import io.github.jonjonesbr.jangada.chat.ChatUi
import io.github.jonjonesbr.jangada.lan.LanServer
import io.github.jonjonesbr.jangada.lan.TerminalLanBridge
import io.github.jonjonesbr.jangada.linux.LinuxFixture
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.Socket

/** Serviço em primeiro plano: a aba encerrada solta o aviso; o backup o segura até o fim. */
@RunWith(AndroidJUnit4::class)
class ServiceForegroundTest {
    companion object {
        /** Id do aviso do serviço (TerminalService.NOTIFICATION_SESSIONS). */
        private const val SESSIONS_NOTIFICATION = 1

        @JvmStatic
        @BeforeClass
        fun preparar() = LinuxFixture.withFakes
    }

    @get:Rule
    val serviceRule = ServiceTestRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val notifications get() = context.getSystemService(NotificationManager::class.java)

    private fun serviceNotice() = notifications.activeNotifications.firstOrNull { it.id == SESSIONS_NOTIFICATION }

    /** Espera até [timeoutMs] a condição; devolve se ela ficou verdadeira. */
    private fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (condition()) return true
            Thread.sleep(250)
        }
        return condition()
    }

    /**
     * Cada teste começa sem chats, sem abas de terminal (os testes de antes deixam abas abertas) e sem a limpeza
     * diária de caches: ela começa sozinha depois de dois minutos de folga, segura o aviso com razão e passa de 10 s
     * no emulador.
     */
    @Before
    fun semTrabalhos() {
        AppSettings(context).autoClean = false
        ChatUi.closeAllChats()
        val svc = (serviceRule.bindService(Intent(context, TerminalService::class.java)) as TerminalService.LocalBinder).service
        instrumentation.runOnMainSync { svc.sessions.map { it.mHandle }.forEach(svc::closeSession) }
        assertTrue("a limpeza de caches não terminou", waitFor(120_000) { !svc.cleaningCaches() })
        serviceRule.unbindService()
        assertTrue("sobrou o aviso do serviço antes do teste", waitFor(10_000) { serviceNotice() == null })
    }

    @After
    fun religarALimpeza() {
        AppSettings(context).autoClean = true
    }

    @Test
    fun abaEncerradaSoltaOAviso() {
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue("o terminal não pôs o serviço em primeiro plano", waitFor(30_000) { serviceNotice() != null })
            Thread.sleep(3_000) // o bash da aba subir
            // "exit" escrito direto na sessão, como o teclado faria (o foco do teclado no emulador não é garantido).
            val svc = (serviceRule.bindService(Intent(context, TerminalService::class.java)) as TerminalService.LocalBinder).service
            var tabs = 0
            instrumentation.runOnMainSync { tabs = svc.sessions.size; svc.sessions.forEach { it.write("exit\r") } }
            assertTrue("o terminal abriu $tabs abas, e não uma", tabs == 1)
            UiDevice.getInstance(instrumentation).pressHome()
            assertTrue("com a única aba encerrada, o aviso do serviço continuou", waitFor(20_000) { serviceNotice() == null })
        }
    }

    /** Um download ou uma instalação pelo terminal, com a tela apagada, não pode ficar sem o Wi-Fi. */
    @Test
    fun terminalTrabalhandoSeguraOWifi() {
        val device = UiDevice.getInstance(instrumentation)
        fun held() = device.executeShellCommand("dumpsys wifi").contains("WifiLock{jangada:wifi")
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue("o terminal escreveu e o Wi-Fi não foi segurado", waitFor(30_000) { held() })
            val svc = (serviceRule.bindService(Intent(context, TerminalService::class.java)) as TerminalService.LocalBinder).service
            instrumentation.runOnMainSync { svc.sessions.map { it.mHandle }.forEach(svc::closeSession) }
            assertTrue("sem terminal, o Wi-Fi continuou preso", waitFor(20_000) { !held() })
        }
    }

    @Test
    fun excluiAnexosPeloPainelComLanAtivaEPreservaRascunho() {
        val svc = (serviceRule.bindService(Intent(context, TerminalService::class.java)) as TerminalService.LocalBinder).service
        val dir = File(LinuxFixture.rootfs, "root/projetos/anexos").apply { mkdirs() }
        val files = List(4) { File.createTempFile("anexo-lan-", ".txt", dir) }
        val draft = files.last()
        val draftKey = "claude-code|${draft.name}"
        val drafts = ChatDrafts(context)
        // O emulador não tem Wi-Fi: o painel do teste escuta no loopback (o app só escuta na LAN).
        // IPv4 explícito: getLoopbackAddress() devolve ::1 no Android, e o teste conecta em 127.0.0.1.
        val server = LanServer(TerminalLanBridge(svc), bindAddress = InetAddress.getByName("127.0.0.1"))
        try {
            files.forEach { it.writeText("anexo") }
            drafts.putAttachments(draftKey, listOf(Triple(draft.name, "/root/projetos/anexos/${draft.name}", "text/plain")))
            instrumentation.runOnMainSync { assertTrue(server.start() > 0) }
            val port = server.port
            val pin = server.auth.currentPin()
            val host = "127.0.0.1:$port"
            fun request(
                path: String,
                json: JSONObject? = null,
                cookie: String? = null,
                csrf: String? = null,
            ): Pair<List<String>, JSONObject> =
                Socket("127.0.0.1", port).use { socket ->
                    socket.soTimeout = 20_000
                    val body = json?.toString()?.toByteArray() ?: byteArrayOf()
                    val method = if (json == null) "GET" else "POST"
                    val headers = buildString {
                        append("$method $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n")
                        if (cookie != null) append("Cookie: $cookie\r\n")
                        if (csrf != null) append("X-Jangada-CSRF: $csrf\r\n")
                        if (json != null) append("Content-Type: application/json\r\nContent-Length: ${body.size}\r\n")
                        append("\r\n")
                    }
                    socket.getOutputStream().apply {
                        write(headers.toByteArray())
                        write(body)
                        flush()
                    }
                    val input = socket.getInputStream().bufferedReader()
                    assertEquals("HTTP/1.1 200 OK", input.readLine())
                    val responseHeaders = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }.toList()
                    responseHeaders to JSONObject(input.readText())
                }

            val (authHeaders, authBody) = request("/api/auth", JSONObject().put("pin", pin))
            val cookie = authHeaders.first { it.startsWith("Set-Cookie:", ignoreCase = true) }
                .substringAfter(':').substringBefore(';').trim()
            val csrf = authBody.getString("csrfToken")
            val (_, listing) = request("/api/attachments", cookie = cookie)
            val attachments = listing.getJSONArray("attachments")
            val names = files.map { it.name }.toSet()
            val entries = (0 until attachments.length()).map(attachments::getJSONObject)
                .filter { it.getString("name") in names }
            assertEquals(files.size, entries.size)
            assertTrue(entries.first { it.getString("name") == draft.name }.getBoolean("protected"))

            val first = files.first()
            val single = entries.first { it.getString("name") == first.name }
            val (_, singleDeletion) = request("/api/attachments/delete", single, cookie, csrf)
            assertTrue(singleDeletion.getBoolean("ok"))
            assertFalse(first.exists())

            val remaining = entries.filter { it.getString("name") != first.name }
            val batch = JSONObject().put("attachments", JSONArray(remaining))
            val (_, deletion) = request("/api/attachments/delete", batch, cookie, csrf)
            assertEquals(2, deletion.getInt("deleted"))
            assertFalse(files.dropLast(1).any(File::exists))
            assertTrue(draft.exists())
            assertTrue(server.isRunning)
        } finally {
            server.stop()
            drafts.putAttachments(draftKey, emptyList())
            files.forEach { it.delete() }
        }
    }

    @Test
    fun backupSeguraOPrimeiroPlanoAteOFim() {
        val svc = (serviceRule.bindService(Intent(context, TerminalService::class.java)) as TerminalService.LocalBinder).service
        var held = false
        instrumentation.runOnMainSync { held = svc.holdForeground() }
        assertTrue("o serviço recusou o primeiro plano", held)
        try {
            val text = context.getString(R.string.service_backup)
            assertTrue("o aviso não diz que o backup está em andamento", waitFor(10_000) {
                serviceNotice()?.notification?.extras?.getCharSequence("android.text")?.toString() == text
            })
            // O backup "só projetos" leva ~/projetos: um projeto pequeno para ter o que guardar.
            File(LinuxFixture.rootfs, "root/projetos/backup-teste").apply { mkdirs() }.resolve("a.txt").writeText("oi")
            val out = File(context.cacheDir, "backup-teste.tar.gz").apply { delete() }
            val bytes = Backup.export(context, Uri.fromFile(out)).bytes
            assertTrue("o backup saiu vazio", bytes > 0 && out.length() > 0)
        } finally {
            instrumentation.runOnMainSync { svc.releaseForeground() }
        }
        assertTrue("o serviço não saiu do primeiro plano depois do backup", waitFor(10_000) { serviceNotice() == null })
    }
}
