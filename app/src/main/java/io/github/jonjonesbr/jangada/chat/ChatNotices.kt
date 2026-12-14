package io.github.jonjonesbr.jangada.chat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Últimos avisos efêmeros (erro, dormir e parada forçada) de cada trabalho, guardados para o painel
 * da LAN reexibir o que se perdeu. Os itens da conversa vivem só na memória: se o serviço reiniciar
 * ou o chat for fechado antes do painel reconectar, o aviso sumiria junto. A conversa não volta;
 * o painel mostra o aviso numa linha discreta, com hora e pasta.
 */
class ChatNotices(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    /** Snapshot é refeito a cada mudança; o log só muda quando entra um aviso, então ele fica em memória. */
    private val lock = Any()
    private var cached: List<Notice>? = null
    /** A varredura de chaves antigas é cara e o resultado dura: roda de vez em quando, não a cada aviso. */
    private var lastPruneAt = 0L

    data class Notice(
        val at: Long,
        val key: String,
        val agentId: String,
        val folder: String,
        val text: String,
        val isError: Boolean,
    )

    /** Guarda um aviso do trabalho [key]; o mesmo texto repetido em [DEDUPE_MS] não entra duas vezes. */
    fun record(key: String, agentId: String, folder: String, text: String, isError: Boolean) {
        val clean = text.trim().take(MAX_TEXT)
        if (clean.isEmpty()) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val editor = prefs.edit()
            // Avisos velhos não voltam: poda as chaves sem nenhum dentro do prazo (de vez em quando).
            if (now - lastPruneAt >= PRUNE_EVERY_MS) {
                lastPruneAt = now
                for ((storedKey, value) in prefs.all) {
                    if (storedKey == key || value !is String) continue
                    if (decodeNotices(value).none { now - it.at <= TTL_MS }) editor.remove(storedKey)
                }
            }
            val kept = decodeNotices(prefs.getString(key, null)).filter { now - it.at <= TTL_MS }
            // Repetido em seguida: fica o aviso antigo (o painel não volta a mostrar o que já foi visto).
            val duplicate = kept.any {
                it.text == clean && it.isError == isError && now - it.at < DEDUPE_MS
            }
            val next = if (duplicate) {
                kept
            } else {
                (kept + Notice(now, key, agentId, folder, clean, isError)).takeLast(MAX_PER_CHAT)
            }
            editor.putString(key, encodeNotices(next)).apply()
            cached = null
        }
    }

    /** Avisos recentes de todos os trabalhos, do mais novo para o mais antigo. */
    fun recent(limit: Int = MAX_RECENT): List<Notice> {
        val all = synchronized(lock) { cached ?: loadAll().also { cached = it } }
        return recentNotices(all, System.currentTimeMillis(), limit)
    }

    private fun loadAll(): List<Notice> {
        val all = ArrayList<Notice>()
        for ((_, value) in prefs.all) {
            if (value is String) all += decodeNotices(value)
        }
        return all
    }

    companion object {
        private const val PREFS = "chat_notices"
        /** Avisos por trabalho guardados (o painel mostra só o mais novo). */
        const val MAX_PER_CHAT = 4
        /** Avisos servidos ao painel por vez (vão em cada snapshot: o teto também pesa na rede). */
        const val MAX_RECENT = 5
        const val MAX_TEXT = 500
        /** Um aviso só volta para o painel dentro deste prazo. */
        const val TTL_MS = 30 * 60_000L
        private const val DEDUPE_MS = 5_000L
        private const val PRUNE_EVERY_MS = 10 * 60_000L
    }
}

/** Avisos ainda dentro do prazo, do mais novo para o mais antigo, até [limit]. */
internal fun recentNotices(
    notices: List<ChatNotices.Notice>,
    now: Long,
    limit: Int,
    ttlMs: Long = ChatNotices.TTL_MS,
): List<ChatNotices.Notice> = notices
    .filter { it.at > 0 && it.at <= now && now - it.at <= ttlMs }
    .sortedByDescending { it.at }
    .take(limit)

/** O aviso já presente na conversa enviada ao painel: (trabalho, erro, texto). */
internal fun noticeId(key: String, text: String, isError: Boolean): String =
    "$key\u0000$isError\u0000${text.trim().take(ChatNotices.MAX_TEXT)}"

internal fun encodeNotices(list: List<ChatNotices.Notice>): String {
    val array = JSONArray()
    for (n in list) {
        array.put(
            JSONObject()
                .put("at", n.at)
                .put("key", n.key)
                .put("agentId", n.agentId)
                .put("folder", n.folder)
                .put("text", n.text)
                .put("isError", n.isError),
        )
    }
    return array.toString()
}

/** Lê os avisos do JSON guardado. Ausente ou inválido vira lista vazia. */
internal fun decodeNotices(raw: String?): List<ChatNotices.Notice> {
    if (raw == null) return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        (0 until array.length()).map { i ->
            val obj = array.getJSONObject(i)
            ChatNotices.Notice(
                at = obj.getLong("at"),
                key = obj.getString("key"),
                agentId = obj.getString("agentId"),
                folder = obj.getString("folder"),
                text = obj.getString("text"),
                isError = obj.getBoolean("isError"),
            )
        }
    }.getOrDefault(emptyList())
}
