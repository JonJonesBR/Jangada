package io.github.jonjonesbr.jangada.chat

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.linux.Fs
import io.github.jonjonesbr.jangada.linux.LinuxFixture
import io.github.jonjonesbr.jangada.linux.Workspace
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Chat do Claude: buscar nas conversas (Histórico > Buscar) e o anexo que ficou no rascunho volta ao abrir
 * o chat. Com o claude falso; nenhuma conta nem chave.
 */
@RunWith(AndroidJUnit4::class)
class ClaudeHistoryTest {
    companion object {
        private const val FAKE = "claude"
        private const val PKG = "io.github.jonjonesbr.jangada"
        private val PASTA_RAIZ = Workspace.claudeProjectKey("/root/projetos")

        @JvmStatic
        @BeforeClass
        fun preparar() = LinuxFixture.withFakes
    }

    private val context = ChatUi.context
    private val device = ChatUi.device
    private val conversasRaiz: File get() = File(LinuxFixture.rootfs, "root/.claude/projects/$PASTA_RAIZ")
    private val longa: File get() = File(conversasRaiz, "conversa-longa.jsonl")
    private val outraPasta: File get() = File(LinuxFixture.rootfs, "root/.claude/projects/${Workspace.claudeProjectKey("/root/outro")}")
    private val busca: File get() = File(conversasRaiz, "busca-1.jsonl")
    private val sessoesFixture: List<File>
        get() = (0 until 55).map { File(conversasRaiz, "regressao-$it.jsonl") } + listOf(
            File(conversasRaiz, "regressao-antiga.jsonl"),
            File(conversasRaiz, "regressao-sem-titulo.jsonl"),
        )
    private val fixturesApagar: List<File>
        get() = sessoesFixture + listOf(
            File(conversasRaiz, "regressao-arquivo-alheio.txt"),
            File(conversasRaiz, "apagar-individual.jsonl"),
            File(conversasRaiz, "apagar-individual"),
            File(conversasRaiz, "apagar-lote.jsonl"),
            File(conversasRaiz, "manter-individual.jsonl"),
            File(conversasRaiz, "falha-atual.jsonl"),
            File(outraPasta, "preservar.jsonl"),
        )

    @Before
    fun comecarDoZero() {
        ChatUi.closeAllChats()
        LinuxFixture.clearFakeLogs()
    }

    @After
    fun limparFixtures() {
        if (conversasRaiz.exists()) runCatching { Fs.setMode(conversasRaiz.toPath(), 0b111_101_101) }
        Fs.deleteTree(busca.toPath())
        Fs.deleteTree(longa.toPath())
        fixturesApagar.forEach { Fs.deleteTree(it.toPath()) }
    }

    private fun linha(texto: String) = """{"type":"user","message":{"role":"user","content":"$texto"}}"""

    /** Espera o elemento [seletor] aparecer; falha com a tela se não aparecer. */
    private fun achar(seletor: BySelector, descricao: String): UiObject2 {
        val achado = device.wait(Until.findObject(seletor), 30_000)
        if (achado == null) fail("$descricao não apareceu.\nNa tela: ${ChatUi.screenTexts()}")
        return achado!!
    }

    /** O campo de texto do diálogo de busca: o EditText que não é a caixa do chat (que tem o id chat_input). */
    private fun campoDoDialogo(): UiObject2 {
        val fim = System.currentTimeMillis() + 15_000
        while (true) {
            val campo = device.findObjects(By.clazz("android.widget.EditText"))
                .firstOrNull { it.resourceName?.endsWith("chat_input") != true }
            if (campo != null) return campo
            if (System.currentTimeMillis() > fim) throw AssertionError("o campo da busca não apareceu.\nNa tela: ${ChatUi.screenTexts()}")
            Thread.sleep(300)
        }
    }

