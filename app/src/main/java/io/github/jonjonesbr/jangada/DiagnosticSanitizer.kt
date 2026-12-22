package io.github.jonjonesbr.jangada

/**
 * Redige tokens, senhas e cabeçalhos de autorização antes de exibir ou copiar
 * relatórios de diagnóstico.
 */
internal object DiagnosticSanitizer {

    private const val REDACTED = "[REDACTED]"

    private val AUTH_HEADER = Regex(
        """(?i)(Authorization:\s*(?:Bearer|Basic)\s+)[^\s"']+""",
    )
    private val URL_CREDENTIALS = Regex(
        """(https?://[^/\s:@]+:)[^@\s/]+(@)""",
    )
    private val TOKEN_PREFIX = Regex(
        """\b(sk-[A-Za-z0-9_-]{16,}|gh[pousr]_[A-Za-z0-9_]{20,}|github_pat_[A-Za-z0-9_]{20,}|glpat-[A-Za-z0-9_-]{16,}|AIza[0-9A-Za-z_-]{20,}|xox[baprs]-[0-9A-Za-z-]{10,})\b""",
    )
    private val SENSITIVE_ENV = Regex(
        """(?i)\b([A-Z0-9_]*(?:API_KEY|TOKEN|SECRET|PASSWORD|PASSWD)\s*=\s*)("[^"\n]*"|'[^'\n]*'|[^\s,;]+)""",
    )

    fun redact(text: String): String {
        var sanitized = AUTH_HEADER.replace(text, "$1$REDACTED")
        sanitized = URL_CREDENTIALS.replace(sanitized, "$1$REDACTED$2")
        sanitized = TOKEN_PREFIX.replace(sanitized, REDACTED)
        sanitized = SENSITIVE_ENV.replace(sanitized, "$1$REDACTED")
        return sanitized
    }
}
