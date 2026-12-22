package io.github.jonjonesbr.jangada.service

import android.os.Handler
import android.util.Log
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.lan.LanAuth
import io.github.jonjonesbr.jangada.lan.LanNetwork
import io.github.jonjonesbr.jangada.lan.LanServer
import io.github.jonjonesbr.jangada.lan.LanTls
import io.github.jonjonesbr.jangada.lan.TerminalLanBridge
import java.io.File
import java.io.IOException
import java.net.InetAddress

/**
 * Gerencia o ciclo de vida do servidor LAN (HTTP/HTTPS, rebind em troca de rede, PIN e clientes).
 * Mantém a regra de escutar apenas no IPv4 da rede local e preserva o PIN entre rebinds.
 */
internal class LanHost(
    private val service: TerminalService,
    private val main: Handler,
    private val onBeforeStart: () -> Unit,
    private val onGoForeground: () -> Unit,
    private val onLeaveForegroundIfIdle: () -> Unit,
    private val onSessionsChanged: () -> Unit,
    onLocked: (String?, Int) -> Unit,
) {
    private var server: LanServer? = null
    /** Endereço em que o painel escuta (o IPv4 local); null quando o servidor está parado. */
    private var ip: String? = null
    /** Impressão digital SHA-256 do certificado TLS ativo; null em HTTP puro. */
    private var tlsFingerprint: String? = null
    /** O painel estava no ar: se a rede local mudar, ele volta sozinho (ver [rebindIfAddressChanged]). */
    private var wanted = false
    /** Endereço já mostrado ao usuário; se o rebind mudar, a tela avisa que há um link novo. */
    private var announcedIp: String? = null
    /** O PIN sobrevive a um rebind (o servidor novo não sorteia outro; as sessões caem com o servidor). */
    private val auth = LanAuth().apply {
        this.onLocked = { address, retryAfterSec -> main.post { onLocked(address, retryAfterSec) } }
    }

    /**
     * O endereço do painel mudou (a tela avisa que o link/QR antigo não vale mais). Só a thread principal.
     */
    var onAddressChanged: ((String) -> Unit)? = null

    val isRunning: Boolean get() = server?.isRunning == true
    val connectedClients: Int get() = server?.connectedClients ?: 0

    fun status(): TerminalService.LanStatus {
        val srv = server
        val tlsEnabled = AppSettings(service).lanTls
        if (srv == null || !srv.isRunning) {
            return TerminalService.LanStatus(
                running = false,
                url = null,
                pin = null,
                port = 0,
                connectedClients = 0,
                tls = tlsEnabled,
            )
        }
        // O painel escuta num endereço só: o link mostra esse, não o que a varredura achar agora.
        val currentIp = ip ?: LanNetwork.findLocalIpv4(service)
        val scheme = if (srv.isTls) "https" else "http"
        val url = currentIp?.let { "$scheme://$it:${srv.port}" }
        return TerminalService.LanStatus(
            running = true,
            url = url,
            pin = srv.auth.currentPin(),
            port = srv.port,
            connectedClients = srv.connectedClients,
            blockedClients = srv.auth.blockedCount(),
            tls = srv.isTls,
            certFingerprint = tlsFingerprint,
        )
    }

    fun start(): TerminalService.LanStatus {
        val current = server
        if (current != null && current.isRunning) return status()
        // Escutar no endereço curinga aceitaria dados móveis e túneis VPN; o painel é da rede local.
        val localIp = LanNetwork.findLinkIpv4(service) ?: return status()
        onBeforeStart()
        val address = runCatching { InetAddress.getByName(localIp) }.getOrNull() ?: return status()
        val tlsBundle = if (AppSettings(service).lanTls) {
            runCatching { LanTls.loadOrCreate(File(service.filesDir, "lan-tls"), localIp) }
                .onFailure { Log.w(TAG, "não foi possível preparar TLS do servidor LAN", it) }
                .getOrNull() ?: return status()
        } else {
            null
        }
        val srv = LanServer(
            bridge = TerminalLanBridge(service),
            auth = auth,
            bindAddress = address,
            onClientsChanged = { main.post { onSessionsChanged() } },
            sslContext = tlsBundle?.sslContext,
        )
        try {
            srv.start()
        } catch (e: IOException) {
            Log.w(TAG, "não foi possível iniciar o servidor LAN", e)
            return status()
        }
        server = srv
        ip = localIp
        tlsFingerprint = tlsBundle?.fingerprint
        // Só um painel que subiu de verdade volta sozinho quando a rede muda.
        wanted = true
        val previousIp = announcedIp
        announcedIp = localIp
        if (LanNetwork.shouldAnnounceAddressChange(previousIp, localIp)) {
            val url = status().url
            if (url != null) main.post { onAddressChanged?.invoke(url) }
        }
        onGoForeground()
        onSessionsChanged()
        return status()
    }

    fun stop() {
        wanted = false
        // O usuário desligou de propósito: o próximo link é um começo, não uma troca de endereço.
        announcedIp = null
        val had = server != null
        stopInternal()
        if (had) onLeaveForegroundIfIdle()
    }

    /** Para o servidor sem mexer no pedido do usuário (o rebind sobe outro em seguida). */
    fun stopInternal() {
        val srv = server ?: return
        server = null
        ip = null
        tlsFingerprint = null
        srv.stop()
        onSessionsChanged()
    }

    /** Para o servidor no encerramento do serviço/reset sem disparar notificações extras. */
    fun stopForShutdown() {
        server?.stop()
        server = null
        ip = null
        tlsFingerprint = null
        wanted = false
        announcedIp = null
    }

    /** Liga ou desliga HTTPS (TLS autoassinado) na rede local; se ativo, reinicia o servidor. */
    fun setTls(enabled: Boolean): TerminalService.LanStatus {
        AppSettings(service).lanTls = enabled
        if (isRunning) {
            stopInternal()
            return start()
        }
        onSessionsChanged()
        return status()
    }

    /** A rede mudou: o servidor escutava no IP antigo e sobe de novo no novo (ou para sem rede local). */
    fun rebindIfAddressChanged() {
        if (!wanted) return
        val srv = server
        if (srv == null || !srv.isRunning) {
            // A rede caiu antes: com endereço local de novo, o painel volta.
            start()
            return
        }
        val currentIp = LanNetwork.findLinkIpv4(service)
        if (currentIp == ip) return
        // Troca de endereço: para e sobe no novo, sem sair do primeiro plano no meio.
        stopInternal()
        if (currentIp != null) start()
        // Sem IP novo (ou bind recusado), não há por que segurar o serviço em primeiro plano.
        if (!isRunning) onLeaveForegroundIfIdle()
    }

    fun regeneratePin(): TerminalService.LanStatus {
        val srv = server ?: return status()
        srv.regeneratePin()
        onSessionsChanged()
        return status()
    }

    companion object {
        private const val TAG = "Jangada"
    }
}
