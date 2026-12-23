package io.github.jonjonesbr.jangada.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiscardTest {
    @Test
    fun recusaRenomeacaoEArquivoSemCommitParaVoltar() {
        assertEquals(Discard.Refusal.RENAME, Discard.refusal(Git.Change("b", "R ", from = "a"), hasHead = true))
        assertEquals(Discard.Refusal.NO_HEAD, Discard.refusal(Git.Change("a", " M"), hasHead = false))
        assertNull(Discard.refusal(Git.Change("a", " M"), hasHead = true))
        assertNull(Discard.refusal(Git.Change("a", "??"), hasHead = false))
        assertNull(Discard.refusal(Git.Change("a", "A "), hasHead = false))
    }
}
