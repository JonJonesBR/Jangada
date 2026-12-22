package io.github.jonjonesbr.jangada

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertTrue
import org.junit.Test

class AppExecutorsTest {

    @Test
    fun ioExecutaEmThreadDaemonComPrefixoEsperado() {
        val done = CountDownLatch(1)
        val threadName = AtomicReference("")
        val isDaemon = AtomicBoolean(false)

        AppExecutors.io.execute {
            val current = Thread.currentThread()
            threadName.set(current.name)
            isDaemon.set(current.isDaemon)
            done.countDown()
        }

        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertTrue(threadName.get().startsWith("jangada-io-"))
        assertTrue(isDaemon.get())
    }

    @Test
    fun networkExecutaEmThreadDaemonComPrefixoEsperado() {
        val done = CountDownLatch(1)
        val threadName = AtomicReference("")
        val isDaemon = AtomicBoolean(false)

        AppExecutors.network.execute {
            val current = Thread.currentThread()
            threadName.set(current.name)
            isDaemon.set(current.isDaemon)
            done.countDown()
        }

        assertTrue(done.await(2, TimeUnit.SECONDS))
        assertTrue(threadName.get().startsWith("jangada-net-"))
        assertTrue(isDaemon.get())
    }

    @Test
    fun ioNaoBloqueiaQuandoPoolNetworkEstaSaturado() {
        val networkStarted = CountDownLatch(3)
        val releaseNetwork = CountDownLatch(1)
        val networkFinished = CountDownLatch(3)

        try {
            repeat(3) {
                AppExecutors.network.execute {
                    networkStarted.countDown()
                    try {
                        releaseNetwork.await(5, TimeUnit.SECONDS)
                    } finally {
                        networkFinished.countDown()
                    }
                }
            }
            assertTrue(networkStarted.await(2, TimeUnit.SECONDS))

            val ioDone = CountDownLatch(1)
            AppExecutors.io.execute { ioDone.countDown() }
            assertTrue(ioDone.await(2, TimeUnit.SECONDS))
        } finally {
            releaseNetwork.countDown()
            networkFinished.await(2, TimeUnit.SECONDS)
        }
    }
}
