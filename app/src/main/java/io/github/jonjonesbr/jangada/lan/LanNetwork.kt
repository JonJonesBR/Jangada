package io.github.jonjonesbr.jangada.lan

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Descobre o endereço IPv4 local do aparelho na rede (preferindo Wi-Fi) para acesso via LAN.
 */
object LanNetwork {

    /** O IP muda pouco; varrer as interfaces a cada redesenho da Home custa caro na thread principal. */
    @Volatile private var cached: Pair<Long, String?>? = null

    private const val CACHE_MS = 5_000L

    /** A rede mudou (link properties): a próxima leitura descobre o IP de novo. */
    fun invalidate() {
        cached = null
    }

    fun findLocalIpv4(context: Context): String? {
        val now = android.os.SystemClock.elapsedRealtime()
        cached?.let { (at, ip) -> if (now - at <= CACHE_MS) return ip }
        return findUncached(context).also { cached = now to it }
    }

    /**
     * IPv4 da rede local de verdade (Wi-Fi, Ethernet ou ponto de acesso): dados móveis e VPN ficam
     * de fora. É o endereço em que o painel da LAN escuta (ver TerminalService.startLanServer).
     */
    fun findLinkIpv4(context: Context): String? {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        if (cm != null) {
            val active = cm.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            val link = caps != null && isLinkTransport(
                wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                ethernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            )
            if (link && active != null) {
                val ip = cm.getLinkProperties(active)?.linkAddresses
                    ?.mapNotNull { it.address as? Inet4Address }
                    ?.firstOrNull { isUsableLocalIpv4(it) }
                if (ip != null) return ip.hostAddress
            }
        }
        // Sem rede padrão de link (ex.: ponto de acesso sem internet): só as interfaces de LAN valem.
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull() ?: return null
        for (iface in interfaces) {
            val up = runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)
            if (!up) continue
            val name = iface.name.lowercase()
            if (!(name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("ap") ||
                    name.startsWith("swlan") || name.startsWith("softap"))
            ) continue
            for (addr in iface.inetAddresses) {
                if (addr is Inet4Address && isUsableLocalIpv4(addr)) return addr.hostAddress
            }
        }
        return null
    }

    private fun findUncached(context: Context): String? {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        if (cm != null) {
            val active = cm.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            val preferLink = caps != null && isLinkTransport(
                wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                ethernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            )
            if (preferLink && active != null) {
                val props = cm.getLinkProperties(active)
                val ip = props?.linkAddresses
                    ?.mapNotNull { it.address as? Inet4Address }
                    ?.firstOrNull { isUsableLocalIpv4(it) }
                if (ip != null) return ip.hostAddress
            }
        }

        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull() ?: return null
        val candidates = ArrayList<Pair<Int, String>>()
        for (iface in interfaces) {
            val up = runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)
            if (!up) continue
            val name = iface.name.lowercase()
            if (name.startsWith("tun") || name.startsWith("tap") || name.startsWith("ppp") || name.startsWith("wg") || name.startsWith("tailscale")) {
                continue
            }
            val priority = when {
                name.startsWith("wlan") || name.startsWith("eth") -> 0
                name.startsWith("ap") || name.startsWith("swlan") -> 1
                else -> 2
            }
            for (addr in iface.inetAddresses) {
                if (addr is Inet4Address && isUsableLocalIpv4(addr)) {
                    addr.hostAddress?.let { candidates += priority to it }
                }
            }
        }
        return candidates.minByOrNull { it.first }?.second
    }

    /** Rede de link de verdade: Wi‑Fi ou Ethernet, e nunca por cima de uma VPN. */
    internal fun isLinkTransport(wifi: Boolean, ethernet: Boolean, vpn: Boolean): Boolean =
        !vpn && (wifi || ethernet)

    /**
     * O painel precisa avisar que o link mudou: havia um endereço em uso e o novo é outro.
     * (O navegador não descobre o IP novo sozinho; ver `TerminalService.onLanAddressChanged`.)
     */
    internal fun shouldAnnounceAddressChange(previous: String?, current: String?): Boolean =
        previous != null && current != null && previous != current

    internal fun isUsableLocalIpv4(addr: Inet4Address): Boolean {
        if (addr.isLoopbackAddress || addr.isLinkLocalAddress) return false
        if (addr.isSiteLocalAddress) return true
        // CGNAT (100.64.0.0/10): é a faixa de redes como Tailscale e de alguns roteadores móveis.
        val b = addr.address
        return (b[0].toInt() and 0xFF) == 100 && (b[1].toInt() and 0xC0) == 0x40
    }
}
