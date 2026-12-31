package io.github.jonjonesbr.jangada.linux

import io.github.jonjonesbr.jangada.agents.AgentRecipe
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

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
    private const val STORE = "root/.local/share/jangada/pontos"
    private const val LIST = ".tsv"
    /** O que o script guarda para cada projeto, além do nome dele. */
    private val SUFFIXES = listOf(LIST, "$LIST.new", ".lock", ".git", ".git.new")
    private const val SAVE_LIMIT_MS = 12_000L
    private const val VIEW_LIMIT_MS = 30_000L
    private const val END_LIMIT_MS = 5_000L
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
        process.outputStream.close()
        val code = exitWithin(process)
        if (code == null || code == TOO_BIG) skipped += folder
        return code == 0
    }

    /**
     * Espera [process] por [limitMs] e devolve o código dele, ou null se não terminou. Nesse caso só volta com ele
     * encerrado: vivo, guardaria mais tarde, como "antes da mensagem", arquivos que o agente já mudou.
     */
    internal fun exitWithin(process: Process, limitMs: Long = SAVE_LIMIT_MS): Int? {
        if (process.waitFor(limitMs, TimeUnit.MILLISECONDS)) return process.exitValue()
        ProcessEnd.force(process)
        process.waitFor(END_LIMIT_MS, TimeUnit.MILLISECONDS)
        return null
    }

    fun list(rootfs: File, folder: String, nowMs: Long = System.currentTimeMillis()): List<Point> {
        val file = File(rootfs, "$STORE/$folder$LIST")
        if (!Fs.exists(file.toPath()) || file.length() > MAX_LIST_BYTES) return emptyList()
        // Ilegível ou apagado entre a checagem e a leitura: sem pontos, em vez de derrubar quem pediu.
        val text = try {
            file.readText()
        } catch (e: IOException) {
            return emptyList()
        }
        return parse(text).filter { nowMs - it.timeMs < MAX_AGE_MS }
    }

    /**
     * Apaga os pontos de [folder]: o projeto saiu, ou um novo vai nascer com o nome dele e não pode herdar
     * os pontos do outro. Aproveita e tira os já vencidos de projetos que não existem mais. Os que ficam no
     * git do próprio projeto saem com a pasta.
     */
    fun forget(rootfs: File, folder: String) {
        if (!Workspace.isListable(folder)) return
        skipped -= folder
        val store = store(rootfs) ?: return
        SUFFIXES.forEach { runCatching { Fs.deleteTree(store.resolve(folder + it)) } }
        val limit = System.currentTimeMillis() - MAX_AGE_MS
        val expired = store.toFile().listFiles().orEmpty().filter {
            it.name.endsWith(LIST) && it.lastModified() < limit &&
                !Fs.exists(Workspace.hostPath(rootfs, Workspace.path(it.name.removeSuffix(LIST))).toPath())
        }
        for (list in expired) {
            val name = list.name.removeSuffix(LIST)
            SUFFIXES.forEach { runCatching { Fs.deleteTree(store.resolve(name + it)) } }
        }
    }

    /** O projeto [old] agora se chama [new]: os pontos vão junto. O que houver no nome novo é de outro projeto e sai. */
    fun move(rootfs: File, old: String, new: String) {
        if (!Workspace.isListable(old) || !Workspace.isListable(new) || old == new) return
        skipped -= old
        skipped -= new
        val store = store(rootfs) ?: return
        for (suffix in SUFFIXES) runCatching {
            val from = store.resolve(old + suffix)
            val to = store.resolve(new + suffix)
            // Num disco que não diferencia maiúsculas, "app" e "App" são o mesmo arquivo.
            val same = Fs.exists(from) && Fs.exists(to) && Files.isSameFile(from, to)
            if (Fs.exists(to) && !same) Fs.deleteTree(to)
            if (Fs.exists(from)) Files.move(from, to, StandardCopyOption.ATOMIC_MOVE)
        }
    }

    /** A pasta dos pontos, se ela e as de cima são pastas de verdade (nenhum link no caminho). */
    private fun store(rootfs: File): Path? {
        var dir = rootfs.toPath()
        for (part in STORE.split('/')) {
            dir = dir.resolve(part)
            if (!Fs.isDir(dir)) return null
        }
        return dir
    }

    fun preview(linux: LinuxEnv, folder: String, point: Point): Preview {
        val (code, output) = run(linux, command("ver", folder, point.kind, point.tree), VIEW_LIMIT_MS)
        val changes = if (code == 0) parseChanges(output) else null
        return if (changes != null) Preview.Ready(changes) else Preview.Failed(failure(code))
    }

    /** Volta os arquivos. O estado de agora vira um ponto com [label], para dar para desfazer. Null se deu certo. */
    fun restore(linux: LinuxEnv, folder: String, point: Point, now: String, label: String): Failure? {
        // Sem prazo: encerrar um "voltar" no meio deixaria os arquivos restaurados pela metade.
        val (code, _) = run(linux, command("voltar", folder, point.kind, point.tree, now, label.take(MAX_LABEL)), null)
        return if (code == 0) null else failure(code)
    }

    private fun failure(code: Int): Failure = when (code) {
        4 -> Failure.CHANGED
        5 -> Failure.EXPIRED
        else -> Failure.OTHER
    }

    private fun command(action: String, folder: String, vararg args: String): String =
        (listOf(action, Workspace.path(folder)) + args).joinToString(" ", prefix = "exec bash $SCRIPT ") { AgentRecipe.q(it) }

    private fun run(linux: LinuxEnv, command: String, limitMs: Long?): Pair<Int, String> =
        runProcess(linux.startProcess(command, login = false, secrets = false), limitMs)

    internal fun runProcess(process: Process, limitMs: Long?): Pair<Int, String> {
        // Saída e erro em threads próprias: sem drenar o stderr, um erro grande por lá trava o processo.
        val output = StringBuffer()
        val reader = thread(isDaemon = true, name = "jangada-pontos-out") {
            runCatching {
                process.inputStream.bufferedReader().use { out -> output.append(out.readText()) }
            }
        }
        val errors = thread(isDaemon = true, name = "jangada-pontos-err") {
            runCatching {
                process.errorStream.bufferedReader().use { err ->
                    val buffer = CharArray(4096)
                    while (err.read(buffer) >= 0) {
                        // Descarta: quem decide o resultado é o código de saída.
                    }
                }
            }
        }
        return try {
            process.outputStream.close()
            val code = if (limitMs != null) {
                if (process.waitFor(limitMs, TimeUnit.MILLISECONDS)) {
                    process.exitValue()
                } else {
                    ProcessEnd.force(process)
                    process.waitFor(END_LIMIT_MS, TimeUnit.MILLISECONDS)
                    -1
                }
            } else {
                process.waitFor()
                process.exitValue()
            }
            reader.join(END_LIMIT_MS)
            errors.join(END_LIMIT_MS)
            code to output.toString()
        } finally {
            if (process.isAlive) ProcessEnd.force(process)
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
