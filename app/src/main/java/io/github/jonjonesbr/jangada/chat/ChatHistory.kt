package io.github.jonjonesbr.jangada.chat

import io.github.jonjonesbr.jangada.linux.Fs
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Workspace
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Path

/**
 * Conversas anteriores do Claude Code numa pasta de trabalho ([cwd], caminho
 * dentro do Debian). O próprio Claude guarda cada conversa num arquivo .jsonl;
 * aqui só listamos e damos um título (o resumo que ele grava, ou a primeira mensagem).
 */
object ChatHistory {

    class Conversation(val id: String, val title: String, val updatedAt: Long)

    /** Conversa que contém o texto buscado, com um trecho em volta dele. */
    class Match(val conversation: Conversation, val snippet: String)

    fun dir(linux: LinuxEnv, cwd: String) = File(linux.rootfs, "root/.claude/projects/${Workspace.claudeProjectKey(cwd)}")

    /**
     * Conversa de uma sessão de terminal do Claude (pura, sem arquivos): a .jsonl mais recente
     * gravada desde [startedAt] (com 2 s de folga); senão [saved] (a que a sessão retomou); senão null.
     * [files] são pares (nome do arquivo, data de alteração), na ordem em que a pasta os lista.
     */
    fun pickSessionConversation(files: List<Pair<String, Long>>, startedAt: Long, saved: String?): String? {
        val newest = files
            .filter { it.first.endsWith(".jsonl") && it.second >= startedAt - 2_000 }
            .maxByOrNull { it.second }
        return newest?.first?.removeSuffix(".jsonl") ?: saved
    }

    fun list(linux: LinuxEnv, cwd: String, limit: Int = 50): List<Conversation> =
        listIn(dir(linux, cwd), limit)

    /** Mesmo que [list], a partir da pasta das conversas (separado para os testes). */
    internal fun listIn(folder: File, limit: Int = 50): List<Conversation> =
        (folder.listFiles() ?: emptyArray())
            .asSequence()
            .filter { it.name.endsWith(".jsonl") && it.length() > 0 }
            // A data é lida uma vez: o Claude pode gravar no arquivo durante a ordenação, e uma
            // comparação que muda no meio faz o TimSort lançar IllegalArgumentException.
            .map { it to it.lastModified() }
            .sortedByDescending { it.second }
            .mapNotNull { (file, modified) ->
                val title = title(file) ?: return@mapNotNull null
                Conversation(file.name.removeSuffix(".jsonl"), title, modified)
            }
            .take(limit)
            .toList()

    /** Inclui arquivos sem título e históricos além do limite da lista do chat. */
    internal fun listForProject(linux: LinuxEnv, cwd: String): List<Conversation> {
        val folder = dir(linux, cwd)
        return idsIn(folder).map { id ->
            val file = File(folder, "$id$JSONL_EXT")
            Conversation(id, title(file).orEmpty(), file.lastModified())
        }
    }

    /** IDs de todos os JSONL, sem limite de UI nem exigir título legível. */
    internal fun idsIn(folder: File): List<String> {
        if (!folder.exists()) return emptyList()
        val entries = folder.listFiles() ?: throw IOException("Cannot list history directory")
        return entries
            .asSequence()
            .filter { it.isFile && it.name.endsWith(JSONL_EXT) && it.name.length > JSONL_EXT.length }
            .map { it.name.removeSuffix(JSONL_EXT) }
            .toList()
    }

    /** Arquivo da conversa [id], se existir. */
    fun file(linux: LinuxEnv, cwd: String, id: String): File? = File(dir(linux, cwd), "$id.jsonl").takeIf { it.isFile }

    /**
     * Procura [query] nas mensagens das conversas da pasta [cwd] (mais recentes primeiro).
     * Lê arquivo a arquivo, linha a linha: rodar fora da thread principal. Cada conversa entra
     * uma vez, com o primeiro trecho achado. Para em [limit] resultados ou quando [cancelled] for verdadeiro.
     */
    fun search(
        linux: LinuxEnv,
        cwd: String,
        query: String,
        limit: Int = 30,
        cancelled: () -> Boolean = { false },
    ): List<Match> = searchIn(dir(linux, cwd), query, limit, cancelled)

