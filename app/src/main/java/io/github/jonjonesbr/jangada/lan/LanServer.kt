package io.github.jonjonesbr.jangada.lan

import android.util.Log
import io.github.jonjonesbr.jangada.linux.FileContent
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import javax.net.ssl.SSLContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread

/**
 * Ponte entre o servidor HTTP/SSE e o estado real do aplicativo (TerminalService).
 */
interface LanBridge {
    fun snapshot(): JSONObject
    fun listProjects(): JSONArray
    fun projectFiles(request: JSONObject): JSONObject
    /** Arquivo do projeto para baixar; null se não existe ou não pode ser lido. */
    fun openProjectFile(project: String, folder: List<String>, name: String): FileContent? = null
    fun listAgents(): JSONArray
    fun listHistory(agentId: String, folder: String, query: String? = null): JSONArray
    fun exportHistory(agentId: String, folder: String, id: String, title: String): Pair<String, String>?
    fun openChat(agentId: String, folder: String, resume: String? = null, restart: Boolean = false): JSONObject
    fun closeChat(key: String): Boolean
    fun sleepChat(key: String): Boolean
    fun createProject(name: String, gitInit: Boolean): JSONObject
    fun cloneProject(url: String, folder: String): JSONObject
    fun sendMessage(key: String, text: String, attachments: List<JSONObject> = emptyList()): Boolean
    fun uploadAttachment(name: String, mimeType: String, bytes: ByteArray): JSONObject
    fun listAttachments(): JSONArray
    fun deleteAttachments(files: List<StoredAttachment>): Long?
    fun openAttachment(file: StoredAttachment): InputStream?
    fun stopChat(key: String): Boolean
    fun answerPermission(key: String, requestId: String, optionId: String?, answers: Map<String, String>?): Boolean
    fun setMode(key: String, modeId: String): Boolean
    fun setAutoApprove(key: String, enabled: Boolean): Boolean
    fun setOption(key: String, optionId: String, value: String): JSONObject
    fun stopBackground(key: String, taskId: String): Boolean
    fun continueChat(key: String): Boolean
    fun listCatalog(): JSONObject
    /** Uma ação de [LanToolsHandler]: tarefas agendadas, pontos, MCP, skills, descartar e abrir PR. */
    fun runTool(action: String, request: JSONObject): JSONObject = JSONObject().put("ok", false).put("error", "unsupported")
    fun runAgentTask(agentId: String, action: String): JSONObject
    fun gitStatus(folder: String): JSONObject
    fun gitDiff(folder: String, path: String?): JSONObject
    /** [paths] null: todas as mudanças. */
    fun gitCommit(folder: String, message: String, paths: Set<String>?): JSONObject
    fun gitSync(folder: String, action: String): JSONObject
    fun createTerminal(folder: String): JSONObject
    fun closeTerminal(handle: String): Boolean
    fun terminalScreen(handle: String): JSONObject?
    fun terminalInput(handle: String, data: String): Boolean
    fun terminalResize(handle: String, cols: Int, rows: Int): Boolean
    fun subscribeTerminal(onText: (String) -> Unit): () -> Unit
    fun getSettings(): JSONObject
    fun updateSettings(patch: JSONObject): JSONObject
    fun clearAcpDefaults(agentId: String): Boolean
    fun putSecret(name: String, value: String): JSONObject
    fun deleteSecret(name: String): Boolean
    fun systemInfo(): JSONObject
    fun systemStorage(): JSONObject
    fun cleanCaches(): JSONObject
    fun renameProject(oldName: String, newName: String): JSONObject
    fun deleteProject(name: String): JSONObject
    fun exportChat(key: String): Pair<String, String>?
    fun deleteHistory(agentId: String, folder: String, conversationId: String): Boolean
    fun createWorktree(repo: String, name: String): JSONObject
    fun copyProject(source: String, target: String): JSONObject
    fun handoffSummary(key: String): JSONObject
    fun readAsset(path: String): ByteArray?
    fun backupReady(): Boolean
    fun beginBackup(): Boolean
    fun endBackup()
    /** Sem [password], só os projetos (.tar.gz); com ela, também os logins, num arquivo cifrado. */
    fun exportBackup(out: OutputStream, password: String?)
    fun restoreBackup(input: InputStream, length: Int): JSONObject
    fun repairLinux(): JSONObject
    fun reinstallLinux(): JSONObject
    fun subscribe(onUpdate: () -> Unit): () -> Unit
}

