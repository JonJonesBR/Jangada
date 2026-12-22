package io.github.jonjonesbr.jangada.lan

import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket

/**
 * Rotas HTTP da API LAN para criação, entrada, tela e encerramento de terminais.
 * O stream SSE (`/api/terminals/stream`) permanece em [LanServer].
 */
internal object LanTerminalRoutes {

    fun handle(
        method: String,
        path: String,
        req: LanHttp.HttpRequest,
        @Suppress("UNUSED_PARAMETER") socket: Socket,
        @Suppress("UNUSED_PARAMETER") input: InputStream,
        out: OutputStream,
        ctx: LanRouteContext,
    ): Boolean {
        when {
            method == "POST" && path == "/api/terminals/create" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val folder = json.optString("folder", "")
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.createTerminal(folder))
            }
            method == "POST" && path == "/api/terminals/close" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val handle = json.optString("handle", "")
                if (handle.isEmpty()) return ctx.badRequest(out)
                ctx.writeActionResult(out, ctx.bridge.closeTerminal(handle))
            }
            method == "GET" && path == "/api/terminals/screen" -> {
                val handle = req.query["handle"].orEmpty()
                val screen = if (handle.isNotEmpty()) ctx.bridge.terminalScreen(handle) else null
                if (screen == null) {
                    LanHttp.writeJson(out, 404, "Not Found", JSONObject().put("error", "terminal_not_found"))
                } else {
                    LanHttp.writeJson(out, 200, "OK", screen)
                }
            }
            method == "POST" && path == "/api/terminals/input" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val handle = json.optString("handle", "")
                val data = json.optString("data", "")
                if (handle.isEmpty() || data.isEmpty()) return ctx.badRequest(out)
                ctx.writeActionResult(out, ctx.bridge.terminalInput(handle, data))
            }
            method == "POST" && path == "/api/terminals/resize" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val handle = json.optString("handle", "")
                val cols = json.optInt("cols", 100).coerceIn(20, 240)
                val rows = json.optInt("rows", 32).coerceIn(5, 120)
                if (handle.isEmpty()) return ctx.badRequest(out)
                ctx.writeActionResult(out, ctx.bridge.terminalResize(handle, cols, rows))
            }
            else -> return false
        }
        return true
    }
}
