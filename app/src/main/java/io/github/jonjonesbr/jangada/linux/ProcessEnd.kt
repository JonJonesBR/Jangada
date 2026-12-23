package io.github.jonjonesbr.jangada.linux

import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Encerra processos do Debian. O proot ignora o pedido educado do sistema (SIGTERM): só com ele, o agente
 * seguiria trabalhando depois de fechado. Forçar o proot encerra também tudo que roda dentro dele.
 *
 * No Android, `destroyForcibly()` manda o mesmo SIGTERM que `destroy()`: quem precisa encerrar usa [force].
 */
object ProcessEnd {
    private const val GRACE_MS = 2_000L

    /** Pede para sair, espera [graceMs] e força. Volta com o processo encerrado; fora da thread principal. */
    fun now(process: Process, graceMs: Long = GRACE_MS) {
        process.destroy()
        if (process.waitFor(graceMs, TimeUnit.MILLISECONDS)) return
        force(process)
        process.waitFor(GRACE_MS, TimeUnit.MILLISECONDS)
    }

    /** Encerra na hora (SIGKILL), sem pedir nem esperar. */
    fun force(process: Process) {
        if (!runCatching { process.isAlive }.getOrDefault(false)) return
        val pid = pidOf(process)
        if (pid == null) process.destroyForcibly() else android.os.Process.killProcess(pid)
    }

    /** O `Process` do Android não tem `pid()`; o número fica num campo dele (nulo fora do Android, nos testes). */
    private fun pidOf(process: Process): Int? = runCatching {
        process.javaClass.getDeclaredField("pid").apply { isAccessible = true }.getInt(process)
    }.getOrNull()?.takeIf { it > 0 }

    /** Como [now], sem fazer quem chama esperar. */
    fun later(process: Process) {
        runCatching { process.destroy() }
        if (!runCatching { process.isAlive }.getOrDefault(false)) return
        thread(name = "jangada-process-end", isDaemon = true) { runCatching { now(process) } }
    }
}
