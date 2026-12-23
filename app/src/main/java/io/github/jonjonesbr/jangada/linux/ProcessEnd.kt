package io.github.jonjonesbr.jangada.linux

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Encerra processos do Debian. O proot ignora o pedido educado do sistema (SIGTERM): só com ele, o agente
 * seguiria trabalhando depois de fechado. E forçar só o proot solta o que roda dentro dele, que continua vivo e
 * invisível: por isso os de dentro saem primeiro ([inside]).
 *
 * No Android, `destroyForcibly()` manda o mesmo SIGTERM que `destroy()`: quem precisa encerrar usa [force].
 */
object ProcessEnd {
    private const val GRACE_MS = 2_000L
    private const val TRACER = "TracerPid:"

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
        if (pid == null) {
            process.destroyForcibly()
            return
        }
        inside(pid)
        android.os.Process.killProcess(pid)
    }

    /** Encerra tudo que roda dentro do proot [prootPid], inclusive o que se soltou do agente (servidores, por exemplo). */
    fun inside(prootPid: Int) {
        // Um terminal que ainda não começou tem pid 0, que no TracerPid quer dizer "ninguém acompanha".
        if (prootPid <= 0) return
        val killed = mutableSetOf<Int>()
        while (true) {
            // Repete até não achar nenhum novo: um deles pode ter aberto outro entre a lista e o encerramento.
            val found = tracedBy(prootPid) - killed
            if (found.isEmpty()) return
            found.forEach(android.os.Process::killProcess)
            killed += found
        }
    }

    /** Processos que o proot [prootPid] acompanha: todos os que nasceram dentro dele, mesmo sem o pai original. */
    internal fun tracedBy(prootPid: Int, proc: File = File("/proc")): Set<Int> =
        proc.list().orEmpty().mapNotNull { it.toIntOrNull() }.filter { pid ->
            runCatching {
                File(proc, "$pid/status").useLines { lines ->
                    lines.firstOrNull { it.startsWith(TRACER) }?.removePrefix(TRACER)?.trim()?.toIntOrNull() == prootPid
                }
            }.getOrDefault(false)
        }.toSet()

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