data class StoredAttachment(val name: String, val bytes: Long, val modifiedAt: Long) {
    internal val previewType: String?
        get() = when (name.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "avif" -> "image/avif"
            "bmp" -> "image/bmp"
            "pdf" -> "application/pdf"
            "txt", "md", "log", "csv", "json" -> "text/plain; charset=utf-8".takeIf { bytes <= 1024 * 1024 }
            else -> null
        }

    internal companion object {
        fun parse(name: String, bytes: Long, modifiedAt: Long): StoredAttachment? =
            if (name.isBlank() || name == "." || name == ".." || '/' in name || '\u0000' in name ||
                bytes < 0 || modifiedAt < 0
            ) null else StoredAttachment(name, bytes, modifiedAt)

        fun parse(json: JSONObject): StoredAttachment? =
            parse(json.optString("name"), json.optLong("bytes", -1), json.optLong("modifiedAt", -1))
    }
}

/** OutputStream que anota o último write, para o vigia do export detectar cliente travado. */
internal class LastWriteOutputStream(private val out: OutputStream) : OutputStream() {
    @Volatile
    var lastWriteNanos: Long = System.nanoTime()
        private set

    override fun write(b: Int) {
        out.write(b)
        lastWriteNanos = System.nanoTime()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        lastWriteNanos = System.nanoTime()
    }

    override fun flush() {
        out.flush()
    }

    override fun close() {
        out.close()
    }
}

/**
 * Contexto leve compartilhado com os módulos de rotas HTTP do servidor LAN.
 */
internal class LanRouteContext(
    val bridge: LanBridge,
    private val onScheduleBroadcast: () -> Unit,
    private val onWatchBackupStall: (Socket, LastWriteOutputStream) -> Unit,
    private val tls: () -> Boolean,
) {
    val backupTickets = LanBackupTickets()

    fun parseBodyJson(req: LanHttp.HttpRequest): JSONObject? = parseBodyJson(req.body)

    fun parseBodyJson(body: ByteArray): JSONObject? {
        if (body.isEmpty()) return null
        return runCatching { JSONObject(String(body, Charsets.UTF_8)) }.getOrNull()
    }

    /** Escreve resposta HTTP 400 e retorna `true` para indicar que a rota foi tratada. */
    fun badRequest(out: OutputStream): Boolean {
        LanHttp.writeJson(out, 400, "Bad Request", JSONObject().put("error", "bad_request"))
        return true
    }

    /**
     * Senha de backup e chave de API só chegam por HTTPS: sem ele, quem está na mesma rede leria as duas.
     * O navegador do próprio celular não passa pela rede. Responde 403 e devolve `true` quando recusa.
     */
    fun refusesSecrets(socket: Socket, out: OutputStream): Boolean {
        if (tls() || socket.inetAddress?.isLoopbackAddress == true) return false
        LanHttp.writeJson(out, 403, "Forbidden", JSONObject().put("ok", false).put("error", "https_required"))
        return true
    }

    fun writeActionResult(out: OutputStream, ok: Boolean) {
        if (ok) {
            LanHttp.writeJson(out, 200, "OK", JSONObject().put("ok", true))
        } else {
            LanHttp.writeJson(out, 404, "Not Found", JSONObject().put("error", "chat_or_item_not_found"))
        }
    }

    fun scheduleBroadcast() = onScheduleBroadcast()

    fun watchBackupStall(socket: Socket, out: LastWriteOutputStream) =
        onWatchBackupStall(socket, out)
}

/**
 * Servidor HTTP + SSE em Kotlin puro para acesso sincronizado pelo navegador na rede local.
 */
