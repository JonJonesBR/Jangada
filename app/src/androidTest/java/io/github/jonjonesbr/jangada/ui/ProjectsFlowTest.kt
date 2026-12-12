package io.github.jonjonesbr.jangada.ui

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import io.github.jonjonesbr.jangada.ProjectsActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.chat.ChatUi
import io.github.jonjonesbr.jangada.linux.Fs
import io.github.jonjonesbr.jangada.linux.LinuxFixture
import io.github.jonjonesbr.jangada.linux.Workspace
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Tela Projetos: os fluxos de Renomear, Duplicar e Excluir de ponta a ponta (diálogo, serviço e disco).
 * Sem agente: só o sistema de arquivos; o projeto de teste não é um repositório git.
 */
@RunWith(AndroidJUnit4::class)
class ProjectsFlowTest {
    companion object {
        private const val FAKE = "claude"
        private const val PROJETO = "fluxo-teste"
        private const val NOVO = "fluxo-renomeado"

        @JvmStatic
        @BeforeClass
        fun preparar() = LinuxFixture.withFakes
    }

    private val device = ChatUi.device
    /** Nome sugerido da cópia: o sufixo muda com o idioma do aparelho (o emulador usa inglês). */
    private val COPIA get() = PROJETO + ChatUi.context.getString(R.string.projects_copy_suffix)
    private fun pasta(nome: String) = File(LinuxFixture.rootfs, "root/projetos/$nome")
    private fun conversas(nome: String) =
        File(LinuxFixture.rootfs, "root/.claude/projects/${Workspace.claudeProjectKey("/root/projetos/$nome")}")

    @Before
    fun comecarDoZero() {
        // Resgate: se uma execução anterior morreu entre mover ~/projetos e devolvê-la, devolve agora.
        val raiz = File(LinuxFixture.rootfs, "root/projetos")
        val guardada = File(LinuxFixture.rootfs, "root/projetos-guardado")
        if (guardada.exists() && !raiz.exists()) guardada.renameTo(raiz)
        ChatUi.closeAllChats()
        LinuxFixture.clearFakeLogs()
        limpar()
        File(pasta(PROJETO), "src").mkdirs()
        File(pasta(PROJETO), "src/a.txt").writeText("codigo")
        File(pasta(PROJETO), ".env").writeText("SEGREDO=falso")
        conversas(PROJETO).mkdirs()
        File(conversas(PROJETO), "c1.jsonl").writeText("""{"type":"user","message":{"role":"user","content":"oi"}}""")
    }

    @After
    fun limpar() {
        for (n in listOf(PROJETO, NOVO, COPIA)) {
            Fs.deleteTree(pasta(n).toPath())
            Fs.deleteTree(conversas(n).toPath())
        }
    }

    private fun esperar(ms: Long = 30_000, condicao: () -> Boolean): Boolean {
        val fim = System.currentTimeMillis() + ms
        while (!condicao() && System.currentTimeMillis() < fim) Thread.sleep(500)
        return condicao()
    }

    /** Abre o painel do projeto [nome] e toca na ação [res]. */
    private fun abrirAcao(nome: String, res: Int) {
        ChatUi.waitText(nome, FAKE).click()
        ChatUi.tap(res, FAKE)
    }

    private fun digitar(texto: String) {
        // A tela de Projetos tem um campo de busca atrás do diálogo: prefira o campo com foco e,
        // sem foco, o último da hierarquia (o do diálogo é criado depois).
        if (!device.wait(Until.hasObject(By.clazz("android.widget.EditText")), 30_000)) {
            fail("o campo de texto não apareceu.\nNa tela: ${ChatUi.screenTexts()}")
        }
        val campos = device.findObjects(By.clazz("android.widget.EditText"))
        val campo = campos.lastOrNull { runCatching { it.isFocused }.getOrDefault(false) } ?: campos.lastOrNull()
        if (campo == null) fail("o campo de texto não apareceu.\nNa tela: ${ChatUi.screenTexts()}")
        campo!!.text = texto
    }

    @Test
    fun renomearLevaPastaEConversas() {
        ActivityScenario.launch(ProjectsActivity::class.java).use {
            abrirAcao(PROJETO, R.string.projects_rename)
            digitar(NOVO)
            ChatUi.tap(R.string.projects_rename_confirm, FAKE)
            assertTrue("a pasta nova não apareceu", esperar { File(pasta(NOVO), "src/a.txt").exists() })
            assertFalse("a pasta antiga continua", pasta(PROJETO).exists())
            assertTrue("o arquivo fora do git sumiu", File(pasta(NOVO), ".env").exists())
            assertTrue("as conversas do Claude não acompanharam", esperar { File(conversas(NOVO), "c1.jsonl").exists() })
        }
    }

