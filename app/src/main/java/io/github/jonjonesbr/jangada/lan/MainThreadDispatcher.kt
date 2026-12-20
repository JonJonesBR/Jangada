package io.github.jonjonesbr.jangada.lan

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dispatcher único para chamadas síncronas à thread principal vindas da bridge LAN.
 * Limita o tempo de espera e evita esgotar o pool HTTP quando a main está ocupada.
 */
internal class MainThreadDispatcher(
    private val postMain: (Runnable) -> Unit,
    private val isMainThread: () -> Boolean,
    private val maxInFlight: Int = MAX_IN_FLIGHT,
) {
    constructor(main: Handler, maxInFlight: Int = MAX_IN_FLIGHT) : this(
        postMain = { main.post(it) },
        isMainThread = { Looper.myLooper() == Looper.getMainLooper() },
        maxInFlight = maxInFlight,
    )

    private val inFlight = AtomicInteger(0)

    fun <T> run(timeoutMs: Long = DEFAULT_TIMEOUT_MS, block: () -> T): T {
        if (isMainThread()) {
            return block()
        }
        if (inFlight.incrementAndGet() > maxInFlight) {
            inFlight.decrementAndGet()
            throw IllegalStateException("Main thread dispatcher saturated")
        }
        try {
            var result: Result<T>? = null
            val latch = CountDownLatch(1)
            // 0 = agendado, 1 = já começou, 2 = abortado pelo timeout (não pode mais começar).
            val state = AtomicInteger(PENDING)
            postMain(Runnable {
                // Se o timeout venceu antes de o bloco começar, não executa o efeito colateral.
                if (!state.compareAndSet(PENDING, STARTED)) return@Runnable
                result = runCatching(block)
                latch.countDown()
            })
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                state.compareAndSet(PENDING, ABORTED)
                Log.w(TAG, "Timeout (${timeoutMs}ms) waiting for main thread")
                throw IllegalStateException("Timeout waiting for main thread")
            }
            return result!!.getOrThrow()
        } finally {
            inFlight.decrementAndGet()
        }
    }

    fun post(block: () -> Unit) {
        postMain(block)
    }

    companion object {
        private const val TAG = "MainThreadDispatcher"
        const val DEFAULT_TIMEOUT_MS = 2_500L
        const val MAX_IN_FLIGHT = 6
        private const val PENDING = 0
        private const val STARTED = 1
        private const val ABORTED = 2
    }
}
