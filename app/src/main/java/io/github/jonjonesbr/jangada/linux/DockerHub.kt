package io.github.jonjonesbr.jangada.linux

import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * Cliente mínimo do Docker Hub: baixa as camadas de uma imagem oficial
 * (ex.: debian:trixie-slim) para a arquitetura do aparelho. É o mesmo
 * caminho que o proot-distro do Termux usa hoje para instalar distros.
 *
 * Cada camada é conferida pelo SHA-256 que o próprio registro publica.
 */
class DockerHub(private val repository: String, private val registryBase: String = REGISTRY) {

    data class Layer(val digest: String, val size: Long, val mediaType: String)
    internal data class ContentRange(val start: Long, val end: Long, val total: Long)

    class HttpError(val code: Int, host: String) : IOException("HTTP $code em $host")

    private var token: String? = null

    /**
     * Lista as camadas da imagem [reference] (tag ou digest "sha256:...") para
     * a arquitetura [architecture] (ex.: "arm64").
     */
    fun layers(reference: String, architecture: String): List<Layer> {
        var manifest = manifest(reference)
        if (manifest.optJSONArray("manifests") != null) {
            val digest = pickManifest(manifest, architecture) ?: throw IOException("imagem sem versão para $architecture")
            manifest = manifest(digest)
        }
        return parseLayers(manifest)
    }

    /** Baixa uma camada para [dest], conferindo o SHA-256 no final. */
    fun download(layer: Layer, dest: File, onProgress: (done: Long, total: Long) -> Unit) {
        download(layer, dest, onProgress, allowRestart = true)
    }

