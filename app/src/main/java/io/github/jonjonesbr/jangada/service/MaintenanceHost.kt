package io.github.jonjonesbr.jangada.service

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordena tarefas de manutenção em segundo plano (limpeza de caches, legado e retenção)
 * garantindo que novas ações do usuário cancelem retenção em curso.
 */
internal class MaintenanceHost {
    @Volatile
    var legacyCleanup: Thread? = null

    @Volatile
    var cacheCleaner: Thread? = null

    @Volatile
    var retentionCancellation: AtomicBoolean? = null

    fun cancelRetention() {
        retentionCancellation?.set(true)
    }

    fun isCleaningCaches(): Boolean = cacheCleaner?.isAlive == true

    fun joinAll(timeoutMs: Long = 60_000L) {
        legacyCleanup?.let { runCatching { it.join(timeoutMs) } }
        cacheCleaner?.let { runCatching { it.join(timeoutMs) } }
    }
}
