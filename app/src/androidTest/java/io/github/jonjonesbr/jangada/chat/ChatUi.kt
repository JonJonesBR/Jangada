package io.github.jonjonesbr.jangada.chat

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.linux.LinuxFixture
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Ajudantes dos testes de chat com os agentes falsos (UiAutomator, textos pelos recursos do app). */
object ChatUi {
    const val PKG = "io.github.jonjonesbr.jangada"
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val context get() = instrumentation.targetContext
    val device: UiDevice get() = UiDevice.getInstance(instrumentation)

    /** Abre o chat de [agentId] em [folder] ("" = a raiz de ~/projetos), numa conversa nova (cada teste começa do zero). */
    fun open(agentId: String, folder: String = ""): ActivityScenario<ChatActivity> {
        val intent = Intent(context, ChatActivity::class.java)
            .putExtra(ChatActivity.EXTRA_AGENT_ID, agentId)
            .putExtra(ChatActivity.EXTRA_FOLDER, folder)
            .putExtra(ChatActivity.EXTRA_NEW, true)
        val scenario = ActivityScenario.launch<ChatActivity>(intent)
        openAnywayIfAsked()
        return scenario
    }

    /**
     * O emulador fica com pouca memória livre depois de instalar o Debian: o app pergunta antes de subir
     * mais um agente (painel de pouca memória). Como faria uma pessoa, escolhe abrir mesmo assim.
     */
    fun openAnywayIfAsked(waitMs: Long = 4_000) {
        device.wait(Until.findObject(By.text(context.getString(io.github.jonjonesbr.jangada.R.string.memory_low_open))), waitMs)?.click()
    }

    /**
     * Fecha todos os chats do serviço e espera os processos acabarem: cada teste começa sem agentes
     * rodando (senão o limite de agentes do emulador poderia pedir para fechar um, e o teste travaria).
     */
    fun closeAllChats() = withService { svc ->
        val slots = onMain { svc.chats.values.toList() }
        val closed = CountDownLatch(slots.size)
        onMain { for (slot in slots) svc.closeChat(slot.agentId, slot.folder) { closed.countDown() } }
        closed.await(30, TimeUnit.SECONDS)
    }

    /** Roda [block] na thread principal e devolve o resultado (uma falha de teste lá dentro derrubaria o app). */
    fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    /** Liga-se ao serviço do app enquanto [block] roda. */
    fun <T> withService(block: (TerminalService) -> T): T {
        val bound = CountDownLatch(1)
        var service: TerminalService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                service = (binder as? TerminalService.LocalBinder)?.service
                bound.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        assertTrue(context.bindService(Intent(context, TerminalService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue("o serviço não ligou", bound.await(20, TimeUnit.SECONDS))
            return block(checkNotNull(service) { "sem o serviço do app" })
        } finally {
            context.unbindService(connection)
        }
    }

    /** Digita [text] na caixa do chat e envia. */
    fun send(text: String) {
        val input = device.wait(Until.findObject(By.res(PKG, "chat_input")), 30_000)
        assertNotNull("a caixa do chat não apareceu", input)
        input.text = text
        device.findObject(By.res(PKG, "chat_send")).click()
        // Acordar um agente que dormiu também confere a memória.
        openAnywayIfAsked(waitMs = 2_000)
    }

    /** Textos visíveis na tela agora (para a mensagem de falha dizer o que o teste estava vendo). */
    fun screenTexts(): String = runCatching {
        // Todas as janelas (diálogos e painéis inclusive), pelo dump da hierarquia.
        val out = java.io.ByteArrayOutputStream()
        device.dumpWindowHierarchy(out)
        Regex(" (?:text|content-desc)=\"([^\"]+)\"").findAll(out.toString())
            .map { it.groupValues[1].take(200) }
            .filter { it.isNotBlank() }
            .joinToString(" | ")
    }.getOrDefault("(não deu para ler a tela)")

    /** Pasta do emulador (do shell, sobrevive à desinstalação do app) que o CI junta ao relatório. */
    private const val SHOTS = "/data/local/tmp/jangada-falhas"
    private var shots = 0

    /** Tira uma captura da tela agora, para o relatório (só dados dos falsos aparecem nela). */
    private fun screenshot(what: String) = runCatching {
        val name = "%02d-%s.png".format(Locale.US, ++shots, what.replace(Regex("[^A-Za-z0-9]+"), "-").take(40))
        // Pelo shell: o app não escreve em /data/local/tmp. O comando não passa por um sh (sem aspas nem &&):
        // um por vez; ler a saída até o fim espera cada um acabar.
        for (cmd in listOf("mkdir -p $SHOTS", "screencap -p $SHOTS/$name")) {
            instrumentation.uiAutomation.executeShellCommand(cmd)
                .let { pfd -> java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes() }; pfd.close() }
        }
    }

    /** Mensagem de falha: o que faltou, o que estava na tela e o log do falso [fake]; guarda uma captura da tela. */
    private fun failure(what: String, fake: String): String {
        val text = "$what\nNa tela: ${screenTexts()}\nLog do $fake falso:\n${LinuxFixture.fakeLog(fake)}"
        screenshot(what)
        return text
    }

    /** Espera um texto (trecho) aparecer na tela; falha com a tela e o log do falso [fake] se não aparecer. */
    fun waitText(text: String, fake: String, timeoutMs: Long = 60_000): UiObject2 {
        val found = device.wait(Until.findObject(By.textContains(text)), timeoutMs)
        if (found == null) fail(failure("\"$text\" não apareceu.", fake))
        return found!!
    }

    /**
     * Toca no botão (ou linha) com o texto do recurso [res], inteiro. Sem diferença de maiúsculas: os
     * botões dos diálogos aparecem em maiúsculas no Android 11 ("DELETE"). Num painel comprido, rola até achar.
     */
    fun tap(res: Int, fake: String, timeoutMs: Long = 30_000) {
        val text = context.getString(res)
        val exact = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(text), java.util.regex.Pattern.CASE_INSENSITIVE)
        val end = System.currentTimeMillis() + timeoutMs
        var found = device.wait(Until.findObject(By.text(exact)), minOf(timeoutMs, 3_000L))
        while (found == null && System.currentTimeMillis() < end) {
            // O painel aberto é a janela ativa: a lista dele vem antes da do chat.
            runCatching { device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 0.6f) }
            found = device.wait(Until.findObject(By.text(exact)), 1_000)
        }
        if (found == null) fail(failure("\"$text\" não apareceu.", fake))
        found!!.click()
    }

    /** Espera o log do falso [fake] conter [piece] (o app manda as respostas fora da thread da tela). */
    fun waitLog(fake: String, piece: String, timeoutMs: Long = 20_000): String {
        // O JSONObject do Android escreve a barra escapada ("session\/load"): o log volta com "/".
        fun read() = LinuxFixture.fakeLog(fake).replace("\\/", "/")
        val end = System.currentTimeMillis() + timeoutMs
        var log = read()
        while (!log.contains(piece) && System.currentTimeMillis() < end) {
            Thread.sleep(250)
            log = read()
        }
        return log
    }
}
