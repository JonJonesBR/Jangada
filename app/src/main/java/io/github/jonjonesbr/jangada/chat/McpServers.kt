package io.github.jonjonesbr.jangada.chat

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Um servidor MCP que o usuário ligou aos chats: um programa do Debian ([command]) ou um endereço ([url]).
 * [values] são variáveis de ambiente (programa) ou cabeçalhos (endereço), e podem citar as chaves de API
 * salvas no app como `${NOME}`: a chave só entra no lugar na hora de abrir o chat.
 */
data class McpServer(
    val name: String,
    val command: List<String> = emptyList(),
    val url: String = "",
    val values: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
) {
    val isRemote: Boolean get() = url.isNotEmpty()

    /** Como aparece na tela e volta ao campo de edição. */
    val target: String get() = if (isRemote) url else command.joinToString(" ") { McpServers.quote(it) }
}

/** Leituras e formatos dos servidores MCP. Puro, para os testes. */
object McpServers {
    val VALID_NAME = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
    private val REFERENCE = Regex("""\$\{([A-Za-z_][A-Za-z0-9_]*)\}""")
    private val LOCAL_HTTP = Regex("""http://(localhost|127\.0\.0\.1|\[::1\])([:/].*)?""", RegexOption.IGNORE_CASE)

    class Invalid(val reason: Reason) : Exception(reason.name)
    enum class Reason { NAME, TARGET, INSECURE_URL, VALUES, JSON }

    fun toJson(servers: List<McpServer>): String = JSONArray().apply {
        for (server in servers) {
            put(
                JSONObject().put("name", server.name).put("command", JSONArray(server.command)).put("url", server.url)
                    .put("values", JSONObject(server.values)).put("enabled", server.enabled),
            )
        }
    }.toString()

