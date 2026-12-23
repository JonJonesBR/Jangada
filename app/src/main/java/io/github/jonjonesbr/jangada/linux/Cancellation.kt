package io.github.jonjonesbr.jangada.linux

/**
 * Cancelamento de uma operação com vários processos em sequência. O processo em curso é encerrado
 * na hora; um que comece depois do cancelamento também é. Seguro entre threads.
 */
internal class Cancellation {
    private var process: Process? = null

    @get:Synchronized
    var cancelled = false
        private set

    /** Passe como `onStart` de cada processo da operação. */
    @Synchronized
    fun track(started: Process) {
        process = started
        if (cancelled) ProcessEnd.force(started)
    }

    @Synchronized
    fun cancel() {
        cancelled = true
        process?.let(ProcessEnd::force)
        process = null
    }
}
