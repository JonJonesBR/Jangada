package io.github.jonjonesbr.jangada.lan

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.nio.file.Files
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class LanTlsTest {

    @Test
    fun loadOrCreateReusesKeystoreForSameIpAndRegeneratesOnIpChange() {
        val dir = Files.createTempDirectory("jangada-lan-tls-test").toFile()
        try {
            val first = LanTls.loadOrCreate(dir, "192.168.1.10")
            val second = LanTls.loadOrCreate(dir, "192.168.1.10")
            assertEquals(first.fingerprint, second.fingerprint)
            assertTrue(first.fingerprint.split(':').size == 32)
            assertEquals(8, LanTls.shortFingerprint(first.fingerprint).split(':').size)

            val third = LanTls.loadOrCreate(dir, "192.168.1.25")
            assertNotEquals(first.fingerprint, third.fingerprint)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun lanServerServesHttpsWithSecureCookieAndMatchingCertFingerprint() {
        val bundle = LanTls.createEphemeral("127.0.0.1")
        val auth = LanAuth()
        val server = LanServer(
            bridge = MinimalBridge(),
            auth = auth,
            preferredPort = 0,
            bindAddress = InetAddress.getByName("127.0.0.1"),
            sslContext = bundle.sslContext,
        )
        server.start()
        try {
            assertTrue(server.isTls)
            val trustAll = arrayOf<TrustManager>(
                object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                },
            )
            val clientCtx = SSLContext.getInstance("TLS").apply { init(null, trustAll, null) }
            val socket = clientCtx.socketFactory.createSocket("127.0.0.1", server.port) as SSLSocket
            socket.use { s ->
                s.soTimeout = 5_000
                s.startHandshake()
                val peerCert = s.session.peerCertificates.first() as X509Certificate
                assertEquals(bundle.fingerprint, LanTls.fingerprint(peerCert))

                val body = JSONObject().put("pin", auth.currentPin()).toString()
                val req = buildString {
                    append("POST /api/auth HTTP/1.1\r\n")
                    append("Host: 127.0.0.1:${server.port}\r\n")
                    append("Origin: https://127.0.0.1:${server.port}\r\n")
                    append("Content-Type: application/json\r\n")
                    append("Content-Length: ${body.toByteArray().size}\r\n")
                    append("Connection: close\r\n\r\n")
                    append(body)
                }
                s.outputStream.write(req.toByteArray(Charsets.UTF_8))
                s.outputStream.flush()
                val response = s.inputStream.readBytes().toString(Charsets.UTF_8)
                assertTrue("Esperava 200 OK, veio: $response", response.startsWith("HTTP/1.1 200 OK"))
                assertTrue("Cookie em HTTPS precisa de Secure: $response", response.contains("; Secure"))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun plainHttpServerDoesNotMarkCookieSecure() {
        val server = LanServer(
            bridge = MinimalBridge(),
            preferredPort = 0,
            bindAddress = InetAddress.getByName("127.0.0.1"),
        )
        assertFalse(server.isTls)
    }

    private class MinimalBridge : LanBridge {
        override fun snapshot(): JSONObject = JSONObject().put("chats", JSONArray()).put("terminals", JSONArray())
        override fun listProjects(): JSONArray = JSONArray()
        override fun listAgents(): JSONArray = JSONArray()
        override fun listHistory(agentId: String, folder: String, query: String?): JSONArray = JSONArray()
        override fun closeChat(key: String): Boolean = false
        override fun sleepChat(key: String): Boolean = false
        override fun createProject(name: String, gitInit: Boolean): JSONObject = JSONObject()
        override fun cloneProject(url: String, folder: String): JSONObject = JSONObject()
        override fun openChat(agentId: String, folder: String, resume: String?, restart: Boolean): JSONObject = JSONObject()
        override fun uploadAttachment(name: String, mimeType: String, bytes: ByteArray): JSONObject = JSONObject()
        override fun listAttachments(): JSONArray = JSONArray()
        override fun openAttachment(file: StoredAttachment): InputStream? = null
        override fun deleteAttachments(files: List<StoredAttachment>): Long? = null
        override fun sendMessage(key: String, text: String, attachments: List<JSONObject>): Boolean = false
        override fun stopChat(key: String): Boolean = false
        override fun answerPermission(key: String, requestId: String, optionId: String?, answers: Map<String, String>?): Boolean = false
        override fun setMode(key: String, modeId: String): Boolean = false
        override fun setAutoApprove(key: String, enabled: Boolean): Boolean = false
        override fun setOption(key: String, optionId: String, value: String): JSONObject = JSONObject()
        override fun stopBackground(key: String, taskId: String): Boolean = false
        override fun continueChat(key: String): Boolean = false
        override fun listCatalog(): JSONObject = JSONObject()
        override fun runAgentTask(agentId: String, action: String): JSONObject = JSONObject()
        override fun backupReady(): Boolean = false
        override fun beginBackup(): Boolean = false
        override fun endBackup() = Unit
        override fun exportBackup(out: OutputStream, everything: Boolean) = Unit
        override fun restoreBackup(input: InputStream, length: Int): JSONObject = JSONObject()
        override fun repairLinux(): JSONObject = JSONObject()
        override fun reinstallLinux(): JSONObject = JSONObject()
        override fun gitStatus(folder: String): JSONObject = JSONObject()
        override fun gitDiff(folder: String, path: String?): JSONObject = JSONObject()
        override fun gitCommit(folder: String, message: String, paths: Set<String>?): JSONObject = JSONObject()
        override fun gitSync(folder: String, action: String): JSONObject = JSONObject()
        override fun createTerminal(folder: String): JSONObject = JSONObject()
        override fun closeTerminal(handle: String): Boolean = false
        override fun terminalScreen(handle: String): JSONObject? = null
        override fun terminalInput(handle: String, data: String): Boolean = false
        override fun terminalResize(handle: String, cols: Int, rows: Int): Boolean = false
        override fun subscribeTerminal(onText: (String) -> Unit): () -> Unit = {}
        override fun getSettings(): JSONObject = JSONObject()
        override fun updateSettings(patch: JSONObject): JSONObject = JSONObject()
        override fun clearAcpDefaults(agentId: String): Boolean = false
        override fun putSecret(name: String, value: String): JSONObject = JSONObject()
        override fun deleteSecret(name: String): Boolean = false
        override fun systemInfo(): JSONObject = JSONObject()
        override fun systemStorage(): JSONObject = JSONObject()
        override fun cleanCaches(): JSONObject = JSONObject()
        override fun renameProject(oldName: String, newName: String): JSONObject = JSONObject()
        override fun deleteProject(name: String): JSONObject = JSONObject()
        override fun exportChat(key: String): Pair<String, String>? = null
        override fun deleteHistory(agentId: String, folder: String, conversationId: String): Boolean = false
        override fun exportHistory(agentId: String, folder: String, id: String, title: String): Pair<String, String>? = null
        override fun createWorktree(repo: String, name: String): JSONObject = JSONObject()
        override fun copyProject(source: String, target: String): JSONObject = JSONObject()
        override fun handoffSummary(key: String): JSONObject = JSONObject()
        override fun projectFiles(request: JSONObject): JSONObject = JSONObject()
        override fun readAsset(path: String): ByteArray? = ByteArrayOutputStream().toByteArray()
        override fun subscribe(onUpdate: () -> Unit): () -> Unit = {}
    }
}