    private fun download(layer: Layer, dest: File, onProgress: (done: Long, total: Long) -> Unit, allowRestart: Boolean) {
        val part = File(dest.parentFile, "${dest.name}.part")
        if (dest.isFile && dest.length() == layer.size && sha256(dest) == layer.digest) {
            onProgress(layer.size, layer.size)
            return
        }
        dest.delete()
        var offset = part.length().takeIf { it <= layer.size } ?: 0L
        if (offset == 0L) part.delete()
        if (offset == layer.size && sha256(part) == layer.digest) {
            Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            onProgress(layer.size, layer.size)
            return
        }
        if (offset == layer.size) {
            part.delete()
            offset = 0
        }
        val connection = try {
            request("$registryBase/v2/$repository/blobs/${layer.digest}", accept = null, rangeStart = offset.takeIf { it > 0 })
        } catch (e: HttpError) {
            if (allowRestart && offset > 0 && e.code == 416) {
                part.delete()
                return download(layer, dest, onProgress, allowRestart = false)
            }
            throw e
        }
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            when {
                offset > 0 && connection.responseCode == HttpURLConnection.HTTP_OK -> {
                    // O servidor ignorou Range: use a resposta inteira e sobrescreva o parcial.
                    offset = 0
                }
                offset > 0 && connection.responseCode == HttpURLConnection.HTTP_PARTIAL -> {
                    val range = contentRange(connection.getHeaderField("Content-Range"))
                    if (range == null || range.start != offset || range.end != layer.size - 1 || range.total != layer.size) {
                        connection.disconnect()
                        part.delete()
                        if (allowRestart) return download(layer, dest, onProgress, allowRestart = false)
                        throw IOException("resposta Range não corresponde ao parcial")
                    }
                }
                connection.responseCode != HttpURLConnection.HTTP_OK -> throw IOException("resposta inesperada ao baixar camada")
            }
            if (offset > 0) {
                FileInputStream(part).use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                    }
                }
            }
            connection.inputStream.use { input ->
                FileOutputStream(part, offset > 0).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = offset
                    onProgress(done, layer.size)
                    while (done < layer.size) {
                        val wanted = minOf(buffer.size.toLong(), layer.size - done).toInt()
                        val n = input.read(buffer, 0, wanted)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        done += n
                        onProgress(done, layer.size)
                    }
                    if (done < layer.size) throw IOException("download interrompido em $done de ${layer.size} bytes")
                    if (input.read() != -1) {
                        part.delete()
                        throw IOException("camada maior que o tamanho anunciado")
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        val actual = hex(digest.digest())
        if (part.length() < layer.size) throw IOException("download incompleto: ${part.length()} de ${layer.size} bytes; parcial preservado")
        if (part.length() != layer.size || actual != layer.digest) {
            part.delete()
            throw IOException("arquivo corrompido no download (esperado ${layer.digest}, veio $actual)")
        }
        Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    /** Pedido por digest: confere se o conteúdo recebido é mesmo aquele. */
    private fun manifest(reference: String): JSONObject {
        val connection = request("$registryBase/v2/$repository/manifests/$reference", MANIFEST_TYPES)
        val bytes = try {
            connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
        if (reference.startsWith("sha256:")) {
            val actual = sha256(bytes)
            if (actual != reference) throw IOException("manifesto diferente do esperado ($reference, veio $actual)")
        }
        return JSONObject(String(bytes, Charsets.UTF_8))
    }

    /**
     * Faz um GET seguindo redirecionamentos à mão: o token só é enviado ao
     * próprio registro. A CDN para onde os arquivos redirecionam recusa
     * pedidos que carregam o token.
     */
    private fun request(url: String, accept: String?, rangeStart: Long? = null): HttpURLConnection {
        var current = URL(url)
        var retriedAuth = false
        repeat(MAX_REDIRECTS) {
            val connection = current.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            if (accept != null) connection.setRequestProperty("Accept", accept)
            if (rangeStart != null && rangeStart > 0) connection.setRequestProperty("Range", "bytes=$rangeStart-")
            if (current.host == REGISTRY_HOST) connection.setRequestProperty("Authorization", "Bearer ${token()}")

            val code = connection.responseCode
            when {
                code in 200..299 -> return connection
                code in 300..399 -> {
                    val location = connection.getHeaderField("Location")
                    connection.disconnect()
                    current = URL(current, location ?: throw HttpError(code, current.host))
                    if (current.protocol != "https") throw IOException("redirecionamento inseguro para ${current.host}")
                }
                code == 401 && !retriedAuth && current.host == REGISTRY_HOST -> {
                    connection.disconnect()
                    token = null
                    retriedAuth = true
                }
                else -> {
                    connection.disconnect()
                    throw HttpError(code, current.host)
                }
            }
        }
        throw IOException("redirecionamentos demais ao baixar $url")
    }

    private fun token(): String {
        token?.let { return it }
        val scope = URLEncoder.encode("repository:$repository:pull", "UTF-8")
        val connection = URL("$AUTH_URL?service=registry.docker.io&scope=$scope").openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", USER_AGENT)
        try {
            if (connection.responseCode !in 200..299) throw HttpError(connection.responseCode, "auth.docker.io")
            val json = JSONObject(connection.inputStream.bufferedReader().readText())
            val value = json.optString("token").ifEmpty { json.getString("access_token") }
            token = value
            return value
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        internal fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

        private fun sha256(file: File): String = FileInputStream(file).use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
            hex(digest.digest())
        }

        /**
         * Escolhe, no índice de manifestos (manifest list ou OCI index), o digest da entrada
         * linux/[architecture]. A primeira que bater vence; null se a arquitetura não existe.
         */
        internal fun pickManifest(index: JSONObject, architecture: String): String? {
            val list = index.optJSONArray("manifests") ?: return null
            for (i in 0 until list.length()) {
                val entry = list.getJSONObject(i)
                val platform = entry.optJSONObject("platform") ?: continue
                if (platform.optString("os") == "linux" && platform.optString("architecture") == architecture) {
                    return entry.getString("digest")
                }
            }
            return null
        }

        /** Camadas de um manifesto de imagem (pura). */
        internal fun parseLayers(manifest: JSONObject): List<Layer> {
            val layers = manifest.getJSONArray("layers")
            return (0 until layers.length()).map {
                val layer = layers.getJSONObject(it)
                Layer(layer.getString("digest"), layer.getLong("size"), layer.getString("mediaType"))
            }
        }

        private fun hex(digest: ByteArray) = "sha256:" + digest.joinToString("") { "%02x".format(Locale.US, it) }

        private const val REGISTRY_HOST = "registry-1.docker.io"
        private const val REGISTRY = "https://$REGISTRY_HOST"
        private const val AUTH_URL = "https://auth.docker.io/token"
        private const val USER_AGENT = "Jangada (Android)"
        private const val MAX_REDIRECTS = 6
        private val SHA256_DIGEST = Regex("^sha256:[0-9a-f]{64}$")
        private const val MANIFEST_TYPES =
            "application/vnd.oci.image.index.v1+json, " +
                "application/vnd.docker.distribution.manifest.list.v2+json, " +
                "application/vnd.oci.image.manifest.v1+json, " +
                "application/vnd.docker.distribution.manifest.v2+json"

        internal fun contentRange(value: String?): ContentRange? = Regex("^bytes (\\d+)-(\\d+)/(\\d+)$")
            .matchEntire(value.orEmpty())?.groupValues?.drop(1)?.mapNotNull(String::toLongOrNull)
            ?.takeIf { it.size == 3 }?.let { ContentRange(it[0], it[1], it[2]) }

        internal fun isSha256Digest(value: String): Boolean = SHA256_DIGEST.matches(value)
    }
}
