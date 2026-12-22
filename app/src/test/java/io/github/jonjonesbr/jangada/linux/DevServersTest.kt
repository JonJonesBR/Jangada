package io.github.jonjonesbr.jangada.linux

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DevServersTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val head = "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n"
    private fun row(port: Int, state: String, uid: Int) =
        "   0: 0100007F:%04X 00000000:0000 %s 00000000:00000000 00:00000000 00000000 %5d        0 1 1 0\n".format(port, state, uid)

    @Test
    fun soPortasEmEscutaDoApp() {
        val table = head + row(5173, "0A", 10123) + row(8080, "0A", 1000) + row(4000, "01", 10123) + "lixo\n"
        assertEquals(setOf(5173), DevServers.listeningPorts(table, 10123))
    }

    @Test
    fun soPaginaContaComoSite() {
        val html = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<title>\n Meu  jogo </title>"
        assertEquals(DevServers.Site(3000, "Meu jogo"), DevServers.parse(3000, html))
        assertEquals(DevServers.Site(3000, null), DevServers.parse(3000, "HTTP/1.1 302 Found\r\nLocation: /login\r\n\r\n"))
        assertNull(DevServers.parse(3000, "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n{}"))
        assertNull(DevServers.parse(3000, "SSH-2.0-OpenSSH"))
    }

    @Test
    fun achaUmServidorDeVerdadeEPulaODoApp() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    while (true) server.accept().use { client ->
                        client.getInputStream().bufferedReader().readLine()
                        client.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n<title>Oi</title>".toByteArray(),
                        )
                    }
                }
            }
            tmp.newFile("tcp").writeText(head + row(server.localPort, "0A", 7))
            assertEquals(listOf(DevServers.Site(server.localPort, "Oi")), DevServers.find(7, emptySet(), tmp.root))
            assertEquals(emptyList<DevServers.Site>(), DevServers.find(7, setOf(server.localPort), tmp.root))
        }
    }
}
