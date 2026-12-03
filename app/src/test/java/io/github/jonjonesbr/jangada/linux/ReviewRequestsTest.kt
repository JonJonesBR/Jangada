package io.github.jonjonesbr.jangada.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewRequestsTest {
    @Test
    fun reconheceHttpsESshSemLevarCredenciaisParaOEndpoint() {
        val github = ReviewRequests.repository("https://utilizador:exemplo@github.com/equipe/projeto.git")!!
        assertEquals("repos/equipe/projeto", github.endpoint)
        assertEquals(github, ReviewRequests.repository("git@github.com:equipe/projeto.git"))
        val gitlab = ReviewRequests.repository("ssh://git@gitlab.com/grupo/subgrupo/projeto.git")!!
        assertEquals("projects/grupo%2Fsubgrupo%2Fprojeto", gitlab.endpoint)
    }

    @Test
    fun recusaDestinoAmbiguoOuForaDosHosts() {
        val origin = "https://github.com/equipe/projeto"
        assertNull(ReviewRequests.repository("$origin\nhttps://github.com/outra/copia"))
        assertNull(ReviewRequests.repository("ssh://git@github.com.exemplo.org/equipe/projeto"))
        assertNull(ReviewRequests.repository("https://gitlab.com/grupo/../projeto"))
        assertNull(ReviewRequests.repository("https://github.com/equipe/grupo/projeto"))
        assertNull(ReviewRequests.repository("https://github.com/equipe/projeto?destino=outro"))
    }

    @Test
    fun criaNoRepositorioExplicitoComOsCamposDeCadaHost() {
        val github = ReviewRequests.repository("https://github.com/equipe/projeto")!!
        val pr = ReviewRequests.createScript(github, "trabalho/app", "main", "O teste d'água", "linha 1\nlinha 2")
        assertTrue(pr.contains("'gh' 'api' '--hostname' 'github.com' 'repos/equipe/projeto/pulls'"))
        assertTrue(pr.contains("'-f' 'head=trabalho/app' '-f' 'base=main'"))
        assertTrue(pr.contains("'body=linha 1\nlinha 2'"))
        assertTrue(pr.contains("'title=O teste d'\\''água'"))

        val gitlab = ReviewRequests.repository("git@gitlab.com:grupo/sub/projeto.git")!!
        val mr = ReviewRequests.createScript(gitlab, "trabalho/app", "dev", "Entrega", "")
        assertTrue(mr.contains("'glab' 'api' '--hostname' 'gitlab.com' 'projects/grupo%2Fsub%2Fprojeto/merge_requests'"))
        assertTrue(mr.contains("'-f' 'source_branch=trabalho/app' '-f' 'target_branch=dev'"))
    }
}
