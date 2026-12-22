package io.github.jonjonesbr.jangada.lan

import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket

/**
 * Rotas HTTP da API LAN para projetos, arquivos e operações Git.
 */
internal object LanProjectRoutes {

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
            method == "GET" && path == "/api/projects" -> {
                LanHttp.writeJson(out, 200, "OK", JSONObject().put("projects", ctx.bridge.listProjects()))
            }
            method == "POST" && path == LanHttp.PROJECT_FILES_PATH -> {
                if (req.bodyLength > LanHttp.PROJECT_FILES_MAX_BODY) {
                    LanHttp.writeJson(out, 413, "Payload Too Large", JSONObject().put("error", "payload_too_large"))
                    return true
                }
                val bytes = LanHttp.readBody(input, req.bodyLength, LanHttp.PROJECT_FILES_MAX_BODY)
                val json = ctx.parseBodyJson(bytes) ?: return ctx.badRequest(out)
                val result = ctx.bridge.projectFiles(json)
                when (result.optString("error")) {
                    "" -> LanHttp.writeJson(out, 200, "OK", result)
                    "bad_request" -> LanHttp.writeJson(out, 400, "Bad Request", result)
                    "payload_too_large" -> LanHttp.writeJson(out, 413, "Payload Too Large", result)
                    else -> LanHttp.writeJson(out, 409, "Conflict", result)
                }
            }
            method == "POST" && path == "/api/projects/create" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val name = json.optString("name", "")
                if (name.isBlank()) return ctx.badRequest(out)
                val gitInit = json.optBoolean("gitInit", true)
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.createProject(name, gitInit))
            }
            method == "POST" && path == "/api/projects/clone" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val url = json.optString("url", "")
                if (url.isBlank()) return ctx.badRequest(out)
                val folder = json.optString("folder", "")
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.cloneProject(url, folder))
            }
            method == "POST" && path == "/api/projects/rename" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val oldName = json.optString("oldName", "")
                val newName = json.optString("newName", "")
                if (oldName.isBlank() || newName.isBlank()) return ctx.badRequest(out)
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.renameProject(oldName, newName))
            }
            method == "POST" && path == "/api/projects/delete" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val name = json.optString("name", "")
                if (name.isBlank()) return ctx.badRequest(out)
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.deleteProject(name))
            }
            method == "POST" && path == "/api/projects/worktree" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val repo = json.optString("repo", "")
                val name = json.optString("name", "")
                if (repo.isBlank() || name.isBlank()) return ctx.badRequest(out)
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.createWorktree(repo, name))
            }
            method == "POST" && path == "/api/projects/copy" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val source = json.optString("source", "")
                val target = json.optString("target", "")
                if (source.isBlank() || target.isBlank()) return ctx.badRequest(out)
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.copyProject(source, target))
            }
            method == "GET" && path == "/api/git/status" -> {
                val folder = req.query["folder"].orEmpty()
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.gitStatus(folder))
            }
            method == "GET" && path == "/api/git/diff" -> {
                val folder = req.query["folder"].orEmpty()
                val filePath = req.query["path"]?.takeIf { it.isNotEmpty() }
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.gitDiff(folder, filePath))
            }
            method == "POST" && path == "/api/git/commit" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val folder = json.optString("folder", "")
                val message = json.optString("message", "")
                if (message.isBlank()) return ctx.badRequest(out)
                val chosen = if (json.has("paths")) {
                    val list = json.optJSONArray("paths") ?: return ctx.badRequest(out)
                    if (list.length() == 0) return ctx.badRequest(out)
                    (0 until list.length()).mapTo(LinkedHashSet()) { list.opt(it) as? String ?: return ctx.badRequest(out) }
                } else {
                    null
                }
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.gitCommit(folder, message, chosen))
            }
            method == "POST" && path == "/api/git/sync" -> {
                val json = ctx.parseBodyJson(req) ?: return ctx.badRequest(out)
                val folder = json.optString("folder", "")
                val action = json.optString("action", "")
                if (action != "push" && action != "pull") return ctx.badRequest(out)
                LanHttp.writeJson(out, 200, "OK", ctx.bridge.gitSync(folder, action))
            }
            else -> return false
        }
        return true
    }
}
