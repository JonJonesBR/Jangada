package io.github.jonjonesbr.jangada.chat

import io.github.jonjonesbr.jangada.linux.Git
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiffReviewPromptTest {

    private fun build(
        changes: List<Git.Change>,
        excluded: Set<String> = emptySet(),
        hasHead: Boolean = true,
    ): String = DiffReviewPrompt.build(
        changes = changes,
        excluded = excluded,
        hasHead = hasHead,
        basePrompt = "Revise apenas o diff.",
        filesHeader = "Arquivos alterados",
        untrackedTag = "novo",
        untrackedNote = "Leia os novos diretamente.",
        moreLabel = { "+$it" },
    )

    @Test
    fun respeitaSelecaoEUsaGitDiffHeadQuandoHaHead() {
        val changes = listOf(
            Git.Change("a.kt", " M"),
            Git.Change("b.kt", " M"),
        )
        val prompt = build(changes, excluded = setOf("b.kt"), hasHead = true)
        assertTrue(prompt.contains("`git diff HEAD`"))
        assertTrue(prompt.contains("- a.kt"))
        assertFalse(prompt.contains("- b.kt"))
        assertFalse(prompt.contains("Leia os novos diretamente."))
    }

    @Test
    fun semHeadUsaGitDiffECaiParaTodosQuandoTudoEstaDesmarcado() {
        val changes = listOf(
            Git.Change("a.kt", "A "),
            Git.Change("novo.kt", "??"),
        )
        val prompt = build(changes, excluded = setOf("a.kt", "novo.kt"), hasHead = false)
        assertTrue(prompt.contains("`git diff`"))
        assertFalse(prompt.contains("`git diff HEAD`"))
        assertTrue(prompt.contains("- a.kt"))
        assertTrue(prompt.contains("- novo.kt (novo)"))
        assertTrue(prompt.contains("Leia os novos diretamente."))
    }

    @Test
    fun limitaListaATrintaArquivosEMostraRestante() {
        val changes = (1..35).map { Git.Change("src/F$it.kt", " M") }
        val prompt = build(changes)
        assertTrue(prompt.contains("- src/F30.kt"))
        assertFalse(prompt.contains("- src/F31.kt"))
        assertTrue(prompt.contains("+5"))
    }
}
