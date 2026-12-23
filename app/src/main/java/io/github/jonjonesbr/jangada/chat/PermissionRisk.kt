package io.github.jonjonesbr.jangada.chat

/**
 * Riscos de um pedido de permissão, lidos do comando (puro: a tela, o serviço e os testes usam direto).
 * Alto risco muda o cartão (Permitir pede um segundo toque) e tira o Permitir do aviso do sistema.
 */
object PermissionRisk {

    /** Motivo do risco; cada um vira uma linha traduzida na tela. */
    enum class Reason { PUSH, MERGE, TAG, RELEASE, API, WORKFLOW, DELETE, OUTSIDE, SHELL_PIPE }

    /** [reasons] sem repetição; [lines] é o comando quebrado nos operadores (para mostrar). */
    data class Analysis(val reasons: List<Reason>, val lines: List<String>) {
        val high get() = reasons.isNotEmpty()
    }

    private val OPERATORS = listOf("&&", "||", "|", ";")

    /** Ferramentas cujo resumo é o caminho do arquivo alterado (o pedido delas não traz "cwd"). */
    val FILE_TOOLS = setOf("edit", "write", "patch", "Edit", "Write", "MultiEdit")

    /**
     * Caminho usado para analisar o risco: o "cwd" do pedido e, quando ele não vem (edição de
     * arquivo), o próprio caminho alterado.
     */
    fun workPath(workdir: String?, toolName: String, command: String): String? =
        workdir ?: command.takeIf { toolName in FILE_TOOLS }

