package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ContextUsageTest {

    @Test
    fun percentualArredondado() {
        assertEquals(50, ContextUsage(100_000, 200_000).percent)
        assertEquals(33, ContextUsage(1, 3).percent)
        assertEquals(67, ContextUsage(2, 3).percent)
    }

    @Test
    fun semTamanhoConhecidoDaZero() {
        assertEquals(0, ContextUsage(500, 0).percent)
    }

    @Test
    fun acimaDaJanelaFicaEm100() {
        assertEquals(100, ContextUsage(300, 200).percent)
    }

    @Test
    fun alertaDeContextoAltoDisparaUmaVezERearmaDepoisDeCair() {
        val alert = HighContextAlert(limit = 180_000L)
        assertEquals(false, alert.check(179_999L))
        // Replay de histórico nunca dispara.
        assertEquals(false, alert.check(200_000L, loadingHistory = true))
        // Primeira leitura real em ou acima do limite dispara uma vez.
        assertEquals(true, alert.check(180_000L))
        assertEquals(false, alert.check(210_000L))
        // Queda parcial (acima da metade) não rearma.
        assertEquals(false, alert.check(100_000L))
        assertEquals(false, alert.check(190_000L))
        // Queda abaixo da metade (ex.: compactação) rearma para avisar de novo se voltar a crescer.
        assertEquals(false, alert.check(50_000L))
        assertEquals(true, alert.check(185_000L))
        // Reset explícito também rearma.
        alert.reset()
        assertEquals(true, alert.check(180_000L))
    }
}