    /** O que não dá para ler fica de fora: um registro ruim não pode impedir os chats de abrir. */
    fun fromJson(json: String): List<McpServer> {
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            McpServer(
                name = item.optString("name"),
                command = strings(item.optJSONArray("command")),
                url = item.optString("url"),
                values = map(item.optJSONObject("values")),
                enabled = item.optBoolean("enabled", true),
            ).takeIf { VALID_NAME.matches(it.name) && (it.isRemote || it.command.isNotEmpty()) }
        }
    }

    /** Lê o que o usuário digitou: [target] é um comando ou um endereço, e [values], uma por linha. */
    fun parse(name: String, target: String, values: String): McpServer {
        if (!VALID_NAME.matches(name)) throw Invalid(Reason.NAME)
        val text = target.trim()
        val pairs = parseValues(values)
        if (text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)) {
            checkUrl(text)
            return McpServer(name, url = text, values = pairs)
        }
        val command = split(text)
        if (command.isEmpty()) throw Invalid(Reason.TARGET)
        return McpServer(name, command = command, values = pairs)
    }

    private fun checkUrl(url: String) {
        if (url.any { it.isWhitespace() }) throw Invalid(Reason.TARGET)
        // Sem HTTPS, a chave do cabeçalho viaja aberta; só vale para um servidor do próprio celular.
        if (!url.startsWith("https://", ignoreCase = true) && !LOCAL_HTTP.matches(url)) throw Invalid(Reason.INSECURE_URL)
    }

    /** `NOME=valor` ou `Nome: valor`, uma por linha. */
    private fun parseValues(text: String): Map<String, String> = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.associate { line ->
        val cut = line.indexOfAny(charArrayOf('=', ':'))
        val key = if (cut > 0) line.substring(0, cut).trim() else ""
        if (key.isEmpty() || key.any { it.isWhitespace() }) throw Invalid(Reason.VALUES)
        key to line.substring(cut + 1).trim()
    }

    fun formatValues(server: McpServer): String =
        server.values.entries.joinToString("\n") { (key, value) -> if (server.isRemote) "$key: $value" else "$key=$value" }

    /** O trecho `{"mcpServers": {...}}` que os projetos põem no README. */
    fun parseSnippet(text: String): List<McpServer> {
        val root = try {
            JSONObject(text.trim())
        } catch (_: JSONException) {
            throw Invalid(Reason.JSON)
        }
        val servers = root.optJSONObject("mcpServers") ?: root.optJSONObject("servers") ?: root
        val result = servers.keys().asSequence().toList().map { name ->
            val item = servers.optJSONObject(name) ?: throw Invalid(Reason.JSON)
            if (!VALID_NAME.matches(name)) throw Invalid(Reason.NAME)
            val url = item.optString("url")
            if (url.isNotEmpty()) {
                checkUrl(url)
                McpServer(name, url = url, values = map(item.optJSONObject("headers")))
            } else {
                val command = item.optString("command").ifEmpty { throw Invalid(Reason.TARGET) }
                McpServer(name, listOf(command) + strings(item.optJSONArray("args")), values = map(item.optJSONObject("env")))
            }
        }
        if (result.isEmpty()) throw Invalid(Reason.JSON)
        return result
    }

    /** As chaves citadas que não estão salvas: o servidor abriria sem senha e falharia sem explicar. */
    fun missingKeys(server: McpServer, has: (String) -> Boolean): List<String> =
        (server.command + server.url + server.values.values)
            .flatMap { text -> REFERENCE.findAll(text).map { it.groupValues[1] } }
            .distinct().filterNot(has)

    private fun fill(text: String, secret: (String) -> String?): String =
        REFERENCE.replace(text) { match -> secret(match.groupValues[1]) ?: match.value }

    /** O arquivo de `--mcp-config` do Claude Code. Null se não há nenhum servidor ligado. */
    fun claudeConfig(servers: List<McpServer>, secret: (String) -> String?): String? {
        val active = servers.filter { it.enabled }
        if (active.isEmpty()) return null
        val map = JSONObject()
        for (server in active) {
            val values = JSONObject(server.values.mapValues { fill(it.value, secret) })
            map.put(
                server.name,
                if (server.isRemote) {
                    JSONObject().put("type", remoteType(server)).put("url", fill(server.url, secret)).put("headers", values)
                } else {
                    val command = server.command.map { fill(it, secret) }
                    JSONObject().put("type", "stdio").put("command", command.first())
                        .put("args", JSONArray(command.drop(1))).put("env", values)
                },
            )
        }
        return JSONObject().put("mcpServers", map).toString()
    }

    /** O `mcpServers` do session/new do ACP. Os remotos só vão para o agente que diz aceitar o tipo deles. */
    fun acpServers(servers: List<McpServer>, http: Boolean, sse: Boolean, secret: (String) -> String?): JSONArray {
        val array = JSONArray()
        for (server in servers.filter { it.enabled }) {
            val values = JSONArray().apply {
                for ((key, value) in server.values) put(JSONObject().put("name", key).put("value", fill(value, secret)))
            }
            if (server.isRemote) {
                val type = remoteType(server)
                if (if (type == "sse") !sse else !http) continue
                array.put(JSONObject().put("type", type).put("name", server.name).put("url", fill(server.url, secret)).put("headers", values))
            } else {
                // O protocolo pede o caminho completo do programa; o env o procura no PATH do agente.
                val command = server.command.map { fill(it, secret) }.let { if (it.first().startsWith("/")) it else listOf("/usr/bin/env") + it }
                array.put(
                    JSONObject().put("name", server.name).put("command", command.first())
                        .put("args", JSONArray(command.drop(1))).put("env", values),
                )
            }
        }
        return array
    }

    /** O transporte antigo (SSE) usa, por convenção, um endereço que termina em /sse. */
    private fun remoteType(server: McpServer): String =
        if (server.url.substringBefore('?').trimEnd('/').endsWith("/sse")) "sse" else "http"

    /** Separa um comando em partes, respeitando aspas e barra invertida como o shell. */
    internal fun split(text: String): List<String> {
        val parts = ArrayList<String>()
        val current = StringBuilder()
        var started = false
        var quote: Char? = null
        var index = 0
        while (index < text.length) {
            val c = text[index]
            when {
                c == '\\' && quote != '\'' && index + 1 < text.length -> {
                    current.append(text[++index])
                    started = true
                }
                quote != null -> if (c == quote) quote = null else current.append(c)
                c == '"' || c == '\'' -> {
                    quote = c
                    started = true
                }
                c.isWhitespace() -> if (started) {
                    parts += current.toString()
                    current.clear()
                    started = false
                }
                else -> {
                    current.append(c)
                    started = true
                }
            }
            index++
        }
        if (quote != null) throw Invalid(Reason.TARGET)
        if (started) parts += current.toString()
        return parts
    }

    internal fun quote(part: String): String =
        if (part.isNotEmpty() && part.none { it.isWhitespace() || it in "\"'\\" }) part else "'" + part.replace("'", "'\\''") + "'"

    private fun strings(array: JSONArray?): List<String> =
        if (array == null) emptyList() else (0 until array.length()).map { array.optString(it) }

    private fun map(json: JSONObject?): Map<String, String> =
        json?.keys()?.asSequence()?.associateWith { json.optString(it) }.orEmpty()

    /** Lê overrides de MCP por pasta (`{"pasta": {"servidor": true/false}}`). Entradas inválidas ficam de fora. */
    fun parseOverrides(json: String): Map<String, Map<String, Boolean>> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, Map<String, Boolean>>()
        for (folder in root.keys()) {
            if (folder.isEmpty()) continue
            val entries = root.optJSONObject(folder) ?: continue
            val map = LinkedHashMap<String, Boolean>()
            for (server in entries.keys()) {
                val value = entries.opt(server)
                if (VALID_NAME.matches(server) && value is Boolean) map[server] = value
            }
            if (map.isNotEmpty()) out[folder] = map
        }
        return out
    }

    /** Grava os overrides por pasta em JSON (vazio se não houver nenhum). */
    fun overridesToJson(overrides: Map<String, Map<String, Boolean>>): String {
        if (overrides.isEmpty()) return ""
        val root = JSONObject()
        for ((folder, servers) in overrides) {
            if (folder.isEmpty() || servers.isEmpty()) continue
            val obj = JSONObject()
            for ((name, enabled) in servers) obj.put(name, enabled)
            root.put(folder, obj)
        }
        return if (root.length() == 0) "" else root.toString()
    }

    /** Aplica os overrides da pasta sobre a lista global de servidores MCP. */
    fun effectiveForFolder(servers: List<McpServer>, overrides: Map<String, Boolean>): List<McpServer> =
        if (overrides.isEmpty()) servers
        else servers.map { server ->
            val chosen = overrides[server.name]
            if (chosen == null || chosen == server.enabled) server else server.copy(enabled = chosen)
        }

    /**
     * Define se [serverName] fica ligado ou desligado em [folder]. Quando coincide com o padrão
     * global ([globalEnabled]), remove o override para a pasta voltar a seguir o geral.
     */
    fun withOverride(
        all: Map<String, Map<String, Boolean>>,
        folder: String,
        serverName: String,
        enabled: Boolean,
        globalEnabled: Boolean,
    ): Map<String, Map<String, Boolean>> {
        if (folder.isEmpty() || !VALID_NAME.matches(serverName)) return all
        val out = LinkedHashMap<String, Map<String, Boolean>>(all)
        val current = LinkedHashMap(out[folder].orEmpty())
        if (enabled == globalEnabled) current.remove(serverName) else current[serverName] = enabled
        if (current.isEmpty()) out.remove(folder) else out[folder] = current
        return out
    }

    /** Remove todos os overrides de [folder] (pasta apagada ou volta ao padrão geral). */
    fun clearFolder(all: Map<String, Map<String, Boolean>>, folder: String): Map<String, Map<String, Boolean>> {
        if (folder.isEmpty() || folder !in all) return all
        return LinkedHashMap(all).apply { remove(folder) }
    }

    /** Transfere os overrides quando um projeto muda de nome. */
    fun renameFolder(all: Map<String, Map<String, Boolean>>, old: String, new: String): Map<String, Map<String, Boolean>> {
        if (old == new || old !in all || new.isEmpty()) return all
        return LinkedHashMap(all).apply {
            val moved = remove(old)
            if (moved != null) put(new, moved)
        }
    }

    /** Atualiza ou apaga ([newName] == null) o nome de um servidor nos overrides de todas as pastas. */
    fun renameServer(all: Map<String, Map<String, Boolean>>, oldName: String, newName: String?): Map<String, Map<String, Boolean>> {
        if (oldName == newName || all.isEmpty()) return all
        val out = LinkedHashMap<String, Map<String, Boolean>>()
        for ((folder, servers) in all) {
            if (oldName !in servers) {
                out[folder] = servers
                continue
            }
            val updated = LinkedHashMap(servers)
            val value = updated.remove(oldName)
            if (value != null && newName != null && VALID_NAME.matches(newName)) updated[newName] = value
            if (updated.isNotEmpty()) out[folder] = updated
        }
        return out
    }
}