    /** Mesmo que [search], a partir da pasta das conversas (separado para os testes). */
    internal fun searchIn(
        folder: File,
        query: String,
        limit: Int = 30,
        cancelled: () -> Boolean = { false },
    ): List<Match> {
        if (limit <= 0 || query.trim().isEmpty() || cancelled()) return emptyList()
        val results = mutableListOf<Match>()
        val files = (folder.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(JSONL_EXT) && it.length() > 0 }
            // Mesma regra de [list]: a data é lida uma vez, para a ordenação ser estável.
            .map { it to it.lastModified() }
            .sortedByDescending { it.second }
        for ((file, modified) in files) {
            if (results.size >= limit || cancelled()) break
            runCatching {
                val snippet = file.bufferedReader().useLines { lines -> findSnippet(lines, query, cancelled) }
                if (snippet != null) {
                    val title = title(file)
                    if (title != null) {
                        results += Match(Conversation(file.name.removeSuffix(JSONL_EXT), title, modified), snippet)
                    }
                }
            }
        }
        return results
    }

    /** Primeiro trecho de uma mensagem (do usuário ou do agente) que contém [query]; null se não achar. */
    internal fun findSnippet(lines: Sequence<String>, query: String, cancelled: () -> Boolean): String? {
        val needle = query.trim()
        if (needle.isEmpty()) return null
        for (line in lines) {
            if (cancelled()) return null
            // Pré-filtro barato antes de alocar JSONObject (mantém linhas com escape unicode \u).
            if (!line.contains(needle, ignoreCase = true) && !line.contains("\\u")) continue
            for (item in parse(sequenceOf(line), Int.MAX_VALUE)) {
                val text = when (item) {
                    is ChatItem.User -> item.text
                    is ChatItem.Assistant -> item.text
                    else -> null
                } ?: continue
                snippet(text, needle)?.let { return it }
            }
        }
        return null
    }

    /**
     * Trecho de [radius] caracteres antes e depois de [query] em [text] (sem maiúsculas). Quebras de
     * linha viram espaço; "…" marca o corte. Null se não achar, ou se a busca estiver em branco.
     */
    fun snippet(text: String, query: String, radius: Int = 60): String? {
        val needle = query.trim()
        if (needle.isEmpty()) return null
        val at = text.indexOf(needle, ignoreCase = true)
        if (at < 0) return null
        var start = (at - radius).coerceAtLeast(0)
        var end = (at + needle.length + radius).coerceAtMost(text.length)
        // Não corta um par de surrogates (emoji) ao meio.
        if (start > 0 && Character.isLowSurrogate(text[start])) start++
        if (end < text.length && Character.isHighSurrogate(text[end - 1])) end--
        val middle = text.substring(start, end).replace('\n', ' ').replace('\r', ' ').trim()
        return (if (start > 0) "…" else "") + middle + (if (end < text.length) "…" else "")
    }

    /**
     * O que já foi conversado, lido do arquivo que o próprio Claude Code
     * grava (.jsonl): mensagens suas, respostas e ações. Fica com as [max]
     * últimas. Lê arquivo: rodar fora da thread principal.
     */
    fun read(file: File, max: Int): List<ChatItem> = runCatching {
        file.bufferedReader().useLines { parse(it, max) }
    }.getOrDefault(emptyList())

