package io.github.jonjonesbr.jangada.linux

import io.github.jonjonesbr.jangada.agents.AgentRecipe
import java.io.File
import java.io.IOException
import java.io.Reader
import java.util.UUID

/**
 * Git dentro do Debian. [run] espera o processo terminar: chame só fora da
 * thread principal. As funções de texto ([parseStatus], [parseNul], [branchName],
 * [identityMissing]) são puras.
 */
object Git {

    /**
     * Resultado de um comando: código de saída (-1 se nem chegou a rodar), a saída (stdout e
     * stderr juntos) e se ela foi cortada em [MAX_OUTPUT] (o resto foi lido e descartado).
     */
    class Result(val code: Int, val output: String, val cut: Boolean = false) {
        /** A saída para mostrar: com "…" no fim, se foi cortada. */
        val shown: String get() = if (cut) "$output\n…" else output
    }

    /** `diff --no-index` usa 1 para indicar diferenças; códigos acima de 1 são falhas. */
    fun diffFailed(code: Int, noIndex: Boolean, output: String = ""): Boolean = when {
        !noIndex -> code != 0
        code == 0 -> false
        code != 1 -> true
        else -> output.lineSequence().any { it.startsWith("error:") || it.startsWith("fatal:") }
    }

    /**
     * Uma entrada de `git status --porcelain=v1 -z`: o caminho (o novo, em renomeação ou cópia),
     * o código de 2 letras e, em renomeação ou cópia, o caminho antigo. Pasta não rastreada
     * termina em "/" (o modo padrão mostra a pasta, não os arquivos dela).
     */
    class Change(val path: String, val code: String, val from: String? = null) {
        val isUntrackedDir: Boolean get() = code == "??" && path.endsWith("/")
    }

    /** Tamanho máximo da saída guardada; o resto é descartado. */
    private const val MAX_OUTPUT = 200 * 1024

    /** Comandos só de leitura: ganham tempo limite (ver [run]). Os que mudam o repositório nunca são cortados. */
    private val READ_ONLY = setOf("status", "diff", "rev-parse", "rev-list", "symbolic-ref", "ls-files", "log", "show", "for-each-ref")
    private const val READ_TIMEOUT_S = 120
    /** Código de saída do `timeout` quando o comando passou do limite. */
    const val TIMED_OUT = 124

    /** Maior nome de branch aceito vindo do git. */
    private const val MAX_BRANCH = 200

    /** Trechos da mensagem do git quando falta nome ou e-mail para o commit. */
    private val IDENTITY = listOf("Please tell me who you are", "user.email", "auto-detect email")

    /**
     * Roda `git args...` na pasta [cwd] do Debian, sem pager, sem cores e sem pedir senha, com a
     * mensagem em inglês (é o que [identityMissing] reconhece). Cada argumento vai entre aspas
     * simples ([AgentRecipe.q]): aspas, `$`, crase e quebras de linha chegam ao git como texto.
     * Exceções viram Result(-1, mensagem).
     *
     * Lê em blocos para preservar CR e LF nos caminhos e limitar a memória mesmo sem quebras de linha.
     */
    fun run(linux: LinuxEnv, cwd: String, vararg args: String): Result =
        runCancellable(linux, cwd, null, *args)

    /** Como [run], mas entrega o [Process] em [onStart] para permitir cancelamento imediato. */
    fun runCancellable(linux: LinuxEnv, cwd: String, onStart: ((Process) -> Unit)?, vararg args: String): Result {
        val out = StringBuilder()
        var cut = false
        return try {
            // Leitura que trava (repositório enorme, proot lento) não deixa a tela girando para sempre: sai com 124.
            val limit = if (args.firstOrNull { !it.startsWith("-") } in READ_ONLY) "timeout -k 5 $READ_TIMEOUT_S " else ""
            val command = "cd ${AgentRecipe.q(cwd)} && GIT_PAGER=cat GIT_TERMINAL_PROMPT=0 LC_ALL=C.UTF-8 " +
                "${limit}git -c color.ui=false -c core.quotepath=false " +
                args.joinToString(" ") { AgentRecipe.q(it) }
            val code = linux.runReader(command, onStart) { cut = readOutput(it, out) }
            Result(code, out.toString(), cut)
        } catch (e: Exception) {
            Result(-1, e.message ?: e.javaClass.simpleName)
        }
    }

    /** Drena até EOF para não bloquear o processo. Devolve true se descartou parte da saída. */
    internal fun readOutput(reader: Reader, out: StringBuilder): Boolean {
        val buffer = CharArray(8192)
        var cut = false
        while (true) {
            val count = reader.read(buffer)
            if (count < 0) return cut
            val keep = minOf(count, MAX_OUTPUT - out.length)
            out.append(buffer, 0, keep)
            if (keep < count) cut = true
        }
    }

    /**
     * `git status --porcelain=v1 -z` na pasta [cwd], com o modo padrão de não rastreados (uma
     * pasta nova aparece como "pasta/", sem listar o que tem dentro, como node_modules). Não
     * pega a trava do índice (`--no-optional-locks`): pode rodar junto com um commit ou um agente.
     */
    fun status(linux: LinuxEnv, cwd: String): Result =
        run(linux, cwd, "--no-optional-locks", "status", "--porcelain=v1", "-z")

