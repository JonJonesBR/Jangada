package io.github.jonjonesbr.jangada

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretStorePolicyTest {

    @Test
    fun cadaAgenteRecebeSoAsChavesDele() {
        val all = listOf("ANTHROPIC_API_KEY=a=b", "OPENAI_API_KEY=o", "GITHUB_TOKEN=g")
        val rules = mapOf("OPENAI_API_KEY" to setOf("codex"), "GITHUB_TOKEN" to emptySet())
        // Sem escolha salva, a chave vai para todos.
        assertEquals(listOf(all[0]), SecretStore.forAgent(all, "claude-code", { rules[it] }))
        assertEquals(all.take(2), SecretStore.forAgent(all, "codex", { rules[it] }))
        // No terminal que a pessoa abre, todas.
        assertEquals(all, SecretStore.forAgent(all, null, { rules[it] }))
    }

    @Test
    fun validaNomesPermitidosParaChaves() {
        val valid = listOf(
            "A_",
            "OPENAI_API_KEY",
            "_CUSTOM_KEY",
            "KEY_123",
            "A" + "B".repeat(63),
        )
        for (name in valid) {
            assertTrue("Esperava valido: $name", SecretStore.VALID_NAME.matches(name))
        }
    }

    @Test
    fun rejeitaNomesInvalidosParaChaves() {
        val invalid = listOf(
            "",
            "A",
            "1KEY",
            "openai_api_key",
            "MY-KEY",
            "MY KEY",
            "A" + "B".repeat(64),
        )
        for (name in invalid) {
            assertFalse("Esperava invalido: $name", SecretStore.VALID_NAME.matches(name))
        }
    }

    @Test
    fun identificaVariaveisReservadasIndependenteDeCaixa() {
        assertTrue(SecretStore.isReserved("PATH"))
        assertTrue(SecretStore.isReserved("path"))
        assertTrue(SecretStore.isReserved("LD_PRELOAD"))
        assertTrue(SecretStore.isReserved("ld_library_path"))
        assertTrue(SecretStore.isReserved("PROOT_TMP_DIR"))
        assertTrue(SecretStore.isReserved("proot_tmp_dir"))

        assertFalse(SecretStore.isReserved("OPENAI_API_KEY"))
        assertFalse(SecretStore.isReserved("openai_api_key"))
        assertFalse(SecretStore.isReserved("GITHUB_TOKEN"))
    }
}
