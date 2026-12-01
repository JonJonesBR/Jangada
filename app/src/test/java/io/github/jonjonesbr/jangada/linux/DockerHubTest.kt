package io.github.jonjonesbr.jangada.linux

import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference

class DockerHubTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** Índice (manifest list) no formato que o Docker Hub devolve para debian:trixie-slim. */
    private val indice = JSONObject(
        """
        {"schemaVersion":2,"mediaType":"application/vnd.oci.image.index.v1+json","manifests":[
         {"mediaType":"application/vnd.oci.image.manifest.v1+json","size":529,
          "digest":"sha256:1111111111111111111111111111111111111111111111111111111111111111",
          "platform":{"architecture":"amd64","os":"linux"}},
         {"mediaType":"application/vnd.oci.image.manifest.v1+json","size":529,
          "digest":"sha256:2222222222222222222222222222222222222222222222222222222222222222",
          "platform":{"architecture":"arm64","os":"linux","variant":"v8"}},
         {"mediaType":"application/vnd.oci.image.manifest.v1+json","size":529,
          "digest":"sha256:3333333333333333333333333333333333333333333333333333333333333333",
          "platform":{"architecture":"arm","os":"linux","variant":"v7"}},
         {"mediaType":"application/vnd.oci.image.manifest.v1+json","size":566,
          "digest":"sha256:4444444444444444444444444444444444444444444444444444444444444444",
          "platform":{"architecture":"unknown","os":"unknown"}}
        ]}
        """.trimIndent(),
    )

    /** Manifesto de imagem (não índice) com duas camadas. */
    private val manifesto = JSONObject(
        """
        {"schemaVersion":2,"mediaType":"application/vnd.oci.image.manifest.v1+json",
         "config":{"mediaType":"application/vnd.oci.image.config.v1+json","size":1469,
          "digest":"sha256:5555555555555555555555555555555555555555555555555555555555555555"},
         "layers":[
          {"mediaType":"application/vnd.oci.image.layer.v1.tar+gzip","size":29133404,
           "digest":"sha256:6666666666666666666666666666666666666666666666666666666666666666"},
          {"mediaType":"application/vnd.oci.image.layer.v1.tar+gzip","size":1024,
           "digest":"sha256:7777777777777777777777777777777777777777777777777777777777777777"}
         ]}
        """.trimIndent(),
    )

    @Test
    fun escolheArm64DoIndice() {
        val digest = DockerHub.pickManifest(indice, LinuxEnv.ARCHITECTURE)
        assertEquals("sha256:2222222222222222222222222222222222222222222222222222222222222222", digest)
    }

    @Test
    fun arquiteturaAusenteViraNull() {
        assertNull(DockerHub.pickManifest(indice, "s390x"))
        assertNull(DockerHub.pickManifest(JSONObject("""{"manifests":[]}"""), "arm64"))
    }

    @Test
    fun entradaSemPlataformaEIgnorada() {
        val semPlataforma = JSONObject(
            """{"manifests":[{"digest":"sha256:8888888888888888888888888888888888888888888888888888888888888888"}]}""",
        )
        assertNull(DockerHub.pickManifest(semPlataforma, "arm64"))
    }

    @Test
    fun camadasDoManifesto() {
        val layers = DockerHub.parseLayers(manifesto)
        assertEquals(2, layers.size)
        assertEquals("sha256:6666666666666666666666666666666666666666666666666666666666666666", layers[0].digest)
        assertEquals(29133404L, layers[0].size)
        assertEquals("application/vnd.oci.image.layer.v1.tar+gzip", layers[0].mediaType)
        assertEquals(1024L, layers[1].size)
    }

    // Sem "layers" o JSON não serve: a leitura falha em vez de devolver lista vazia.
    @Test(expected = JSONException::class)
    fun manifestoSemCamadasDaErro() {
        DockerHub.parseLayers(JSONObject("""{"schemaVersion":2}"""))
    }

    @Test
    fun sha256DeTextoConhecido() {
        assertEquals(
            "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            DockerHub.sha256("abc".toByteArray()),
        )
    }

    @Test
    fun aceitaContentRangeQueComecaNoOffsetSolicitado() {
        assertEquals(DockerHub.ContentRange(1234, 1999, 2000), DockerHub.contentRange("bytes 1234-1999/2000"))
        assertEquals(DockerHub.ContentRange(0, 10, 11), DockerHub.contentRange("bytes 0-10/11"))
        assertNull(DockerHub.contentRange("bytes 6-10/*"))
        assertNull(DockerHub.contentRange("garbage"))
    }

    @Test
    fun validaDigestAntesDeUsaLoComoNomeDeCache() {
        assertTrue(DockerHub.isSha256Digest("sha256:" + "a".repeat(64)))
        assertFalse(DockerHub.isSha256Digest("sha256:../../outside"))
        assertFalse(DockerHub.isSha256Digest("sha512:" + "a".repeat(128)))
    }

    @Test
    fun retomaPrefixoAposEofEConfereRespostaRangeCompleta() {
        val bytes = "hello world".toByteArray(StandardCharsets.UTF_8)
        val layer = DockerHub.Layer(DockerHub.sha256(bytes), bytes.size.toLong(), "application/vnd.oci.image.layer.v1.tar+gzip")
        val dest = tmp.newFile("layer.tar.gz")
        val requestedRange = AtomicReference<String?>()
        val serverError = AtomicReference<Throwable?>()
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val worker = Thread {
                try {
                    repeat(2) { attempt ->
                        server.accept().use { socket ->
                            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))
                            reader.readLine()
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                if (line.startsWith("Range:", ignoreCase = true)) requestedRange.set(line.substringAfter(':').trim())
                            }
                            val (status, range, body) = if (attempt == 0) {
                                Triple("200 OK", null, bytes.copyOfRange(0, 6))
                            } else {
                                Triple("206 Partial Content", "bytes 6-10/11", bytes.copyOfRange(6, bytes.size))
                            }
                            val headers = buildString {
                                append("HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\nConnection: close\r\n")
                                if (range != null) append("Content-Range: $range\r\n")
                                append("\r\n")
                            }.toByteArray(StandardCharsets.US_ASCII)
                            socket.getOutputStream().apply { write(headers); write(body); flush() }
                        }
                    }
                } catch (e: Throwable) {
                    serverError.set(e)
                }
            }.apply { start() }
            val downloader = DockerHub("unused/repo", "http://127.0.0.1:${server.localPort}")
            try {
                downloader.download(layer, dest) { _, _ -> }
                throw AssertionError("A truncated response should fail while retaining its prefix")
            } catch (_: java.io.IOException) {
                // EOF normal preserva prefixo para a próxima tentativa.
            }
            val partial = java.io.File(dest.parentFile, "${dest.name}.part")
            assertTrue(partial.isFile)
            assertEquals("hello ", partial.readText())
            downloader.download(layer, dest) { _, _ -> }
            worker.join(5_000)
            assertNull(serverError.get())
            assertEquals("bytes=6-", requestedRange.get())
            assertEquals("hello world", dest.readText())
            assertTrue(!partial.exists())
        }
    }
}
