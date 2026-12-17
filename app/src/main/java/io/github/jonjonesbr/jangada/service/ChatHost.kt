package io.github.jonjonesbr.jangada.service

import io.github.jonjonesbr.jangada.chat.AgentChat

/**
 * Dono do mapa de trabalhos de chat ativos (chave `agente|pasta`) e consultas de estado.
 */
internal class ChatHost<T>(private val chatOf: (T) -> AgentChat) {
    val slots = LinkedHashMap<String, T>()

    fun put(key: String, slot: T): T? = slots.put(key, slot)

    fun get(key: String): T? = slots[key]

    fun remove(key: String): T? = slots.remove(key)

    fun runningCount(): Int = slots.values.count { chatOf(it).running }

    fun anyNeedsCpu(): Boolean = slots.values.any { chatOf(it).needsCpu }

    fun keys(): Set<String> = slots.keys.toSet()

    fun clearAndReturn(): List<T> {
        val copy = slots.values.toList()
        slots.clear()
        return copy
    }

    companion object {
        fun key(agentId: String, folder: String): String = "$agentId|$folder"
    }
}
