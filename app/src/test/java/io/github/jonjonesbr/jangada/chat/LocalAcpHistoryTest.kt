package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** O ID só chega ao shell depois de passar por [LocalAcpHistory.canDelete]. */
class LocalAcpHistoryTest {

    private val agyId = "123e4567-e89b-12d3-a456-426614174000"
    private val commandCodeId = "01234567-89ab-4cde-8fab-0123456789ab"

    private val agentes = listOf(LocalAcpHistory.ANTIGRAVITY, LocalAcpHistory.COMMAND_CODE)

    @Test
    fun aceitaUuidNoFormatoDosAgentes() {
        assertTrue(LocalAcpHistory.ANTIGRAVITY.canDelete(agyId))
        assertTrue(LocalAcpHistory.COMMAND_CODE.canDelete(commandCodeId))
        // Maiúsculas também são UUID.
        assertTrue(LocalAcpHistory.ANTIGRAVITY.canDelete(agyId.uppercase()))
    }

    @Test
    fun recusaIdHostil() {
        val hostis = listOf(
            "",
            "..",
            "../../etc/passwd",
            "id; rm -rf ~",
            "id\noutro",
            "\$(id)",
            "id' OR 1=1 --",
            "id && curl exemplo.invalido",
            "$agyId ",
            " $agyId",
        )
        for (agente in agentes) {
            for (id in hostis) {
                assertFalse("$agente aceitou \"$id\"", agente.canDelete(id))
            }
        }
    }

    @Test
    fun recusaUuidSemOFormatoDoAgente() {
        // O agy espera hífens; sem eles não é o formato que ele lista.
        assertFalse(LocalAcpHistory.ANTIGRAVITY.canDelete(agyId.replace("-", "")))
        // Um caractere fora de hexadecimal.
        assertFalse(LocalAcpHistory.COMMAND_CODE.canDelete(commandCodeId.dropLast(1) + "g"))
    }
}
