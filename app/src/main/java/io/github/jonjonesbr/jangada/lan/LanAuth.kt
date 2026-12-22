package io.github.jonjonesbr.jangada.lan

import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/**
 * Autenticação por PIN de 6 dígitos e tokens de sessão em memória para o servidor LAN.
 * Tentativas inválidas são contadas por endereço de origem, com bloqueio crescente a cada rodada:
 * um aparelho que erra o PIN não tranca o painel para os outros (nem para o dono).
 */
class LanAuth(
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    sealed class AuthResult {
        class Ok(val token: String, val csrfToken: String = "") : AuthResult()
        object Invalid : AuthResult()
        class Locked(val retryAfterSec: Int) : AuthResult()
    }

    private val random = SecureRandom()
    private val lock = Any()

    /** Sessão do painel: quando entrou, último uso (em [nowMs]) e token CSRF por sessão. */
    private class Session(val createdMs: Long, var lastUsedMs: Long, val csrfToken: String)

    /** Tentativas de um endereço: falhas seguidas e quantos bloqueios já levou (o próximo dura o dobro). */
    private class AddressAttempts {
        var failures = 0
        var lockouts = 0
        var lockedUntilMs = 0L
        var lastSeenMs = 0L
    }

    @Volatile
    private var pin: String = generatePin()
    private val sessions = HashMap<String, Session>()
    private val attempts = HashMap<String, AddressAttempts>()

    /** Avisado (fora da trava) quando um endereço fica bloqueado, para a tela avisar o usuário. */
    @Volatile
    var onLocked: ((address: String?, retryAfterSec: Int) -> Unit)? = null

    fun currentPin(): String = pin

    /** Gera um novo PIN, limpa tentativas falhas e invalida todas as sessões ativas. */
    fun regeneratePin(): String = synchronized(lock) {
        pin = generatePin()
        attempts.clear()
        sessions.clear()
        pin
    }

    /** Revoga todas as sessões ativas (sem trocar o PIN). */
    fun revokeAll() = synchronized(lock) {
        sessions.clear()
    }

    /**
     * Confere o PIN. [address] é o IP de quem pediu: as falhas contam por endereço, e só ele fica
     * bloqueado. Sem endereço (testes, chamada interna), todas as tentativas caem no mesmo balde.
     */
    fun authenticate(candidate: String?, address: String? = null): AuthResult {
        val key = address?.trim().orEmpty()
        var lockedSec = 0
        val result = synchronized(lock) {
            val now = nowMs()
            val record = attempts.getOrPut(key) { AddressAttempts() }
            record.lastSeenMs = now
            if (now < record.lockedUntilMs) {
                return@synchronized AuthResult.Locked(remainingSeconds(record.lockedUntilMs - now))
            }
            if (constantTimeEquals(candidate?.trim().orEmpty(), pin)) {
                attempts.remove(key)
                val token = generateToken()
                val csrfToken = generateToken()
                forgetExpired(now)
                // Teto de sessões: a usada há mais tempo sai para a nova entrar.
                while (sessions.size >= MAX_SESSIONS) {
                    val oldest = sessions.entries.minByOrNull { it.value.lastUsedMs }?.key ?: break
                    sessions.remove(oldest)
                }
                sessions[token] = Session(now, now, csrfToken)
                return@synchronized AuthResult.Ok(token, csrfToken)
            }
            record.failures++
            if (record.failures >= MAX_FAILURES) {
                // Bloqueio crescente: cada rodada de erros do mesmo aparelho espera o dobro da anterior.
                record.failures = 0
                record.lockouts++
                val durationMs = lockoutMs(record.lockouts)
                record.lockedUntilMs = now + durationMs
                lockedSec = (durationMs / 1000L).toInt()
                trimAttempts(now, key)
                return@synchronized AuthResult.Locked(lockedSec)
            }
            trimAttempts(now, key)
            AuthResult.Invalid
        }
        if (lockedSec > 0) onLocked?.invoke(key.ifEmpty { null }, lockedSec)
        return result
    }

    /** Quantos endereços estão bloqueados agora (o painel avisa sem guardar os IPs na tela). */
    fun blockedCount(): Int = synchronized(lock) {
        val now = nowMs()
        attempts.values.count { now < it.lockedUntilMs }
    }

    fun isValidSession(token: String?): Boolean = synchronized(lock) {
        if (token.isNullOrBlank()) return false
        val now = nowMs()
        // Comparação em tempo constante, como no PIN (o mapa é pequeno).
        val found = sessions.keys.firstOrNull { constantTimeEquals(token, it) } ?: return false
        val session = sessions[found] ?: return false
        if (expired(session, now)) {
            sessions.remove(found)
            return false
        }
        // Cada uso renova a ociosidade, até o teto absoluto.
        session.lastUsedMs = now
        true
    }

    fun removeSession(token: String?) {
        if (token.isNullOrBlank()) return
        synchronized(lock) { sessions.remove(token) }
    }

    /** Confere se a sessão ainda está ativa sem renovar o tempo de ociosidade (usado no ping SSE). */
    fun isSessionActive(token: String?): Boolean = csrfTokenFor(token) != null

    /** Token CSRF da sessão ativa [token], ou null se a sessão não existir/expirou. */
    fun csrfTokenFor(token: String?): String? = synchronized(lock) {
        if (token.isNullOrBlank()) return null
        val now = nowMs()
        val found = sessions.keys.firstOrNull { constantTimeEquals(token, it) } ?: return null
        val session = sessions[found] ?: return null
        if (expired(session, now)) {
            sessions.remove(found)
            return null
        }
        session.csrfToken
    }

    /** Confere em tempo constante o token CSRF enviado no cabeçalho para a sessão [sessionToken]. */
    fun isValidCsrf(sessionToken: String?, csrfHeader: String?): Boolean {
        val expected = csrfTokenFor(sessionToken) ?: return false
        val actual = csrfHeader?.trim().orEmpty()
        if (actual.isEmpty()) return false
        return constantTimeEquals(actual, expected)
    }

    /** Esquece as sessões vencidas por ociosidade ou pelo teto absoluto. */
    private fun forgetExpired(now: Long) {
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            if (expired(iterator.next().value, now)) iterator.remove()
        }
    }

    private fun expired(session: Session, now: Long): Boolean =
        now - session.lastUsedMs > SESSION_IDLE_MS || now - session.createdMs > SESSION_TTL_MS

    private fun remainingSeconds(remainingMs: Long): Int =
        (((remainingMs) + 999L) / 1000L).toInt().coerceAtLeast(1)

    /** 30 s, 1 min, 2 min… até o teto de 15 min. */
    private fun lockoutMs(lockouts: Int): Long =
        (LOCKOUT_MS shl (lockouts - 1).coerceIn(0, 5)).coerceAtMost(MAX_LOCKOUT_MS)

    /**
     * Mantém o mapa de endereços pequeno: um visitante novo (ou varredura da rede) não pode crescer
     * sem fim. Sai primeiro quem não está bloqueado e foi visto há mais tempo; [keep] nunca sai.
     */
    private fun trimAttempts(now: Long, keep: String) {
        if (attempts.size <= MAX_TRACKED_ADDRESSES) return
        while (attempts.size > MAX_TRACKED_ADDRESSES) {
            val others = attempts.entries.filter { it.key != keep }
            val victim = others
                .filter { now >= it.value.lockedUntilMs }
                .minByOrNull { it.value.lastSeenMs }
                ?: others.minByOrNull { it.value.lockedUntilMs }
                ?: break
            attempts.remove(victim.key)
        }
    }

    fun extractSessionCookie(cookieHeader: String?): String? {
        if (cookieHeader.isNullOrBlank()) return null
        for (part in cookieHeader.split(';')) {
            val idx = part.indexOf('=')
            if (idx <= 0) continue
            val name = part.substring(0, idx).trim()
            if (name == COOKIE_NAME) {
                return part.substring(idx + 1).trim().takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    /**
     * Proteção contra DNS rebinding: aceita apenas IP literal (ou localhost/loopback) e, quando o
     * servidor informa [expectedHost]/[expectedPort], exige correspondência com o endereço vinculado.
     */
    fun isHostAllowed(host: String?, expectedHost: String? = null, expectedPort: Int? = null): Boolean {
        if (host.isNullOrBlank()) return false
        val parsed = parseAuthority(host.trim()) ?: return false
        val (hostname, port) = parsed
        if (!isLocalOrIpHost(hostname)) return false
        // Com porta fixa o Host precisa trazê-la: sem porta o navegador fala com 80/443, não com o painel.
        if (expectedPort != null && port != expectedPort) return false
        if (expectedHost != null) {
            val expected = expectedHost.trim().lowercase()
            val normalized = hostname.lowercase()
            if (normalized != expected && !isLoopbackHost(normalized)) return false
        }
        return true
    }

    /**
     * Proteção contra CSRF e DNS rebinding: o `Host` precisa ser aceito por [isHostAllowed] e, se o
     * navegador enviar `Origin`, o esquema precisa ser http/https e o host(+porta) precisa bater com
     * o `Host` permitido.
     */
    fun isOriginAllowed(
        origin: String?,
        host: String?,
        expectedHost: String? = null,
        expectedPort: Int? = null,
        expectedScheme: String? = null,
    ): Boolean {
        if (!host.isNullOrBlank() && !isHostAllowed(host, expectedHost, expectedPort)) return false
        if (origin.isNullOrBlank()) return true
        if (host.isNullOrBlank()) return false
        val uri = runCatching { URI(origin.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        if (expectedScheme != null && scheme != expectedScheme.lowercase()) return false
        val originHost = uri.host ?: return false
        val originAuthority = if (uri.port > 0) "$originHost:${uri.port}" else originHost
        return originAuthority.equals(host.trim(), ignoreCase = true) &&
            isHostAllowed(originAuthority, expectedHost, expectedPort)
    }

    private fun parseAuthority(raw: String): Pair<String, Int?>? {
        if (raw.isEmpty() || raw.any { it.isWhitespace() || it == '/' || it == '@' }) return null
        if (raw.startsWith("[")) {
            val close = raw.indexOf(']')
            if (close <= 1) return null
            val host = raw.substring(1, close)
            val rest = raw.substring(close + 1)
            val port = if (rest.isEmpty()) null else if (rest.startsWith(":")) rest.substring(1).toIntOrNull() ?: return null else return null
            return host to port
        }
        val colon = raw.indexOf(':')
        if (colon < 0) return raw to null
        if (raw.indexOf(':', colon + 1) >= 0) return null
        val host = raw.substring(0, colon)
        val port = raw.substring(colon + 1).toIntOrNull() ?: return null
        if (host.isEmpty() || port !in 1..65535) return null
        return host to port
    }

    private fun isLoopbackHost(host: String): Boolean =
        host == "localhost" || host == "127.0.0.1" || host == "::1"

    private fun isLocalOrIpHost(host: String): Boolean {
        val h = host.lowercase()
        if (isLoopbackHost(h)) return true
        if (IPV4.matches(h)) {
            return h.split('.').all { it.toIntOrNull()?.let { n -> n in 0..255 } == true }
        }
        return IPV6.matches(h)
    }

    private fun generatePin(): String {
        val code = random.nextInt(1_000_000)
        return String.format(Locale.US, "%06d", code)
    }

    private fun generateToken(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(Locale.US, it) }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        return MessageDigest.isEqual(
            a.toByteArray(Charsets.UTF_8),
            b.toByteArray(Charsets.UTF_8),
        )
    }

    companion object {
        const val COOKIE_NAME = "jangada_sid"
        const val CSRF_HEADER = "x-jangada-csrf"
        const val CSRF_HEADER_OUT = "X-Jangada-CSRF"
        private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
        private val IPV6 = Regex("""^[0-9a-f:]*:[0-9a-f:]*$""")
        const val MAX_FAILURES = 5
        const val LOCKOUT_MS = 30_000L

        /** Teto do bloqueio de um endereço que insiste (15 min). */
        const val MAX_LOCKOUT_MS = 15 * 60_000L

        /** Endereços com histórico de tentativas guardados ao mesmo tempo. */
        const val MAX_TRACKED_ADDRESSES = 64

        /** Sessão sem uso por este tempo pede o PIN de novo. */
        const val SESSION_IDLE_MS = 12 * 60 * 60 * 1000L

        /** Teto absoluto da sessão, mesmo em uso contínuo (1 dia: o painel não fala TLS). */
        const val SESSION_TTL_MS = 24 * 60 * 60 * 1000L

        /** Quantos aparelhos podem ficar autenticados ao mesmo tempo. */
        const val MAX_SESSIONS = 8
    }
}
