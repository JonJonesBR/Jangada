package io.github.jonjonesbr.jangada.chat

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * Avisa antes de dois gastos do Claude que passam despercebidos numa conversa longa: trocar de modelo
 * e voltar depois de uma hora. Nos dois, o Claude relê a conversa inteira sem o desconto do que já
 * estava guardado (o cache do serviço é por modelo e, na assinatura, dura uma hora sem uso).
 */
object ConversationCost {
    /** Abaixo disso, a releitura pesa pouco e o aviso só atrapalharia. */
    const val LONG_TOKENS = 100_000L
    const val CACHE_MS = 60 * 60_000L

    /** Quanto a conversa ocupa e quando foi a última resposta (0 = não se sabe). */
    class State(val tokens: Long, val lastAtMs: Long) {
        /** Em milhares, para mostrar. */
        val tokensK: Int get() = ((tokens + 500) / 1000).toInt()
    }

    /** Trocar de modelo agora faz reler muita coisa? Passada uma hora, a releitura aconteceria de qualquer jeito. */
    fun warnsOnModelSwitch(state: State?, now: Long): Boolean =
        state != null && state.tokens >= LONG_TOKENS && !expired(state, now)

    /** Trocar o nível de esforço com o cache ainda quente também pode invalidar o prefixo e reler tudo. */
    fun warnsOnEffortSwitch(state: State?, now: Long): Boolean =
        warnsOnModelSwitch(state, now)

    /** A próxima mensagem vai reler uma conversa longa porque passou mais de uma hora? */
    fun warnsOnReturn(state: State?, now: Long): Boolean =
        state != null && state.tokens >= LONG_TOKENS && expired(state, now)

    private fun expired(state: State, now: Long) = state.lastAtMs > 0 && now - state.lastAtMs >= CACHE_MS

    /** Lê o fim do arquivo da conversa. Rodar fora da thread principal. */
    fun read(file: File): State? = runCatching {
        RandomAccessFile(file, "r").use { input ->
            val start = (input.length() - TAIL_BYTES).coerceAtLeast(0)
            input.seek(start)
            val bytes = ByteArray((input.length() - start).toInt())
            input.readFully(bytes)
            parse(String(bytes, Charsets.UTF_8).lines())
        }
    }.getOrNull()

    /**
     * O uso da última resposta da conversa principal. Depois de compactar, o uso antigo não vale mais:
     * sem resposta nova, não se sabe o tamanho. Linha cortada ou estranha é ignorada.
     */
    fun parse(lines: List<String>): State? {
        for (line in lines.asReversed()) {
            val json = runCatching { JSONObject(line) }.getOrNull() ?: continue
            if (json.optBoolean("isSidechain")) continue
            if (json.optString("subtype") == "compact_boundary") return null
            if (json.optString("type") != "assistant") continue
            val usage = json.optJSONObject("message")?.optJSONObject("usage") ?: continue
            val tokens = ClaudeParse.contextTokens(usage)
            if (tokens > 0) return State(tokens, ChatTime.parseIso(json.optString("timestamp")))
        }
        return null
    }

    private const val TAIL_BYTES = 512 * 1024L
}
