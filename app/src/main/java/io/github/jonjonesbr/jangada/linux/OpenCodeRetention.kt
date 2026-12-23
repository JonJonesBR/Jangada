package io.github.jonjonesbr.jangada.linux

import io.github.jonjonesbr.jangada.agents.AgentRecipe
import org.json.JSONException
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Validade das conversas do OpenCode 2.x. Ele guarda tudo num banco próprio, então quem apaga é o próprio
 * OpenCode: o app só lista e pede a exclusão de cada uma. A lista vem da API (`GET /api/session`), porque o
 * `opencode session list` só mostra as do projeto em que roda.
 */
internal object OpenCodeRetention {
    /** [parent]: conversa que abriu esta (subagente); null numa conversa comum. [lastUsed] em milissegundos. */
    data class Session(val id: String, val parent: String?, val lastUsed: Long)

    data class Page(val sessions: List<Session>, val next: String?)

    private val ID = Regex("ses[A-Za-z0-9_-]+")
    private const val PAGE_SIZE = 200
    /** Trava contra um cursor que não acaba. */
    private const val MAX_PAGES = 200

    /** `--standalone`: sem ele, o OpenCode deixa um servidor rodando depois (ver OpenCodeStats). */
    fun listCommand(cursor: String?): String {
        val query = if (cursor == null) "limit=$PAGE_SIZE" else "cursor=" + URLEncoder.encode(cursor, "UTF-8")
        return "timeout 90 opencode api GET ${AgentRecipe.q("/api/session?$query")} --standalone </dev/null 2>/dev/null"
    }

    fun deleteCommand(id: String): String =
        "timeout 90 opencode session delete ${AgentRecipe.q(id)} --standalone </dev/null >/dev/null 2>&1"

    /** Uma página da lista (pode ter avisos do bash antes do JSON). Null se não for o formato esperado. */
    fun parsePage(text: String): Page? = try {
        val root = JSONObject(text.substring(text.indexOf('{').coerceAtLeast(0)))
        val data = root.getJSONArray("data")
        val sessions = (0 until data.length()).map { i ->
            val session = data.getJSONObject(i)
            val time = session.getJSONObject("time")
            time.getLong("updated") // sem a data não dá para saber se é antiga
            Session(
                id = session.getString("id"),
                parent = if (session.isNull("parentID")) null else session.getString("parentID"),
                // A mais recente das datas (criada, atualizada, vista...): na dúvida, a conversa fica.
                lastUsed = time.keys().asSequence().maxOf { time.optLong(it) },
            )
        }
        val cursor = root.optJSONObject("cursor")
        Page(sessions, if (cursor == null || cursor.isNull("next")) null else cursor.getString("next"))
    } catch (e: JSONException) {
        null
    }

    /**
     * Conversas para apagar: as que, com todas as que abriram (o OpenCode apaga as filhas junto), não são
     * usadas desde [cutoff].
     */
    fun expired(sessions: List<Session>, cutoff: Long): List<String> {
        val children = sessions.filter { it.parent != null }.groupBy { it.parent }
        fun allOld(session: Session, seen: Set<String>): Boolean =
            session.lastUsed < cutoff && session.id !in seen &&
                children[session.id].orEmpty().all { allOld(it, seen + session.id) }
        return sessions.filter { it.parent == null && ID.matches(it.id) && allOld(it, emptySet()) }.map { it.id }
    }

    /**
     * Apaga as conversas não usadas desde [cutoff] e devolve os ids das que saíram. [run] roda um comando no
     * Debian e devolve o código de saída e a saída. Se a lista não vier inteira, não apaga nada.
     */
    fun clean(cutoff: Long, cancelled: () -> Boolean, run: (String) -> Pair<Int, String>): List<String> {
        val sessions = ArrayList<Session>()
        var cursor: String? = null
        var pages = 0
        do {
            if (cancelled() || pages++ == MAX_PAGES) return emptyList()
            val (code, output) = run(listCommand(cursor))
            val page = (if (code == 0) parsePage(output) else null) ?: return emptyList()
            sessions += page.sessions
            cursor = page.next
        } while (cursor != null)
        val deleted = ArrayList<String>()
        for (id in expired(sessions, cutoff)) {
            if (cancelled()) break
            if (run(deleteCommand(id)).first == 0) deleted += id
        }
        return deleted
    }
}