    /** Mesmo que [read], a partir das linhas (separado para os testes). */
    fun parse(lines: Sequence<String>, max: Int): List<ChatItem> {
        val loaded = ArrayDeque<ChatItem>()
        fun add(item: ChatItem) {
            loaded.addLast(item)
            if (loaded.size > max) loaded.removeFirst()
        }
        var plan: ChatItem.Plan? = null
        val taskList = ClaudeTaskList()
        // Um único plano, atualizado (se ainda estiver na lista). Uma lista nova ganha outro cartão.
        fun showPlan() {
            val current = plan
            if (current != null && !taskList.restarted && loaded.any { it === current }) current.entries = taskList.entries
            else plan = ChatItem.Plan(taskList.entries).also { add(it) }
        }
        // Ações pelo id, para o resultado com erro (que vem depois) marcar a ação certa.
        val tools = HashMap<String, ChatItem.Tool>()
        for (line in lines) {
            val json = runCatching { JSONObject(line) }.getOrNull() ?: continue
            if (json.optBoolean("isMeta") || json.optBoolean("isSidechain")) continue
            val message = json.optJSONObject("message") ?: continue
            val ts = ChatTime.parseIso(json.optString("timestamp"))
            when (json.optString("type")) {
                "user" -> {
                    val content = message.opt("content")
                    if (content is String && content.isNotBlank() && !isInternal(content)) {
                        add(ChatItem.User(content, timestampMs = ts))
                    } else if (content is JSONArray) {
                        for (i in 0 until content.length()) {
                            val block = content.optJSONObject(i) ?: continue
                            if (block.optString("type") == "tool_result") {
                                val changed = taskList.onResult(
                                    block.optString("tool_use_id"), block.optBoolean("is_error"),
                                    json.optJSONObject("toolUseResult").takeIf { content.length() == 1 }, block.opt("content"),
                                )
                                if (changed) showPlan()
                                // Resultado de uma ação: a saída fica na ação; erro de verdade é falha.
                                tools[block.optString("tool_use_id")]?.let { tool ->
                                    tool.mark(
                                        if (block.optBoolean("is_error")) ToolState.FAILED else ToolState.DONE,
                                        0,
                                    )
                                    tool.output = ToolOutput.fromClaude(block.opt("content"))
                                }
                                continue
                            }
                            val text = block.optString("text")
                            if (block.optString("type") == "text" && text.isNotBlank() && !isInternal(text)) {
                                add(ChatItem.User(text, timestampMs = ts))
                            }
                        }
                    }
                }
                "assistant" -> {
                    val content = message.optJSONArray("content") ?: continue
                    for (i in 0 until content.length()) {
                        val block = content.optJSONObject(i) ?: continue
                        when (block.optString("type")) {
                            "text" -> block.optString("text").takeIf { it.isNotBlank() }
                                ?.let { add(ChatItem.Assistant(it, streaming = false, timestampMs = ts)) }
                            "thinking" -> block.optString("thinking").takeIf { it.isNotBlank() }
                                ?.let { add(ChatItem.Thinking(it)) }
                            "tool_use" -> if (ClaudeTaskList.handles(block.optString("name"))) {
                                val changed = taskList.onCall(
                                    block.optString("id"), block.optString("name"), block.optJSONObject("input"),
                                )
                                if (changed) showPlan()
                            } else {
                                val tool = ChatItem.Tool(
                                    block.optString("id"), block.optString("name"),
                                    ToolText.summary(block.optString("name"), block.optJSONObject("input")),
                                ).apply { mark(ToolState.DONE, 0) }
                                tools[tool.id] = tool
                                add(tool)
                            }
                        }
                    }
                }
            }
        }
        return loaded.toList()
    }

    internal class DeleteAllResult(
        val remainingIds: List<String>,
        val listFailed: Boolean,
        val hadFailure: Boolean,
        val deletedIds: List<String>,
    ) {
        val allDeleted: Boolean get() = !listFailed && !hadFailure && remainingIds.isEmpty()
    }

    /** Apaga uma conversa (o arquivo e a pasta de anexos que o Claude cria com o mesmo id). */
    fun delete(linux: LinuxEnv, cwd: String, id: String): Boolean = deleteIn(dir(linux, cwd), id)

    /** Apaga cada conversa e devolve os IDs que saíram; os que falharam ficam de fora para outra tentativa. */
    internal fun deleteSelected(linux: LinuxEnv, cwd: String, ids: List<String>): List<String> {
        val folder = dir(linux, cwd)
        return ids.filter { id -> runCatching { deleteIn(folder, id) }.getOrDefault(false) }
    }

