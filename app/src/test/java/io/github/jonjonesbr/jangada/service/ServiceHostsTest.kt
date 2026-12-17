package io.github.jonjonesbr.jangada.service

import io.github.jonjonesbr.jangada.HomeReviewFlow
import io.github.jonjonesbr.jangada.chat.ChatScreenPresenter
import io.github.jonjonesbr.jangada.linux.ReviewReady
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ServiceHostsTest {

    @Test
    fun agentTaskHostDeduplicaEnfileiraEDesenfileira() {
        val host = AgentTaskHost<String, Pair<String, Boolean>>(
            queuedId = { it.first },
            isRunning = { it == "RUNNING" },
        )
        assertTrue(host.enqueue("claude" to false))
        assertFalse(host.enqueue("claude" to true))
        assertTrue(host.enqueue("codex" to false))
        assertTrue(host.isQueued("claude"))
        assertTrue(host.unqueue("claude"))
        assertFalse(host.isQueued("claude"))
        assertEquals("codex" to false, host.pollNext())
        assertNull(host.pollNext())
        host.tasks["agy"] = "RUNNING"
        assertTrue(host.hasRunning())
    }

    @Test
    fun chatScreenPresenterDerivaEstadosCorretamente() {
        val empty = ChatScreenPresenter.derive(
            visibleSnapshotCount = 0,
            chatBusy = false,
            chatInterrupted = true,
            previousBusy = true,
            pendingPermissions = 2,
        )
        assertTrue(empty.showEmpty)
        assertTrue(empty.showContinueChip)
        assertTrue(empty.showPermissionBar)
        assertTrue(empty.shouldRefreshChanges)

        val busy = ChatScreenPresenter.derive(
            visibleSnapshotCount = 3,
            chatBusy = true,
            chatInterrupted = true,
            previousBusy = true,
            pendingPermissions = 0,
        )
        assertFalse(busy.showEmpty)
        assertFalse(busy.showContinueChip)
        assertFalse(busy.showPermissionBar)
        assertFalse(busy.shouldRefreshChanges)
    }

    @Test
    fun homeReviewFlowLeEmBackgroundEAplicaCache() {
        val latch = CountDownLatch(1)
        var applied = 0
        val flow = HomeReviewFlow(
            reader = { folder -> ReviewReady.Review(commits = 2, uncommitted = 1, base = "base", files = setOf("$folder/a.kt")) },
            runOnUi = { block -> block() },
            isActive = { true },
            onResultsApplied = {
                applied++
                latch.countDown()
            },
            nowMs = { 10_000L },
        )
        flow.request(listOf("repo--feat"), forced = setOf("repo--feat"))
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals(1, applied)
        assertEquals(2, flow.results["repo--feat"]?.commits)
        assertEquals(10_000L, flow.readAt["repo--feat"])
    }
}
