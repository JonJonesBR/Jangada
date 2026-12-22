package io.github.jonjonesbr.jangada

import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pools compartilhados fora da thread principal, segregando I/O local de chamadas HTTP/downloads.
 * Evita criar dezenas de `thread {}` crus e impede que saturação de rede bloqueie leituras locais
 * ou execute tarefas na Main Thread via `CallerRunsPolicy`.
 */
object AppExecutors {

    /** Pool para leituras rápidas de disco, SharedPreferences, Keystore e git local. */
    val io: ExecutorService = newPool(size = 4, prefix = "jangada-io")

    /** Pool isolado para chamadas HTTP e downloads (GitHub Releases, etc.). */
    val network: ExecutorService = newPool(size = 3, prefix = "jangada-net")

    private fun newPool(size: Int, prefix: String): ExecutorService {
        val count = AtomicInteger(0)
        return ThreadPoolExecutor(
            size,
            size,
            30L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
            ThreadFactory { r ->
                Thread(r, "$prefix-${count.incrementAndGet()}").apply { isDaemon = true }
            },
        ).apply { allowCoreThreadTimeOut(true) }
    }
}
