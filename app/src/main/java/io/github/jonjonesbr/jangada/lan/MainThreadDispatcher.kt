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
    private val main: Handler = Handler(Looper.getMainLooper()),
    private val maxInFlight: Int = MAX_IN_FLIGHT,
) {
    private val inFlight = AtomicInteger(0)

    fun <T> run(timeoutMs: Long = DEFAULT_TIMEOUT_MS, block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return block()
        }
        if (inFlight.incrementAndGet() > maxInFlight) {
            inFlight.decrementAndGet()
            throw IllegalStateException("Main thread dispatcher saturated")
        }
        try {
            var result: Result<T>? = null
            val latch = CountDownLatch(1)
            main.post {
                result = runCatching(block)
                latch.countDown()
            }
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                Log.w(TAG, "Timeout (${timeoutMs}ms) waiting for main thread")
                throw IllegalStateException("Timeout waiting for main thread")
            }
            return result!!.getOrThrow()
        } finally {
            inFlight.decrementAndGet()
        }
    }

    fun post(block: () -> Unit) {
        main.post(block)
    }

    companion object {
        private const val TAG = "MainThreadDispatcher"
        const val DEFAULT_TIMEOUT_MS = 2_500L
        const val MAX_IN_FLIGHT = 6
    }
}
