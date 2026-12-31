package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgyHistoryTest {

    private val id = "0f8e6c2a-1b3d-4e5f-9a7b-c1d2e3f4a5b6"

    @Test
    fun aceitaSoUmUuidInteiro() {
        assertTrue(AgyHistory.canDelete(id))
        assertTrue(AgyHistory.canDelete(id.uppercase()))
    }

    @Test
    fun recusaIdsQuePoderiamMudarOComando() {
        val hostile = listOf(
            "", " ", "--all", "*", "..", "../$id", "$id; rm -rf /", "$id && true", "$id `id`", "\$(id)",
            "$id ", " $id", "$id\n", "$id\nrm", "$id/..", id.dropLast(1), id + "0", id.replace('-', '_'),
        )
        for (value in hostile) assertFalse(value, AgyHistory.canDelete(value))
    }
}