    /**
     * Quebra o comando em linhas pelos operadores `&&`, `||`, `;` e `|`, mantendo o operador no fim
     * da linha anterior (ex.: "cd /x && git push | tail" → ["cd /x &&", "git push |", "tail"]).
     * Linhas vazias saem da lista.
     */
    fun split(command: String): List<String> {
        val out = mutableListOf<String>()
        for (rawLine in command.split('\n')) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            var start = 0
            var i = 0
            while (i < line.length) {
                // O operador mais longo primeiro: "&&" antes de "&", "||" antes de "|".
                val op = OPERATORS.firstOrNull { line.startsWith(it, i) }
                if (op == null) {
                    i++
                    continue
                }
                val piece = line.substring(start, i + op.length).trim()
                if (piece.isNotEmpty()) out += piece
                i += op.length
                start = i
            }
            val rest = line.substring(start).trim()
            if (rest.isNotEmpty()) out += rest
        }
        return out
    }

    // `git` com as opções globais antes do subcomando ("git -C pasta push", "git -c a=b push").
    private const val GIT =
        """\bgit(?:\s+(?:-[Cc]\s+(?:"[^"]*"|'[^']*'|\S+)|--(?:git-dir|work-tree|namespace)\s+\S+|-\S+))*\s+"""

    // Resto do mesmo comando, sem passar por um operador do shell.
    private const val REST = """[^\n;&|]*"""

    private const val DOWNLOAD = """(?:curl|wget)\b"""
    private const val SHELL = """(?:/\S*/)?(?:ba|z|da|k|a)?sh\b"""
    private const val INTERPRETER = """(?:/\S*/)?(?:(?:ba|z|da|k|a)?sh|python3?|node|perl|ruby)\b"""

    private val PUSH = Regex("""${GIT}push\b""")
    private val MERGE = Regex("""${GIT}merge\b|\bgh\s+pr\s+merge\b""")
    private val TAG = Regex("""${GIT}tag\b""")
    private val RELEASE = Regex("""\bgh\s+release\b|\b(?:npm|pnpm|yarn|bun|cargo)\s+publish\b|\btwine\s+upload\b""")
    private val API = Regex("""\bgh\s+api\b""")
    private val WORKFLOW = Regex("""\bgh\s+workflow\s+run\b""")

    /** O que apaga arquivo, ou descarta mudança que o Git ainda não guardou. */
    private val DELETE = listOf(
        """\brm\b""",
        """\b(?:shred|unlink|mkfs(?:\.\w+)?)\b""",
        """\btruncate\s+-""",
        """\bdd\b$REST\bof=""",
        """\bfind\b[^\n;&]*\s-delete\b""",
        """\brsync\b$REST\s--delete""",
        """\bgh\s+[\w-]+\s+delete\b""",
        """${GIT}clean\b""",
        """${GIT}reset\b$REST\s--(?:hard|merge)\b""",
        // Só tirar da área de commit (--staged) não mexe nos arquivos.
        """${GIT}restore\b(?!$REST\s(?:--staged|-S)\b(?!$REST\s(?:--worktree|-W)\b))""",
        """${GIT}checkout\b$REST\s(?:--(?=\s|$)|\.(?=\s|$)|-f\b|--force\b)""",
        """${GIT}switch\b$REST\s(?:-f\b|--force\b|--discard-changes\b)""",
        """${GIT}stash\s+(?:drop|clear)\b""",
        """${GIT}branch\b$REST\s-D\b""",
        """${GIT}worktree\s+remove\b$REST\s(?:-f\b|--force\b)""",
    ).map { Regex(it) }

    /** Rodar direto o que acabou de baixar: pelo pipe, por `<(...)` ou por `$(...)`. */
    private val SHELL_PIPE = listOf(
        """$DOWNLOAD[^\n]*\|\s*(?:sudo\s+(?:-\S+\s+)*)?(?:env\s+)?$SHELL""",
        // Sem argumento, o interpretador roda o que recebe; "| python3 -m json.tool" só formata.
        """$DOWNLOAD[^\n]*\|\s*(?:sudo\s+(?:-\S+\s+)*)?(?:env\s+)?$INTERPRETER\s*-?\s*(?:$|[\n;&|])""",
        """(?:$INTERPRETER|\bsource|(?:^|\s)\.)\s+(?:-\S+\s+)*<\(\s*$DOWNLOAD""",
        """(?:$INTERPRETER\s+-c|\beval)\s+["']?(?:\$\(|`)\s*$DOWNLOAD""",
    ).map { Regex(it) }

    /**
     * Caminho normalizado para comparar: separa por "/", ignora "." e vazios e resolve ".." com
     * pilha (preservando a barra inicial). Assim "/projeto/../fora" não passa por dentro do projeto.
     */
    fun normalize(path: String): String {
        val absolute = path.startsWith('/')
        val parts = mutableListOf<String>()
        for (part in path.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> when {
                    parts.isNotEmpty() && parts.last() != ".." -> parts.removeAt(parts.lastIndex)
                    // Relativo pode subir; absoluto para na raiz.
                    !absolute -> parts += part
                }
                else -> parts += part
            }
        }
        val body = parts.joinToString("/")
        return if (absolute) "/$body" else body
    }

    /**
     * Riscos de [command] rodando em [workdir] (o cwd que o agente mandou) dentro do projeto [project].
     * Fora do projeto só conta quando os dois caminhos são conhecidos.
     */
    fun analyze(command: String, workdir: String?, project: String?): Analysis {
        val reasons = mutableListOf<Reason>()
        if (PUSH.containsMatchIn(command)) reasons += Reason.PUSH
        if (MERGE.containsMatchIn(command)) reasons += Reason.MERGE
        if (TAG.containsMatchIn(command)) reasons += Reason.TAG
        if (RELEASE.containsMatchIn(command)) reasons += Reason.RELEASE
        if (API.containsMatchIn(command)) reasons += Reason.API
        if (WORKFLOW.containsMatchIn(command)) reasons += Reason.WORKFLOW
        if (DELETE.any { it.containsMatchIn(command) }) reasons += Reason.DELETE
        if (SHELL_PIPE.any { it.containsMatchIn(command) }) reasons += Reason.SHELL_PIPE
        if (!workdir.isNullOrBlank() && !project.isNullOrBlank()) {
            val base = normalize(project).trimEnd('/')
            val dir = normalize(workdir).trimEnd('/')
            if (dir != base && !dir.startsWith("$base/")) reasons += Reason.OUTSIDE
        }
        return Analysis(reasons, split(command))
    }
}
