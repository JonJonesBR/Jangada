package io.github.jonjonesbr.jangada.service

/**
 * Fila e controle de tarefas de agentes (instalar, atualizar, desinstalar) com deduplicação por agente.
 */
internal class AgentTaskHost<T, Q>(
    private val queuedId: (Q) -> String,
    private val isRunning: (T) -> Boolean,
) {
    val tasks = LinkedHashMap<String, T>()
    val queue = ArrayDeque<Q>()

    fun hasRunning(): Boolean = tasks.values.any(isRunning)

    fun isQueued(agentId: String): Boolean = queue.any { queuedId(it) == agentId }

    fun enqueue(item: Q): Boolean {
        val id = queuedId(item)
        if (isQueued(id)) return false
        queue.addLast(item)
        return true
    }

    fun unqueue(agentId: String): Boolean {
        val idx = queue.indexOfFirst { queuedId(it) == agentId }
        if (idx < 0) return false
        queue.removeAt(idx)
        return true
    }

    fun pollNext(): Q? = if (queue.isEmpty()) null else queue.removeFirst()

    fun clearQueue() = queue.clear()
}