    /**
     * Arquivos alterados desta cópia desde o [baseSha] (commits com `base...HEAD`, pelo merge-base)
     * e os sem commit. Null se algum comando falhou ou a saída foi cortada: quem chama só omite o aviso.
     * Fora da thread principal.
     */
    fun changedSince(linux: LinuxEnv, cwd: String, baseSha: String, statusRead: Result? = null): Set<String>? {
        val diff = run(linux, cwd, "diff", "--name-only", "-z", "$baseSha...HEAD")
        if (diff.code != 0 || diff.cut) return null
        // Quem já leu o status agora (a Home) passa a leitura, para não rodar o git duas vezes.
        val status = statusRead ?: status(linux, cwd)
        if (status.code != 0 || status.cut) return null
        return WorktreeOverlap.changedFiles(diff.output, status.output)
    }

    /**
     * Commit das mudanças [selected], ou de tudo se null (`add -A`, inclusive o que não coube na lista).
     * Escolhendo arquivos, o que já estava preparado (staged) e ficou de fora continua preparado. Os
     * caminhos vão por arquivo: a lista pode passar do tamanho máximo de um argumento.
     */
    fun commit(linux: LinuxEnv, cwd: String, message: String, selected: List<Change>? = null): Result {
        if (selected == null) {
            val added = run(linux, cwd, "add", "-A")
            // A mensagem vai como um argumento só, entre aspas simples: nada nela vira comando.
            return if (added.code == 0) run(linux, cwd, "commit", "-m", message) else added
        }
        val name = "jangada-commit-${UUID.randomUUID()}"
        val list = File(linux.rootfs, "tmp/$name")
        return try {
            val toAdd = pathsToAdd(selected)
            if (toAdd.isNotEmpty()) {
                list.writeText(toAdd.joinToString("") { "$it\u0000" })
                val added = run(linux, cwd, *addArgs("/tmp/$name"))
                if (added.code != 0) return added
            }
            list.writeText(pathsToCommit(selected).joinToString("") { "$it\u0000" })
            run(linux, cwd, *commitArgs(message, "/tmp/$name"))
        } catch (e: IOException) {
            Result(-1, e.message ?: e.javaClass.simpleName)
        } finally {
            list.delete()
        }
    }

    /** Só quem tem mudança fora do índice: o `add` recusa um caminho que já saiu dele e do disco. */
    internal fun pathsToAdd(selected: List<Change>): List<String> =
        selected.filter { it.code.last() != ' ' }.map { it.path }

    /** Uma renomeação leva os dois caminhos; sem o antigo, ele continuaria no commit. */
    internal fun pathsToCommit(selected: List<Change>): List<String> =
        selected.flatMap { listOfNotNull(it.from.takeIf { _ -> 'R' in it.code }, it.path) }

    internal fun addArgs(list: String): Array<String> =
        arrayOf("--literal-pathspecs", "add", "-A", "--pathspec-from-file=$list", "--pathspec-file-nul")

    internal fun commitArgs(message: String, list: String): Array<String> = arrayOf(
        "--literal-pathspecs", "commit", "-m", message, "--only", "--pathspec-from-file=$list", "--pathspec-file-nul",
    )

    /**
     * Lê `git status --porcelain=v1 -z`: entradas separadas por NUL, "XY caminho". Em renomeação
     * ou cópia, o caminho antigo vem como a entrada seguinte. Entradas vazias são ignoradas.
     * Com a saída cortada, a última entrada pode estar
     * pela metade: quem chama descarta ela (ver [Result.cut]).
     */
    fun parseStatus(output: String): List<Change> {
        val fields = output.split('\u0000')
        val changes = ArrayList<Change>()
        var i = 0
        while (i < fields.size) {
            val entry = fields[i++]
            if (entry.length < 4 || entry[2] != ' ') continue
            val code = entry.substring(0, 2)
            val path = entry.substring(3)
            var from: String? = null
            if ('R' in code || 'C' in code) {
                from = fields.getOrNull(i)?.takeIf { it.isNotEmpty() && (i < fields.lastIndex || it != "\n") }
                i++
            }
            changes += Change(path, code, from)
        }
        return changes
    }

    /** Caminhos de uma saída com `-z` (ex.: `git ls-files -z`): separados por NUL, sem os vazios. */
    fun parseNul(output: String): List<String> =
        output.removeSuffix("\n").split('\u0000').filter { it.isNotEmpty() }

    /**
     * Branch da saída de `git symbolic-ref -q --short HEAD`; null se o HEAD está solto (código
     * diferente de 0) ou se o nome não é confiável para virar argumento: vazio, com espaço ou
     * controle, comprido demais ou começando com "-" (seria lido como opção).
     */
    fun branchName(result: Result): String? {
        if (result.code != 0 || result.cut) return null
        return branchName(result.output)
    }

    internal fun branchName(output: String): String? {
        val name = output.trim()
        if (name.isEmpty() || name.length > MAX_BRANCH || name.startsWith("-")) return null
        if (name.any { it.isWhitespace() || it.isISOControl() }) return null
        return name
    }

    /** A saída do git diz que falta nome ou e-mail para o commit. */
    fun identityMissing(output: String): Boolean = IDENTITY.any { output.contains(it) }
}
