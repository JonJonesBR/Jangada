package io.github.jonjonesbr.jangada.lan

import io.github.jonjonesbr.jangada.linux.FileContent
import io.github.jonjonesbr.jangada.linux.ProjectFiles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class LanServerTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeBridge : LanBridge {
        val messages = CopyOnWriteArrayList<Pair<String, String>>()
        val permissions = CopyOnWriteArrayList<Triple<String, String, String?>>()
        var currentMode = "default"
        var termText = "$ "
        var uploadCalls = 0
        var onSnapshot: (() -> Unit)? = null
        private var listener: (() -> Unit)? = null
        private var termListener: ((String) -> Unit)? = null

        fun emitUpdate() {
            listener?.invoke()
        }

        override fun snapshot(): JSONObject {
            onSnapshot?.invoke()
            return JSONObject().put(
                "chats",
                JSONArray().put(
                    JSONObject()
                        .put("key", "claude-code|demo")
                        .put("agentId", "claude-code")
                        .put("agentName", "Claude Code")
                        .put("folder", "demo")
                        .put("state", "READY")
                        .put("currentMode", currentMode)
                        .put("items", JSONArray().put(JSONObject().put("type", "user").put("text", "oi"))),
                ),
            )
        }

        var files: ProjectFiles? = null
        override fun projectFiles(request: JSONObject): JSONObject =
            runProjectFileOperation(checkNotNull(files), request) { it() }
        override fun openProjectFile(project: String, folder: List<String>, name: String): FileContent? =
            runCatching { checkNotNull(files).open(folder, name) }.getOrNull()
        override fun listProjects(): JSONArray = JSONArray().put(JSONObject().put("name", "demo"))
        override fun listAgents(): JSONArray = JSONArray().put(JSONObject().put("id", "claude-code").put("name", "Claude Code"))
        override fun listHistory(agentId: String, folder: String, query: String?): JSONArray =
            if (query == null) JSONArray()
            else JSONArray().put(JSONObject().put("id", "c1").put("title", "Conversa").put("snippet", "...$query..."))

        override fun openChat(agentId: String, folder: String, resume: String?, restart: Boolean): JSONObject =
            JSONObject().put("ok", true).put("key", "$agentId|$folder")

        override fun runTool(action: String, request: JSONObject): JSONObject =
            JSONObject().put("ok", true).put("action", action).put("folder", request.optString("folder"))

        override fun closeChat(key: String): Boolean = true
        override fun sleepChat(key: String): Boolean = true
        override fun createProject(name: String, gitInit: Boolean): JSONObject =
            JSONObject().put("ok", true).put("folder", name)

        override fun cloneProject(url: String, folder: String): JSONObject =
            JSONObject().put("ok", true).put("folder", folder.ifEmpty { "repo" })

        override fun sendMessage(key: String, text: String, attachments: List<JSONObject>): Boolean {
            messages += key to (if (attachments.isEmpty()) text else "$text[${attachments.size}]")
            emitUpdate()
            return true
        }

        override fun uploadAttachment(name: String, mimeType: String, bytes: ByteArray): JSONObject {
            uploadCalls++
            return JSONObject()
                .put("ok", true)
                .put("name", name)
                .put("guestPath", "/root/projetos/anexos/$name")
                .put("mimeType", mimeType)
                .put("isImage", mimeType.startsWith("image/"))
        }

        val storedAttachments = linkedMapOf<StoredAttachment, ByteArray>()
        var attachmentsBusy = false
        override fun listAttachments(): JSONArray = JSONArray().apply {
            storedAttachments.keys.forEach { file ->
                put(JSONObject().put("name", file.name).put("bytes", file.bytes).put("modifiedAt", file.modifiedAt))
            }
        }
        override fun deleteAttachments(files: List<StoredAttachment>): Long? =
            if (attachmentsBusy) null else files.count { storedAttachments.remove(it) != null }.toLong()

        override fun openAttachment(file: StoredAttachment) = storedAttachments[file]?.let(::ByteArrayInputStream)

        override fun stopChat(key: String): Boolean = true

        override fun answerPermission(
            key: String,
            requestId: String,
            optionId: String?,
            answers: Map<String, String>?,
        ): Boolean {
            permissions += Triple(key, requestId, optionId)
            return true
        }

        override fun setMode(key: String, modeId: String): Boolean {
            currentMode = modeId
            return true
        }

        override fun setAutoApprove(key: String, enabled: Boolean): Boolean = true

        override fun setOption(key: String, optionId: String, value: String): JSONObject =
            JSONObject().put("ok", true).put("optionId", optionId).put("value", value)

        override fun stopBackground(key: String, taskId: String): Boolean = true
        override fun continueChat(key: String): Boolean = true
        override fun listCatalog(): JSONObject = JSONObject().put("agents", JSONArray().put(JSONObject().put("id", "opencode")))
        override fun runAgentTask(agentId: String, action: String): JSONObject =
            JSONObject().put("ok", true).put("agentId", agentId).put("action", action)

        override fun gitStatus(folder: String): JSONObject = JSONObject()
            .put("ok", true)
            .put("isRepo", true)
            .put("branch", "main")
            .put("changes", JSONArray().put(JSONObject().put("path", "README.md").put("code", " M")))

        override fun gitDiff(folder: String, path: String?): JSONObject = JSONObject()
            .put("ok", true)
            .put("diff", "+linha nova")
            .put("cut", false)

        override fun gitCommit(folder: String, message: String, paths: Set<String>?): JSONObject = JSONObject()
            .put("ok", true)
            .put("output", "[main abc] $message")
            .put("identityMissing", false)

        override fun gitSync(folder: String, action: String): JSONObject = JSONObject()
            .put("ok", true)
            .put("output", "$action ok")

        override fun createTerminal(folder: String): JSONObject = JSONObject()
            .put("ok", true)
            .put("handle", "term-1")
            .put("title", "Terminal")
            .put("folder", folder)
            .put("running", true)

        override fun closeTerminal(handle: String): Boolean = handle == "term-1"

        override fun terminalScreen(handle: String): JSONObject? =
            if (handle == "term-1") {
                JSONObject()
                    .put("handle", "term-1")
                    .put("title", "Terminal")
                    .put("folder", "")
                    .put("running", true)
                    .put("text", termText)
            } else null

        override fun terminalInput(handle: String, data: String): Boolean {
            if (handle != "term-1") return false
            termText += data
            termListener?.invoke(handle)
            return true
        }

        override fun terminalResize(handle: String, cols: Int, rows: Int): Boolean = handle == "term-1"

        override fun subscribeTerminal(onText: (String) -> Unit): () -> Unit {
            termListener = onText
            return { termListener = null }
        }

        override fun getSettings(): JSONObject = JSONObject().put("simpleMode", true).put("secretNames", JSONArray())
        override fun updateSettings(patch: JSONObject): JSONObject = patch.put("ok", true)
        override fun clearAcpDefaults(agentId: String): Boolean = true
        override fun putSecret(name: String, value: String): JSONObject = JSONObject().put("ok", true).put("name", name)
        override fun deleteSecret(name: String): Boolean = true
        override fun systemInfo(): JSONObject = JSONObject().put("linuxReady", true).put("appVersion", "1.34.0")
        override fun systemStorage(): JSONObject = JSONObject().put("ok", true).put("linuxBytes", 1024L)
        override fun cleanCaches(): JSONObject = JSONObject().put("ok", true).put("freedKb", 512L)
        override fun renameProject(oldName: String, newName: String): JSONObject = JSONObject().put("ok", true).put("status", "OK")
        override fun deleteProject(name: String): JSONObject = JSONObject().put("ok", true)
        override fun exportChat(key: String): Pair<String, String>? = "chat.md" to "# Chat\n\nOi"
        var exportHistoryCall: List<String>? = null
        override fun exportHistory(agentId: String, folder: String, id: String, title: String): Pair<String, String>? {
            exportHistoryCall = listOf(agentId, folder, id, title)
            return "Conversa.md" to "# $title\n\n**Você:** oi\n"
        }
        override fun deleteHistory(agentId: String, folder: String, conversationId: String): Boolean = true
        override fun createWorktree(repo: String, name: String): JSONObject = JSONObject().put("ok", true).put("folder", "$repo--$name")
        override fun copyProject(source: String, target: String): JSONObject = JSONObject().put("ok", true).put("folder", target)
        override fun handoffSummary(key: String): JSONObject = JSONObject().put("ok", true).put("prompt", "Resumo")

        override fun backupReady(): Boolean = true

        /** Quando true, beginBackup recusa (simula outro backup em andamento). */
        @Volatile
        var backupBlocked = false
        @Volatile
        var exportCalls = 0
        @Volatile
        var restoreCalls = 0
        @Volatile
        var endCalls = 0
        @Volatile
        var lastRestore = ByteArray(0)
        @Volatile
        private var backupHeld = false

        override fun beginBackup(): Boolean {
            if (backupBlocked || backupHeld) return false
            backupHeld = true
            return true
        }

        override fun endBackup() {
            endCalls++
            backupHeld = false
        }

        override fun exportBackup(out: java.io.OutputStream, password: String?) {
            exportCalls++
            out.write(if (password != null) "tudo com $password".toByteArray() else "projetos".toByteArray())
        }

        override fun restoreBackup(input: java.io.InputStream, length: Int): JSONObject {
            restoreCalls++
            val bytes = LanHttp.LimitedInputStream(input, length.toLong()).readBytes()
            lastRestore = bytes
            return JSONObject().put("ok", bytes.size == length)
        }

        override fun repairLinux(): JSONObject = JSONObject().put("ok", true)

        override fun reinstallLinux(): JSONObject = JSONObject().put("ok", true)

        override fun readAsset(path: String): ByteArray? = when {
            path == "web/index.html" -> "<html><body>Jangada</body></html>".toByteArray()
            LanServer.STATIC_ASSETS.values.any { it.first == path } -> "// stub $path\n".toByteArray()
            else -> null
        }

        override fun subscribe(onUpdate: () -> Unit): () -> Unit {
            listener = onUpdate
            return { listener = null }
        }
    }

    private var server: LanServer? = null

    @After
    fun tearDown() {
        server?.stop()
    }

    /** Autentica e devolve o cookie de sessão pronto para o cabeçalho Cookie. */
    private fun authCookie(srv: LanServer, base: String): String {
        val authConn = (URL("$base/api/auth").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            outputStream.use { it.write("""{"pin":"${srv.auth.currentPin()}"}""".toByteArray()) }
        }
        assertEquals(200, authConn.responseCode)
        return authConn.getHeaderField("Set-Cookie").substringBefore(';')
    }

    private fun HttpURLConnection.withAuth(srv: LanServer, cookie: String) {
        setRequestProperty("Cookie", cookie)
        val token = srv.auth.extractSessionCookie(cookie)
        srv.auth.csrfTokenFor(token)?.let { setRequestProperty(LanAuth.CSRF_HEADER_OUT, it) }
    }

    @Test
    fun sseEntregaFimDoTurnoOcorridoDuranteCapturaInicial() {
        val updates = FakeBridge()
        val captures = AtomicInteger()
        val bridge = object : LanBridge by updates {
            override fun snapshot(): JSONObject {
                val busy = captures.getAndIncrement() == 0
                val items = JSONArray()
                if (!busy) {
                    items.put(JSONObject().put("type", "assistant").put("text", "Resposta final"))
                }
                val chat = JSONObject()
                    .put("key", "claude-code|demo")
                    .put("busy", busy)
                    .put("items", items)
                val snapshot = JSONObject().put("chats", JSONArray().put(chat))
                if (busy) updates.emitUpdate()
                return snapshot
            }
        }
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val base = "http://127.0.0.1:${srv.start()}"
        val cookie = authCookie(srv, base)
        val connection = (URL("$base/api/events").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
            readTimeout = 5_000
        }
        try {
            assertEquals(200, connection.responseCode)
            val reader = connection.inputStream.bufferedReader()
            fun nextChat(): JSONObject {
                assertEquals("event: snapshot", reader.readLine())
                val snapshot = JSONObject(reader.readLine().removePrefix("data: "))
                assertEquals("", reader.readLine())
                return snapshot.getJSONArray("chats").getJSONObject(0)
            }
            assertEquals(true, nextChat().getBoolean("busy"))
            val finished = nextChat()
            assertEquals(false, finished.getBoolean("busy"))
            assertEquals("Resposta final", finished.getJSONArray("items").getJSONObject(0).getString("text"))
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun fluxoCompletoAuthEstadoSseEAcoes() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()
        val base = "http://127.0.0.1:$port"

        // 1. Sem cookie, /api/state devolve 401
        val unauth = (URL("$base/api/state").openConnection() as HttpURLConnection)
        assertEquals(401, unauth.responseCode)

        // 2. Autentica via POST /api/auth com PIN
        val authConn = (URL("$base/api/auth").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            outputStream.use { it.write("""{"pin":"${srv.auth.currentPin()}"}""".toByteArray()) }
        }
        assertEquals(200, authConn.responseCode)
        val setCookie = authConn.getHeaderField("Set-Cookie")
        assertNotNull(setCookie)
        val cookie = setCookie.substringBefore(';')

        // 3. /api/state autenticado
        val stateConn = (URL("$base/api/state").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
        }
        assertEquals(200, stateConn.responseCode)
        val stateJson = JSONObject(stateConn.inputStream.bufferedReader().readText())
        assertEquals("claude-code|demo", stateJson.getJSONArray("chats").getJSONObject(0).getString("key"))

        // 4. SSE recebe snapshot inicial e atualização após /api/chats/send
        val sseConn = (URL("$base/api/events").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
            readTimeout = 5_000
        }
        assertEquals(200, sseConn.responseCode)
        val reader = BufferedReader(InputStreamReader(sseConn.inputStream))
        var firstEvent: String? = null
        while (true) {
            val line = reader.readLine() ?: break
            if (line.startsWith("data: ")) {
                firstEvent = line.removePrefix("data: ")
                break
            }
        }
        assertNotNull(firstEvent)
        assertTrue(firstEvent!!.contains("claude-code|demo"))
        assertEquals(1, srv.connectedClients)

        val sendConn = (URL("$base/api/chats/send").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            setRequestProperty("Content-Type", "application/json")
            outputStream.use { it.write("""{"key":"claude-code|demo","text":"olá pc"}""".toByteArray()) }
        }
        assertEquals(200, sendConn.responseCode)
        assertEquals("claude-code|demo" to "olá pc", bridge.messages.single())

        var secondEvent: String? = null
        while (true) {
            val line = reader.readLine() ?: break
            if (line.startsWith("data: ")) {
                secondEvent = line.removePrefix("data: ")
                break
            }
        }
        assertNotNull(secondEvent)
        sseConn.disconnect()

        // 5. Permissão e modo
        val permConn = (URL("$base/api/chats/permission").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            setRequestProperty("Content-Type", "application/json")
            outputStream.use { it.write("""{"key":"claude-code|demo","requestId":"9","optionId":"allow"}""".toByteArray()) }
        }
        assertEquals(200, permConn.responseCode)
        assertEquals(Triple("claude-code|demo", "9", "allow"), bridge.permissions.single())

        // 6. Regenerar PIN invalida cookie antigo
        srv.regeneratePin()
        val afterRegen = (URL("$base/api/state").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
        }
        assertEquals(401, afterRegen.responseCode)
    }

    @Test
    fun queryPinNaoAutenticaMais() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()
        val conn = (URL("http://127.0.0.1:$port/?pin=${srv.auth.currentPin()}&chat=claude-code%7Cdemo").openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
        }
        // O PIN só vale por POST /api/auth (o link o leva no fragmento): a query serve a página, sem sessão.
        assertEquals(200, conn.responseCode)
        assertEquals(null, conn.getHeaderField("Set-Cookie"))
    }

    @Test
    fun endpointsGitFuncionamEValidamAcao() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()
        val base = "http://127.0.0.1:$port"

        val authConn = (URL("$base/api/auth").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            outputStream.use { it.write("""{"pin":"${srv.auth.currentPin()}"}""".toByteArray()) }
        }
        val cookie = authConn.getHeaderField("Set-Cookie").substringBefore(';')

        val statusConn = (URL("$base/api/git/status?folder=demo").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
        }
        assertEquals(200, statusConn.responseCode)
        val statusJson = JSONObject(statusConn.inputStream.bufferedReader().readText())
        assertEquals("main", statusJson.getString("branch"))

        val diffConn = (URL("$base/api/git/diff?folder=demo&path=README.md").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
        }
        assertEquals(200, diffConn.responseCode)
        assertTrue(diffConn.inputStream.bufferedReader().readText().contains("+linha nova"))

        val commitConn = (URL("$base/api/git/commit").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"folder":"demo","message":"feat: teste"}""".toByteArray()) }
        }
        assertEquals(200, commitConn.responseCode)
        assertTrue(commitConn.inputStream.bufferedReader().readText().contains("feat: teste"))

        val pushConn = (URL("$base/api/git/sync").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"folder":"demo","action":"push"}""".toByteArray()) }
        }
        assertEquals(200, pushConn.responseCode)

        val badSync = (URL("$base/api/git/sync").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"folder":"demo","action":"rebase"}""".toByteArray()) }
        }
        assertEquals(400, badSync.responseCode)
    }

    @Test
    fun listaAnexosEExcluiSomenteAEntradaSelecionada() {
        val bridge = FakeBridge().apply { storedAttachments[StoredAttachment("print.png", 4L, 123L)] = ByteArray(4) }
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val base = "http://127.0.0.1:${srv.start()}"
        val auth = (URL("$base/api/auth").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            outputStream.use { it.write("""{"pin":"${srv.auth.currentPin()}"}""".toByteArray()) }
        }
        val cookie = auth.getHeaderField("Set-Cookie").substringBefore(';')
        fun list(): JSONArray = (URL("$base/api/attachments").openConnection() as HttpURLConnection).run {
            withAuth(srv, cookie)
            inputStream.bufferedReader().use { JSONObject(it.readText()).getJSONArray("attachments") }
        }
        fun delete(entry: JSONObject): Int = (URL("$base/api/attachments/delete").openConnection() as HttpURLConnection).run {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write(entry.toString().toByteArray()) }
            responseCode
        }

        val entry = list().getJSONObject(0)
        assertEquals("print.png", entry.getString("name"))
        assertEquals(404, delete(JSONObject(entry.toString()).put("modifiedAt", 124)))
        assertEquals(400, delete(JSONObject(entry.toString()).put("name", "../print.png")))
        assertEquals(200, delete(entry))
        assertEquals(0, list().length())
    }

    @Test
    fun loteValidaTodasAsEntradasEInformaExclusaoParcial() {
        val first = StoredAttachment("foto.png", 4, 123)
        val second = StoredAttachment("nota.txt", 3, 124)
        val bridge = FakeBridge().apply {
            storedAttachments[first] = ByteArray(4)
            storedAttachments[second] = ByteArray(3)
        }
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val base = "http://127.0.0.1:${srv.start()}"
        val cookie = authCookie(srv, base)
        val firstJson = """{"name":"foto.png","bytes":4,"modifiedAt":123}"""
        fun delete(secondJson: String) = (URL("$base/api/attachments/delete").openConnection() as HttpURLConnection).run {
            try {
                requestMethod = "POST"
                doOutput = true
                withAuth(srv, cookie)
                outputStream.use { it.write("""{"attachments":[$firstJson,$secondJson]}""".toByteArray()) }
                val responseBody = (if (responseCode == 200) inputStream else errorStream).bufferedReader().use { it.readText() }
                responseCode to JSONObject(responseBody)
            } finally {
                disconnect()
            }
        }

        assertEquals(400, delete("""{"name":"../nota.txt","bytes":3,"modifiedAt":124}""").first)
        assertEquals(setOf(first, second), bridge.storedAttachments.keys)
        val stale = """{"name":"nota.txt","bytes":3,"modifiedAt":120}"""
        bridge.attachmentsBusy = true
        assertEquals(409, delete(stale).first)
        bridge.attachmentsBusy = false
        val (status, response) = delete(stale)
        assertEquals(200, status)
        assertEquals(1L, response.getLong("deleted"))
        assertEquals(setOf(second), bridge.storedAttachments.keys)
    }

    @Test
    fun anexoExigeSessaoEForcaDownloadDeConteudoAtivo() {
        val bridge = FakeBridge().apply {
            storedAttachments[StoredAttachment("nota.txt", 3, 123)] = "abc".toByteArray()
            storedAttachments[StoredAttachment("teste.html", 3, 123)] = "<b>".toByteArray()
        }
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val base = "http://127.0.0.1:${srv.start()}"
        val cookie = authCookie(srv, base)
        fun open(name: String, version: Int = 123, authenticated: Boolean = true, download: Boolean = false) =
            (URL("$base/api/attachments/file?name=$name&bytes=3&modifiedAt=$version&download=${if (download) 1 else 0}")
                .openConnection() as HttpURLConnection).apply {
                if (authenticated) withAuth(srv, cookie)
            }

        open("nota.txt", authenticated = false).run {
            try { assertEquals(401, responseCode) } finally { disconnect() }
        }
        open("nota.txt", version = 122).run {
            try { assertEquals(404, responseCode) } finally { disconnect() }
        }
        open("nota.txt").run {
            try {
                assertEquals("text/plain; charset=utf-8", contentType)
                assertTrue(getHeaderField("Content-Disposition").startsWith("inline;"))
                assertEquals("nosniff", getHeaderField("X-Content-Type-Options"))
                assertEquals("abc", inputStream.bufferedReader().use { it.readText() })
            } finally {
                disconnect()
            }
        }
        for (connection in listOf(open("teste.html"), open("nota.txt", download = true))) {
            try {
                assertEquals("application/octet-stream", connection.contentType)
                assertTrue(connection.getHeaderField("Content-Disposition").startsWith("attachment;"))
            } finally {
                connection.disconnect()
            }
        }
    }

    @Test
    fun uploadDeAnexoEEnvioComAnexo() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()
        val base = "http://127.0.0.1:$port"

        val authConn = (URL("$base/api/auth").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            outputStream.use { it.write("""{"pin":"${srv.auth.currentPin()}"}""".toByteArray()) }
        }
        val cookie = authConn.getHeaderField("Set-Cookie").substringBefore(';')

        val upConn = (URL("$base/api/attachments?name=print.png").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            setRequestProperty("Content-Type", "image/png")
            outputStream.use { it.write(byteArrayOf(1, 2, 3, 4)) }
        }
        assertEquals(200, upConn.responseCode)
        val upJson = JSONObject(upConn.inputStream.bufferedReader().readText())
        assertTrue(upJson.getBoolean("ok"))
        assertEquals("print.png", upJson.getString("name"))
        assertTrue(upJson.getBoolean("isImage"))

        val sendConn = (URL("$base/api/chats/send").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            setRequestProperty("Content-Type", "application/json")
            outputStream.use {
                it.write(
                    """{"key":"claude-code|demo","text":"","attachments":[{"name":"print.png","guestPath":"/root/projetos/anexos/print.png","mimeType":"image/png"}]}""".toByteArray(),
                )
            }
        }
        assertEquals(200, sendConn.responseCode)
        assertEquals("claude-code|demo" to "[1]", bridge.messages.single())
    }

    @Test
    fun gestaoDeChatsProjetosEBuscaNoHistorico() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()
        val base = "http://127.0.0.1:$port"

        val authConn = (URL("$base/api/auth").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            outputStream.use { it.write("""{"pin":"${srv.auth.currentPin()}"}""".toByteArray()) }
        }
        val cookie = authConn.getHeaderField("Set-Cookie").substringBefore(';')

        val sleepConn = (URL("$base/api/chats/sleep").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"key":"claude-code|demo"}""".toByteArray()) }
        }
        assertEquals(200, sleepConn.responseCode)

        val closeConn = (URL("$base/api/chats/close").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"key":"claude-code|demo"}""".toByteArray()) }
        }
        assertEquals(200, closeConn.responseCode)

        val createConn = (URL("$base/api/projects/create").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"name":"novo-app","gitInit":true}""".toByteArray()) }
        }
        assertEquals(200, createConn.responseCode)
        assertTrue(createConn.inputStream.bufferedReader().readText().contains("novo-app"))

        val cloneConn = (URL("$base/api/projects/clone").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"url":"https://github.com/org/repo.git","folder":""}""".toByteArray()) }
        }
        assertEquals(200, cloneConn.responseCode)
        assertTrue(cloneConn.inputStream.bufferedReader().readText().contains("repo"))

        val histConn = (URL("$base/api/history?agentId=claude-code&folder=demo&q=teste").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
        }
        assertEquals(200, histConn.responseCode)
        assertTrue(histConn.inputStream.bufferedReader().readText().contains("...teste..."))
    }

    @Test
    fun terminalCriarLerEnviarInputEStreamSse() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()
        val base = "http://127.0.0.1:$port"

        val authConn = (URL("$base/api/auth").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            outputStream.use { it.write("""{"pin":"${srv.auth.currentPin()}"}""".toByteArray()) }
        }
        val cookie = authConn.getHeaderField("Set-Cookie").substringBefore(';')

        val createConn = (URL("$base/api/terminals/create").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"folder":"demo"}""".toByteArray()) }
        }
        assertEquals(200, createConn.responseCode)
        assertTrue(createConn.inputStream.bufferedReader().readText().contains("term-1"))

        val sseConn = (URL("$base/api/terminals/stream?handle=term-1").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
            readTimeout = 5_000
        }
        assertEquals(200, sseConn.responseCode)
        val reader = BufferedReader(InputStreamReader(sseConn.inputStream))
        var first: String? = null
        while (true) {
            val line = reader.readLine() ?: break
            if (line.startsWith("data: ")) {
                first = line.removePrefix("data: ")
                break
            }
        }
        assertTrue(first.orEmpty().contains("$ "))

        val inputConn = (URL("$base/api/terminals/input").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"handle":"term-1","data":"ls\r"}""".toByteArray()) }
        }
        assertEquals(200, inputConn.responseCode)

        var second: String? = null
        while (true) {
            val line = reader.readLine() ?: break
            if (line.startsWith("data: ")) {
                second = line.removePrefix("data: ")
                break
            }
        }
        assertTrue(second.orEmpty().contains("ls"))
        sseConn.disconnect()

        val resizeConn = (URL("$base/api/terminals/resize").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"handle":"term-1","cols":120,"rows":40}""".toByteArray()) }
        }
        assertEquals(200, resizeConn.responseCode)

        val closeConn = (URL("$base/api/terminals/close").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"handle":"term-1"}""".toByteArray()) }
        }
        assertEquals(200, closeConn.responseCode)
    }

    @Test
    fun opcoesCatalogoETarefas() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()
        val base = "http://127.0.0.1:$port"

        val authConn = (URL("$base/api/auth").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            outputStream.use { it.write("""{"pin":"${srv.auth.currentPin()}"}""".toByteArray()) }
        }
        val cookie = authConn.getHeaderField("Set-Cookie").substringBefore(';')

        val optConn = (URL("$base/api/chats/option").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"key":"claude-code|demo","optionId":"claude_effort","value":"high"}""".toByteArray()) }
        }
        assertEquals(200, optConn.responseCode)
        assertTrue(optConn.inputStream.bufferedReader().readText().contains("high"))

        val catConn = (URL("$base/api/agents/catalog").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
        }
        assertEquals(200, catConn.responseCode)
        assertTrue(catConn.inputStream.bufferedReader().readText().contains("opencode"))

        val taskConn = (URL("$base/api/agents/task").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"agentId":"opencode","action":"update"}""".toByteArray()) }
        }
        assertEquals(200, taskConn.responseCode)
    }

    @Test
    fun configuracoesChavesSistemaEProjetos() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()
        val base = "http://127.0.0.1:$port"

        val authConn = (URL("$base/api/auth").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            outputStream.use { it.write("""{"pin":"${srv.auth.currentPin()}"}""".toByteArray()) }
        }
        val cookie = authConn.getHeaderField("Set-Cookie").substringBefore(';')

        val getCfg = (URL("$base/api/settings").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
        }
        assertEquals(200, getCfg.responseCode)
        assertTrue(getCfg.inputStream.bufferedReader().readText().contains("simpleMode"))

        val postCfg = (URL("$base/api/settings").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"enterSends":true}""".toByteArray()) }
        }
        assertEquals(200, postCfg.responseCode)

        val secConn = (URL("$base/api/secrets").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"name":"OPENAI_API_KEY","value":"sk-123"}""".toByteArray()) }
        }
        assertEquals(200, secConn.responseCode)

        val sysConn = (URL("$base/api/system/info").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
        }
        assertEquals(200, sysConn.responseCode)
        assertTrue(sysConn.inputStream.bufferedReader().readText().contains("linuxReady"))

        val toolConn = (URL("$base/api/tools/points").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"folder":"demo"}""".toByteArray()) }
        }
        assertEquals(200, toolConn.responseCode)
        val tool = JSONObject(toolConn.inputStream.bufferedReader().readText())
        assertEquals("points", tool.getString("action"))
        assertEquals("demo", tool.getString("folder"))

        val cleanConn = (URL("$base/api/system/clean-caches").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("{}".toByteArray()) }
        }
        assertEquals(200, cleanConn.responseCode)
        assertTrue(cleanConn.inputStream.bufferedReader().readText().contains("512"))

        val renConn = (URL("$base/api/projects/rename").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"oldName":"a","newName":"b"}""".toByteArray()) }
        }
        assertEquals(200, renConn.responseCode)
    }

    @Test
    fun exportarExcluirHistoricoWorktreeCopiaEHandoff() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()
        val base = "http://127.0.0.1:$port"

        val authConn = (URL("$base/api/auth").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            outputStream.use { it.write("""{"pin":"${srv.auth.currentPin()}"}""".toByteArray()) }
        }
        val cookie = authConn.getHeaderField("Set-Cookie").substringBefore(';')

        val expConn = (URL("$base/api/chats/export?key=claude-code%7Cdemo").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
        }
        assertEquals(200, expConn.responseCode)
        assertTrue(expConn.inputStream.bufferedReader().readText().contains("# Chat"))

        val histExp = (URL("$base/api/history/export").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            setRequestProperty("Content-Type", "application/json")
            outputStream.use {
                it.write("""{"agentId":"claude-code","folder":"demo","id":"c1","title":"Conversa"}""".toByteArray())
            }
        }
        assertEquals(200, histExp.responseCode)
        assertEquals("text/markdown; charset=utf-8", histExp.getHeaderField("Content-Type"))
        assertTrue(histExp.inputStream.bufferedReader().readText().contains("**Você:** oi"))
        assertEquals(listOf("claude-code", "demo", "c1", "Conversa"), bridge.exportHistoryCall)

        val missingId = (URL("$base/api/history/export").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"agentId":"claude-code","folder":"demo"}""".toByteArray()) }
        }
        assertEquals(400, missingId.responseCode)

        val delHist = (URL("$base/api/history/delete").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"agentId":"claude-code","folder":"demo","id":"c1"}""".toByteArray()) }
        }
        assertEquals(200, delHist.responseCode)

        val wtConn = (URL("$base/api/projects/worktree").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"repo":"demo","name":"feat"}""".toByteArray()) }
        }
        assertEquals(200, wtConn.responseCode)
        assertTrue(wtConn.inputStream.bufferedReader().readText().contains("demo--feat"))

        val copyConn = (URL("$base/api/projects/copy").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write("""{"source":"demo","target":"demo2"}""".toByteArray()) }
        }
        assertEquals(200, copyConn.responseCode)

        val handoffConn = (URL("$base/api/chats/handoff?key=claude-code%7Cdemo").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
        }
        assertEquals(200, handoffConn.responseCode)
        assertTrue(handoffConn.inputStream.bufferedReader().readText().contains("Resumo"))
    }

    @Test
    fun arquivosDoProjetoExigemSessaoEPreservamEdicaoConcorrente() {
        val project = tmp.newFolder("root", "projetos", "demo")
        val note = project.resolve("nota.txt")
        val original = "\t".repeat(ProjectFiles.MAX_TEXT_BYTES)
        note.writeText(original)
        val bridge = FakeBridge().apply { files = ProjectFiles(tmp.root, "demo") }
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val base = "http://127.0.0.1:${srv.start()}"
        val route = "$base${LanHttp.PROJECT_FILES_PATH}"
        fun post(url: String, body: JSONObject, cookie: String? = null): HttpURLConnection =
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 5_000
                readTimeout = 5_000
                setRequestProperty("Content-Type", "application/json")
                if (cookie != null) withAuth(srv, cookie)
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                setFixedLengthStreamingMode(bytes.size)
                outputStream.use { it.write(bytes) }
            }

        fun request(action: String): JSONObject =
            JSONObject().put("project", "demo").put("path", JSONArray()).put("action", action)

        val read = request("read").put("name", note.name)
        val unauthorized = post(route, read)
        assertEquals(401, unauthorized.responseCode)
        unauthorized.disconnect()
        val auth = post("$base/api/auth", JSONObject().put("pin", srv.auth.currentPin()))
        val cookie = auth.getHeaderField("Set-Cookie").substringBefore(';')
        auth.disconnect()

        val listed = post(route, request("list").put("page", 0), cookie)
        assertEquals(200, listed.responseCode)
        assertTrue(listed.inputStream.bufferedReader().use { it.readText() }.contains(note.name))
        listed.disconnect()

        val invalid = post(route, read.put("path", JSONArray().put("..")), cookie)
        assertEquals(400, invalid.responseCode)
        invalid.disconnect()

        val save = request("save").put("name", note.name).put("original", original).put("text", "editado")
        val saved = post(route, save, cookie)
        assertEquals(200, saved.responseCode)
        saved.disconnect()

        val stale = post(route, save.put("text", "desatualizado"), cookie)
        assertEquals(409, stale.responseCode)
        val error = stale.errorStream.bufferedReader().use { JSONObject(it.readText()).getString("error") }
        assertEquals("file_changed", error)
        assertEquals("editado", note.readText())
        stale.disconnect()

        val download = "$route/download?project=demo&path=%5B%5D&name="
        fun get(url: String, cookie: String?): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
            if (cookie != null) withAuth(srv, cookie)
        }
        val anonymous = get(download + note.name, null)
        assertEquals(401, anonymous.responseCode)
        anonymous.disconnect()
        val downloaded = get(download + note.name, cookie)
        assertEquals(200, downloaded.responseCode)
        assertEquals("application/octet-stream", downloaded.contentType)
        assertTrue(downloaded.getHeaderField("Content-Disposition").startsWith("attachment;"))
        assertEquals("editado", downloaded.inputStream.bufferedReader().use { it.readText() })
        downloaded.disconnect()
        for ((name, code) in listOf("sumiu.txt" to 404, ".." to 400)) {
            val refused = get(download + name, cookie)
            assertEquals(code, refused.responseCode)
            refused.disconnect()
        }
    }

    @Test
    fun timeoutDeRestauracaoTemPisoEProporcional() {
        assertEquals(600_000, LanServer.restoreTimeoutMs(0))
        assertEquals(600_000, LanServer.restoreTimeoutMs(60 * 1024 * 1024))
        assertEquals(716_800, LanServer.restoreTimeoutMs(700 * 1024 * 1024))
        assertEquals(1_464_843, LanServer.restoreTimeoutMs(1_500_000_000))
    }

    @Test
    fun exportarBackupRecusaQuandoSlotOcupado() {
        val bridge = FakeBridge().apply { backupBlocked = true }
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val base = "http://127.0.0.1:${srv.start()}"
        val cookie = authCookie(srv, base)

        val conn = (URL("$base/api/backup/export?scope=projects").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
        }
        assertEquals(409, conn.responseCode)
        assertTrue(conn.errorStream.bufferedReader().readText().contains("backup_busy"))
        assertEquals(0, bridge.exportCalls)
        assertEquals(0, bridge.endCalls)
    }

    @Test
    fun exportarBackupEntregaChunksELiberaSlot() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()
        val base = "http://127.0.0.1:$port"
        val cookie = authCookie(srv, base)

        // Socket cru: o HttpURLConnection esconderia os chunks e o terminador.
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 15_000
            s.getOutputStream().write(
                (
                    "GET /api/backup/export?scope=projects HTTP/1.1\r\n" +
                        "Host: 127.0.0.1:$port\r\n" +
                        "Cookie: $cookie\r\n" +
                        "\r\n"
                    ).toByteArray(Charsets.ISO_8859_1),
            )
            s.getOutputStream().flush()
            val text = s.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
            assertTrue(text.startsWith("HTTP/1.1 200 OK"))
            assertTrue(text.contains("Transfer-Encoding: chunked"))
            assertTrue(text.contains("projetos"))
            assertTrue(text.endsWith("0\r\n\r\n"))
        }
        assertEquals(1, bridge.exportCalls)
        assertEquals(1, bridge.endCalls)
    }

    @Test
    fun segundaExportacaoComSlotTomadoRecebe409() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val base = "http://127.0.0.1:${srv.start()}"
        val cookie = authCookie(srv, base)
        assertTrue(bridge.beginBackup())

        val conn = (URL("$base/api/backup/export?scope=everything").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
        }
        assertEquals(409, conn.responseCode)
        assertEquals(0, bridge.exportCalls)
        assertEquals(0, bridge.endCalls)

        bridge.endBackup()
        assertEquals(1, bridge.endCalls)
    }

    /** Os logins só saem do celular cifrados: sem o bilhete da senha não há download, e ele vale uma vez. */
    @Test
    fun backupDeTudoPedeSenhaAntes() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val base = "http://127.0.0.1:${srv.start()}"
        val cookie = authCookie(srv, base)
        fun export(ticket: String?) = (URL("$base/api/backup/export?scope=everything" + (ticket?.let { "&ticket=$it" } ?: "")).openConnection() as HttpURLConnection)
            .apply { withAuth(srv, cookie) }
        fun askTicket(password: String) = (URL("$base/api/backup/password").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write(JSONObject().put("password", password).toString().toByteArray()) }
        }

        assertEquals(400, export(null).responseCode)
        assertEquals(400, export("inventado").responseCode)
        assertEquals(400, askTicket("curta").responseCode)
        assertEquals(0, bridge.exportCalls)
        assertEquals("o slot ficou preso", 2, bridge.endCalls)

        val ticket = JSONObject(askTicket("senha-comprida").inputStream.bufferedReader().readText()).getString("ticket")
        val download = export(ticket)
        assertEquals(200, download.responseCode)
        assertTrue(download.getHeaderField("Content-Disposition").contains(".jgbk"))
        assertEquals("tudo com senha-comprida", download.inputStream.bufferedReader().readText())
        assertEquals("o bilhete valeu duas vezes", 400, export(ticket).responseCode)
    }

    @Test
    fun restaurarBackupLeCorpoELiberaSlot() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val base = "http://127.0.0.1:${srv.start()}"
        val cookie = authCookie(srv, base)
        val body = ByteArray(4096) { (it % 251).toByte() }

        val conn = (URL("$base/api/backup/restore").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            withAuth(srv, cookie)
            outputStream.use { it.write(body) }
        }
        assertEquals(200, conn.responseCode)
        assertTrue(JSONObject(conn.inputStream.bufferedReader().readText()).getBoolean("ok"))
        assertTrue(bridge.lastRestore.contentEquals(body))
        assertEquals(1, bridge.restoreCalls)
        assertEquals(1, bridge.endCalls)
    }

    @Test
    fun uploadDeAnexoSemLoginRecusa401SemLerCorpo() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()

        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 5_000
            s.getOutputStream().write(
                (
                    "POST /api/attachments?name=big.bin HTTP/1.1\r\n" +
                        "Host: 127.0.0.1:$port\r\n" +
                        "Content-Length: 10485760\r\n" +
                        "Connection: close\r\n" +
                        "\r\n"
                    ).toByteArray(Charsets.ISO_8859_1),
            )
            s.getOutputStream().flush()
            val text = s.getInputStream().readBytes().toString(Charsets.UTF_8)
            assertTrue(text.startsWith("HTTP/1.1 401"))
            assertTrue(text.contains("unauthorized"))
        }
        assertEquals(0, bridge.uploadCalls)
    }

    @Test
    fun uploadDeAnexoAcimaDoLimiteRecusa413SemLerCorpo() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()
        val cookie = authCookie(srv, "http://127.0.0.1:$port")

        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 5_000
            s.getOutputStream().write(
                (
                    "POST /api/attachments?name=huge.bin HTTP/1.1\r\n" +
                        "Host: 127.0.0.1:$port\r\n" +
                        "Cookie: $cookie\r\n" +
                        "${LanAuth.CSRF_HEADER_OUT}: ${srv.auth.csrfTokenFor(srv.auth.extractSessionCookie(cookie)).orEmpty()}\r\n" +
                        "Content-Length: ${LanHttp.UPLOAD_MAX_BODY + 1}\r\n" +
                        "Connection: close\r\n" +
                        "\r\n"
                    ).toByteArray(Charsets.ISO_8859_1),
            )
            s.getOutputStream().flush()
            val text = s.getInputStream().readBytes().toString(Charsets.UTF_8)
            assertTrue(text.startsWith("HTTP/1.1 413"))
            assertTrue(text.contains("payload_too_large"))
        }
        assertEquals(0, bridge.uploadCalls)
    }

    @Test
    fun cabecalhoAcimaDoLimiteRecusa431SemDrenar() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()

        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 5_000
            // Sem o "\r\n\r\n" final: o servidor tem que responder 431 sem esperar o fim da linha.
            s.getOutputStream().write(
                ("GET / HTTP/1.1\r\nX: " + "a".repeat(9000)).toByteArray(Charsets.ISO_8859_1),
            )
            s.getOutputStream().flush()
            // Acumula tolerando reset: o servidor fecha logo após responder, e o RST pode chegar antes do fim.
            val buf = ByteArrayOutputStream()
            runCatching { s.getInputStream().copyTo(buf) }
            val text = buf.toString("UTF-8")
            assertTrue(text.startsWith("HTTP/1.1 431"))
            assertTrue(text.contains("header_too_large"))
        }
    }

    @Test
    fun limitaClientesSseEClientesSseDeTerminal() {
        val bridge = FakeBridge()
        lateinit var srv: LanServer
        val twoSse = CountDownLatch(1)
        srv = LanServer(
            bridge,
            preferredPort = 0,
            bindAddress = InetAddress.getByName("127.0.0.1"),
            onClientsChanged = { if (srv.connectedClients == 2) twoSse.countDown() },
            maxSseClients = 2,
            maxTerminalSseClients = 2,
        )
        server = srv
        val base = "http://127.0.0.1:${srv.start()}"
        val cookie = authCookie(srv, base)

        fun openSse(url: String): HttpURLConnection =
            (URL(url).openConnection() as HttpURLConnection).apply {
                withAuth(srv, cookie)
                readTimeout = 5_000
            }

        val sse1 = openSse("$base/api/events")
        assertEquals(200, sse1.responseCode)
        BufferedReader(InputStreamReader(sse1.inputStream)).readLine()

        val sse2 = openSse("$base/api/events")
        assertEquals(200, sse2.responseCode)
        BufferedReader(InputStreamReader(sse2.inputStream)).readLine()
        assertTrue(twoSse.await(5, TimeUnit.SECONDS))

        val sse3 = openSse("$base/api/events")
        assertEquals(429, sse3.responseCode)
        assertTrue(sse3.errorStream.bufferedReader().readText().contains("too_many_clients"))

        val term1 = openSse("$base/api/terminals/stream?handle=term-1")
        assertEquals(200, term1.responseCode)
        BufferedReader(InputStreamReader(term1.inputStream)).readLine()

        val term2 = openSse("$base/api/terminals/stream?handle=term-1")
        assertEquals(200, term2.responseCode)
        BufferedReader(InputStreamReader(term2.inputStream)).readLine()

        val term3 = openSse("$base/api/terminals/stream?handle=term-1")
        assertEquals(429, term3.responseCode)
        assertTrue(term3.errorStream.bufferedReader().readText().contains("too_many_clients"))

        sse1.disconnect()
        sse2.disconnect()
        term1.disconnect()
        term2.disconnect()
        srv.regeneratePin()
        assertEquals(0, srv.connectedClients)

        val cookie2 = authCookie(srv, base)
        val sse4 = (URL("$base/api/events").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie2)
            readTimeout = 5_000
        }
        assertEquals(200, sse4.responseCode)
        sse4.disconnect()
    }

    @Test
    fun limitaPoolDeWorkersDoServidor() {
        val bridge = FakeBridge()
        val srv = LanServer(
            bridge,
            preferredPort = 0,
            bindAddress = InetAddress.getByName("127.0.0.1"),
            maxWorkers = 1,
            maxPending = 1,
        )
        server = srv
        val port = srv.start()
        val base = "http://127.0.0.1:$port"
        val cookie = authCookie(srv, base)

        val inSnapshot = CountDownLatch(1)
        val releaseSnapshot = CountDownLatch(1)
        bridge.onSnapshot = {
            inSnapshot.countDown()
            releaseSnapshot.await(10, TimeUnit.SECONDS)
        }

        val holder = thread(isDaemon = true) {
            runCatching {
                (URL("$base/api/state").openConnection() as HttpURLConnection).apply {
                    withAuth(srv, cookie)
                    readTimeout = 10_000
                }.responseCode
            }
        }
        assertTrue(inSnapshot.await(5, TimeUnit.SECONDS))

        val got503 = AtomicInteger(0)
        val twoRejected = CountDownLatch(2)
        val codes = CopyOnWriteArrayList<Int>()
        val clients = (1..4).map {
            thread(isDaemon = true) {
                val code = Socket("127.0.0.1", port).use { s ->
                    s.soTimeout = 10_000
                    s.getOutputStream().write(
                        (
                            "GET /api/state HTTP/1.1\r\n" +
                                "Host: 127.0.0.1:$port\r\n" +
                                "Cookie: $cookie\r\n" +
                                "Connection: close\r\n" +
                                "\r\n"
                            ).toByteArray(Charsets.ISO_8859_1),
                    )
                    s.getOutputStream().flush()
                    val statusLine = BufferedReader(InputStreamReader(s.getInputStream())).readLine().orEmpty()
                    statusLine.substringAfter("HTTP/1.1 ").take(3).toIntOrNull() ?: -1
                }
                codes.add(code)
                if (code == 503) {
                    got503.incrementAndGet()
                    twoRejected.countDown()
                }
            }
        }

        assertTrue("esperava rejeição 503 com pool cheio", twoRejected.await(5, TimeUnit.SECONDS))
        bridge.onSnapshot = null
        releaseSnapshot.countDown()
        holder.join(5_000)
        clients.forEach { it.join(5_000) }

        assertTrue(got503.get() >= 2)
        assertTrue(codes.all { it == 200 || it == 503 })

        val afterConn = (URL("$base/api/state").openConnection() as HttpURLConnection).apply {
            withAuth(srv, cookie)
        }
        assertEquals(200, afterConn.responseCode)
    }

    @Test
    fun serveApenasAssetsNaWhitelist() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()
        val base = "http://127.0.0.1:$port"

        // Todos os assets da whitelist devem responder 200 com Content-Type correto sem precisar de cookie.
        for ((path, spec) in LanServer.STATIC_ASSETS) {
            val conn = (URL("$base$path").openConnection() as HttpURLConnection)
            assertEquals("esperava 200 para $path", 200, conn.responseCode)
            assertEquals("Content-Type inesperado para $path", spec.second, conn.getHeaderField("Content-Type"))
        }

        // Caminhos fora da whitelist continuam bloqueados (401 sem cookie / 404 com cookie).
        fun rawGetStatus(rawPath: String, cookieHeader: String? = null): Int =
            Socket("127.0.0.1", port).use { s ->
                s.soTimeout = 5_000
                val cookieLine = if (cookieHeader != null) "Cookie: $cookieHeader\r\n" else ""
                s.getOutputStream().write(
                    (
                        "GET $rawPath HTTP/1.1\r\n" +
                            "Host: 127.0.0.1:$port\r\n" +
                            cookieLine +
                            "Connection: close\r\n" +
                            "\r\n"
                        ).toByteArray(Charsets.ISO_8859_1),
                )
                s.getOutputStream().flush()
                val statusLine = BufferedReader(InputStreamReader(s.getInputStream())).readLine().orEmpty()
                statusLine.substringAfter("HTTP/1.1 ").take(3).toIntOrNull() ?: -1
            }

        for (blocked in listOf("/outro.mjs", "/../secret", "/web/app.js")) {
            assertEquals("esperava 401 sem cookie para $blocked", 401, rawGetStatus(blocked))
        }
        val cookie = authCookie(srv, base)
        for (blocked in listOf("/outro.mjs", "/../secret", "/web/app.js")) {
            assertEquals("esperava 404 com cookie para $blocked", 404, rawGetStatus(blocked, cookie))
        }
    }

    @Test
    fun rotasApiExigemLoginSemSessao() {
        val srv = LanServer(FakeBridge(), preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()

        fun status(method: String, path: String): Int =
            Socket("127.0.0.1", port).use { s ->
                s.soTimeout = 5_000
                s.getOutputStream().write(
                    (
                        "$method $path HTTP/1.1\r\n" +
                            "Host: 127.0.0.1:$port\r\n" +
                            "Content-Length: 0\r\n" +
                            "Connection: close\r\n" +
                            "\r\n"
                        ).toByteArray(Charsets.ISO_8859_1),
                )
                s.getOutputStream().flush()
                val statusLine = BufferedReader(InputStreamReader(s.getInputStream())).readLine().orEmpty()
                statusLine.substringAfter("HTTP/1.1 ").take(3).toIntOrNull() ?: -1
            }

        // Toda rota /api exige sessão, menos /api/auth e /api/logout; rota nova cai no 401 por padrão.
        val routes = listOf(
            "GET" to "/api/events",
            "GET" to "/api/terminals/stream?handle=1",
            "GET" to "/api/state",
            "GET" to "/api/projects",
            "GET" to "/api/attachments",
            "GET" to "/api/attachments/file?name=a.png",
            "GET" to "/api/agents",
            "GET" to "/api/history",
            "GET" to "/api/chats/export",
            "GET" to "/api/chats/handoff",
            "GET" to "/api/agents/catalog",
            "GET" to "/api/git/status",
            "GET" to "/api/git/diff",
            "GET" to "/api/terminals/screen",
            "GET" to "/api/settings",
            "GET" to "/api/system/info",
            "GET" to "/api/system/storage",
            "GET" to "/api/backup/export",
            "POST" to "/api/projects/files",
            "POST" to "/api/history/export",
            "POST" to "/api/history/delete",
            "POST" to "/api/chats/close",
            "POST" to "/api/chats/sleep",
            "POST" to "/api/chats/open",
            "POST" to "/api/chats/send",
            "POST" to "/api/chats/stop",
            "POST" to "/api/chats/permission",
            "POST" to "/api/chats/mode",
            "POST" to "/api/chats/auto-approve",
            "POST" to "/api/chats/option",
            "POST" to "/api/chats/stop-bg",
            "POST" to "/api/chats/continue",
            "POST" to "/api/agents/task",
            "POST" to "/api/git/commit",
            "POST" to "/api/git/sync",
            "POST" to "/api/terminals/create",
            "POST" to "/api/terminals/close",
            "POST" to "/api/terminals/input",
            "POST" to "/api/terminals/resize",
            "POST" to "/api/settings",
            "POST" to "/api/settings/clear-acp-defaults",
            "POST" to "/api/tools/schedules",
            "POST" to "/api/secrets",
            "POST" to "/api/secrets/delete",
            "POST" to "/api/system/clean-caches",
            "POST" to "/api/backup/restore",
            "POST" to "/api/backup/password",
            "POST" to "/api/linux/repair",
            "POST" to "/api/linux/reinstall",
            "POST" to "/api/projects/create",
            "POST" to "/api/projects/clone",
            "POST" to "/api/projects/rename",
            "POST" to "/api/projects/delete",
            "POST" to "/api/projects/worktree",
            "POST" to "/api/projects/copy",
            "POST" to "/api/attachments",
            "POST" to "/api/attachments/delete",
            "GET" to "/api/rota-inexistente",
            "POST" to "/api/rota-inexistente",
        )

        for ((method, path) in routes) {
            assertEquals("$method $path sem sessão deve responder 401", 401, status(method, path))
        }
    }

    @Test
    fun rejeitaPostSemCsrfEHostDnsRebinding() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()
        val base = "http://127.0.0.1:$port"
        val cookie = authCookie(srv, base)

        val noCsrf = (URL("$base/api/chat/send").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Cookie", cookie)
            outputStream.use { it.write("""{"key":"k","text":"oi"}""".toByteArray()) }
        }
        assertEquals(403, noCsrf.responseCode)

        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 5_000
            s.getOutputStream().write(
                (
                    "GET /api/state HTTP/1.1\r\n" +
                        "Host: evil.example:$port\r\n" +
                        "Cookie: $cookie\r\n" +
                        "Connection: close\r\n\r\n"
                    ).toByteArray(Charsets.ISO_8859_1),
            )
            s.getOutputStream().flush()
            val statusLine = s.getInputStream().bufferedReader().readLine()
            assertEquals("HTTP/1.1 403 Forbidden", statusLine)
        }
    }

    @Test
    fun rejeitaRequisicaoSemHostOuComPortaErradaEAceitaHostValido() {
        val bridge = FakeBridge()
        val srv = LanServer(bridge, preferredPort = 0, bindAddress = InetAddress.getByName("127.0.0.1"))
        server = srv
        val port = srv.start()
        val base = "http://127.0.0.1:$port"
        val cookie = authCookie(srv, base)

        fun raw(request: String): Pair<String, JSONObject?> {
            Socket("127.0.0.1", port).use { s ->
                s.soTimeout = 5_000
                s.getOutputStream().write(request.toByteArray(Charsets.ISO_8859_1))
                s.getOutputStream().flush()
                val reader = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val statusLine = reader.readLine()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                }
                val body = reader.readText()
                val json = if (body.isBlank()) null else runCatching { JSONObject(body) }.getOrNull()
                return statusLine to json
            }
        }

        // HTTP/1.0 sem Host também é recusado (não dá para conferir DNS rebinding).
        val semHost = raw("GET /api/state HTTP/1.0\r\n\r\n")
        assertEquals("HTTP/1.1 403 Forbidden", semHost.first)
        assertEquals("invalid_host", semHost.second?.optString("error"))

        val portaErrada = raw(
            "GET /api/state HTTP/1.1\r\nHost: 127.0.0.1:${port + 1}\r\nCookie: $cookie\r\nConnection: close\r\n\r\n",
        )
        assertEquals("HTTP/1.1 403 Forbidden", portaErrada.first)
        assertEquals("invalid_host", portaErrada.second?.optString("error"))

        val valido = raw(
            "GET /api/state HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nCookie: $cookie\r\nConnection: close\r\n\r\n",
        )
        assertEquals("HTTP/1.1 200 OK", valido.first)
    }
}
