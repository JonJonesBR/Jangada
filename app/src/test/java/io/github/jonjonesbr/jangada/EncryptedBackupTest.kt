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
            EncryptedBackup.encrypt(EncryptedBackup.Payload(emptyMap(), emptyMap()), "senha-123")
        }
    }

    /** Arquivo no formato de antes, com senha de 6 caracteres: o mínimo novo só vale para criar. */
    @Test
    fun backupAntigoComSenhaCurtaContinuaAbrindo() {
        val old = java.util.Base64.getDecoder().decode(
            "SkdCSwAAAAEAAdTAAAAAEA8eLTxLWml4h5altMPS4fAAAAAMABEiM0RVZneImaq7AAAAZg29w/tHMSKScBU9RSSRcMeMlqvquOpi" +
                "THZNjS1ZNBMqEjQQ4QmQ7CwavNHSGEyJAygWSLS1T1VWBvDS7cbXQo8M2jVSB9kMATILFcGa087NNpPlDCn1HQ2ZiBj7MN9EGfUD" +
                "E/XI6A==",
        )
        val restored = EncryptedBackup.decrypt(old, "abc123")
        assertEquals(14, restored.settings["chat_font"])
        assertEquals("valor-de-exemplo", restored.secrets["CHAVE_TESTE"])
    }

    private class MapSecrets(val data: MutableMap<String, String>, val failOn: String? = null) : EncryptedBackup.Secrets {
        override fun has(name: String) = name in data
        override fun get(name: String) = data[name]
        override fun put(name: String, value: String) {
            if (name == failOn) throw IllegalStateException("keystore")
            data[name] = value
        }
        override fun remove(name: String) {
            data.remove(name)
        }
    }

    @Test
    fun backupDoAparelhoAcimaDoTetoFalhaSemLerTudo() {
        val big = java.io.ByteArrayInputStream(ByteArray(64))
        assertThrows(java.io.IOException::class.java) { EncryptedBackup.readDevice(big, max = 32) }
        assertEquals(32, EncryptedBackup.readDevice(java.io.ByteArrayInputStream(ByteArray(32)), max = 32).size)
    }

    @Test
    fun falhaNoKeystoreDesfazAsChavesENaoMudaOsAjustes() {
        val secrets = MapSecrets(mutableMapOf("A_KEY" to "velha"), failOn = "C_KEY")
        var imported: Map<String, Any?>? = null
        val payload = EncryptedBackup.Payload(
            settings = mapOf("simple_mode" to true),
            secrets = linkedMapOf("A_KEY" to "nova", "B_KEY" to "nova", "C_KEY" to "nova"),
        )
        assertThrows(IllegalStateException::class.java) {
            EncryptedBackup.restoreDevice(payload, secrets) { imported = it }
        }
        assertEquals(mapOf("A_KEY" to "velha"), secrets.data)
        assertEquals(null, imported)
    }

    @Test
    fun restauraChavesAntesDosAjustes() {
        val secrets = MapSecrets(mutableMapOf())
        var keysWhenSettings: Map<String, String>? = null
        val payload = EncryptedBackup.Payload(settings = mapOf("max_agents" to 2), secrets = mapOf("A_KEY" to "v"))
        EncryptedBackup.restoreDevice(payload, secrets) { keysWhenSettings = secrets.data.toMap() }
        assertEquals(mapOf("A_KEY" to "v"), keysWhenSettings)
    }
}