    @Test
    fun buscaAchaConversa() {
        conversasRaiz.mkdirs()
        busca.writeText(linha("falamos da palavra jaboticaba aqui"))
        ChatUi.open(TerminalService.CLAUDE).use {
            assertNotNull("a caixa do chat não apareceu", device.wait(Until.findObject(By.res(PKG, "chat_input")), 30_000))
            achar(By.res(PKG, "chat_menu"), "O botão de mais opções").click()
            ChatUi.tap(R.string.chat_menu_history, FAKE)
            ChatUi.tap(R.string.chat_history_search, FAKE)
            val campo = campoDoDialogo()
            campo.text = "jaboticaba"
            ChatUi.tap(R.string.chat_history_search_go, FAKE)
            // O título só existe no painel de resultados (a conversa aparece também no Histórico, por isso o título vem antes).
            val titulo = context.getString(R.string.chat_history_search_results, "jaboticaba")
            achar(By.text(titulo), "O título \"$titulo\"")
            assertTrue("o resultado não mostra a conversa.\nNa tela: ${ChatUi.screenTexts()}", device.findObject(By.textContains("jaboticaba")) != null)
        }
    }

    @Test
    fun apagarTudoIncluiMaisDeCinquentaSessaoAntigaESemTitulo() {
        fixturesApagar.forEach { Fs.deleteTree(it.toPath()) }
        conversasRaiz.mkdirs()
        repeat(55) { index ->
            File(conversasRaiz, "regressao-$index.jsonl").apply {
                writeText(linha("conversa de regressão $index"))
                setLastModified(1_000_000L + index)
            }
        }
        File(conversasRaiz, "regressao-antiga.jsonl").apply {
            writeText(linha("conversa antiga fora da lista"))
            setLastModified(1_000L)
        }
        File(conversasRaiz, "regressao-sem-titulo.jsonl").apply {
            writeText("""{"type":"user","isMeta":true,"message":{"role":"user","content":"sem título"}}""")
            setLastModified(2_000L)
        }
        File(conversasRaiz, "regressao-arquivo-alheio.txt").writeText("preservar")
        outraPasta.mkdirs()
        File(outraPasta, "preservar.jsonl").writeText(linha("outro trabalho"))

        ChatUi.open(TerminalService.CLAUDE).use {
            val device = ChatUi.device
            val menu = device.wait(Until.findObject(By.res(PKG, "chat_menu")), 30_000)
            assertNotNull("o menu do chat não apareceu", menu)
            menu!!.click()
            ChatUi.tap(R.string.chat_menu_history, FAKE)
            val history = UiScrollable(UiSelector().scrollable(true))
            history.setMaxSearchSwipes(20)
            assertTrue(
                "a opção de apagar o histórico não apareceu",
                history.scrollIntoView(UiSelector().text(context.getString(R.string.chat_history_delete_all))),
            )
            ChatUi.tap(R.string.chat_history_delete_all, FAKE)
            ChatUi.tap(R.string.chat_delete, FAKE)

            val deadline = System.currentTimeMillis() + 30_000
            while (sessoesFixture.any { it.exists() } && System.currentTimeMillis() < deadline) {
                Thread.sleep(200)
            }
            sessoesFixture.forEach { assertFalse("sessão ficou no histórico: ${it.name}", it.exists()) }
            assertEquals("preservar", File(conversasRaiz, "regressao-arquivo-alheio.txt").readText())
            assertTrue("outro trabalho foi alterado", File(outraPasta, "preservar.jsonl").exists())
        }
    }

    @Test
    fun selecaoIncluiConversaAntigaForaDasCinquentaMaisRecentes() {
        conversasRaiz.mkdirs()
        repeat(55) { index ->
            File(conversasRaiz, "regressao-$index.jsonl").apply {
                writeText(linha("Conversa recente $index"))
                setLastModified(1_000_000L + index)
            }
        }
        val antiga = File(conversasRaiz, "regressao-antiga.jsonl").apply {
            writeText(linha("Conversa antiga para apagar"))
            setLastModified(1_000L)
        }
        val recente = File(conversasRaiz, "regressao-0.jsonl")

        ChatUi.open(TerminalService.CLAUDE).use {
            achar(By.res(PKG, "chat_menu"), "O botão de mais opções").click()
            ChatUi.tap(R.string.chat_menu_history, FAKE)
            ChatUi.tap(R.string.chat_history_delete_row, FAKE)
            achar(By.text(context.getString(R.string.chat_history_delete_title)), "A lista de exclusão")
            val selecao = UiScrollable(UiSelector().scrollable(true))
            selecao.setMaxSearchSwipes(30)
            assertTrue(selecao.scrollIntoView(UiSelector().text("Conversa antiga para apagar")))
            achar(By.text("Conversa antiga para apagar"), "A conversa antiga").click()
            val apagar = botaoApagarSelecao(1)
            val cancelar = achar(By.text(context.getString(android.R.string.cancel)), "O botão para cancelar")
            val areaApagar = apagar.visibleBounds
            val areaCancelar = cancelar.visibleBounds
            assertTrue("O rodapé deve ficar abaixo da lista",
                minOf(areaApagar.top, areaCancelar.top) >= selecao.visibleBounds.bottom)
            assertTrue("Os dois botões devem ficar visíveis na mesma linha",
                areaApagar.top < areaCancelar.bottom && areaCancelar.top < areaApagar.bottom)
            apagar.click()
            ChatUi.tap(R.string.chat_delete, FAKE)

            val limite = System.currentTimeMillis() + 15_000
            while (antiga.exists() && System.currentTimeMillis() < limite) Thread.sleep(100)
            assertFalse("A conversa antiga deveria ser apagada", antiga.exists())
            assertTrue("A conversa não selecionada deveria continuar salva", recente.exists())
        }
    }

