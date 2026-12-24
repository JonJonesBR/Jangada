package io.github.jonjonesbr.jangada.ui

import android.content.Context
import android.provider.DocumentsContract
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import io.github.jonjonesbr.jangada.AutoBackup
import io.github.jonjonesbr.jangada.Backup
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.SettingsActivity
import io.github.jonjonesbr.jangada.chat.ChatUi
import io.github.jonjonesbr.jangada.linux.LinuxFixture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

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
            // "Usar esta pasta" e, depois, "Permitir": o mesmo botão, em janelas que se trocam no meio da busca.
            val guardada = esperar {
                val button = device.findObject(By.res(SELETOR).enabled(true))
                if (button != null) runCatching { button.click() }
                context.contentResolver.persistedUriPermissions.any { it.isWritePermission && it.uri == AutoBackup.folder(context) }
            }
            assertTrue("a permissão da pasta não ficou guardada.\nNa tela: ${ChatUi.screenTexts()}", guardada)
        }
        device.executeShellCommand("cmd jobscheduler run -f ${context.packageName} ${AutoBackup.JOB_ID}")
        assertTrue("o trabalho semanal não gravou o backup: ${arquivos()}", esperar { AutoBackup.lastMs(context) > 0 })
        // No carregador e no Wi-Fi, como no emulador, o Android também o roda por conta própria assim que é ligado.
        val tree = requireNotNull(AutoBackup.folder(context))
        val name = arquivos().maxOrNull() ?: error("backup ausente")
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, "primary:$PASTA/$name")
        Backup.validate(context, uri)
        assertTrue(projeto.deleteRecursively())
        Backup.restore(context, uri)
        assertEquals("um", File(projeto, "a.txt").readText())
        arquivoIlegivelNaoTiraNadaEOAvisoDizQual()
    }

    private fun arquivoIlegivelNaoTiraNadaEOAvisoDizQual() {
        val antes = arquivos()
        assertTrue(File(projeto, "a.txt").setReadable(false, false))
        val error = assertThrows(IOException::class.java) { AutoBackup.run(context) { false } }
        assertTrue("sumiu um backup: $antes, agora ${arquivos()}", arquivos().containsAll(antes))
        val text = AutoBackup.failureText(context, error)
        assertTrue("o aviso não diz qual arquivo: $text", "$PROJETO/a.txt" in text)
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
