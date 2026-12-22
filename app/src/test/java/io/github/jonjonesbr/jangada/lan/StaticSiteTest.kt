package io.github.jonjonesbr.jangada.lan

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StaticSiteTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var root: File
    private lateinit var site: StaticSite

    @Before
    fun subir() {
        root = tmp.newFolder("projeto")
        File(root, "index.html").writeText("<h1>Olá</h1>")
        File(root, "meu jogo.html").writeText("jogo")
        File(root, "js").mkdir()
        File(root, "js/app.js").writeText("oi()")
        File(root, ".env").writeText("SEGREDO")
        val outside = tmp.newFile("fora.txt").apply { writeText("fora") }
        Files.createSymbolicLink(File(root, "link.txt").toPath(), outside.toPath())
        site = StaticSite(root)
        site.start()
    }

    @After
    fun descer() = site.stop()

    private fun get(url: String): Triple<Int, String?, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        return try {
            val code = connection.responseCode
            val body = (if (code < 400) connection.inputStream else connection.errorStream)?.bufferedReader()?.readText().orEmpty()
            Triple(code, connection.contentType, body)
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun entregaAPastaComOsTiposCertos() {
        assertEquals(Triple(200, "text/html; charset=utf-8", "<h1>Olá</h1>"), get(site.url("")))
        assertEquals("jogo", get(site.url("meu jogo.html")).third)
        assertEquals(Triple(200, "text/javascript; charset=utf-8", "oi()"), get(site.url("js/app.js")))
    }

    @Test
    fun naoEntregaOQueNaoDeve() {
        for (path in listOf(".env", "link.txt", "sumiu.html", "js")) assertEquals(path, 404, get(site.url(path)).first)
        val base = site.url("").trimEnd('/')
        assertEquals(404, get("$base/%2e%2e/fora.txt").first)
        // Sem o código do endereço, nem a página inicial.
        assertEquals(404, get(base.substringBeforeLast('/') + "/index.html").first)
        assertNull(site.resolve("/%zz"))
    }

    @Test
    fun listaAsPaginasDaPasta() {
        File(root, "dist").mkdir()
        File(root, "dist/index.html").writeText("x")
        assertEquals(listOf("index.html", "dist/index.html", "meu jogo.html"), StaticSite.pages(root))
    }
}
