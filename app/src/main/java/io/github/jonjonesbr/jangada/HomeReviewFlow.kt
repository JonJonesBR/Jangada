package io.github.jonjonesbr.jangada

import io.github.jonjonesbr.jangada.linux.ReviewReady
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordena o cache e a fila de leitura de estado git ("pronto para revisar") para trabalhos
 * isolados na tela inicial, executando uma leitura por vez no pool compartilhado.
 */
internal class HomeReviewFlow(
    private val reader: (String) -> ReviewReady.Review?,
    private val runOnUi: (() -> Unit) -> Unit,
    private val isActive: () -> Boolean,
    private val onResultsApplied: () -> Unit,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    val readAt = HashMap<String, Long>()
    val results = HashMap<String, ReviewReady.Review?>()
    private val pending = HashSet<String>()
    private val running = AtomicBoolean(false)
    private var generation = 0

    fun invalidate() {
        generation++
        pending.clear()
    }

    fun request(folders: Iterable<String>, forced: Set<String> = emptySet()) {
        val now = nowMs()
        for (folder in folders) {
            if (folder in forced || ReviewReady.isStale(readAt[folder], now)) {
                pending.add(folder)
            }
        }
        drain()
    }

    private fun drain() {
        if (pending.isEmpty() || !running.compareAndSet(false, true)) return
        val batch = pending.toList()
        pending.clear()
        val gen = generation
        AppExecutors.io.execute {
            val measured = batch.associateWith { reader(it) }
            runOnUi {
                running.set(false)
                if (gen == generation && isActive()) {
                    val now = nowMs()
                    for ((folder, review) in measured) {
                        results[folder] = review
                        readAt[folder] = now
                    }
                    onResultsApplied()
                }
                drain()
            }
        }
    }
}