    /** Exclui JSONL e anexos; ausente é sucesso idempotente, falhas propagam ou retornam false. */
    internal fun deleteIn(
        dir: File,
        id: String,
        canDelete: () -> Boolean = { true },
        deleteTree: (Path) -> Unit = { Fs.deleteTree(it, canDelete) },
    ): Boolean {
        require(id.isNotBlank() && id != "." && id != ".." && '/' !in id && '\\' !in id)
        val transcript = File(dir, "$id$JSONL_EXT")
        val attachments = File(dir, id)
        // Só a pasta convencional é anexo; um arquivo homônimo pode ser alheio.
        if (!canDelete()) return false
        if (Fs.isDir(attachments.toPath())) {
            deleteTree(attachments.toPath())
        }
        // Mantém o JSONL disponível para nova tentativa se a remoção dos anexos falhar.
        if (!canDelete()) return false
        if (Fs.exists(transcript.toPath()) && !transcript.delete()) return false
        return !Fs.exists(transcript.toPath()) && !Fs.isDir(attachments.toPath())
    }

    internal fun deleteAll(linux: LinuxEnv, cwd: String): DeleteAllResult =
        deleteAllIn(dir(linux, cwd))

    /**
     * Enumera todos os JSONL de [folder] e tenta apagar cada um (sem parar em falhas).
     * Confere o que restou na pasta ao final para não confirmar sucesso quando algo permanece.
     */
    internal fun deleteAllIn(
        folder: File,
        deleteEntry: (File, String) -> Boolean = { dir, id -> deleteIn(dir, id) },
    ): DeleteAllResult {
        val initial = runCatching { idsIn(folder) }
        val ids = initial.getOrDefault(emptyList())
        var hadFailure = initial.isFailure
        for (id in ids) {
            val deleted = runCatching { deleteEntry(folder, id) }.getOrDefault(false)
            if (!deleted) hadFailure = true
        }
        val finalIds = runCatching { idsIn(folder) }
        val remaining = finalIds.getOrDefault(emptyList())
        return DeleteAllResult(
            remainingIds = remaining,
            listFailed = initial.isFailure || finalIds.isFailure,
            hadFailure = hadFailure,
            deletedIds = if (finalIds.isSuccess) ids - remaining.toSet() else emptyList(),
        )
    }

    /** Resumo gravado pelo Claude ou a primeira mensagem do usuário. */
    private fun title(file: File): String? {
        var firstMessage: String? = null
        runCatching {
            file.bufferedReader().useLines { lines ->
                for (line in lines.take(MAX_LINES)) {
                    val json = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    if (json.optString("type") == "summary") {
                        json.optString("summary").takeIf { it.isNotBlank() }?.let { return it.take(80) }
                    }
                    if (firstMessage == null && json.optString("type") == "user" && !json.optBoolean("isMeta")) {
                        firstMessage = userText(json.optJSONObject("message"))
                    }
                }
            }
        }
        return firstMessage?.replace('\n', ' ')?.take(80)
    }

    private fun userText(message: JSONObject?): String? {
        when (val content = message?.opt("content")) {
            is String -> return content.takeIf { it.isNotBlank() && !isInternal(it) }
            is JSONArray -> for (i in 0 until content.length()) {
                val block = content.optJSONObject(i) ?: continue
                val text = block.optString("text")
                if (block.optString("type") == "text" && text.isNotBlank() && !isInternal(text)) return text
            }
        }
        return null
    }

    /** Marcadores que o próprio Claude Code grava (comandos, "!", avisos): não são mensagens digitadas. */
    private val INTERNAL_MARKERS = listOf(
        "<command-name>", "<command-message>", "<command-args>", "<local-command-",
        "<bash-input>", "<bash-stdout>", "<bash-stderr>", "<system-reminder>", "<user-prompt-submit-hook>",
    )

    /** Texto que começa com um desses marcadores. Mensagens comuns com "<" (ex.: "<div>") ficam. */
    private fun isInternal(text: String): Boolean {
        val trimmed = text.trimStart()
        return INTERNAL_MARKERS.any { trimmed.startsWith(it) }
    }

    private const val JSONL_EXT = ".jsonl"
    private const val MAX_LINES = 60
}
