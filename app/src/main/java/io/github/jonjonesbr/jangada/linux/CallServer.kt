package io.github.jonjonesbr.jangada.linux

import android.util.Log
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.lan.LanHttp
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Ponte local para um agente chamar outro: escuta só no loopback (IPv4; `::1` só se o IPv4 não
 * abrir) e exige o token gravado em `~/.config/jangada/call.conf` (modo 600), que o `jangada-call`
 * lê de dentro do Debian.
 *
 * Um pedido de cada vez: o segundo recebe 429 (cada agente chamado é um processo pesado).
 * As conexões passam por um pool com teto; com fila e threads ocupadas, a resposta é 503.
 */
class CallServer(
    private val texts: CallTexts,
    private val statusProvider: (() -> Reply)? = null,
    private val queueWaitMs: Long = 0L,
    private val handle: (Call) -> Reply,
) {

    /** Pedido do `jangada-call`. [chat] vazio quando veio de um terminal. */
    class Call(
        val agent: String,
        val role: String,
        val cwd: String,
        val chat: String,
        val prompt: String,
        private val onProcess: ((Process) -> Unit)? = null,
    ) {
        /** Registra o processo em execução para encerrá-lo caso a ponte pare. */
        fun registerProcess(process: Process) {
            onProcess?.invoke(process)
        }
    }

    /** Resposta: [code] HTTP e [text] devolvido ao chamador. */
    class Reply(val code: Int, val text: String)

    private var socket: ServerSocket? = null
    private var thread: Thread? = null
    /** Conexões HTTP atendidas pelas poucas threads do teto (substitui uma thread por conexão). */
    @Volatile private var pool: ThreadPoolExecutor? = null
    /** Arquivo de acesso do `jangada-call` (apagado no [stop]). */
    private var conf: Path? = null
    private var confRoot: Path? = null
    @Volatile private var token = ""
    private val busy = Semaphore(1)
    private val activeLock = Any()
    private var activeProcess: Process? = null
    private var activeWorker: Thread? = null
    private var activeCancelled = false
    val hasActiveCall: Boolean get() = synchronized(activeLock) { activeWorker != null }
    @Volatile private var stopped = false

    /** Porta em uso (0 = desligado). */
    @Volatile
    var port = 0
        private set

    /**
     * Endereço em que a ponte subiu ("" = desligada): `127.0.0.1` por padrão, `::1` só se o IPv4
     * não abrir. Vai no `call.conf` para o `jangada-call` saber onde bater.
     */
    @Volatile
    var host = ""
        private set

    val isRunning: Boolean get() = port > 0

    /**
     * Sobe o servidor, grava o arquivo de acesso e começa a aceitar conexões. Devolve false sem
     * Debian instalado ou se a porta não abriu (o chamador segue sem a ponte).
     */
    fun start(linux: LinuxEnv, mayStart: () -> Boolean = { true }): Boolean {
        if (isRunning) return true
        if (!runCatching { linux.isReady }.getOrDefault(false)) return false
        return start(linux.rootfs.toPath(), mayStart)
    }

    /** Versão testável: sobe sobre o rootfs [root] já pronto. */
    internal fun start(root: Path, mayStart: () -> Boolean = { true }): Boolean {
        if (isRunning) return true
        // O IPv4 é pedido explicitamente: no Android getLoopbackAddress() devolve ::1 e o
        // `jangada-call` fala com 127.0.0.1, que não alcançava a ponte. O IPv6 fica só como reserva.
        val ipv4 = runCatching { ServerSocket(0, 8, InetAddress.getByName(HOST_IPV4)) }.getOrNull()
        val server = ipv4 ?: runCatching { ServerSocket(0, 8, InetAddress.getByName(HOST_IPV6)) }.getOrNull() ?: return false
        val boundHost = if (ipv4 != null) HOST_IPV4 else HOST_IPV6
        val secret = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(Locale.US, it.toInt() and 0xff) }
        val content = "port=${server.localPort}\nhost=$boundHost\ntoken=$secret\n"
        val file = root.resolve("root/.config/jangada/call.conf")
        synchronized(confLock) {
            if (!mayStart()) {
                runCatching { server.close() }
                return false
            }
            if (runCatching { OpenCodePreset.writeFile(root, file, content) }.getOrNull() == null) {
                runCatching { server.close() }
                Log.w(TAG, "não deu para gravar o acesso da ponte")
                return false
            }
            if (!mayStart()) {
                deleteOwnConf(root, file, secret)
                runCatching { server.close() }
                return false
            }
        }
        token = secret
        host = boundHost
        conf = file
        confRoot = root
        socket = server
        port = server.localPort
        synchronized(activeLock) {
            stopped = false
            activeProcess = null
            activeWorker = null
        }
        // Teto de threads para as conexões: uma rajada não esgota a memória do aparelho.
        pool = ThreadPoolExecutor(
            2, MAX_WORKERS, 30L, TimeUnit.SECONDS, ArrayBlockingQueue(MAX_PENDING),
            { runnable -> Thread(runnable, "jangada-call").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy(),
        )
        thread = Thread({ acceptLoop(server) }, "jangada-calls").apply {
            isDaemon = true
            start()
        }
        return true
    }

    fun stop(stopAllAgents: Boolean = true) {
        val toKill: Process?
        val worker: Thread?
        synchronized(activeLock) {
            stopped = true
            toKill = activeProcess
            activeProcess = null
            worker = activeWorker
        }
        port = 0
        socket?.let { runCatching { it.close() } }
        socket = null
        thread?.interrupt()
        thread = null
        pool?.shutdownNow()
        pool = null
        // Sem o arquivo, um `jangada-call` antigo não alcança mais a ponte.
        synchronized(confLock) {
            val file = conf
            val base = confRoot
            // Outra instância do serviço pode já ter trocado o call.conf: só apaga o do nosso token.
            if (file != null && base != null) deleteOwnConf(base, file, token)
            conf = null
            confRoot = null
        }
        token = ""
        host = ""
        toKill?.let { ProcessEnd.later(it) }
        worker?.interrupt()
        if (stopAllAgents) HeadlessAgent.stopAll()
    }

    /** Apaga o call.conf só se ainda é o desta instância, sem seguir links (nem no arquivo, nem nas pastas até o rootfs). */
    private fun deleteOwnConf(root: Path, file: Path, secret: String) {
        runCatching {
            if (!OpenCodePreset.parentsAreReal(root, file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return
            if (Files.readAllLines(file).any { it == "token=$secret" }) Files.deleteIfExists(file)
        }
    }

    /** Aguarda o encerramento do worker de chamada em andamento, até [timeoutMs]. */
    fun awaitStopped(timeoutMs: Long) {
        val worker = synchronized(activeLock) { activeWorker } ?: return
        if (worker !== Thread.currentThread()) {
            runCatching { worker.join(timeoutMs) }
        }
    }

    /** Cancela a chamada em andamento, se houver. Devolve true quando havia um turno ativo. */
    fun cancelActiveCall(): Boolean {
        val toKill: Process?
        val worker: Thread?
        synchronized(activeLock) {
            toKill = activeProcess
            activeProcess = null
            worker = activeWorker
            if (toKill != null || worker != null) activeCancelled = true
        }
        if (toKill == null && worker == null) return false
        toKill?.let { ProcessEnd.later(it) }
        worker?.interrupt()
        return true
    }

    /**
     * Executa uma chamada local (ex.: ação do chat) compartilhando o mesmo semáforo e controle de
     * cancelamento das chamadas HTTP do `jangada-call`.
     */
    fun executeLocal(agent: String, role: String, cwd: String, chat: String, prompt: String): Reply {
        if (!busy.tryAcquire()) return Reply(429, texts.of(R.string.call_error_busy))
        val call = Call(
            agent = agent,
            role = role,
            cwd = cwd,
            chat = chat,
            prompt = prompt,
            onProcess = { registerActiveProcess(it) },
        )
        return runExclusive(call)
    }

    private fun registerActiveProcess(process: Process) {
        val reject = synchronized(activeLock) {
            if (stopped || activeCancelled) true else {
                activeProcess = process
                false
            }
        }
        if (reject) ProcessEnd.later(process)
    }

    private fun acceptLoop(server: ServerSocket) {
        while (!server.isClosed) {
            val client = runCatching { server.accept() }.getOrNull() ?: break
            val workers = pool
            if (workers == null) {
                runCatching { client.close() }
                break
            }
            try {
                workers.execute { serve(client) }
            } catch (_: RejectedExecutionException) {
                // Sem vaga: responde e solta, em vez de criar mais uma thread para a rajada.
                runCatching {
                    client.use { write(it.getOutputStream(), Reply(503, texts.of(R.string.call_error_busy))) }
                }
            }
        }
    }

    private fun serve(client: Socket) {
        client.use { c ->
            c.soTimeout = 30_000
            val request = runCatching { LanHttp.parseRequest(c.getInputStream(), MAX_BODY) }.getOrNull()
            val reply = when {
                request == null -> Reply(400, texts.of(R.string.call_error_request))
                request.path != "/call" && request.path != "/status" -> Reply(404, texts.of(R.string.call_error_request))
                !tokenMatches(request.headers["x-jangada-token"]) -> Reply(403, texts.of(R.string.call_error_token))
                request.path == "/status" -> when (request.method) {
                    "GET" -> runCatching { statusProvider?.invoke() ?: Reply(404, texts.of(R.string.call_error_request)) }
                        .getOrElse {
                            Log.w(TAG, "status falhou", it)
                            Reply(500, texts.of(R.string.call_error_run, it.message.orEmpty()))
                        }
                    else -> Reply(405, texts.of(R.string.call_error_request))
                }
                request.method != "POST" -> Reply(405, texts.of(R.string.call_error_request))
                else -> runCall(request)
            }
            write(c.getOutputStream(), reply)
        }
    }

    private fun tokenMatches(provided: String?): Boolean {
        val expected = token
        if (expected.isEmpty() || provided.isNullOrEmpty()) return false
        return MessageDigest.isEqual(
            provided.toByteArray(Charsets.UTF_8),
            expected.toByteArray(Charsets.UTF_8),
        )
    }

    private fun runCall(request: LanHttp.HttpRequest): Reply {
        val acquired = try {
            if (queueWaitMs > 0L) busy.tryAcquire(queueWaitMs, TimeUnit.MILLISECONDS) else busy.tryAcquire()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return Reply(503, texts.of(R.string.call_error_stopped))
        }
        if (!acquired) return Reply(429, texts.of(R.string.call_error_busy))
        val call = Call(
            agent = request.query["agent"].orEmpty(),
            role = request.query["role"].orEmpty(),
            cwd = request.headers["x-jangada-cwd"].orEmpty(),
            chat = request.headers["x-jangada-chat"].orEmpty(),
            prompt = request.body.toString(Charsets.UTF_8),
            onProcess = { registerActiveProcess(it) },
        )
        return runExclusive(call)
    }

    private fun runExclusive(call: Call): Reply {
        try {
            synchronized(activeLock) {
                if (stopped) return Reply(503, texts.of(R.string.call_error_stopped))
                activeCancelled = false
                activeWorker = Thread.currentThread()
            }
            if (call.agent.isEmpty()) return Reply(400, texts.of(R.string.call_error_no_agent))
            return runCatching { handle(call) }
                .getOrElse {
                    Log.w(TAG, "chamada falhou", it)
                    Reply(500, texts.of(R.string.call_error_run, it.message.orEmpty()))
                }
        } finally {
            synchronized(activeLock) {
                activeProcess = null
                activeWorker = null
                activeCancelled = false
            }
            busy.release()
        }
    }

    private fun write(out: OutputStream, reply: Reply) {
        runCatching {
            LanHttp.writeResponse(
                out, reply.code, LanHttp.reason(reply.code), "text/plain; charset=utf-8",
                reply.text.toByteArray(Charsets.UTF_8),
            )
        }
    }

    companion object {
        private const val TAG = "JangadaCalls"
        /** Conexões atendidas ao mesmo tempo (a chamada em si já é uma por vez, ver [busy]). */
        private const val MAX_WORKERS = 4
        /** Conexões esperando vaga; acima disso a resposta é 503. */
        private const val MAX_PENDING = 4
        /** Protects shared call.conf across overlapping TerminalService instances. */
        private val confLock = Any()

        /** Loopback IPv4: é nele que o `jangada-call` bate por padrão. */
        private const val HOST_IPV4 = "127.0.0.1"

        /** Reserva quando o IPv4 não abre; o script escreve `host` entre colchetes. */
        private const val HOST_IPV6 = "::1"

        /** Pedido de até 40 KB (o pedido do chamador, sem histórico). */
        const val MAX_BODY = 40_000
    }
}
