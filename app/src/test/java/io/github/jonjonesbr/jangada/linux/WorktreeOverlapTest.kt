package io.github.jonjonesbr.jangada.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorktreeOverlapTest {

    @Test
    fun uneDiffComArquivosSemCommit() {
        val files = WorktreeOverlap.changedFiles("a.kt\u0000pasta/b.kt\u0000\n", " M c.kt\u0000?? d.kt\u0000")
        assertEquals(setOf("a.kt", "pasta/b.kt", "c.kt", "d.kt"), files)
    }

    @Test
    fun renomeacaoContaOCaminhoAntigo() {
        val files = WorktreeOverlap.changedFiles("", "R  novo.kt\u0000velho.kt\u0000\n")
        assertEquals(setOf("novo.kt", "velho.kt"), files)
    }

    @Test
    fun mesmoArquivoNoDiffENoStatusContaUmaVez() {
        val files = WorktreeOverlap.changedFiles("a.kt\u0000", " M a.kt\u0000")
        assertEquals(setOf("a.kt"), files)
    }

    @Test
    fun semNadaEhVazio() {
        assertTrue(WorktreeOverlap.changedFiles("\n", "\n").isEmpty())
    }

    @Test
    fun soIrmasComInterseccaoEntram() {
        val mine = setOf("a.kt", "b.kt", "c.kt")
        val siblings = mapOf(
            "zeta" to setOf("c.kt", "z.kt"),
            "alfa" to setOf("b.kt", "a.kt", "x.kt"),
            "livre" to setOf("q.kt"),
        )
        val overlap = WorktreeOverlap.overlaps(mine, siblings)
        assertEquals(listOf("alfa", "zeta"), overlap.keys.toList())
        assertEquals(listOf("a.kt", "b.kt"), overlap["alfa"])
        assertEquals(listOf("c.kt"), overlap["zeta"])
    }

    @Test
    fun semArquivosOuSemIrmasEhVazio() {
        assertTrue(WorktreeOverlap.overlaps(emptySet(), mapOf("a" to setOf("x.kt"))).isEmpty())
        assertTrue(WorktreeOverlap.overlaps(setOf("x.kt"), emptyMap()).isEmpty())
    }

    @Test
    fun mostraNoMaximoCincoArquivos() {
        val seis = (1..6).map { "f$it.kt" }
        val preview = WorktreeOverlap.preview(seis)
        assertEquals(seis.take(5), preview.files)
        assertEquals(1, preview.more)
    }

    @Test
    fun listaCurtaNaoTemResto() {
        val preview = WorktreeOverlap.preview(listOf("a.kt", "b.kt"))
        assertEquals(listOf("a.kt", "b.kt"), preview.files)
        assertEquals(0, preview.more)
    }
}
