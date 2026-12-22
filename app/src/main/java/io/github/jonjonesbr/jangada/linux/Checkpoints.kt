package io.github.jonjonesbr.jangada.linux

import io.github.jonjonesbr.jangada.agents.AgentRecipe
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Pontos do chat: como estavam os arquivos de um projeto antes de cada mensagem. O trabalho é do script
 * `jangada-pontos` (assets/linux), que não muda nada no repositório do usuário. Tudo fora da thread principal.
 */
internal object Checkpoints {
    /** [kind]: "git" (guardado no repositório do projeto) ou "apart" (repositório à parte). */
    data class Point(val timeMs: Long, val kind: String, val tree: String, val label: String)

    /** O que muda ao voltar. [now] é o estado de agora: se ele mudar antes da confirmação, a volta é recusada. */
    data class Changes(val now: String, val changed: List<String>, val restored: List<String>, val removed: List<String>) {
        val total: Int get() = changed.size + restored.size + removed.size
    }

    enum class Failure { EXPIRED, CHANGED, OTHER }

    sealed interface Preview {
        data class Ready(val changes: Changes) : Preview
        data class Failed(val reason: Failure) : Preview
    }

    /** O git guarda por 14 dias o que nenhum commit usa; um dia a menos evita oferecer um ponto que acabou de vencer. */
    private const val MAX_AGE_MS = 13L * 24 * 60 * 60 * 1000
    private const val SAVE_LIMIT_S = 12L
    private const val MAX_LABEL = 200
    private const val TOO_BIG = 3
    private const val SCRIPT = "/usr/local/lib/jangada/jangada-pontos"
    private val TREE = Regex("[0-9a-f]{40,64}")

    /** Pastas em que guardar demorou ou não coube: não se tenta de novo até o app reabrir, para não atrasar cada mensagem. */
    private val skipped = ConcurrentHashMap.newKeySet<String>()

    fun isSkipped(folder: String): Boolean = folder in skipped

    /** Guarda um ponto de [folder] e espera terminar, porque o agente só pode começar depois. Devolve se guardou. */
    fun save(linux: LinuxEnv, folder: String, label: String): Boolean {
        if (folder.isEmpty() || isSkipped(folder)) return false
        val process = linux.startProcess(command("salvar", folder, label.take(MAX_LABEL)), login = false, secrets = false)
        try {
            process.outputStream.close()
            if (!process.waitFor(SAVE_LIMIT_S, TimeUnit.SECONDS)) {
                skipped += folder
                return false
            }
            if (process.exitValue() == TOO_BIG) skipped += folder
            return process.exitValue() == 0
        } finally {
            process.destroy()
        }
    }

    fun list(rootfs: File, folder: String, nowMs: Long = System.currentTimeMillis()): List<Point> {
        val file = File(rootfs, "root/.local/share/jangada/pontos/$folder.tsv")
        if (!Fs.exists(file.toPath()) || file.length() > MAX_LIST_BYTES) return emptyList()
        return parse(file.readText()).filter { nowMs - it.timeMs < MAX_AGE_MS }
    }

    fun preview(linux: LinuxEnv, folder: String, point: Point): Preview {
        val (code, output) = run(linux, command("ver", folder, point.kind, point.tree))
        val changes = if (code == 0) parseChanges(output) else null
        return if (changes != null) Preview.Ready(changes) else Preview.Failed(failure(code))
    }

    /** Volta os arquivos. O estado de agora vira um ponto com [label], para dar para desfazer. Null se deu certo. */
    fun restore(linux: LinuxEnv, folder: String, point: Point, now: String, label: String): Failure? {
        val (code, _) = run(linux, command("voltar", folder, point.kind, point.tree, now, label.take(MAX_LABEL)))
        return if (code == 0) null else failure(code)
    }

    private fun failure(code: Int): Failure = when (code) {
        4 -> Failure.CHANGED
        5 -> Failure.EXPIRED
        else -> Failure.OTHER
    }

    private fun command(action: String, folder: String, vararg args: String): String =
        (listOf(action, Workspace.path(folder)) + args).joinToString(" ", prefix = "exec bash $SCRIPT ") { AgentRecipe.q(it) }

    private fun run(linux: LinuxEnv, command: String): Pair<Int, String> {
        val process = linux.startProcess(command, login = false, secrets = false)
        return try {
            process.outputStream.close()
            val output = process.inputStream.bufferedReader().readText()
            process.waitFor() to output
        } finally {
            process.destroy()
        }
    }

    internal fun parse(text: String): List<Point> = text.lines().mapNotNull { line ->
        val fields = line.split('\t', limit = 4)
        if (fields.size < 4 || fields[1] !in setOf("git", "apart") || !TREE.matches(fields[2])) return@mapNotNull null
        Point(fields[0].toLongOrNull() ?: return@mapNotNull null, fields[1], fields[2], fields[3].trim())
    }

    /** Saída de "ver": `agora <árvore>` e depois pares de situação e caminho, tudo separado por NUL. */
    internal fun parseChanges(output: String): Changes? {
        val fields = output.split('\u0000')
        val now = fields.first().removePrefix("agora ").takeIf { TREE.matches(it) } ?: return null
        val paths = fields.drop(1).chunked(2).filter { it.size == 2 }.groupBy({ it[0] }, { it[1] })
        return Changes(
            now,
            changed = paths.filterKeys { it != "A" && it != "D" }.values.flatten(),
            restored = paths["A"].orEmpty(),
            removed = paths["D"].orEmpty(),
        )
    }

    /** O ponto da mensagem [text]: entre os de texto igual, o mais perto de [timeMs] (0 = o mais novo). */
    internal fun forMessage(points: List<Point>, text: String, timeMs: Long): Point? {
        val label = label(text)
        val same = points.filter { it.label == label }
        return if (timeMs <= 0) same.lastOrNull() else same.minByOrNull { kotlin.math.abs(it.timeMs - timeMs) }
    }

    /** O começo da mensagem numa linha só, igual ao que o script grava. */
    internal fun label(text: String): String = text.replace(Regex("\\s+"), " ").trim().take(MAX_LABEL).trim()

    private const val MAX_LIST_BYTES = 256 * 1024L
}
