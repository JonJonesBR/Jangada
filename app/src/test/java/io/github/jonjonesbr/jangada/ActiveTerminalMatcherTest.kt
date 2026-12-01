package io.github.jonjonesbr.jangada

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveTerminalMatcherTest {
    @Test
    fun reuseRequiresRunningSameAgentAndFolder() {
        assertTrue(ActiveTerminalMatcher.matches("agy", "projeto", "agy", "projeto", isRunning = true))
        assertFalse(ActiveTerminalMatcher.matches("agy", "projeto", "agy", "projeto", isRunning = false))
        assertFalse(ActiveTerminalMatcher.matches("agy", "projeto", "claude-code", "projeto", isRunning = true))
        assertFalse(ActiveTerminalMatcher.matches("agy", "projeto", "agy", "outro", isRunning = true))
        assertFalse(ActiveTerminalMatcher.matches("agy", "projeto", null, "projeto", isRunning = true))
    }
}
