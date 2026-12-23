package io.github.jonjonesbr.jangada.linux

import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Encerra processos do Debian. O proot ignora o pedido educado do sistema (SIGTERM): só com ele, o agente
 * seguiria trabalhando depois de fechado. Forçar o proot encerra também tudo que roda dentro dele.
 */
object ProcessEnd {
    private const val GRACE_MS = 2_000L

    /** Pede para sair, espera [graceMs] e força. Volta com o processo encerrado; fora da thread principal. */
    fun now(process: Process, graceMs: Long = GRACE_MS) {
        process.destroy()
        if (process.waitFor(graceMs, TimeUnit.MILLISECONDS)) return
        process.destroyForcibly()
        process.waitFor(GRACE_MS, TimeUnit.MILLISECONDS)
    }

    /** Como [now], sem fazer quem chama esperar. */
    fun later(process: Process) {
        runCatching { process.destroy() }
        if (!runCatching { process.isAlive }.getOrDefault(false)) return
        thread(name = "jangada-process-end", isDaemon = true) { runCatching { now(process) } }
    }
}
