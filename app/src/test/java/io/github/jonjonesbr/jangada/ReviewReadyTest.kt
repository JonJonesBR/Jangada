package io.github.jonjonesbr.jangada

import io.github.jonjonesbr.jangada.ReviewReady.Review
import io.github.jonjonesbr.jangada.chat.ChatState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewReadyTest {

    private val sha = "a".repeat(40)

    @Test
    fun contaCommitsEArquivosSemCommit() {
        val r = ReviewReady.parse(0, "3\n", 0, " M a.kt\u0000?? b.kt\u0000", false)
        assertEquals(Review(3, 2), r)
    }

    @Test
    fun semCommitSemArquivosNaoMostra() {
        assertNull(ReviewReady.parse(0, "0\n", 0, "", false))
    }

    @Test
    fun soArquivosSemCommit() {
        assertEquals(Review(0, 1), ReviewReady.parse(0, "0", 0, "?? x\u0000", false))
    }

    @Test
    fun falhaDeCommandoEhNull() {
        assertNull(ReviewReady.parse(128, "", 0, "", false))
        assertNull(ReviewReady.parse(0, "1", 1, "", false))
        assertNull(ReviewReady.parse(-1, "", -1, "", false))
    }

    @Test
    fun saidaCortadaEhNull() {
        assertNull(ReviewReady.parse(0, "2", 0, " M a\u0000", true))
    }

    @Test
    fun numeroInvalidoEhNull() {
        assertNull(ReviewReady.parse(0, "abc", 0, " M a\u0000", false))
        assertNull(ReviewReady.parse(0, "", 0, " M a\u0000", false))
        assertNull(ReviewReady.parse(0, "-2", 0, " M a\u0000", false))
    }

    @Test
    fun mostraSoParado() {
        val r = Review(1, 0)
        assertTrue(ReviewReady.shows(ChatState.READY, r))
        assertTrue(ReviewReady.shows(ChatState.ASLEEP, r))
        assertTrue(ReviewReady.shows(ChatState.STOPPED, r))
        assertFalse(ReviewReady.shows(ChatState.WORKING, r))
        assertFalse(ReviewReady.shows(ChatState.WAITING, r))
    }

    @Test
    fun naoMostraSemRevisao() {
        assertFalse(ReviewReady.shows(ChatState.READY, null))
    }

    @Test
    fun leituraVenceAposIntervalo() {
        assertTrue(ReviewReady.isStale(null, 1_000L))
        assertFalse(ReviewReady.isStale(1_000L, 20_000L))
        assertFalse(ReviewReady.isStale(1_000L, 30_999L))
        assertTrue(ReviewReady.isStale(1_000L, 31_000L))
    }

    @Test
    fun relogioAndouParaTrasForcaLeitura() {
        assertTrue(ReviewReady.isStale(5_000L, 1_000L))
    }

    @Test
    fun reconheceSha() {
        assertTrue(ReviewReady.isSha(sha))
        assertFalse(ReviewReady.isSha("abc"))
        assertFalse(ReviewReady.isSha(sha.uppercase()))
    }
}