    @Test
    fun duplicarCopiaTudoEMantemOOriginal() {
        ActivityScenario.launch(ProjectsActivity::class.java).use {
            abrirAcao(PROJETO, R.string.projects_copy)
            ChatUi.tap(R.string.projects_copy_confirm, FAKE)
            assertTrue("a cópia não ficou pronta\nNa tela: ${ChatUi.screenTexts()}", esperar(60_000) { File(pasta(COPIA), ".env").exists() })
            assertEquals("codigo", File(pasta(COPIA), "src/a.txt").readText())
            assertTrue("o original sumiu", File(pasta(PROJETO), "src/a.txt").exists())
        }
    }

    @Test
    fun excluirExigeONomeEApagaAPasta() {
        ActivityScenario.launch(ProjectsActivity::class.java).use {
            abrirAcao(PROJETO, R.string.projects_delete)
            // Sem o nome digitado o botão fica desligado: tocar não apaga nada.
            val botao = device.wait(Until.findObject(By.res("android", "button1")), 30_000)
            assertFalse("o Excluir estava ligado sem o nome", botao!!.isEnabled)
            digitar(PROJETO)
            device.wait(Until.findObject(By.res("android", "button1").enabled(true)), 10_000)!!.click()
            assertTrue("a pasta não foi apagada", esperar { !pasta(PROJETO).exists() })
            assertTrue("as conversas sumiram sem o usuário marcar", File(conversas(PROJETO), "c1.jsonl").exists())
        }
    }

    /** Editor: Salvar só liga com mudança e fechar com texto alterado pede confirmação. */
    @Test
    fun editorSoSalvaComMudancaEConfirmaODescarte() {
        ActivityScenario.launch(ProjectsActivity::class.java).use { scenario ->
            ChatUi.waitText(PROJETO, FAKE).click()
            ChatUi.tap(R.string.project_files, FAKE)
            ChatUi.waitText("src", FAKE).click()
            ChatUi.tap(R.string.project_files_open_folder, FAKE)
            ChatUi.waitText("a.txt", FAKE).click()
            ChatUi.tap(R.string.project_files_edit, FAKE)
            device.waitForIdle()

            // O texto "codigo" distingue o editor do campo de busca dos Projetos atrás dele.
            val campo = device.wait(
                Until.findObject(By.clazz("android.widget.EditText").text("codigo")),
                30_000,
            )
            if (campo == null) fail("o editor não abriu.\nNa tela: ${ChatUi.screenTexts()}")
            assertTrue(
                "o editor não mostrou o texto",
                device.wait(Until.hasObject(By.text("codigo")), 10_000),
            )
            val salvar = ChatUi.context.getString(R.string.project_files_save)
            assertFalse(
                "Salvar estava ligado sem mudança",
                device.wait(Until.findObject(By.text(salvar)), 10_000)!!.isEnabled,
            )
            campo!!.text = "codigo alterado"
            assertTrue(
                "Salvar não ligou com a mudança",
                device.wait(Until.findObject(By.text(salvar).enabled(true)), 10_000) != null,
            )

            // O teclado pode consumir o primeiro Voltar: fecha o IME antes.
            scenario.onActivity { activity ->
                activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
            }
            device.pressBack()
            ChatUi.waitText(ChatUi.context.getString(R.string.project_files_discard_title), FAKE)
            // "Cancelar" do diálogo (button2), não o Cancelar do editor atrás dele.
            device.wait(Until.findObject(By.res("android", "button2")), 10_000)!!.click()
            assertTrue(
                "o editor fechou ao cancelar o descarte",
                device.wait(Until.hasObject(By.text("codigo alterado")), 10_000),
            )

            device.pressBack()
            ChatUi.tap(R.string.project_files_discard, FAKE)
            assertEquals("codigo", File(pasta(PROJETO), "src/a.txt").readText())
        }
    }

    /** Pasta de ~/projetos ilegível: a tela diz que não conseguiu ler, em vez de parecer vazia. */
    @Test
    fun falhaAoLerAProjetosMostraErroEPermiteTentarDeNovo() {
        val raiz = File(LinuxFixture.rootfs, "root/projetos")
        val guardada = File(LinuxFixture.rootfs, "root/projetos-guardado")
        if (guardada.exists()) Fs.deleteTree(guardada.toPath())
        assertTrue("não consegui mover a pasta de projetos", raiz.renameTo(guardada))
        try {
            ActivityScenario.launch(ProjectsActivity::class.java).use {
                val erro = ChatUi.context.getString(R.string.projects_load_failed)
                ChatUi.waitText(erro, FAKE)
                // A pasta volta e o "Tentar de novo" precisa reler de verdade (o projeto aparece).
                assertTrue("não consegui devolver a pasta de projetos", guardada.renameTo(raiz))
                ChatUi.tap(R.string.projects_retry, FAKE)
                ChatUi.waitText(PROJETO, FAKE)
            }
        } finally {
            if (guardada.exists()) guardada.renameTo(raiz)
        }
    }
}
