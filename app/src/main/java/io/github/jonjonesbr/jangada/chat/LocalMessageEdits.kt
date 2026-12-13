package io.github.jonjonesbr.jangada.chat

import android.content.Context
import io.github.jonjonesbr.jangada.linux.Workspace
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64
import java.util.IdentityHashMap
import java.util.WeakHashMap

/** Alterações na cópia exibida pelo app. A sessão e seu conteúdo original pertencem ao agente. */
internal class LocalMessageEdits(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("local_message_edits", Context.MODE_PRIVATE)
    private val keys = MessageKeys()

    fun keyOf(items: List<ChatItem>, source: ChatItem): String? =
        keys.entries(items).firstOrNull { (item, _) -> item === source }?.second

    fun apply(
        session: String?,
        items: List<ChatItem>,
        sources: IdentityHashMap<ChatItem, ChatItem>? = null,
    ): List<ChatItem> {
        sources?.clear()
        val edited = read(session) ?: return items
        return applyEdits(items, edited, keys, sources)
    }

    data class VisibleMessage(val key: String, val text: String, val fromUser: Boolean)

    fun visibleMessages(session: String, items: List<ChatItem>): Sequence<VisibleMessage> {
        val edited = read(session)
        return keys.entries(items).mapNotNull { (item, key) ->
            val text = if (edited?.has(key) == true) {
                if (edited.isNull(key)) null else edited.getString(key)
            } else {
                textOf(item)
            }
            text?.let { VisibleMessage(key, it, item is ChatItem.User) }
        }
    }

    fun save(session: String, key: String, text: String?) = save(session, listOf(key), text)

    fun save(session: String, keys: List<String>, text: String?) {
        if (keys.isEmpty()) return
        val edited = read(session) ?: JSONObject()
        for (key in keys) edited.put(key, text ?: JSONObject.NULL)
        prefs.edit().putString(session, edited.toString()).apply()
    }

    fun hasChanges(session: String?): Boolean = session != null && prefs.contains(session)

    fun restore(session: String) {
        prefs.edit().remove(session).apply()
    }

    fun removeConversations(agentId: String, ids: Collection<String>) {
        if (ids.isEmpty()) return
        val editor = prefs.edit()
        ids.forEach { editor.remove(sessionKey(agentId, it)) }
        editor.apply()
    }

    private fun read(session: String?): JSONObject? =
        session?.let { prefs.getString(it, null) }?.let { runCatching { JSONObject(it) }.getOrNull() }

    companion object {
        /**
         * Aplica as edições (chave → texto ou nulo) sobre [items], preservando anexos e horário.
         * Função pura: a tela e os testes usam a mesma regra de edição/exclusão.
         */
        fun applyEdits(
            items: List<ChatItem>,
            edited: JSONObject?,
            keys: MessageKeys = MessageKeys(),
            sources: MutableMap<ChatItem, ChatItem>? = null,
        ): List<ChatItem> {
            if (edited == null) return items
            val changes = IdentityHashMap<ChatItem, String?>()
            for ((item, key) in keys.entries(items)) {
                if (edited.has(key)) changes[item] = if (edited.isNull(key)) null else edited.getString(key)
            }
            return items.mapNotNull { item ->
                if (!changes.containsKey(item)) return@mapNotNull item
                val text = changes[item] ?: return@mapNotNull null
                val updated = when (item) {
                    is ChatItem.User -> ChatItem.User(text, item.attachments, item.timestampMs)
                    is ChatItem.Assistant -> ChatItem.Assistant(text, streaming = false, timestampMs = item.timestampMs)
                    else -> item
                }
                sources?.put(updated, item)
                updated
            }
        }

        fun sessionKey(agentId: String, sessionId: String): String = "$agentId:$sessionId"

        fun textOf(item: ChatItem): String? = when (item) {
            is ChatItem.User -> item.text.takeUnless { item.auto || item.queued || item.dropped }
            is ChatItem.Assistant -> item.text.takeUnless { item.streaming }
            else -> null
        }
    }
}

/** Usa o conteúdo original e a mensagem anterior para distinguir mensagens repetidas no replay. */
internal class MessageKeys {
    private val cache = WeakHashMap<ChatItem, Pair<String, String>>()
    /** O cache também é lido fora da main (exportação da conversa): toda visita passa por aqui. */
    private val cacheLock = Any()
    private val promptPrefixes = Conciseness.GENERAL.map { Conciseness.instruction(it) + "\n\n" }

    fun entries(items: List<ChatItem>): Sequence<Pair<ChatItem, String>> = sequence {
        val counts = HashMap<String, Int>()
        var previous = ""
        for (item in items) {
            val text = LocalMessageEdits.textOf(item) ?: continue
            val cached = synchronized(cacheLock) { cache[item]?.takeIf { it.first == text }?.second }
            val hash = cached ?: hash(item, text).also { computed ->
                synchronized(cacheLock) { cache[item] = text to computed }
            }
            val pair = "$previous/$hash"
            val count = (counts[pair] ?: 0) + 1
            counts[pair] = count
            previous = hash
            yield(item to "$pair/$count")
        }
    }

    private fun hash(item: ChatItem, text: String): String {
        val role = if (item is ChatItem.User) "user" else "assistant"
        val original = if (item is ChatItem.User) userText(text) else text
        val digest = MessageDigest.getInstance("SHA-256").digest("$role\u0000$original".toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    /** O replay pode incluir o prefixo e os caminhos acrescentados pelo app no envio. */
    private fun userText(text: String): String {
        val prefix = promptPrefixes.firstOrNull { text.startsWith(it) }.orEmpty()
        val body = text.removePrefix(prefix)
        return if (body.endsWith(')')) body.substringBeforeLast("\n\n(Anexos: ${Workspace.ATTACHMENTS}/") else body
    }
}
