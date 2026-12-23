package io.github.jonjonesbr.jangada.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.net.Socket

class LanSecretsTransportTest {

    private class FromAddress(private val ip: ByteArray) : Socket() {
        override fun getInetAddress(): InetAddress = InetAddress.getByAddress(ip)
    }

    private val computer = FromAddress(byteArrayOf(192.toByte(), 168.toByte(), 0, 20))
    private val phone = FromAddress(byteArrayOf(127, 0, 0, 1))

    private fun context(tls: Boolean): LanRouteContext {
        val bridge = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(LanBridge::class.java)) { _, _, _ -> null } as LanBridge
        return LanRouteContext(bridge, {}, { _, _ -> }) { tls }
    }

    @Test
    fun senhaEChaveSoPassamPelaRedeComHttps() {
        val out = ByteArrayOutputStream()
        assertTrue(context(tls = false).refusesSecrets(computer, out))
        val response = out.toString("UTF-8")
        assertEquals("HTTP/1.1 403 Forbidden", response.lineSequence().first())
        assertTrue(response, response.contains("https_required"))
    }

    @Test
    fun httpsENavegadorDoCelularPassam() {
        val out = ByteArrayOutputStream()
        assertFalse(context(tls = true).refusesSecrets(computer, out))
        assertFalse(context(tls = false).refusesSecrets(phone, out))
        assertEquals(0, out.size())
    }
}
