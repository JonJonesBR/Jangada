package io.github.jonjonesbr.jangada

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class CallServerLifecycleTest {
    @Test
    fun delayedStartupCannotPublishAfterCleanupAndResetAllowsFreshStartup() {
        val lifecycle = CallServerLifecycle()
        val token = lifecycle.begin()!!
        val delayed = CountDownLatch(1)
        val continueStart = CountDownLatch(1)
        var published: String? = null
        val startup = thread {
            delayed.countDown()
            continueStart.await()
            lifecycle.publish(token) { published = "stale" }
            lifecycle.finishStart()
        }

        assertTrue(delayed.await(1, TimeUnit.SECONDS))
        val resetToken = lifecycle.invalidate()
        continueStart.countDown()
        startup.join(1_000)
        assertFalse(startup.isAlive)
        assertNull(published)

        assertTrue(lifecycle.resume(resetToken))
        val fresh = lifecycle.begin()!!
        assertTrue(lifecycle.publish(fresh) { published = "fresh" })
        lifecycle.finishStart()
        assertTrue(published == "fresh")
    }

    @Test
    fun shutdownCannotBeReopenedByResetCompletion() {
        val lifecycle = CallServerLifecycle()
        val resetToken = lifecycle.invalidate(permanent = true)
        assertFalse(lifecycle.resume(resetToken))
        assertNull(lifecycle.begin())
    }

    @Test
    fun olderResetCompletionCannotReopenNewerCleanup() {
        val lifecycle = CallServerLifecycle()
        val oldReset = lifecycle.invalidate()
        lifecycle.invalidate()
        assertFalse(lifecycle.resume(oldReset))
        assertNull(lifecycle.begin())
    }
}
