package io.github.jonjonesbr.jangada.lan

import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.URLEncoder

/**
 * Rotas HTTP da API LAN para conversas, histórico e anexos.
 */
internal object LanChatRoutes {

    fun handle(
        method: String,
        path: String,
        req: LanHttp.HttpRequest,
        @Suppress("UNUSED_PARAMETER") socket: Socket,
        input: InputStream,
        out: OutputStream,
        ctx: LanRouteContext,
    ): Boolean {
        when {
            method == "GET" && path == "/api/history" -> {
                val agentId = req.query["agentId"].orEmpty()
                val folder = req.query["folder"].orEmpty()
                val q = req.query["q"]?.trim()?.takeIf { it.isNotEmpty() }
                LanHttp.writeJson(out, 200, "OK", JSONObject().put("conversations", ctx.bridge.listHistory(agentId, folder, q)))
            }
            method == "POST" && path == "/api/history/export" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val agentId = json.optString("agentId", "")
                val folder = json.optString("folder", "")
                val id = json.optString("id", "")
                if (agentId.isEmpty() || id.isEmpty()) return ctx.badRequest(out)
                val title = json.optString("title", "")
                val exported = ctx.bridge.exportHistory(agentId, folder, id, title)
                if (exported == null) {
                    LanHttp.writeJson(out, 404, "Not Found", JSONObject().put("error", "history_not_found"))
                } else {
                    writeMarkdownExport(out, exported)
                }
            }
            method == "POST" && path == "/api/history/delete" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val agentId = json.optString("agentId", "")
                val folder = json.optString("folder", "")
                val id = json.optString("id", "")
                if (agentId.isEmpty() || id.isEmpty()) return ctx.badRequest(out)
                ctx.writeActionResult(out, ctx.bridge.deleteHistory(agentId, folder, id))
            }
            method == "POST" && path == "/api/chats/open" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val agentId = json.optString("agentId", "").trim()
                if (agentId.isEmpty()) return ctx.badRequest(out)
                val folder = json.optString("folder", "")
                val resume = json.optString("resume", "").takeIf { it.isNotEmpty() }
                val restart = json.optBoolean("restart", false)
                val result = ctx.bridge.openChat(agentId, folder, resume, restart)
                val status = if (result.optBoolean("ok", true)) 200 else 409
                LanHttp.writeJson(out, status, if (status == 200) "OK" else "Conflict", result)
            }
            method == "POST" && path == "/api/chats/close" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val key = json.optString("key", "")
                if (key.isEmpty()) return ctx.badRequest(out)
                ctx.writeActionResult(out, ctx.bridge.closeChat(key))
            }
            method == "POST" && path == "/api/chats/sleep" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val key = json.optString("key", "")
                if (key.isEmpty()) return ctx.badRequest(out)
                LanHttp.writeJson(out, 200, "OK", JSONObject().put("ok", ctx.bridge.sleepChat(key)))
            }
            method == "POST" && path == "/api/chats/send" -> return handleChatSend(req, out, ctx)
            method == "POST" && path == "/api/chats/stop" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val key = json.optString("key", "")
                if (key.isEmpty()) return ctx.badRequest(out)
                ctx.writeActionResult(out, ctx.bridge.stopChat(key))
            }
            method == "POST" && path == "/api/chats/permission" -> return handleChatPermission(req, out, ctx)
            method == "POST" && path == "/api/chats/mode" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val key = json.optString("key", "")
                val modeId = json.optString("modeId", "")
                if (key.isEmpty() || modeId.isEmpty()) return ctx.badRequest(out)
                ctx.writeActionResult(out, ctx.bridge.setMode(key, modeId))
            }
            method == "POST" && path == "/api/chats/auto-approve" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val key = json.optString("key", "")
                if (key.isEmpty() || !json.has("enabled")) return ctx.badRequest(out)
                val enabled = json.optBoolean("enabled", false)
                ctx.writeActionResult(out, ctx.bridge.setAutoApprove(key, enabled))
            }
            method == "POST" && path == "/api/chats/option" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val key = json.optString("key", "")
                val optionId = json.optString("optionId", "")
                val value = json.optString("value", "")
                if (key.isEmpty() || optionId.isEmpty() || !json.has("value")) return ctx.badRequest(out)
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.setOption(key, optionId, value))
            }
            method == "POST" && path == "/api/chats/stop-bg" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val key = json.optString("key", "")
                val taskId = json.optString("taskId", "")
                if (key.isEmpty() || taskId.isEmpty()) return ctx.badRequest(out)
                ctx.writeActionResult(out, ctx.bridge.stopBackground(key, taskId))
            }
            method == "POST" && path == "/api/chats/continue" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val key = json.optString("key", "")
                if (key.isEmpty()) return ctx.badRequest(out)
                ctx.writeActionResult(out, ctx.bridge.continueChat(key))
            }
            method == "GET" && path == "/api/chats/export" -> {
                val key = req.query["key"].orEmpty()
                val exported = if (key.isNotEmpty()) ctx.bridge.exportChat(key) else null
                if (exported == null) {
                    LanHttp.writeJson(out, 404, "Not Found", JSONObject().put("error", "chat_not_found"))
                } else {
                    writeMarkdownExport(out, exported)
                }
            }
            method == "GET" && path == "/api/chats/handoff" -> {
                val key = req.query["key"].orEmpty()
                if (key.isEmpty()) return ctx.badRequest(out)
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.handoffSummary(key))
            }
            method == "GET" && path == LanServer.ATTACHMENTS_PATH -> {
                LanHttp.writeJson(out, 200, "OK", JSONObject().put("attachments", ctx.bridge.listAttachments()))
            }
            method == "POST" && path == "/api/attachments/delete" -> return handleAttachmentDelete(req, out, ctx)
            method == "GET" && path == "/api/attachments/file" -> return handleAttachmentFile(req, out, ctx)
            method == "POST" && path == LanServer.ATTACHMENTS_PATH -> return handleAttachmentUpload(req, input, out, ctx)
            else -> return false
        }
        return true
    }

    private fun handleChatSend(req: LanHttp.HttpRequest, out: OutputStream, ctx: LanRouteContext): Boolean {
        val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
        val key = json.optString("key", "")
        val text = json.optString("text", "")
        val arr = json.optJSONArray("attachments")
        val attachments = ArrayList<JSONObject>(arr?.length() ?: 0)
        if (arr != null) {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { attachments += it }
            }
        }
        if (key.isEmpty() || (text.isBlank() && attachments.isEmpty())) return ctx.badRequest(out)
        val ok = ctx.bridge.sendMessage(key, text, attachments)
        ctx.writeActionResult(out, ok)
        return true
    }

    private fun handleChatPermission(req: LanHttp.HttpRequest, out: OutputStream, ctx: LanRouteContext): Boolean {
        val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
        val key = json.optString("key", "")
        val requestId = json.optString("requestId", "")
        val optionId = json.optString("optionId", "").takeIf { it.isNotEmpty() }
        val answersObj = json.optJSONObject("answers")
        val answers = answersObj?.let { obj ->
            val map = LinkedHashMap<String, String>()
            for (k in obj.keys()) {
                map[k] = obj.optString(k, "")
            }
            map
        }
        if (key.isEmpty() || requestId.isEmpty() || (optionId == null && answers == null)) {
            return ctx.badRequest(out)
        }
        ctx.writeActionResult(out, ctx.bridge.answerPermission(key, requestId, optionId, answers))
        return true
    }

    private fun handleAttachmentDelete(req: LanHttp.HttpRequest, out: OutputStream, ctx: LanRouteContext): Boolean {
        val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
        if (!json.has("attachments")) {
            val file = StoredAttachment.parse(json) ?: return ctx.badRequest(out)
            val deleted = ctx.bridge.deleteAttachments(listOf(file))
            if (deleted == null) {
                LanHttp.writeJson(out, 409, "Conflict", JSONObject().put("error", "attachments_busy"))
            } else {
                ctx.writeActionResult(out, deleted == 1L)
            }
        } else {
            val items = json.optJSONArray("attachments") ?: return ctx.badRequest(out)
            if (items.length() == 0) return ctx.badRequest(out)
            val files = (0 until items.length()).map { index ->
                val item = items.optJSONObject(index) ?: return ctx.badRequest(out)
                StoredAttachment.parse(item) ?: return ctx.badRequest(out)
            }
            val deleted = ctx.bridge.deleteAttachments(files)
            if (deleted == null) {
                LanHttp.writeJson(out, 409, "Conflict", JSONObject().put("error", "attachments_busy"))
            } else {
                LanHttp.writeJson(out, 200, "OK", JSONObject().put("deleted", deleted))
            }
        }
        return true
    }

    private fun handleAttachmentFile(req: LanHttp.HttpRequest, out: OutputStream, ctx: LanRouteContext): Boolean {
        val file = StoredAttachment.parse(
            req.query["name"].orEmpty(),
            req.query["bytes"]?.toLongOrNull() ?: -1L,
            req.query["modifiedAt"]?.toLongOrNull() ?: -1L,
        ) ?: return ctx.badRequest(out)
        val input = ctx.bridge.openAttachment(file)
        if (input == null) {
            LanHttp.writeJson(out, 404, "Not Found", JSONObject().put("error", "attachment_not_found"))
        } else {
            val previewType = file.previewType.takeUnless { req.query["download"] == "1" }
            val disposition = if (previewType == null) "attachment" else "inline"
            val filename = URLEncoder.encode(file.name, "UTF-8").replace("+", "%20").replace("*", "%2A")
            input.use {
                LanHttp.writeStream(
                    out,
                    previewType ?: "application/octet-stream",
                    it,
                    file.bytes,
                    mapOf(
                        "Content-Disposition" to "$disposition; filename*=UTF-8''$filename",
                        "X-Content-Type-Options" to "nosniff",
                        "Content-Security-Policy" to "default-src 'none'; frame-ancestors 'self'",
                        "Cross-Origin-Resource-Policy" to "same-origin",
                    ),
                )
            }
        }
        return true
    }

    private fun handleAttachmentUpload(
        req: LanHttp.HttpRequest,
        input: InputStream,
        out: OutputStream,
        ctx: LanRouteContext,
    ): Boolean {
        if (req.bodyLength <= 0) return ctx.badRequest(out)
        if (req.bodyLength > LanHttp.UPLOAD_MAX_BODY) {
            LanHttp.writeJson(out, 413, "Payload Too Large", JSONObject().put("error", "payload_too_large"))
            return true
        }
        val bytes = LanHttp.readBody(input, req.bodyLength, LanHttp.UPLOAD_MAX_BODY)
        val name = req.query["name"]?.takeIf { it.isNotBlank() } ?: "anexo"
        val mime = req.headers["content-type"]?.substringBefore(';')?.trim().orEmpty()
            .ifEmpty { "application/octet-stream" }
        val res = ctx.bridge.uploadAttachment(name, mime, bytes)
        val status = if (res.optBoolean("ok", false)) 200 else 400
        LanHttp.writeJson(out, status, if (status == 200) "OK" else "Bad Request", res)
        return true
    }

    private fun writeMarkdownExport(out: OutputStream, exported: Pair<String, String>) {
        val (filename, md) = exported
        val safeFile = filename.replace(Regex("[^A-Za-z0-9._-]"), "_")
        LanHttp.writeResponse(
            out,
            200,
            "OK",
            "text/markdown; charset=utf-8",
            md.toByteArray(Charsets.UTF_8),
            mapOf("Content-Disposition" to "attachment; filename=\"$safeFile\""),
        )
    }
}
