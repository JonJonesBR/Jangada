package io.github.jonjonesbr.jangada

import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pool compartilhado para leituras de disco, git e consultas curtas fora da thread principal.
 * Evita criar dezenas de `thread {}` crus em rotações, polling e requisições rápidas.
 */
object AppExecutors {

    private val ioCount = AtomicInteger(0)

    val io: ExecutorService = ThreadPoolExecutor(
        2,
        6,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(64),
        ThreadFactory { r ->
            Thread(r, "jangada-io-${ioCount.incrementAndGet()}").apply { isDaemon = true }
        },
        ThreadPoolExecutor.CallerRunsPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }
}