    @Test
    fun apagarLoteAtualizaListaERemoveAnexos() {
        fixturesApagar.forEach { Fs.deleteTree(it.toPath()) }
        conversasRaiz.mkdirs()
        val apagarJsonl = File(conversasRaiz, "apagar-individual.jsonl").apply {
            writeText(linha("Conversa apagar"))
            setLastModified(2_000_000L)
        }
        val apagarAnexos = File(conversasRaiz, "apagar-individual").apply {
            mkdir()
            File(this, "anexo.txt").writeText("anexo")
        }
        val outroJsonl = File(conversasRaiz, "apagar-lote.jsonl").apply {
            writeText(linha("Outra conversa para apagar"))
            setLastModified(1_500_000L)
        }
        val manterJsonl = File(conversasRaiz, "manter-individual.jsonl").apply {
            writeText(linha("Conversa manter"))
            setLastModified(1_000_000L)
        }

        ChatUi.open(TerminalService.CLAUDE).use {
            achar(By.res(PKG, "chat_menu"), "O botão de mais opções").click()
            ChatUi.tap(R.string.chat_menu_history, FAKE)
            ChatUi.tap(R.string.chat_history_delete_row, FAKE)
            ChatUi.tap(R.string.batch_select_all, FAKE)
            ChatUi.tap(R.string.batch_clear_selection, FAKE)
            achar(By.text("Conversa apagar"), "A conversa para apagar").click()
            achar(By.text("Outra conversa para apagar"), "A segunda conversa para apagar").click()
            confirmarSelecao(2)
            ChatUi.tap(R.string.chat_delete, FAKE)

            val deadline = System.currentTimeMillis() + 15_000
            while ((apagarJsonl.exists() || apagarAnexos.exists() || outroJsonl.exists()) && System.currentTimeMillis() < deadline) {
                Thread.sleep(200)
            }
            assertFalse("o arquivo da conversa deveria ter sido apagado", apagarJsonl.exists())
            assertFalse("a pasta de anexos deveria ter sido apagada", apagarAnexos.exists())
            assertFalse("a segunda conversa deveria ter sido apagada", outroJsonl.exists())
            assertTrue("a conversa desmarcada deveria continuar salva", manterJsonl.exists())

            achar(By.text(context.getString(R.string.chat_history_delete_title)), "A lista de exclusão reaberta")
            achar(By.text("Conversa manter"), "A conversa mantida na lista")
            assertTrue(
                "a conversa apagada não deveria continuar na lista.\nNa tela: ${ChatUi.screenTexts()}",
                device.findObject(By.text("Conversa apagar")) == null,
            )
        }
    }

