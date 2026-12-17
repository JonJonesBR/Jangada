package io.github.jonjonesbr.jangada

import io.github.jonjonesbr.jangada.linux.Workspace
import java.net.URI
import java.net.URLDecoder

/**
 * Interpreta links `jangada://job` para abrir diretamente um trabalho (agente + pasta).
 * Formatos aceitos:
 * - `jangada://job?agent=claude-code&folder=meu-app`
 * - `jangada://job/claude-code/meu-app`
 */
object JobDeepLink {

    const val SCHEME = "jangada"
    const val HOST = "job"
    private val AGENT_ID = Regex("[a-z0-9][a-z0-9_-]{0,63}")

    data class Target(val agentId: String, val folder: String)

    fun parse(rawUri: String?): Target? {
        if (rawUri.isNullOrBlank()) return null
        val uri = runCatching { URI(rawUri.trim()) }.getOrNull() ?: return null
        if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null
        if (!HOST.equals(uri.host, ignoreCase = true)) return null

        val query = parseQuery(uri.rawQuery)
        val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }.map(::decode)
        val agent = (query["agent"] ?: segments.getOrNull(0)).orEmpty().trim()
        val folder = (query["folder"] ?: segments.getOrNull(1)).orEmpty().trim()

        if (!AGENT_ID.matches(agent)) return null
        if (folder.isNotEmpty() && !Workspace.isListable(folder)) return null
        return Target(agent, folder)
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val k = decode(pair.substring(0, idx))
            val v = decode(pair.substring(idx + 1))
            out[k] = v
        }
        return out
    }

    private fun decode(s: String): String =
        runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
}
