package io.github.jonjonesbr.jangada

import org.junit.Assert.assertEquals
import org.junit.Test

class StartupGuardTest {
    @Test
    fun soQuedasSeguidasAoAbrirContam() {
        val first = StartupGuard.after(0, upTimeMs = 300)
        val second = StartupGuard.after(first, upTimeMs = 2_000)
        assertEquals(StartupGuard.LIMIT, second)
        // Uma queda depois de um tempo de uso zera a conta.
        assertEquals(0, StartupGuard.after(first, upTimeMs = StartupGuard.STARTUP_MS))
    }
}
