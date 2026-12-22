package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenTextTest {

    @Test
    fun tiraAMarcacaoEResumeOCodigo() {
        val markdown = """
            ## Pronto

            Corrigi o **login** em `Main.kt` e *testei*. Veja [o guia](https://exemplo.com/a?b=c).

            ```kotlin
            fun main() = println("**oi**")
            ```

            - [x] primeiro
            - segundo
            > nota

            | A | B |
            |---|---|
            | 1 | 2 |

            Abra https://exemplo.com/pagina/longa agora.
        """.trimIndent()
        val expected = """
            Pronto

            Corrigi o login em Main.kt e testei. Veja o guia.

            Código.

            primeiro
            segundo
            nota

            A   B
            1   2

            Abra exemplo.com agora.
        """.trimIndent()
        assertEquals(expected, SpokenText.of(markdown, "Código."))
    }

    @Test
    fun preservaContasENomesComSublinhado() {
        assertEquals("2 * 3 em minha_variavel_nova", SpokenText.of("2 * 3 em minha_variavel_nova", "x"))
    }

    @Test
    fun blocoAbertoNaoVazaCodigo() {
        assertEquals("antes\nCódigo.", SpokenText.of("antes\n```\nval x = 1", "Código."))
    }

    @Test
    fun divideSemPerderTexto() {
        val text = (1..200).joinToString(" ") { "Frase número $it." }
        val chunks = SpokenText.chunks(text, 300)
        assertTrue(chunks.all { it.length <= 300 })
        assertEquals(text, chunks.joinToString(" "))
        assertEquals(listOf("aaaaa", "aaaaa", "a"), SpokenText.chunks("a".repeat(11), 5))
        assertTrue(SpokenText.chunks("  ", 5).isEmpty())
    }
}
