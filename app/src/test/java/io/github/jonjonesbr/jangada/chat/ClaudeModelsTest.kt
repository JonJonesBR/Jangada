package io.github.jonjonesbr.jangada.chat

import io.github.jonjonesbr.jangada.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeModelsTest {
    @Test
    fun cadaModeloTemUmNomeQueAPessoaEntende() {
        val labels = ClaudeModels.ALIASES.map { alias -> ClaudeModels.label(alias) { "texto $it" } }
        assertEquals(
            listOf("texto ${R.string.chat_model_default}", "Fable", "Opus", "texto ${R.string.model_opusplan}", "Sonnet", "Haiku"),
            labels,
        )
        // Um modelo digitado no painel, fora da lista, aparece pelo nome.
        assertEquals("Claude-opus-4-7", ClaudeModels.label("claude-opus-4-7") { "" })
    }

    @Test
    fun modelosEspecificosDaAnthropicSaoEscolhiveisComNomeProprio() {
        assertEquals(
            mapOf(
                "claude-opus-5-6" to "Opus 5.6",
                "claude-opus-5-5" to "Opus 5.5",
                "claude-sonnet-5-6" to "Sonnet 5.6",
                "claude-sonnet-5-5" to "Sonnet 5.5",
                "claude-haiku-5-5" to "Haiku 5.5",
                "claude-fable-5-2" to "Fable 5.2",
            ),
            ClaudeModels.SPECIFIC.associateWith { ClaudeModels.label(it) { "" } },
        )
        // Toda versão específica é uma escolha do app e cabe no argumento do Claude Code.
        for (id in ClaudeModels.SPECIFIC) {
            assertTrue(id, id in ClaudeModels.CHOICES)
            assertTrue(id, ClaudeModels.isChoice(id))
            assertTrue(id, ClaudeModels.isAllowed(id))
        }
        // Um id fora das listas continua aceito como texto, mas não é uma opção de lista.
        assertTrue(ClaudeModels.isAllowed("claude-opus-4-7[1m]"))
        assertFalse(ClaudeModels.isChoice("claude-opus-4-7"))
        assertFalse(ClaudeModels.isAllowed("claude-opus-5-5; rm -rf /"))
    }

    @Test
    fun haikuEspecificoContaComoHaiku() {
        assertTrue(ClaudeModels.isHaiku("haiku"))
        assertTrue(ClaudeModels.isHaiku("claude-haiku-5-5"))
        assertFalse(ClaudeModels.isHaiku("opus"))
        assertFalse(ClaudeModels.isHaiku("claude-opus-5-5"))
    }

    @Test
    fun oFableAvisaDoGastoAParte() {
        assertEquals(R.string.model_fable_note, ClaudeModels.noteRes("fable"))
        assertEquals(R.string.model_fable_note, ClaudeModels.noteRes("claude-fable-5-2"))
        assertEquals(null, ClaudeModels.noteRes("opus"))
    }
}