    @Test
    fun falhaAoApagarSessaoAtualMantemNaListaERecuperaChat() {
        fixturesApagar.forEach { Fs.deleteTree(it.toPath()) }
        conversasRaiz.mkdirs()
        val falhaJsonl = File(conversasRaiz, "falha-atual.jsonl").apply {
            writeText("""{"type":"summary","summary":"Resumo falha"}""" + "\n" + linha("mensagem falha"))
        }

        val intent = Intent(context, ChatActivity::class.java)
            .putExtra(ChatActivity.EXTRA_AGENT_ID, TerminalService.CLAUDE)
            .putExtra(ChatActivity.EXTRA_FOLDER, "")
            .putExtra(ChatActivity.EXTRA_RESUME, "falha-atual")
        ActivityScenario.launch<ChatActivity>(intent).use {
            ChatUi.openAnywayIfAsked()
            achar(By.res(PKG, "chat_menu"), "O botão de mais opções").click()
            ChatUi.tap(R.string.chat_menu_history, FAKE)
            ChatUi.tap(R.string.chat_history_delete_row, FAKE)
            achar(By.text("Resumo falha"), "A conversa atual na lista de exclusão").click()
            confirmarSelecao(1)

            Fs.setMode(conversasRaiz.toPath(), 0b101_101_101)
            try {
                ChatUi.tap(R.string.chat_delete, FAKE)
                achar(By.text(context.getString(R.string.chat_history_delete_title)), "A lista de exclusão após falha")
                achar(By.text("Resumo falha"), "A conversa que falhou ainda na lista")
                assertTrue("o arquivo não apagado deveria continuar no disco", falhaJsonl.exists())
            } finally {
                Fs.setMode(conversasRaiz.toPath(), 0b111_101_101)
            }

            device.pressBack()
            ChatUi.openAnywayIfAsked(waitMs = 2_000)
            achar(By.res(PKG, "chat_input"), "A caixa do chat recuperada após fechar a sessão")
        }
    }

    private fun confirmarSelecao(count: Int) {
        botaoApagarSelecao(count).click()
    }

    private fun botaoApagarSelecao(count: Int): UiObject2 {
        val label = context.getString(R.string.batch_delete_selection, count)
        val exact = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(label), java.util.regex.Pattern.CASE_INSENSITIVE)
        return achar(By.text(exact), "O botão para apagar a seleção")
    }

    @Test
    fun voltarAConversaLongaDepoisDeUmaHoraPerguntaAntes() {
        conversasRaiz.mkdirs()
        val resposta = """{"type":"assistant","timestamp":"2026-01-01T12:00:00Z","message":{"content":[{"type":"text","text":"resposta antiga"}],""" +
            """"usage":{"input_tokens":10,"cache_read_input_tokens":230000,"output_tokens":5}}}"""
        longa.writeText(linha("pergunta antiga") + "\n" + resposta + "\n")
        val intent = Intent(context, ChatActivity::class.java)
            .putExtra(ChatActivity.EXTRA_AGENT_ID, TerminalService.CLAUDE)
            .putExtra(ChatActivity.EXTRA_FOLDER, "")
            .putExtra(ChatActivity.EXTRA_RESUME, "conversa-longa")
        ActivityScenario.launch<ChatActivity>(intent).use {
            ChatUi.waitText("resposta antiga", FAKE)
            ChatUi.send("mensagem da volta")
            ChatUi.waitText(context.getString(R.string.cost_return_title), FAKE)
            // Só a escolha envia: até lá o agente não recebeu nada.
            assertFalse(LinuxFixture.fakeLog(FAKE).contains("mensagem da volta"))
            ChatUi.tap(R.string.cost_send_anyway, FAKE)
            ChatUi.waitLog(FAKE, "mensagem da volta")
        }
    }

    @Test
    fun anexoDoRascunhoVolta() {
        val arquivo = File(LinuxFixture.rootfs, "root/projetos/anexos/rascunho-teste.txt").apply {
            parentFile!!.mkdirs()
            writeText("oi")
        }
        val rascunhos = ChatDrafts(context)
        val chave = TerminalService.chatKey(TerminalService.CLAUDE, "")
        rascunhos.putAttachments(chave, listOf(Triple("rascunho-teste.txt", "/root/projetos/anexos/rascunho-teste.txt", "text/plain")))
        try {
            // Sem EXTRA_NEW: abre o chat como ele estava, com o rascunho guardado.
            val intent = Intent(context, ChatActivity::class.java)
                .putExtra(ChatActivity.EXTRA_AGENT_ID, TerminalService.CLAUDE)
                .putExtra(ChatActivity.EXTRA_FOLDER, "")
            ActivityScenario.launch<ChatActivity>(intent).use {
                ChatUi.openAnywayIfAsked()
                ChatUi.waitText("rascunho-teste.txt", FAKE)
            }
        } finally {
            rascunhos.putAttachments(chave, emptyList())
            Fs.deleteTree(arquivo.toPath())
        }
    }
}
