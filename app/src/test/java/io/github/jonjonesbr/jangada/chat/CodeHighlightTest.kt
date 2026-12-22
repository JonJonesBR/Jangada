package io.github.jonjonesbr.jangada.chat

import io.github.jonjonesbr.jangada.chat.CodeHighlight.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeHighlightTest {

    private fun marks(language: String, code: String): List<Pair<Kind, String>> =
        CodeHighlight.tokens(code, checkNotNull(CodeHighlight.forLanguage(language)))
            .map { it.kind to code.substring(it.start, it.end) }

    @Test
    fun kotlin() {
        assertEquals(
            listOf(
                Kind.KEYWORD to "val",
                Kind.STRING to "\"a \\\" b\"",
                Kind.COMMENT to "// fim \"x\"",
                Kind.KEYWORD to "if",
                Kind.NUMBER to "1.5f",
                Kind.COMMENT to "/* um\n dois */",
                Kind.KEYWORD to "return",
            ),
            marks("kotlin", "val x1 = \"a \\\" b\" // fim \"x\"\nif (y > 1.5f) /* um\n dois */ return"),
        )
    }

    @Test
    fun membroComNomeDePalavraChaveFicaSemCor() {
        assertEquals(listOf(Kind.KEYWORD to "const"), marks("js", "const a = b.default"))
    }

    @Test
    fun shellSoAbreComentarioNoComecoDaPalavra() {
        assertEquals(
            listOf(Kind.KEYWORD to "if", Kind.NUMBER to "0", Kind.COMMENT to "# nota"),
            marks("bash", "if [ \$# -gt 0 ] # nota"),
        )
    }

    @Test
    fun aspasSemFimParamNaLinha() {
        assertEquals(listOf(Kind.STRING to "'abc", Kind.KEYWORD to "def"), marks("python", "x = 'abc\ndef"))
        assertEquals(listOf(Kind.STRING to "`a\nb`"), marks("ts", "`a\nb`"))
    }

    @Test
    fun yamlNaoConfundeApostrofoComTexto() {
        assertEquals(listOf(Kind.STRING to "'x'", Kind.KEYWORD to "true"), marks("yml", "a: don't\nb: 'x'\nc: true"))
    }

    @Test
    fun htmlColoreTagsEAtributosMasNaoOTexto() {
        assertEquals(
            listOf(
                Kind.COMMENT to "<!-- c -->", Kind.KEYWORD to "a", Kind.STRING to "\"x\"", Kind.KEYWORD to "a",
            ),
            marks("html", "<!-- c --><a href=\"x\">it's \"texto\" 12</a>"),
        )
    }

    @Test
    fun linguagemPelaExtensaoOuPeloNome() {
        assertSame(CodeHighlight.forLanguage("kotlin"), CodeHighlight.forFile("app/src/Main.KT"))
        assertNotNull(CodeHighlight.forFile("docker/Dockerfile"))
        assertNull(CodeHighlight.forFile("LEIAME"))
        assertNull(CodeHighlight.forLanguage(""))
        assertTrue(CodeHighlight.tokens("val x", null).isEmpty())
    }

    @Test
    fun respeitaOsLimitesESempreTermina() {
        val kotlin = CodeHighlight.forLanguage("kt")
        assertEquals(3, CodeHighlight.tokens("1 2 3 4 5", kotlin, maxTokens = 3).size)
        assertTrue(CodeHighlight.tokens("1 ".repeat(CodeHighlight.MAX_CHARS), kotlin).isEmpty())
        val ugly = "\"'`/*<!--<a \\ #;{}\"\"\"\n".repeat(50)
        for (name in listOf("kt", "js", "py", "sh", "c", "go", "rs", "sql", "json", "yaml", "toml", "css", "html", "php")) {
            val tokens = CodeHighlight.tokens(ugly, CodeHighlight.forLanguage(name))
            assertTrue(name, tokens.zipWithNext().all { (a, b) -> a.end <= b.start })
            assertTrue(name, tokens.all { it.start < it.end && it.end <= ugly.length })
        }
    }
}
