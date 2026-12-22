package io.github.jonjonesbr.jangada

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException

class EncryptedBackupTest {

    @Test
    fun cifraEDecifraAjustesEChaves() {
        val payload = EncryptedBackup.Payload(
            settings = mapOf(
                "simple_mode" to false,
                "chat_text_scale" to 1.25,
                "app_language" to "pt-BR",
                "max_agents" to 3,
                "custom_tags" to setOf("a", "b"),
            ),
            secrets = mapOf(
                "OPENAI_API_KEY" to "valor-exemplo-openai-123456",
                "ANTHROPIC_API_KEY" to "valor-exemplo-anthropic-7890",
            ),
        )
        val blob = EncryptedBackup.encrypt(payload, "senha-forte-123")
        assertTrue(blob.size > 48)

        val restored = EncryptedBackup.decrypt(blob, "senha-forte-123")
        assertEquals(false, restored.settings["simple_mode"])
        assertEquals("pt-BR", restored.settings["app_language"])
        assertEquals(3, restored.settings["max_agents"])
        assertEquals(setOf("a", "b"), restored.settings["custom_tags"])
        assertEquals("valor-exemplo-openai-123456", restored.secrets["OPENAI_API_KEY"])
        assertEquals("valor-exemplo-anthropic-7890", restored.secrets["ANTHROPIC_API_KEY"])
    }

    @Test
    fun senhaErradaOuBlobAdulteradoFalham() {
        val blob = EncryptedBackup.encrypt(
            EncryptedBackup.Payload(mapOf("a" to true), mapOf("K" to "V")),
            "segredo-99",
        )
        assertThrows(AEADBadTagException::class.java) {
            EncryptedBackup.decrypt(blob, "senha-errada")
        }
        val tampered = blob.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 0xFF).toByte() }
        assertThrows(AEADBadTagException::class.java) {
            EncryptedBackup.decrypt(tampered, "segredo-99")
        }
    }

    @Test
    fun rejeitaSenhaCurta() {
        assertThrows(IllegalArgumentException::class.java) {
            EncryptedBackup.encrypt(EncryptedBackup.Payload(emptyMap(), emptyMap()), "123")
        }
    }
}