class LanServer(
    private val bridge: LanBridge,
    val auth: LanAuth = LanAuth(),
    private val preferredPort: Int = DEFAULT_PORT,
    private val bindAddress: InetAddress? = null,
    private val onClientsChanged: (() -> Unit)? = null,
    private val maxWorkers: Int = MAX_WORKERS,
    private val maxPending: Int = MAX_PENDING,
    private val maxSseClients: Int = MAX_SSE_CLIENTS,
    private val maxTerminalSseClients: Int = MAX_TERMINAL_SSE_CLIENTS,
    private val sslContext: SSLContext? = null,
) {
    /** Indica se o servidor está escutando com HTTPS/TLS. */
    val isTls: Boolean get() = sslContext != null
    /**
     * Cliente de eventos (SSE) com escritor próprio: enviar não bloqueia quem avisa, então um cliente
     * que parou de ler (celular dormindo, Wi-Fi caído) não segura os demais. Snapshot e tela são
     * estados inteiros: só o mais novo espera, sem acumular memória. Erro de escrita derruba só este.
     */
    private class SseClient(
        private val socket: Socket,
        private val out: OutputStream,
        val sessionToken: String?,
        /** Chamado na thread do escritor quando a escrita falha (o cliente saiu). */
        private val onGone: (SseClient) -> Unit,
    ) {
        private val lock = ReentrantLock()
        private val signal = lock.newCondition()
        private var snapshot: String? = null
        private var screen: String? = null
        private var ping = false
        private var closed = false
        private val writer = thread(name = "jangada-lan-sse", isDaemon = true) { writeLoop() }

        /** Guarda o evento para o escritor enviar. O SSE só usa `snapshot`, `screen` e `ping`. */
        fun send(event: String, data: String): Boolean {
            lock.lock()
            try {
                if (closed) return false
                when (event) {
                    "snapshot" -> snapshot = data
                    "screen" -> screen = data
                    "ping" -> ping = true
                    else -> return false
                }
                signal.signalAll()
                return true
            } finally {
                lock.unlock()
            }
        }

        private fun writeLoop() {
            while (true) {
                val event: String
                val data: String
                lock.lock()
                try {
                    while (!closed && snapshot == null && screen == null && !ping) {
                        try {
                            signal.await()
                        } catch (_: InterruptedException) {
                            return
                        }
                    }
                    if (closed) return
                    val snap = snapshot
                    val scr = screen
                    // Snapshot e tela valem pelo estado mais novo; o ping só sai sem nada na frente.
                    when {
                        snap != null -> {
                            event = "snapshot"
                            data = snap
                            snapshot = null
                        }
                        scr != null -> {
                            event = "screen"
                            data = scr
                            screen = null
                        }
                        else -> {
                            event = "ping"
                            data = "{}"
                            ping = false
                        }
                    }
                } finally {
                    lock.unlock()
                }
                val ok = runCatching {
                    LanHttp.writeSseEvent(out, event, data)
                    true
                }.getOrDefault(false)
                if (!ok) {
                    close()
                    onGone(this)
                    return
                }
            }
        }

        fun close() {
            lock.lock()
            try {
                if (closed) return
                closed = true
                snapshot = null
                screen = null
                ping = false
                signal.signalAll()
            } finally {
                lock.unlock()
            }
            // Fecha o socket para soltar uma escrita travada num cliente que não lê.
            runCatching { socket.close() }
        }
    }

    private val routeContext = LanRouteContext(bridge, ::scheduleBroadcast, ::watchBackupStall) { isTls }
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workers: ExecutorService? = null
    private var scheduler: ScheduledExecutorService? = null
    private var unsubscribe: (() -> Unit)? = null
    private var unsubscribeTerminal: (() -> Unit)? = null
    private val sseLock = Any()
    private var pendingSse = 0
    private var pendingTermSse = 0
    private val sseClients = CopyOnWriteArrayList<SseClient>()
    private val terminalSseClients = CopyOnWriteArrayList<Pair<String, SseClient>>()
    private val broadcastLock = Any()
    private var pendingBroadcast: ScheduledFuture<*>? = null
    /** Falhas seguidas do snapshot: uma renderização lenta não pode derrubar todos os clientes de uma vez. */
    private var snapshotFailures = 0
    private val pendingTermBroadcasts = java.util.concurrent.ConcurrentHashMap<String, ScheduledFuture<*>>()
    private var pingTask: ScheduledFuture<*>? = null

    @Volatile
    var port: Int = 0
        private set

    val isRunning: Boolean get() = running.get()

    val connectedClients: Int get() = sseClients.size

    fun start(): Int {
        if (running.get()) return port
        val socket = openSocket()
        serverSocket = socket
        port = socket.localPort
        val workerIds = AtomicInteger(0)
        val factory = ThreadFactory { r ->
            Thread(r, "jangada-lan-worker-${workerIds.incrementAndGet()}").apply { isDaemon = true }
        }
        val pool = ThreadPoolExecutor(
            maxWorkers,
            maxWorkers,
            60L,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(maxPending),
            factory,
        ).apply { allowCoreThreadTimeOut(true) }
        workers = pool
        scheduler = Executors.newSingleThreadScheduledExecutor()
        running.set(true)

        unsubscribe = bridge.subscribe { scheduleBroadcast() }
        unsubscribeTerminal = bridge.subscribeTerminal { handle -> scheduleTerminalBroadcast(handle) }
        pingTask = scheduler?.scheduleAtFixedRate({ sendPing() }, PING_SEC, PING_SEC, TimeUnit.SECONDS)

        acceptThread = thread(name = "jangada-lan-accept") {
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (e: IOException) {
                    // Fechar o socket é o stop(): sai. Outra falha (sockets esgotados, por exemplo)
                    // é passageira e não pode derrubar o painel com isRunning ainda dizendo que está no ar.
                    if (!running.get() || socket.isClosed) break
                    Log.w(TAG, "falha ao aceitar conexão", e)
                    runCatching { Thread.sleep(ACCEPT_RETRY_MS) }
                    continue
                }
                try {
                    pool.execute { handleClient(client) }
                } catch (_: RejectedExecutionException) {
                    rejectBusy(client)
                }
            }
        }
        return port
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        unsubscribe?.invoke()
        unsubscribe = null
        unsubscribeTerminal?.invoke()
        unsubscribeTerminal = null
        synchronized(broadcastLock) {
            pendingBroadcast?.cancel(false)
            pendingBroadcast = null
            pendingTermBroadcasts.values.forEach { it.cancel(false) }
            pendingTermBroadcasts.clear()
        }
        pingTask?.cancel(false)
        pingTask = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        closeAllSse()
        auth.revokeAll()
        scheduler?.shutdownNow()
        scheduler = null
        workers?.shutdownNow()
        workers = null
        port = 0
    }

    fun regeneratePin(): String {
        val next = auth.regeneratePin()
        closeAllSse()
        return next
    }

    private fun openSocket(): ServerSocket {
        val factory = sslContext?.serverSocketFactory
        if (preferredPort > 0) {
            val bound = runCatching {
                factory?.createServerSocket(preferredPort, 32, bindAddress)
                    ?: ServerSocket(preferredPort, 32, bindAddress)
            }.getOrNull()
            if (bound != null) return bound
        }
        return factory?.createServerSocket(0, 32, bindAddress)
            ?: ServerSocket(0, 32, bindAddress)
    }

    private fun closeAllSse() {
        val clients: List<SseClient>
        val termClients: List<Pair<String, SseClient>>
        synchronized(sseLock) {
            clients = sseClients.toList()
            sseClients.clear()
            termClients = terminalSseClients.toList()
            terminalSseClients.clear()
        }
        clients.forEach { it.close() }
        termClients.forEach { it.second.close() }
        if (clients.isNotEmpty()) onClientsChanged?.invoke()
    }

    private fun closeSseForToken(token: String?) {
        if (token.isNullOrBlank()) return
        val clients = mutableListOf<SseClient>()
        val termClients = mutableListOf<SseClient>()
        synchronized(sseLock) {
            sseClients.removeIf { client ->
                if (client.sessionToken == token) {
                    clients += client
                    true
                } else {
                    false
                }
            }
            terminalSseClients.removeIf { pair ->
                if (pair.second.sessionToken == token) {
                    termClients += pair.second
                    true
                } else {
                    false
                }
            }
        }
        clients.forEach { it.close() }
        termClients.forEach { it.close() }
        if (clients.isNotEmpty()) onClientsChanged?.invoke()
    }

    private fun rejectBusy(client: Socket) {
        // Em TLS, escrever no socket dispara o handshake na acceptThread e trava novas conexões.
        if (client is javax.net.ssl.SSLSocket) {
            runCatching { client.close() }
            return
        }
        runCatching {
            client.soTimeout = 1_000
            LanHttp.writeJson(
                client.getOutputStream(),
                503,
                "Service Unavailable",
                JSONObject().put("error", "server_busy"),
            )
        }
        runCatching { client.close() }
    }

    private fun scheduleTerminalBroadcast(handle: String) {
        if (!running.get() || terminalSseClients.none { it.first == handle }) return
        synchronized(broadcastLock) {
            val prev = pendingTermBroadcasts[handle]
            if (prev != null && !prev.isDone) return
            val fut = scheduler?.schedule(
                { broadcastTerminalScreen(handle) },
                80L,
                TimeUnit.MILLISECONDS,
            )
            if (fut != null) pendingTermBroadcasts[handle] = fut
        }
    }

    private fun broadcastTerminalScreen(handle: String) {
        if (!running.get()) return
        val targets = terminalSseClients.filter { it.first == handle }
        if (targets.isEmpty()) return
        val data = runCatching { bridge.terminalScreen(handle)?.toString() }.getOrNull() ?: return
        for (pair in targets) {
            if (!pair.second.send("screen", data)) {
                terminalSseClients.remove(pair)
                pair.second.close()
            }
        }
    }

    private fun scheduleBroadcast() {
        if (!running.get() || sseClients.isEmpty()) return
        synchronized(broadcastLock) {
            if (pendingBroadcast?.isDone == false) return
            pendingBroadcast = scheduler?.schedule(
                {
                    // Uma mudança durante a captura ou o envio precisa de outro snapshot.
                    synchronized(broadcastLock) { pendingBroadcast = null }
                    broadcastSnapshot()
                },
                BROADCAST_DEBOUNCE_MS,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun broadcastSnapshot() {
        if (!running.get()) return
        val targets = sseClients.toList()
        if (targets.isEmpty()) return
        val data = runCatching { bridge.snapshot().toString() }.getOrNull()
        if (data == null) {
            // O ping segue detectando socket morto; o snapshot pode falhar por alguns ciclos sob carga.
            snapshotFailures++
            if (snapshotFailures < SNAPSHOT_FAILURES) return
            snapshotFailures = 0
        } else {
            snapshotFailures = 0
        }
        var removed = false
        for (client in targets) {
            if (data == null || !client.send("snapshot", data)) {
                if (sseClients.remove(client)) removed = true
                client.close()
            }
        }
        if (removed) onClientsChanged?.invoke()
    }

    private fun sendPing() {
        if (!running.get()) return
        if (sseClients.isNotEmpty()) {
            var removed = false
            for (client in sseClients) {
                if (!auth.isSessionActive(client.sessionToken) || !client.send("ping", "{}")) {
                    if (sseClients.remove(client)) removed = true
                    client.close()
                }
            }
            if (removed) onClientsChanged?.invoke()
        }
        for (pair in terminalSseClients) {
            if (!auth.isSessionActive(pair.second.sessionToken) || !pair.second.send("ping", "{}")) {
                terminalSseClients.remove(pair)
                pair.second.close()
            }
        }
    }

    private fun handleClient(socket: Socket) {
        var keepOpen = false
        try {
            socket.soTimeout = 15_000
            val input = socket.getInputStream()
            val out = socket.getOutputStream()
            val req = try {
                LanHttp.parseRequest(input, deferBody = DEFERRED_BODY_PATHS)
            } catch (_: LanHttp.PayloadTooLargeException) {
                LanHttp.writeJson(out, 413, "Payload Too Large", JSONObject().put("error", "payload_too_large"))
                return
            } catch (_: LanHttp.HeaderTooLargeException) {
                LanHttp.writeJson(out, 431, "Request Header Fields Too Large", JSONObject().put("error", "header_too_large"))
                drainQuietly(socket)
                return
            } catch (_: LanHttp.HeaderTimeoutException) {
                LanHttp.writeJson(out, 408, "Request Timeout", JSONObject().put("error", "header_timeout"))
                drainQuietly(socket)
                return
            } catch (_: SocketTimeoutException) {
                // Cliente parou de enviar no meio dos cabeçalhos (soTimeout de cada leitura).
                LanHttp.writeJson(out, 408, "Request Timeout", JSONObject().put("error", "header_timeout"))
                drainQuietly(socket)
                return
            } ?: return

            val expectedHost = bindAddress?.hostAddress
            val expectedPort = port.takeIf { it > 0 }
            val hostHeader = req.headers["host"]
            // Sem Host (HTTP/1.0, por exemplo) não dá para conferir DNS rebinding: recusa.
            if (hostHeader == null || !auth.isHostAllowed(hostHeader, expectedHost, expectedPort)) {
                LanHttp.writeJson(out, 403, "Forbidden", JSONObject().put("error", "invalid_host"))
                return
            }

            val expectedScheme = if (sslContext != null) "https" else "http"
            if (req.method == "POST" && !auth.isOriginAllowed(req.headers["origin"], hostHeader, expectedHost, expectedPort, expectedScheme)) {
                LanHttp.writeJson(out, 403, "Forbidden", JSONObject().put("error", "invalid_origin"))
                return
            }

            keepOpen = dispatch(socket, input, out, req, clientAddress(socket))
        } catch (e: Exception) {
            if (e !is SocketTimeoutException && e !is IOException) {
                Log.w(TAG, "Erro ao tratar requisição LAN", e)
            }
        } finally {
            if (!keepOpen) {
                runCatching { socket.close() }
            }
        }
    }

    private fun clientAddress(socket: Socket): String? =
        runCatching { socket.inetAddress?.hostAddress }.getOrNull()

    /**
     * Drena de forma limitada o que sobrou da requisição antes de fechar: sem isso o cliente
     * recebe RST e perde a resposta de erro. Lê no máximo [LanHttp.MAX_HEADER_LINE] bytes, com
     * 250 ms por leitura e 500 ms no total, então não reabre o slowloris.
     */
    private fun drainQuietly(socket: Socket) {
        val timeoutAnterior = runCatching { socket.soTimeout }.getOrDefault(0)
        val prazo = System.nanoTime() + 500_000_000L
        try {
            socket.soTimeout = 250
            val input = socket.getInputStream()
            val buf = ByteArray(1024)
            var total = 0
            while (total < LanHttp.MAX_HEADER_LINE && System.nanoTime() < prazo) {
                val n = try {
                    input.read(buf)
                } catch (_: SocketTimeoutException) {
                    break
                }
                if (n < 0) break
                total += n
            }
        } catch (_: IOException) {
            // Conexão já encerrada: nada a drenar.
        } finally {
            runCatching { socket.soTimeout = timeoutAnterior }
        }
    }

    private fun dispatch(
        socket: Socket,
        input: InputStream,
        out: OutputStream,
        req: LanHttp.HttpRequest,
        address: String?,
    ): Boolean {
        val token = auth.extractSessionCookie(req.headers["cookie"])
        val authed = auth.isValidSession(token)

        if (req.method == "GET" && req.path == "/") {
            // O PIN nunca chega pela URL: o link o carrega no fragmento (#pin=), que o navegador não
            // envia ao servidor, e a página troca por uma sessão com POST /api/auth.
            return serveAsset(out, "web/index.html", "text/html; charset=utf-8")
        }

        if (req.method == "GET") {
            val asset = STATIC_ASSETS[req.path]
            if (asset != null) {
                return serveAsset(out, asset.first, asset.second)
            }
        }

        if (req.method == "POST" && req.path == "/api/auth") {
            val json = routeContext.parseBodyJson(req)
            val pin = json?.optString("pin", "").orEmpty()
            when (val res = auth.authenticate(pin, address)) {
                is LanAuth.AuthResult.Ok -> {
                    LanHttp.writeJson(
                        out,
                        200,
                        "OK",
                        JSONObject().put("ok", true).put("csrfToken", res.csrfToken),
                        mapOf(
                            "Set-Cookie" to cookieHeader(res.token),
                            LanAuth.CSRF_HEADER_OUT to res.csrfToken,
                        ),
                    )
                }
                is LanAuth.AuthResult.Locked -> {
                    LanHttp.writeJson(
                        out,
                        429,
                        "Too Many Requests",
                        JSONObject().put("error", "locked").put("retryAfter", res.retryAfterSec),
                    )
                }
                is LanAuth.AuthResult.Invalid -> {
                    LanHttp.writeJson(out, 401, "Unauthorized", JSONObject().put("error", "invalid_pin"))
                }
            }
            return false
        }

        if (req.method == "POST" && req.path == "/api/logout") {
            if (authed && !auth.isValidCsrf(token, req.headers[LanAuth.CSRF_HEADER])) {
                LanHttp.writeJson(out, 403, "Forbidden", JSONObject().put("error", "invalid_csrf"))
                return false
            }
            auth.removeSession(token)
            closeSseForToken(token)
            LanHttp.writeJson(
                out,
                200,
                "OK",
                JSONObject().put("ok", true),
                mapOf("Set-Cookie" to clearCookieHeader()),
            )
            return false
        }

        if (!authed) {
            LanHttp.writeJson(out, 401, "Unauthorized", JSONObject().put("error", "unauthorized"))
            return false
        }

        if (req.method == "POST" && !auth.isValidCsrf(token, req.headers[LanAuth.CSRF_HEADER])) {
            LanHttp.writeJson(out, 403, "Forbidden", JSONObject().put("error", "invalid_csrf"))
            return false
        }

        if (req.method == "GET" && req.path == "/api/events") {
            val reserved = synchronized(sseLock) {
                if (sseClients.size + pendingSse >= maxSseClients) {
                    false
                } else {
                    pendingSse++
                    true
                }
            }
            if (!reserved) {
                LanHttp.writeJson(out, 429, "Too Many Requests", JSONObject().put("error", "too_many_clients"))
                return false
            }
            var added = false
            var client: SseClient? = null
            try {
                socket.soTimeout = 0
                LanHttp.writeSseHeaders(out)
                val sse = SseClient(socket, out, token) { gone ->
                    if (sseClients.remove(gone)) onClientsChanged?.invoke()
                }
                client = sse
                val active = synchronized(sseLock) {
                    if (!running.get()) {
                        false
                    } else {
                        sseClients.add(sse)
                        pendingSse--
                        added = true
                        true
                    }
                }
                if (!active) return false
                // A primeira atualização passa pela mesma fila das demais.
                scheduleBroadcast()
                onClientsChanged?.invoke()
                return true
            } finally {
                if (!added) {
                    synchronized(sseLock) { pendingSse-- }
                    // Não entrou na lista: o escritor não pode ficar parado esperando evento.
                    client?.close()
                }
            }
        }

        if (req.method == "GET" && req.path == "/api/terminals/stream") {
            val handle = req.query["handle"].orEmpty()
            val screen = if (handle.isNotEmpty()) bridge.terminalScreen(handle) else null
            if (screen == null) {
                LanHttp.writeJson(out, 404, "Not Found", JSONObject().put("error", "terminal_not_found"))
                return false
            }
            val reserved = synchronized(sseLock) {
                if (terminalSseClients.size + pendingTermSse >= maxTerminalSseClients) {
                    false
                } else {
                    pendingTermSse++
                    true
                }
            }
            if (!reserved) {
                LanHttp.writeJson(out, 429, "Too Many Requests", JSONObject().put("error", "too_many_clients"))
                return false
            }
            var added = false
            var client: SseClient? = null
            try {
                socket.soTimeout = 0
                LanHttp.writeSseHeaders(out)
                val sse = SseClient(socket, out, token) { gone -> terminalSseClients.removeIf { it.second === gone } }
                client = sse
                if (!sse.send("screen", screen.toString())) {
                    return false
                }
                val active = synchronized(sseLock) {
                    if (!running.get()) {
                        false
                    } else {
                        terminalSseClients.add(handle to sse)
                        pendingTermSse--
                        added = true
                        true
                    }
                }
                return active
            } finally {
                if (!added) {
                    synchronized(sseLock) { pendingTermSse-- }
                    // Não entrou na lista: o escritor não pode ficar parado esperando evento.
                    client?.close()
                }
            }
        }

        val handled = when {
            req.method == "GET" && req.path == "/api/state" -> {
                val csrf = auth.csrfTokenFor(token)
                val extra = if (csrf != null) mapOf(LanAuth.CSRF_HEADER_OUT to csrf) else emptyMap()
                LanHttp.writeJson(out, 200, "OK", bridge.snapshot(), extra)
                true
            }
            req.method == "GET" && req.path == "/api/csrf" -> {
                val csrf = auth.csrfTokenFor(token).orEmpty()
                LanHttp.writeJson(
                    out,
                    200,
                    "OK",
                    JSONObject().put("ok", true).put("csrfToken", csrf),
                    mapOf(LanAuth.CSRF_HEADER_OUT to csrf),
                )
                true
            }
            else -> {
                LanChatRoutes.handle(req.method, req.path, req, socket, input, out, routeContext) ||
                    LanProjectRoutes.handle(req.method, req.path, req, socket, input, out, routeContext) ||
                    LanTerminalRoutes.handle(req.method, req.path, req, socket, input, out, routeContext) ||
                    LanSystemRoutes.handle(req.method, req.path, req, socket, input, out, routeContext)
            }
        }
        if (!handled) {
            LanHttp.writeJson(out, 404, "Not Found", JSONObject().put("error", "not_found"))
        }
        return false
    }

    private fun serveAsset(out: OutputStream, path: String, contentType: String): Boolean {
        val bytes = bridge.readAsset(path)
        if (bytes == null) {
            LanHttp.writeResponse(
                out, 404, "Not Found", "text/plain; charset=utf-8", "Not Found".toByteArray(), ASSET_HEADERS,
            )
        } else {
            LanHttp.writeResponse(out, 200, "OK", contentType, bytes, ASSET_HEADERS)
        }
        return false
    }

    /**
     * Vigia do export: se o cliente parar de receber por 120 s (aba suspensa, rede caída), fecha o
     * socket. O write travado estoura, o tar é destruído no caminho de erro e o slot é liberado.
     */
    private fun watchBackupStall(socket: Socket, out: LastWriteOutputStream) {
        while (!Thread.currentThread().isInterrupted) {
            try {
                Thread.sleep(BACKUP_WATCH_TICK_MS)
            } catch (_: InterruptedException) {
                return
            }
            if (System.nanoTime() - out.lastWriteNanos >= BACKUP_STALL_NS) {
                runCatching { socket.close() }
                return
            }
        }
    }

    private fun cookieHeader(token: String): String =
        "${LanAuth.COOKIE_NAME}=$token; Path=/; HttpOnly; SameSite=Strict" + if (isTls) "; Secure" else ""

    private fun clearCookieHeader(): String =
        "${LanAuth.COOKIE_NAME}=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0" + if (isTls) "; Secure" else ""

    companion object {
        const val DEFAULT_PORT = 8765
        const val MAX_WORKERS = 16
        const val MAX_PENDING = 32
        const val MAX_SSE_CLIENTS = 8
        const val MAX_TERMINAL_SSE_CLIENTS = 8
        private const val TAG = "LanServer"
        /** Espera antes de tentar aceitar de novo depois de uma falha passageira (não girar em vazio). */
        private const val ACCEPT_RETRY_MS = 100L
        private const val BROADCAST_DEBOUNCE_MS = 100L
        private const val SNAPSHOT_FAILURES = 3
        private const val PING_SEC = 15L
        internal const val RESTORE_PATH = "/api/backup/restore"
        internal const val ATTACHMENTS_PATH = "/api/attachments"
        private val DEFERRED_BODY_PATHS = setOf(RESTORE_PATH, ATTACHMENTS_PATH, LanHttp.PROJECT_FILES_PATH)
        private const val BACKUP_STALL_NS = 120_000L * 1_000_000
        private const val BACKUP_WATCH_TICK_MS = 5_000L

        /**
         * Cabeçalhos do painel: não deixa a página ser enquadrada, o navegador adivinhar o tipo nem
         * o referenciador vazar para fora. O painel só carrega o próprio JS/CSS e fala com a própria API.
         */
        private val ASSET_HEADERS = mapOf(
            "X-Content-Type-Options" to "nosniff",
            "X-Frame-Options" to "DENY",
            "Referrer-Policy" to "no-referrer",
            "Cross-Origin-Resource-Policy" to "same-origin",
            "Content-Security-Policy" to
                "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; " +
                "img-src 'self' data:; connect-src 'self'; object-src 'none'; base-uri 'none'; " +
                "frame-ancestors 'none'; form-action 'self'",
        )

        /** Whitelist estrita de assets estáticos servidos sem autenticação pela Web UI. */
        internal val STATIC_ASSETS: Map<String, Pair<String, String>> = mapOf(
            "/style.css" to ("web/style.css" to "text/css; charset=utf-8"),
            "/app.js" to ("web/app.js" to "application/javascript; charset=utf-8"),
            "/i18n.mjs" to ("web/i18n.mjs" to "application/javascript; charset=utf-8"),
            "/logic.mjs" to ("web/logic.mjs" to "application/javascript; charset=utf-8"),
            "/markdown.mjs" to ("web/markdown.mjs" to "application/javascript; charset=utf-8"),
            "/cards.mjs" to ("web/cards.mjs" to "application/javascript; charset=utf-8"),
            "/api.mjs" to ("web/api.mjs" to "application/javascript; charset=utf-8"),
            "/session.mjs" to ("web/session.mjs" to "application/javascript; charset=utf-8"),
            "/chat.mjs" to ("web/chat.mjs" to "application/javascript; charset=utf-8"),
            "/panels.mjs" to ("web/panels.mjs" to "application/javascript; charset=utf-8"),
            "/stored-attachments.mjs" to ("web/stored-attachments.mjs" to "application/javascript; charset=utf-8"),
            "/project-files.mjs" to ("web/project-files.mjs" to "application/javascript; charset=utf-8"),
            "/tools.mjs" to ("web/tools.mjs" to "application/javascript; charset=utf-8"),
            "/modal-shell.mjs" to ("web/modal-shell.mjs" to "application/javascript; charset=utf-8"),
            "/modal-backup.mjs" to ("web/modal-backup.mjs" to "application/javascript; charset=utf-8"),
            "/modal-settings.mjs" to ("web/modal-settings.mjs" to "application/javascript; charset=utf-8"),
            "/modal-system.mjs" to ("web/modal-system.mjs" to "application/javascript; charset=utf-8"),
            "/modals.mjs" to ("web/modals.mjs" to "application/javascript; charset=utf-8"),
        )

        /**
         * Tempo do upload de restauração: ~1 MB/s, com piso de 10 min. Sem teto: o maior corpo
         * aceito (BACKUP_MAX_BODY, 1,5 GB) dá ~1.465.000 ms, abaixo de 25 min.
         */
        internal fun restoreTimeoutMs(bodyLength: Int): Int =
            maxOf(600_000L, bodyLength / 1024L).toInt()
    }
}
