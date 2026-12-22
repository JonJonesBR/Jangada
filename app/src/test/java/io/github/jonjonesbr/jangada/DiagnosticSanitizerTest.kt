package io.github.jonjonesbr.jangada

import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticSanitizerTest {

    @Test
    fun redigeCabecalhosAuthorizationCaseInsensitive() {
        val bearer = "tok_" + "a".repeat(20)
        val basic = "dXNlcjp" + "wYXNz"
        val input = "GET /v1/models\nAuthorization: Bearer $bearer\nauthorization: basic $basic\n"
        val expected = "GET /v1/models\nAuthorization: Bearer [REDACTED]\nauthorization: basic [REDACTED]\n"
        assertEquals(expected, DiagnosticSanitizer.redact(input))
    }

    @Test
    fun redigeCredenciaisEmUrls() {
        val pass = "s3cr3t" + "Pass99"
        val input = "fatal: failed to clone https://alice:$pass@github.com/org/repo.git and http://bot:${pass}@example.org:8080/a"
        val expected = "fatal: failed to clone https://alice:[REDACTED]@github.com/org/repo.git and http://bot:[REDACTED]@example.org:8080/a"
        assertEquals(expected, DiagnosticSanitizer.redact(input))
    }

    @Test
    fun redigePrefixosConhecidosDeTokens() {
        val tokens = listOf(
            "sk-" + "a".repeat(24),
            "sk-ant-" + "b".repeat(20),
            "ghp_" + "1".repeat(24),
            "gho_" + "2".repeat(24),
            "ghu_" + "3".repeat(24),
            "ghs_" + "4".repeat(24),
            "ghr_" + "5".repeat(24),
            "github_pat_" + "6".repeat(24),
            "glpat-" + "x".repeat(20),
            "AIza" + "B".repeat(24),
            "xoxb-" + "9".repeat(14),
            "xoxp-" + "8".repeat(14),
        )
        for (token in tokens) {
            val redacted = DiagnosticSanitizer.redact("error using $token in request")
            assertEquals("error using [REDACTED] in request", redacted)
        }
    }

    @Test
    fun redigeAtribuicoesDeVariaveisSensiveisPreservandoNome() {
        val secret = "abc" + "123xyz"
        val input = listOf(
            "OPENAI_API_KEY=$secret",
            "github_token=\"$secret\"",
            "CLIENT_SECRET='$secret'",
            "db_password = $secret",
            "ADMIN_PASSWD=$secret; next=1",
        ).joinToString("\n")
        val expected = listOf(
            "OPENAI_API_KEY=[REDACTED]",
            "github_token=[REDACTED]",
            "CLIENT_SECRET=[REDACTED]",
            "db_password = [REDACTED]",
            "ADMIN_PASSWD=[REDACTED]; next=1",
        ).joinToString("\n")
        assertEquals(expected, DiagnosticSanitizer.redact(input))
    }

    @Test
    fun preservaTextoNormalStackTracesCaminhosEVersoes() {
        val input = """
            Jangada 1.52.1
            Android 15 (API 35)
            java.lang.IllegalStateException: falha no processo
                at io.github.jonjonesbr.jangada.SecretStore.get(SecretStore.kt:42)
                at /root/projetos/jangada/app/src/main/java/io/github/jonjonesbr/jangada/Diagnostics.kt
            URL pública sem senha: https://github.com:443/JonJonesBR/Jangada
            Contagem TOKEN_USAGE=120 e PATH=/usr/bin
        """.trimIndent()
        assertEquals(input, DiagnosticSanitizer.redact(input))
    }
}
