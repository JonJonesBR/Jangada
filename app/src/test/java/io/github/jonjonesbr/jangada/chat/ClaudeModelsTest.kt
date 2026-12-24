package io.github.jonjonesbr.jangada.chat

import io.github.jonjonesbr.jangada.R
import org.junit.Assert.assertEquals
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
    fun oFableAvisaDoGastoAParte() {
        assertEquals(R.string.model_fable_note, ClaudeModels.noteRes("fable"))
        assertEquals(null, ClaudeModels.noteRes("opus"))
    }
}
