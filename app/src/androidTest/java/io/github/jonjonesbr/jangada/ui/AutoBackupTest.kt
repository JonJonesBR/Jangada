package io.github.jonjonesbr.jangada.ui

import android.content.Context
import android.provider.DocumentsContract
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import io.github.jonjonesbr.jangada.AutoBackup
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.SettingsActivity
import io.github.jonjonesbr.jangada.chat.ChatUi
import io.github.jonjonesbr.jangada.linux.LinuxFixture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** O backup automático de ponta a ponta: a pasta escolhida no Android, o trabalho semanal e o arquivo gravado. */
@RunWith(AndroidJUnit4::class)
class AutoBackupTest {
    companion object {
        private const val PASTA = "JangadaTeste"
        private const val PROJETO = "projeto-do-backup"
        private const val SELETOR = "android:id/button1"

        @JvmStatic
        @BeforeClass
        fun preparar() = LinuxFixture.withFakes
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val projeto = File(LinuxFixture.rootfs, "root/projetos/$PROJETO")

    private fun arquivos() = device.executeShellCommand("ls /sdcard/$PASTA").lines().filter { it.startsWith("jangada-auto-") }

    @Before
    fun comecarDoZero() {
        device.executeShellCommand("rm -rf /sdcard/$PASTA")
        device.executeShellCommand("mkdir -p /sdcard/$PASTA")
        File(projeto, "a.txt").apply { parentFile!!.mkdirs() }.writeText("um")
        // Só para o seletor já abrir na pasta do teste: sem a permissão, que é o que o seletor dá.
        val pasta = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:$PASTA")
        context.getSharedPreferences("auto_backup", Context.MODE_PRIVATE).edit().putString("folder", pasta.toString()).commit()
    }

    @After
    fun limpar() {
        AutoBackup.turnOff(context)
        projeto.deleteRecursively()
        device.executeShellCommand("rm -rf /sdcard/$PASTA")
    }

    @Test
    fun aPastaEscolhidaRecebeOBackup() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.settings_auto_backup).performClick() }
            ChatUi.tap(R.string.auto_backup_change_folder, "")
            // "Usar esta pasta" e, depois, "Permitir".
            repeat(2) { step ->
                val button = device.wait(Until.findObject(By.res(SELETOR).enabled(true)), 30_000)
                assertTrue("passo $step do seletor não apareceu.\nNa tela: ${ChatUi.screenTexts()}", button != null)
                button.click()
                device.waitForIdle(3_000)
            }
            assertTrue(
                "a permissão da pasta não ficou guardada.\nNa tela: ${ChatUi.screenTexts()}",
                esperar { context.contentResolver.persistedUriPermissions.any { it.isWritePermission && it.uri == AutoBackup.folder(context) } },
            )
        }
        device.executeShellCommand("cmd jobscheduler run -f ${context.packageName} ${AutoBackup.JOB_ID}")
        assertTrue("o trabalho semanal não gravou o backup: ${arquivos()}", esperar { AutoBackup.lastMs(context) > 0 })
        assertEquals("arquivos na pasta: ${arquivos()}", 1, arquivos().size)
    }

    private fun esperar(condicao: () -> Boolean): Boolean {
        val fim = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < fim) {
            if (condicao()) return true
            Thread.sleep(500)
        }
        return condicao()
    }
}
