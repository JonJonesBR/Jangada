package io.github.jonjonesbr.jangada

/** Coordinates bridge startup with service cleanup without holding a lock during Linux I/O. */
internal class CallServerLifecycle {
    private val lock = java.lang.Object()
    private var generation = 0L
    private var accepting = true
    private var starting = false
    private var permanentlyClosed = false

    fun begin(): Long? = synchronized(lock) {
        if (!accepting || starting) return@synchronized null
        starting = true
        generation
    }

    fun invalidate(permanent: Boolean = false): Long = synchronized(lock) {
        generation++
        accepting = false
        permanentlyClosed = permanentlyClosed || permanent
        generation
    }

    fun resume(resetToken: Long): Boolean = synchronized(lock) {
        if (permanentlyClosed || generation != resetToken) return@synchronized false
        accepting = true
        true
    }

    fun publish(token: Long, action: () -> Unit): Boolean = synchronized(lock) {
        if (!accepting || token != generation) return@synchronized false
        action()
        true
    }

    fun isCurrent(token: Long): Boolean = synchronized(lock) { accepting && token == generation }

    fun finishStart() = synchronized(lock) {
        starting = false
        lock.notifyAll()
    }

    fun awaitStart() {
        synchronized(lock) {
            var interrupted = false
            while (starting) try {
                lock.wait()
            } catch (_: InterruptedException) {
                interrupted = true
            }
            if (interrupted) Thread.currentThread().interrupt()
        }
    }
}
