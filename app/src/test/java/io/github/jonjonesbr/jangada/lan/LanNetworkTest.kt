package io.github.jonjonesbr.jangada.lan

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class LanNetworkTest {

    private fun ipv4(text: String) = InetAddress.getByName(text) as Inet4Address

    @Test
    fun aceitaEnderecosPrivadosDaLan() {
        assertTrue(LanNetwork.isUsableLocalIpv4(ipv4("192.168.0.10")))
        assertTrue(LanNetwork.isUsableLocalIpv4(ipv4("10.1.2.3")))
        assertTrue(LanNetwork.isUsableLocalIpv4(ipv4("172.16.5.4")))
        assertTrue(LanNetwork.isUsableLocalIpv4(ipv4("100.72.1.9")))
    }

    @Test
    fun recusaLoopbackLinkLocalEPublico() {
        assertFalse(LanNetwork.isUsableLocalIpv4(ipv4("127.0.0.1")))
        assertFalse(LanNetwork.isUsableLocalIpv4(ipv4("169.254.10.20")))
        assertFalse(LanNetwork.isUsableLocalIpv4(ipv4("8.8.8.8")))
    }

    @Test
    fun soAvisaTrocaDeEnderecoQuandoHaviaUmAnteriorDiferente() {
        assertTrue(LanNetwork.shouldAnnounceAddressChange("192.168.0.10", "192.168.0.11"))
        assertFalse(LanNetwork.shouldAnnounceAddressChange("192.168.0.10", "192.168.0.10"))
        assertFalse(LanNetwork.shouldAnnounceAddressChange(null, "192.168.0.11"))
        assertFalse(LanNetwork.shouldAnnounceAddressChange("192.168.0.10", null))
    }

    @Test
    fun prefereWifiOuEthernetForaDeVpn() {
        assertTrue(LanNetwork.isLinkTransport(wifi = true, ethernet = false, vpn = false))
        assertTrue(LanNetwork.isLinkTransport(wifi = false, ethernet = true, vpn = false))
        assertFalse(LanNetwork.isLinkTransport(wifi = false, ethernet = false, vpn = false))
        assertFalse(LanNetwork.isLinkTransport(wifi = true, ethernet = false, vpn = true))
    }
}
