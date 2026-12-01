package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DanglingIntentTest {

    @Test
    fun anunciaEmPortuguesNoFimDoTurno() {
        assertTrue(DanglingIntent.dangling("Deixa eu verificar a documentação do Freebuff rapidamente para não perder nada."))
        assertTrue(DanglingIntent.dangling("Vou executar a verificação agora."))
        assertTrue(DanglingIntent.dangling("Vou terminar a verificação da issue oficial e te dar o diagnóstico completo."))
        assertTrue(DanglingIntent.dangling("Agora vou checar se o upstream já tem issue/PR de ACP."))
        assertTrue(DanglingIntent.dangling("Vamos ver o backlog do projeto."))
        assertTrue(DanglingIntent.dangling("Agora, vou reler o arquivo."))
        // Casos reais da conversa que travou (ver o log de 29/11): anúncio depois de dois-pontos.
        assertTrue(DanglingIntent.dangling("Vou checar o status da issue oficial antes de fechar o diagnóstico."))
        assertTrue(
            DanglingIntent.dangling(
                "Estou fechando o diagnóstico com uma última verificação: quero ver o estado da issue oficial " +
                    "de modo headless do Freebuff, porque ela decide se vale continuar",
            ),
        )
    }

    @Test
    fun anunciaEmInglesNoFimDoTurno() {
        assertTrue(DanglingIntent.dangling("Let me check the documentation now."))
        assertTrue(DanglingIntent.dangling("I will check the issue status now."))
        assertTrue(DanglingIntent.dangling("I'm going to fetch the issue."))
    }

    @Test
    fun respostaDeVerdadeNaoConta() {
        assertFalse(DanglingIntent.dangling("Verifiquei e está tudo certo."))
        assertFalse(DanglingIntent.dangling("O adaptador só aceita chave de API do Codebuff (`cb_...`)."))
        assertFalse(DanglingIntent.dangling(""))
        assertFalse(DanglingIntent.dangling("   "))
    }

    @Test
    fun verboNoMeioDaFraseNaoConta() {
        // "vou" no meio de uma oração é o verbo ir, não um anúncio do que vem a seguir.
        assertFalse(DanglingIntent.dangling("Quando eu vou lá, o teste passa."))
        assertFalse(DanglingIntent.dangling("O agente vou eu mesmo conferir."))
        assertFalse(DanglingIntent.dangling("Confirmei que assim que vou rodar o build, o CI passa."))
    }

    @Test
    fun perguntaOuEsperaPelaPessoaNaoConta() {
        assertFalse(DanglingIntent.dangling("Vou aguardar você decidir."))
        assertFalse(DanglingIntent.dangling("Fico no aguardo."))
        assertFalse(DanglingIntent.dangling("Quer que eu siga com o plano?"))
        assertFalse(DanglingIntent.dangling("Should I continue?"))
        assertFalse(DanglingIntent.dangling("Let me know if you want the full diff."))
        assertFalse(DanglingIntent.dangling("Vou precisar que você confirme."))
    }

    @Test
    fun soValeAUltimaOracao() {
        assertTrue(DanglingIntent.dangling("Terminei a leitura. Vou verificar a issue agora."))
        assertFalse(DanglingIntent.dangling("Cheguei ao fim. A issue está fechada."))
        assertTrue(DanglingIntent.dangling("**Vou verificar**"))
        assertTrue(DanglingIntent.dangling("- Vou verificar"))
    }

    @Test
    fun doisPontosAnunciam() {
        assertTrue(DanglingIntent.dangling("O diagnóstico completo:"))
    }

    @Test
    fun turnoComAcaoOuComMensagemNaoRepete() {
        assertNull(DanglingIntent.retryPrompt(hasToolCalls = true, retries = 0, lastText = "Vou verificar agora."))
        assertNull(DanglingIntent.retryPrompt(hasToolCalls = false, retries = 3, lastText = "Vou verificar agora."))
        assertNull(DanglingIntent.retryPrompt(hasToolCalls = false, retries = 0, lastText = "A issue está fechada."))
    }

    @Test
    fun turnoQueAnunciaPedeAExecucao() {
        assertEquals(
            DanglingIntent.INTENT_PROMPT,
            DanglingIntent.retryPrompt(hasToolCalls = false, retries = 0, lastText = "Vou verificar a issue agora."),
        )
    }

    @Test
    fun turnoVazioFicaComOCli() {
        // O CLI já retenta o turno sem texto sozinho ("Please continue your response"): aqui, nada.
        assertNull(DanglingIntent.retryPrompt(hasToolCalls = false, retries = 0, lastText = ""))
        assertNull(DanglingIntent.retryPrompt(hasToolCalls = false, retries = 0, lastText = "  \n "))
    }

    @Test
    fun reconheceCutucadaAoRetomarAConversa() {
        // O CLI regrava a cutucada como mensagem do usuário: ao retomar, ela não vira fala da pessoa.
        assertTrue(DanglingIntent.isContinuation(DanglingIntent.INTENT_PROMPT))
        assertTrue(DanglingIntent.isContinuation("Please continue your response. Along with thinking, also tell the user what is happening or what you plan to do next."))
        assertFalse(DanglingIntent.isContinuation("Continue de onde parou."))
        assertFalse(DanglingIntent.isContinuation("Use a ferramenta de shell para rodar: echo oi"))
        assertFalse(DanglingIntent.isContinuation("You ended the turn right after announcing a plan, but I have a question."))
    }

    @Test
    fun replayAcumulaChunksMasSoOcultaTextosConhecidosDoCommandCode() {
        val chunks = listOf("Please continue your response. Along with ", "thinking, also tell the user what is happening or ", "what you plan to do next.")
        assertTrue(DanglingIntent.isReplayContinuation(chunks.joinToString(""), isCommandCodeReplay = true))
        assertFalse(DanglingIntent.isReplayContinuation(chunks.joinToString(""), isCommandCodeReplay = false))
        assertFalse(
            DanglingIntent.isReplayContinuation(
                DanglingIntent.INTENT_PROMPT + " I also have a question.",
                isCommandCodeReplay = true,
            ),
        )
        assertFalse(DanglingIntent.isReplayContinuation("You ended the turn right after announcing a plan, but I have a question.", true))
        assertFalse(DanglingIntent.isReplayContinuation("Please continue your response. Tell me what you plan to do next.", true))
    }
}
