package io.github.jonjonesbr.jangada.lan

import io.github.jonjonesbr.jangada.linux.Fs
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Mostra no navegador uma pasta com páginas prontas (HTML, CSS e JS), sem servidor no Debian. Só
 * responde em 127.0.0.1 e com um código secreto no endereço, porque os outros apps do celular também
 * alcançam essa porta. Não segue links simbólicos nem entrega arquivos ocultos (.git, .env).
 */
internal class StaticSite(root: File) {
    private val root: Path = root.toPath()
    private val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(Locale.ROOT, it) }
    private var server: ServerSocket? = null
    private val workers = ThreadPoolExecutor(4, 4, 10, TimeUnit.SECONDS, ArrayBlockingQueue(64)).apply {
        allowCoreThreadTimeOut(true)
    }

    fun start() {
        val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        server = socket
        thread(name = "static-site", isDaemon = true) {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                try {
                    workers.execute { serve(client) }
                } catch (_: RejectedExecutionException) {
                    runCatching { client.close() }
                }
            }
        }
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        workers.shutdown()
    }

    /** Endereço de um arquivo da pasta ([path] com "/"). */
    fun url(path: String): String {
        val encoded = path.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        return "http://127.0.0.1:${checkNotNull(server).localPort}/$token/$encoded"
    }

    private fun serve(client: Socket) {
        client.use { socket ->
            try {
                socket.soTimeout = 10_000
                val request = LanHttp.parseRequest(socket.getInputStream(), maxBodyBytes = 0) ?: return
                val out = socket.getOutputStream()
                val file = if (request.method == "GET") resolve(request.path) else null
                if (file == null) {
                    LanHttp.writeResponse(out, 404, LanHttp.reason(404), "text/plain; charset=utf-8", "404".toByteArray())
                    return
                }
                val size = Files.size(file)
                Files.newInputStream(file, NOFOLLOW_LINKS).use { input ->
                    LanHttp.writeStream(
                        out, contentType(file.fileName.toString()), input, size,
                        mapOf("X-Content-Type-Options" to "nosniff", "Referrer-Policy" to "same-origin"),
                    )
                }
            } catch (_: Exception) {
                // Pedido torto ou navegador que desistiu: a conexão fecha, e os outros pedidos seguem.
            }
        }
    }

    /** O arquivo pedido, ou null se está fora da pasta, oculto, atrás de um link ou não existe. */
    internal fun resolve(rawPath: String): Path? {
        val decoded = runCatching { java.net.URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return null
        if (!decoded.startsWith("/$token/")) return null
        var path = root
        if (!Fs.isDir(path)) return null
        for (part in decoded.removePrefix("/$token/").split('/').filter { it.isNotEmpty() }) {
            if (part.startsWith(".") || '\u0000' in part || !Fs.isDir(path)) return null
            path = path.resolve(part)
        }
        if (Fs.isDir(path)) path = path.resolve("index.html")
        return path.takeIf { Files.isRegularFile(it, NOFOLLOW_LINKS) }
    }

    companion object {
        /** Pastas onde os projetos costumam deixar a página pronta, na ordem em que valem a pena. */
        private val FOLDERS = listOf("", "dist", "build", "public", "docs", "out", "www", "src")
        private const val MAX_PAGES = 8

        /** Páginas para oferecer: os index.html das pastas usuais e, na raiz, os outros .html. */
        fun pages(root: File): List<String> {
            val indexes = FOLDERS.map { if (it.isEmpty()) "index.html" else "$it/index.html" }.filter { page ->
                val parts = page.split('/')
                (parts.size == 1 || Fs.isDir(File(root, parts[0]).toPath())) && isPage(File(root, page))
            }
            val others = root.listFiles().orEmpty()
                .filter { it.name.endsWith(".html", ignoreCase = true) && !it.name.startsWith(".") && isPage(it) }
                .map { it.name }.sorted()
            return (indexes + others).distinct().take(MAX_PAGES)
        }

        private fun isPage(file: File) = Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)

        internal fun contentType(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "html", "htm" -> "text/html; charset=utf-8"
            "js", "mjs" -> "text/javascript; charset=utf-8"
            "css" -> "text/css; charset=utf-8"
            "json", "map" -> "application/json; charset=utf-8"
            "webmanifest" -> "application/manifest+json"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "avif" -> "image/avif"
            "ico" -> "image/x-icon"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "ttf" -> "font/ttf"
            "wasm" -> "application/wasm"
            "mp3" -> "audio/mpeg"
            "ogg" -> "audio/ogg"
            "wav" -> "audio/wav"
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            "pdf" -> "application/pdf"
            "txt", "md" -> "text/plain; charset=utf-8"
            "xml" -> "application/xml"
            else -> "application/octet-stream"
        }

        private var current: Pair<File, StaticSite>? = null

        /** O endereço de [page] em [root]. Fica um site por vez no ar: abrir outra pasta fecha o anterior. */
        @Synchronized
        fun open(root: File, page: String): String {
            current?.let { (folder, site) ->
                if (folder == root) return site.url(page)
                site.stop()
                current = null
            }
            val site = StaticSite(root)
            site.start()
            current = root to site
            return site.url(page)
        }
    }
}
