package io.github.jonjonesbr.jangada.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.Instrumentation
import android.content.Intent
import android.widget.EditText
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.Intents.intending
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jonjonesbr.jangada.AboutActivity
import io.github.jonjonesbr.jangada.ApiKeysActivity
import io.github.jonjonesbr.jangada.HomeActivity
import io.github.jonjonesbr.jangada.JangadaApp
import io.github.jonjonesbr.jangada.SettingsActivity
import io.github.jonjonesbr.jangada.showDiagnostics
import io.github.jonjonesbr.jangada.ShareActivity
import io.github.jonjonesbr.jangada.TerminalService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Telas que não precisam do Linux: abrem e não caem. Um travamento derruba o processo e o teste falha. */
@RunWith(AndroidJUnit4::class)
class ScreensTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun diagnosticoSoIncluiFalhaAPedidoEPreservaEdicoes() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { settings ->
                val previous = JangadaApp.lastCrashPreview
                try {
                    JangadaApp.lastCrashPreview = "erro-de-teste"
                    val dialog = settings.showDiagnostics()
                    try {
                        val report = requireNotNull(dialog.findViewById<EditText>(android.R.id.edit))
                        assertTrue(report.text.contains("ABI:"))
                        assertFalse(report.text.contains("erro-de-teste"))
                        report.setText("revisado")
                        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
                        assertTrue(report.text.startsWith("revisado"))
                        assertTrue(report.text.contains("erro-de-teste"))
                    } finally {
                        dialog.dismiss()
                    }
                } finally {
                    JangadaApp.lastCrashPreview = previous
                }
            }
        }
    }

    /** O painel só atende pelo IP do celular: o link enviado a outro app precisa levar esse endereço. */
    @Test
    fun compartilharAcessoEnviaOEnderecoDoPainel() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            Intents.init()
            try {
                intending(hasAction(Intent.ACTION_CHOOSER)).respondWith(Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null))
                scenario.onActivity {
                    val url = "http://192.168.0.103:8765"
                    LanAccessSheet.shareAccess(it, TerminalService.LanStatus(running = true, url = url, pin = "123456", port = 8765))
                }
                val chooser = Intents.getIntents().single { it.action == Intent.ACTION_CHOOSER }
                @Suppress("DEPRECATION")
                val sent = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                val text = sent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                assertTrue(text, text.endsWith("http://192.168.0.103:8765/#pin=123456"))
            } finally {
                Intents.release()
            }
        }
    }

    @Test
    fun telasAbremSemTravar() {
        ActivityScenario.launch(AboutActivity::class.java).use {
            assertEquals(Lifecycle.State.RESUMED, it.state)
        }
        ActivityScenario.launch(ApiKeysActivity::class.java).use {
            assertEquals(Lifecycle.State.RESUMED, it.state)
        }
        ActivityScenario.launch(SettingsActivity::class.java).use {
            assertEquals(Lifecycle.State.RESUMED, it.state)
        }
    }

    /** Sem Linux instalado (emulador x86_64), a tela inicial manda para a SetupActivity; só garante que nada cai. */
    @Test
    fun telaInicialSemLinuxNaoTrava() {
        ActivityScenario.launch(HomeActivity::class.java).use { Thread.sleep(2000) }
    }

    /** Antes da correção, um extra de tipo errado lançava ClassCastException e derrubava o app. */
    @Test
    fun compartilharComExtraErradoNaoDerruba() {
        val simples = Intent(context, ShareActivity::class.java)
            .setAction(Intent.ACTION_SEND)
            .setType("*/*")
            .putExtra(Intent.EXTRA_STREAM, "não é um endereço")
        ActivityScenario.launch<ShareActivity>(simples).use { Thread.sleep(1500) }

        val varios = Intent(context, ShareActivity::class.java)
            .setAction(Intent.ACTION_SEND_MULTIPLE)
            .setType("*/*")
            .putStringArrayListExtra(Intent.EXTRA_STREAM, arrayListOf("a", "b"))
        ActivityScenario.launch<ShareActivity>(varios).use { Thread.sleep(1500) }
    }
}
