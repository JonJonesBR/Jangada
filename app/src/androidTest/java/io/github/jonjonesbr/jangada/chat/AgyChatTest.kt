package io.github.jonjonesbr.jangada.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.chat.ChatUi.send
import io.github.jonjonesbr.jangada.chat.ChatUi.tap
import io.github.jonjonesbr.jangada.chat.ChatUi.waitText
import io.github.jonjonesbr.jangada.linux.LinuxFixture
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

/** Chat do Antigravity (agy) com o agy falso (`agy acp`): resposta, permissão e cartão de login. */
@RunWith(AndroidJUnit4::class)
class AgyChatTest {
    companion object {
        private const val FAKE = "agy"
        private const val AGENT = "antigravity"

        @JvmStatic
        @BeforeClass
        fun preparar() = LinuxFixture.withFakes
    }

    private val semLogin get() = File(LinuxFixture.rootfs, "var/log/jangada-fake/sem-login")
    private val conversaAntiga get() = File(LinuxFixture.rootfs, "var/log/jangada-fake/agy-old")

    @Before
    fun comecarDoZero() {
        ChatUi.closeAllChats()
        LinuxFixture.clearFakeLogs()
    }

    @After
    fun restaurar() {
        semLogin.delete()
        conversaAntiga.delete()
    }

    @Test
    fun respostaEPermissao() {
        ChatUi.open(AGENT).use {
            send("oi")
            waitText("Agy: ok", FAKE)
            send("pede permissao")
            waitText("Rodar comando", FAKE)
            tap(R.string.chat_allow, FAKE)
            waitText("Agy permitido.", FAKE)
        }
    }

    @Test
    fun apagaConversaAntigaPeloCliQuandoAcpSoLista() {
        conversaAntiga.writeText("histórico fictício")
        ChatUi.open(AGENT).use {
            send("oi")
            waitText("Agy: ok", FAKE)
            val device = ChatUi.device
            device.wait(Until.findObject(By.res(ChatUi.PKG, "chat_menu")), 30_000)!!.click()
            tap(R.string.chat_menu_history, FAKE)
            tap(R.string.chat_history_delete_row, FAKE)
            waitText("Agy conversa antiga", FAKE).click()
            val botao = ChatUi.context.getString(R.string.batch_delete_selection, 1)
            val rotulo = Pattern.compile(Pattern.quote(botao), Pattern.CASE_INSENSITIVE)
            val confirmar = By.res("android", "button1").text(rotulo)
            device.wait(Until.findObject(confirmar), 30_000)!!.click()
            tap(R.string.chat_delete, FAKE)

            val limite = System.currentTimeMillis() + 15_000
            while (conversaAntiga.exists() && System.currentTimeMillis() < limite) Thread.sleep(100)
            assertFalse("O CLI deveria apagar a conversa selecionada", conversaAntiga.exists())
        }
    }

    @Test
    fun semLoginMostraOCartaoDoTerminal() {
        semLogin.parentFile!!.mkdirs()
        semLogin.writeText("")
        ChatUi.open(AGENT).use {
            send("oi")
            // O erro -32000 do session/new vira o cartão de login, com o método que o agy anunciou.
            waitText("Entrar pelo terminal", FAKE)
        }
    }
}
