package io.github.jonjonesbr.jangada.chat

import android.content.pm.ActivityInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.linux.LinuxFixture
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Layout do chat em paisagem e com fonte grande: a caixa e o Enviar continuam na tela e os atalhos
 * cedem o espaço (modo compacto).
 */
@RunWith(AndroidJUnit4::class)
class ChatLayoutTest {
    companion object {
        private const val PKG = "io.github.jonjonesbr.jangada"

        @JvmStatic
        @BeforeClass
        fun preparar() = LinuxFixture.withFakes
    }

    private val device = ChatUi.device

    @Before
    fun comecarDoZero() {
        ChatUi.closeAllChats()
        LinuxFixture.clearFakeLogs()
    }

    @Test
    fun paisagemCompactaSemPerderACaixaEoEnviar() {
        ChatUi.open(TerminalService.CLAUDE).use { scenario ->
            // A caixa pede foco e o teclado abre: em retrato ele também deixa a tela compacta.
            scenario.onActivity { activity ->
                activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
            }
            assertNotNull(
                "o atalho da pasta não apareceu em retrato",
                device.wait(Until.findObject(By.res(PKG, "chat_chip_folder")), 30_000),
            )

            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }

            assertTrue(
                "os atalhos continuaram na tela em paisagem",
                device.wait(Until.gone(By.res(PKG, "chat_chip_folder")), 10_000),
            )
            assertNotNull("a caixa sumiu em paisagem", device.findObject(By.res(PKG, "chat_input")))
            assertNotNull("o Enviar sumiu em paisagem", device.findObject(By.res(PKG, "chat_send")))

            // A próxima tela do teste não começa deitada.
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        }
    }

    @Test
    fun fonteGrandeMantemACaixaEoEnviarNaTela() {
        device.executeShellCommand("settings put system font_scale 1.3")
        try {
            ChatUi.open(TerminalService.CLAUDE).use {
                val input = device.wait(Until.findObject(By.res(PKG, "chat_input")), 30_000)
                assertNotNull("a caixa sumiu com fonte 1.3", input)
                val send = device.findObject(By.res(PKG, "chat_send"))
                assertNotNull("o Enviar sumiu com fonte 1.3", send)
                assertTrue(
                    "o Enviar ficou fora da tela com fonte 1.3",
                    send!!.visibleBounds.bottom <= device.displayHeight,
                )
            }
        } finally {
            device.executeShellCommand("settings put system font_scale 1.0")
        }
    }
}
