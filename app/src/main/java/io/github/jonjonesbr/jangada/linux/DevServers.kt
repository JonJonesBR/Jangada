package io.github.jonjonesbr.jangada.linux

import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Encontra os sites que os agentes deixaram rodando no celular (`npm run dev`, `python -m http.server`...).
 * O Debian divide a rede com o Android, então basta procurar em localhost. Fora da thread principal.
 */
internal object DevServers {
    data class Site(val port: Int, val title: String?) {
        val url: String get() = "http://localhost:$port/"
    }

    /** Portas usuais dos servidores de desenvolvimento, para quando o Android não deixa ler /proc/net. */
    private val COMMON_PORTS = (3000..3010) + listOf(1234, 1313, 4000, 4173, 4200, 4321, 5000, 5001) + (5173..5180) +
        listOf(5500, 5555, 6006) + (8000..8010) + (8080..8090) + listOf(8787, 8888, 9000, 9090, 19006)

    private const val LISTEN = "0A"
    private const val CONNECT_MS = 300
    private const val READ_MS = 2_000
    private const val MAX_READ = 32 * 1024
    private val TITLE = Regex("<title[^>]*>([^<]*)</title>", RegexOption.IGNORE_CASE)
    private val HTML = Regex("^content-type:\\s*text/html", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

    /** Os sites no ar, sem as portas do próprio app ([ownPorts]). */
    fun find(uid: Int, ownPorts: Set<Int>, proc: File = File("/proc/net")): List<Site> {
        val listening = listOf("tcp", "tcp6").mapNotNull { name ->
            runCatching { File(proc, name).readText() }.getOrNull()?.let { listeningPorts(it, uid) }
        }.flatten().toSortedSet()
        val ports = if (listening.isEmpty()) COMMON_PORTS else listening.toList()
        return ports.filter { it !in ownPorts }.mapNotNull(::probe)
    }

    /** Portas em escuta abertas por [uid], de um texto no formato de /proc/net/tcp. */
    fun listeningPorts(table: String, uid: Int): Set<Int> = table.lineSequence().drop(1).mapNotNull { line ->
        val fields = line.trim().split(Regex("\\s+"))
        if (fields.size < 8 || fields[3] != LISTEN || fields[7].toIntOrNull() != uid) return@mapNotNull null
        fields[1].substringAfterLast(':').toIntOrNull(16)?.takeIf { it in 1..65535 }
    }.toSet()

    /** Pede a página inicial. Null se nada responde, ou se a resposta não é uma página. */
    fun probe(port: Int): Site? {
        for (address in listOf("127.0.0.1", "::1")) {
            val answer = runCatching { request(InetAddress.getByName(address), port) }.getOrNull() ?: continue
            return parse(port, answer)
        }
        return null
    }

    internal fun parse(port: Int, answer: String): Site? {
        if (!answer.startsWith("HTTP/")) return null
        val head = answer.substringBefore("\r\n\r\n")
        // Um redirecionamento (para /login, por exemplo) também é um site.
        val redirect = head.substringAfter(' ', "").startsWith("3")
        if (!redirect && !HTML.containsMatchIn(head)) return null
        val title = TITLE.find(answer)?.groupValues?.get(1)?.replace(Regex("\\s+"), " ")?.trim()?.take(80)
        return Site(port, title?.ifEmpty { null })
    }

    private fun request(address: InetAddress, port: Int): String? = Socket().use { socket ->
        socket.connect(InetSocketAddress(address, port), CONNECT_MS)
        socket.soTimeout = READ_MS
        socket.getOutputStream().run {
            write("GET / HTTP/1.1\r\nHost: localhost:$port\r\nAccept: text/html\r\nConnection: close\r\n\r\n".toByteArray())
            flush()
        }
        val buffer = ByteArray(MAX_READ)
        var size = 0
        val deadline = System.nanoTime() + READ_MS * 1_000_000L
        try {
            while (size < buffer.size && System.nanoTime() < deadline) {
                val read = socket.getInputStream().read(buffer, size, buffer.size - size)
                if (read < 0) break
                size += read
                if (String(buffer, 0, size, Charsets.UTF_8).contains("</title>", ignoreCase = true)) break
            }
        } catch (_: IOException) {
            // Servidor que não fecha a conexão: vale o que já chegou.
        }
        if (size == 0) null else String(buffer, 0, size, Charsets.UTF_8)
    }
}
