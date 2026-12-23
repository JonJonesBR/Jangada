package io.github.jonjonesbr.jangada.lan

import io.github.jonjonesbr.jangada.EncryptedBackup
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Rotas HTTP da API LAN para agentes, catálogo, configurações, segredos, sistema, backup e Linux.
 */
internal object LanSystemRoutes {
    private const val TOOLS = "/api/tools/"

    fun handle(
        method: String,
        path: String,
        req: LanHttp.HttpRequest,
        socket: Socket,
        input: InputStream,
        out: OutputStream,
        ctx: LanRouteContext,
    ): Boolean {
        when {
            method == "GET" && path == "/api/agents" -> {
                LanHttp.writeJson(out, 200, "OK", JSONObject().put("agents", ctx.bridge.listAgents()))
            }
            method == "GET" && path == "/api/agents/catalog" -> {
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.listCatalog())
            }
            method == "POST" && path == "/api/agents/task" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val agentId = json.optString("agentId", "")
                val action = json.optString("action", "")
                if (agentId.isEmpty() || action !in listOf("install", "update", "uninstall", "cancel")) {
                    return ctx.badRequest(out)
                }
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.runAgentTask(agentId, action))
            }
            method == "GET" && path == "/api/settings" -> {
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.getSettings())
            }
            method == "POST" && path == "/api/settings" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.updateSettings(json))
            }
            method == "POST" && path == "/api/settings/clear-acp-defaults" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val agentId = json.optString("agentId", "")
                if (agentId.isEmpty()) return ctx.badRequest(out)
                ctx.writeActionResult(out, ctx.bridge.clearAcpDefaults(agentId))
            }
            method == "POST" && path.startsWith(TOOLS) -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                // A configuração de um servidor MCP costuma trazer a senha dele.
                if (path == TOOLS + "mcp-add" && ctx.refusesSecrets(socket, out)) return true
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.runTool(path.removePrefix(TOOLS), json))
            }
            method == "POST" && path == "/api/secrets" -> {
                if (ctx.refusesSecrets(socket, out)) return true
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val name = json.optString("name", "")
                val value = json.optString("value", "")
                if (name.isBlank() || value.isEmpty()) return ctx.badRequest(out)
                val res = ctx.bridge.putSecret(name, value)
                val status = if (res.optBoolean("ok", false)) 200 else 400
                LanHttp.writeJson(out, status, if (status == 200) "OK" else "Bad Request", res)
            }
            method == "POST" && path == "/api/secrets/delete" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val name = json.optString("name", "")
                if (name.isBlank()) return ctx.badRequest(out)
                ctx.writeActionResult(out, ctx.bridge.deleteSecret(name))
            }
            method == "GET" && path == "/api/system/info" -> {
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.systemInfo())
            }
            method == "GET" && path == "/api/system/storage" -> {
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.systemStorage())
            }
            method == "POST" && path == "/api/system/clean-caches" -> {
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.cleanCaches())
            }
            method == "POST" && path == "/api/backup/password" -> {
                if (ctx.refusesSecrets(socket, out)) return true
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val password = json.optString("password", "")
                if (password.length < EncryptedBackup.MIN_PASSWORD_LENGTH) return ctx.badRequest(out)
                LanHttp.writeJson(out, 200, "OK", JSONObject().put("ok", true).put("ticket", ctx.backupTickets.issue(password)))
            }
            method == "GET" && path == "/api/backup/export" -> return handleBackupExport(req, socket, out, ctx)
            method == "POST" && path == LanServer.RESTORE_PATH -> return handleBackupRestore(req, socket, input, out, ctx)
            method == "POST" && path == "/api/linux/repair" -> {
                // O bridge responde com o resultado real; a preparação abre no celular.
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.repairLinux())
            }
            method == "POST" && path == "/api/linux/reinstall" -> {
                // O bridge agenda o teardown (~800 ms), então a resposta chega antes de o servidor cair.
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.reinstallLinux())
            }
            else -> return false
        }
        return true
    }

    private fun handleBackupExport(
        req: LanHttp.HttpRequest,
        socket: Socket,
        out: OutputStream,
        ctx: LanRouteContext,
    ): Boolean {
        val everything = when (req.query["scope"] ?: "projects") {
            "projects", "" -> false
            "everything" -> true
            else -> return ctx.badRequest(out)
        }
        // Posse do slot antes de qualquer cabeçalho: um segundo export recebe 409, não um 200 quebrado.
        if (!ctx.bridge.backupReady() || !ctx.bridge.beginBackup()) {
            LanHttp.writeJson(out, 409, "Conflict", JSONObject().put("error", "backup_busy"))
            return true
        }
        // Tudo inclui os logins dos agentes: só sai cifrado, com a senha que veio antes por POST.
        val password = if (everything) ctx.backupTickets.take(req.query["ticket"]) else null
        if (everything && password == null) {
            ctx.bridge.endBackup()
            LanHttp.writeJson(out, 400, "Bad Request", JSONObject().put("error", "backup_password"))
            return true
        }
        var watcher: Thread? = null
        try {
            val watched = LastWriteOutputStream(out)
            watcher = thread(isDaemon = true, name = "jangada-backup-watch") {
                ctx.watchBackupStall(socket, watched)
            }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
            if (password == null) LanHttp.writeChunkedHeaders(watched, "application/gzip", "jangada-backup-$stamp.tar.gz")
            else LanHttp.writeChunkedHeaders(watched, "application/octet-stream", "jangada-completo-$stamp.jgbk")
            val chunked = LanHttp.ChunkedOutputStream(watched)
            ctx.bridge.exportBackup(chunked, password)
            chunked.close()
        } catch (_: Exception) {
            // Sem o chunk final o navegador vê o download truncado; o socket fecha no finally.
        } finally {
            watcher?.interrupt()
            ctx.bridge.endBackup()
        }
        return true
    }

    private fun handleBackupRestore(
        req: LanHttp.HttpRequest,
        socket: Socket,
        input: InputStream,
        out: OutputStream,
        ctx: LanRouteContext,
    ): Boolean {
        if (req.bodyLength <= 0) return ctx.badRequest(out)
        if (!ctx.bridge.beginBackup()) {
            LanHttp.writeJson(out, 409, "Conflict", JSONObject().put("error", "backup_busy"))
            return true
        }
        // Upload de ~1 MB/s, com piso de 10 min e prazo total (evita gotejamento infinito).
        val result = try {
            val totalTimeoutMs = LanServer.restoreTimeoutMs(req.bodyLength)
            socket.soTimeout = minOf(60_000, totalTimeoutMs)
            val deadlineMs = System.currentTimeMillis() + totalTimeoutMs
            // O LimitedInputStream é aplicado aqui; o bridge repassa direto ao tar.
            val limited = LanHttp.LimitedInputStream(input, req.bodyLength.toLong(), deadlineMs = deadlineMs)
            ctx.bridge.restoreBackup(limited, req.bodyLength)
        } finally {
            // Libera o slot antes de responder; se o restore estourar, a exceção sobe daqui.
            ctx.bridge.endBackup()
        }
        val ok = result.optBoolean("ok", false)
        LanHttp.writeJson(out, if (ok) 200 else 400, if (ok) "OK" else "Bad Request", result)
        return true
    }
}
