package io.github.jonjonesbr.jangada.chat

import org.json.JSONArray
import org.json.JSONObject

/**
 * A lista de tarefas que o Claude Code mantém durante o trabalho, vista pelas chamadas dele. Há dois formatos: o
 * TodoWrite, que manda a lista inteira a cada vez, e o TaskCreate/TaskUpdate, que mandam uma tarefa de cada vez e
 * só dizem o número dela no resultado. Uma lista por conversa; a dos subagentes não entra aqui.
 */
internal class ClaudeTaskList {

    var entries: List<PlanEntry> = emptyList()
        private set
    /** A última mudança começou outra lista, porque a anterior já estava pronta. */
    var restarted = false
        private set
    /** Tarefas pedidas cujo número ainda não chegou: id da chamada -> texto. */
    private val creating = HashMap<String, String>()

    /** Continua a lista que já está na conversa (ao retomar). */
    fun resume(plan: ChatItem.Plan) {
        entries = plan.entries
        creating.clear()
    }

    /** O Claude chamou a ferramenta [name] (uma das que [handles] reconhece). Devolve se a lista mudou. */
    fun onCall(callId: String, name: String, input: JSONObject?): Boolean {
        restarted = false
        when (name) {
            WRITE -> entries = ChatEngine.todoEntries(input)
            CREATE -> {
                val subject = input?.optString("subject").orEmpty()
                if (subject.isNotBlank()) creating[callId] = subject
                return false
            }
            UPDATE -> {
                val id = UPDATE_ID.firstNotNullOfOrNull { key -> input?.optString(key)?.takeIf { it.isNotEmpty() } } ?: return false
                if (entries.none { it.id == id }) return false
                val status = input?.optString("status").orEmpty()
                val subject = input?.optString("subject").orEmpty()
                entries = entries.mapNotNull { entry ->
                    when {
                        entry.id != id -> entry
                        status == DELETED -> null
                        else -> PlanEntry(subject.ifBlank { entry.text }, status.ifEmpty { entry.status }, id)
                    }
                }
            }
            else -> return false
        }
        return true
    }

    /**
     * Chegou o resultado da chamada [callId]. [structured] é o objeto que o Claude manda junto ({"task":{"id"}});
     * sem ele, o número sai do texto ("Task #1 created…"). Devolve se a lista mudou.
     */
    fun onResult(callId: String, isError: Boolean, structured: JSONObject?, content: Any?): Boolean {
        restarted = false
        val subject = creating.remove(callId) ?: return false
        if (isError) return false
        val id = structured?.optJSONObject("task")?.optString("id")?.takeIf { it.isNotEmpty() }
            ?: NUMBER.find(textOf(content))?.groupValues?.get(1) ?: return false
        // Tudo pronto e o Claude começa outra lista: a antiga não se mistura com a nova.
        restarted = entries.isNotEmpty() && entries.all { it.status == COMPLETED }
        entries = (if (restarted) emptyList() else entries).filterNot { it.id == id } + PlanEntry(subject, "pending", id)
        return true
    }

    private fun textOf(content: Any?): String = when (content) {
        is String -> content
        is JSONArray -> (0 until content.length()).joinToString("\n") { content.optJSONObject(it)?.optString("text").orEmpty() }
        else -> ""
    }

    companion object {
        private const val WRITE = "TodoWrite"
        private const val CREATE = "TaskCreate"
        private const val UPDATE = "TaskUpdate"
        private const val COMPLETED = "completed"
        private const val DELETED = "deleted"
        /** O Claude às vezes erra o nome do campo, e o Claude Code conserta só do lado dele. */
        private val UPDATE_ID = listOf("taskId", "id", "task_id")
        private val NUMBER = Regex("#(\\w+)")
        private val NAMES = setOf(WRITE, CREATE, UPDATE, "TaskList", "TaskGet")

        /** Ferramentas da lista: aparecem no cartão dela, e não como ações na conversa. */
        fun handles(tool: String): Boolean = tool in NAMES

        /**
         * Nos modelos atuais, o Claude Code só mantém a lista se o app pedir. A economia não pede: cada mudança na
         * lista é uma chamada a mais.
         */
        fun envPrefix(economy: Boolean): String = if (economy) "" else "export CLAUDE_CODE_ENABLE_TODO_TOOLS=1; "
    }
}
