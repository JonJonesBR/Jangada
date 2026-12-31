package io.github.jonjonesbr.jangada.linux

import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.chat.AgentRoles
import io.github.jonjonesbr.jangada.chat.AgyEconomy
import org.json.JSONObject
import java.nio.file.Path

/**
 * Executa um agente de verdade, num turno só, para atender uma chamada de outro agente
 * (`jangada-call`). Sem interface: o texto final é a resposta que o chamador recebe.
 *
 * Papel de leitura roda restrito (plan/read-only); papel que escreve só chega aqui quando o chat
 * chamador está com o Aprovar tudo (a decisão é do CallServer, não desta classe).
 */
object HeadlessAgent {
    /** Tempo máximo de um turno chamado (o agente não pode prender o chamador). */
    const val TIMEOUT_SECONDS = 300
    /** Saída máxima devolvida ao chamador. */
    const val MAX_OUTPUT = 64_000
    /** Pedido máximo aceito. */
    const val MAX_PROMPT = 32_000
    /** Teto de turnos de uma chamada headless ao Command Code (evita loops longos). */
    const val COMMAND_CODE_MAX_TURNS = 25

    /** Config do OpenCode para papel de leitura: sem editar arquivos e sem shell. */
    private const val READ_ONLY_CONFIG = "{\n" +
        "  \"\$schema\": \"https://opencode.ai/config.json\",\n" +
        "  \"permissions\": [\n" +
        "    { \"action\": \"edit\", \"resource\": \"*\", \"effect\": \"deny\" },\n" +
        "    { \"action\": \"shell\", \"resource\": \"*\", \"effect\": \"deny\" },\n" +
        "    { \"action\": \"subagent\", \"resource\": \"*\", \"effect\": \"deny\" }\n" +
        "  ]\n" +
        "}\n"

    /** Caminho da config de leitura, dentro do Debian. */
    private const val READ_ONLY_GUEST = "/root/.config/opencode/jangada-leitura.json"

    class Result(val ok: Boolean, val text: String)

    /** Agentes que aceitam chamada hoje (os mesmos que o seletor oferece). */
    val AGENTS = listOf("claude-code", "opencode", "codex", "antigravity", "command-code")

    private const val CODEX_SANDBOX_UNAVAILABLE = 78

    /** Registro dos processos ativos para encerrar tudo em [stopAll]. */
    private val processLock = Any()
    private val activeProcesses = LinkedHashSet<Process>()

    internal fun registerProcess(process: Process) {
        synchronized(processLock) { activeProcesses.add(process) }
    }

    internal fun unregisterProcess(process: Process) {
        synchronized(processLock) { activeProcesses.remove(process) }
    }

    /** Encerra todos os processos ativos de chamadas entre agentes (ex.: ao sair ou fechar o Linux). */
    fun stopAll() {
        val snapshot = synchronized(processLock) {
            val copy = activeProcesses.toList()
            activeProcesses.clear()
            copy
        }
        snapshot.forEach(ProcessEnd::later)
    }

    /** Texto com a instrução do papel prefixada (para agentes sem `--append-system-prompt`). */
    internal fun prefixedPrompt(role: AgentRoles.Role, prompt: String): String = "${role.prompt}\n\n$prompt"

    /** Modelo efetivo de uma chamada, considerando override manual, economia e padrão do papel. */
    fun resolveModel(
        agentId: String,
        role: AgentRoles.Role,
        openCodeModel: String? = null,
        commandCodeModel: String? = null,
        modelOverride: String? = null,
    ): String? {
        val manual = modelOverride?.trim().takeIf { !it.isNullOrEmpty() }
        return when {
            manual != null -> manual
            agentId == "opencode" && !openCodeModel.isNullOrBlank() -> openCodeModel
            agentId == "command-code" && !commandCodeModel.isNullOrBlank() -> commandCodeModel
            else -> role.model(agentId)
        }
    }

    /**
     * Comando do turno (sem o `cd`). [readOnlyConfig] é o caminho da config de leitura do OpenCode;
     * devolve null para agente sem chamada implementada.
     */
    fun command(
        agentId: String,
        role: AgentRoles.Role,
        prompt: String,
        readOnlyConfig: String?,
        agyEconomy: Boolean = false,
        openCodeModel: String? = null,
        commandCodeModel: String? = null,
        modelOverride: String? = null,
    ): String? {
        val q = AgentRecipe.q(prompt)
        val read = role.scope == AgentRoles.Scope.READ
        val manualOverride = !modelOverride.isNullOrBlank()
        val roleModel = resolveModel(agentId, role, openCodeModel, commandCodeModel, modelOverride)
        val model = roleModel?.let { " --model ${AgentRecipe.q(it)}" }.orEmpty()
        val effort = if (manualOverride) null else role.effort(agentId)
        val rolePrompt = " --append-system-prompt ${AgentRecipe.q(role.prompt)}"
        val timeout = "timeout -k 5 $TIMEOUT_SECONDS "
        return when (agentId) {
            "claude-code" -> {
                // Leitura: plan (não edita). Escrita: só chega aqui com o Aprovar tudo; sem o flag o
                // -p não teria quem respondesse aos pedidos de permissão. O Debian roda como root, e
                // o Claude recusa o flag nesse caso sem IS_SANDBOX.
                val perms = if (read) "--permission-mode plan" else "--dangerously-skip-permissions"
                val root = if (read) "" else "env IS_SANDBOX=1 "
                val effortArg = effort?.let { " --effort ${AgentRecipe.q(it)}" }.orEmpty()
                timeout + root + "claude -p $q --output-format text $perms$model$effortArg$rolePrompt"
            }
            "opencode" -> {
                val config = if (read) "OPENCODE_CONFIG=${AgentRecipe.q(readOnlyConfig.orEmpty())} " else ""
                val auto = if (read) "" else "--auto "
                val qWithRole = AgentRecipe.q(prefixedPrompt(role, prompt))
                timeout + "env $config" + "opencode run --standalone ${auto}--format json$model $qWithRole"
            }
            "codex" -> {
                val sandbox = if (read) "read-only" else "workspace-write"
                // O MCP do usuário pode executar fora do sandbox de leitura.
                val config = if (read) " --ignore-user-config" else ""
                val effortArg = effort?.let { " --effort ${AgentRecipe.q(it)}" }.orEmpty()
                val qWithRole = AgentRecipe.q(prefixedPrompt(role, prompt))
                // Detecta o sandbox indisponível antes de gastar quota com um turno sem ferramentas.
                val sandboxConfig = AgentRecipe.q("sandbox_mode=\"$sandbox\"")
                val check = "export PATH=\"\$PATH:\$HOME/.local/bin\"; " +
                    "timeout -k 1 10 codex sandbox -c $sandboxConfig -- /bin/true " +
                    "|| exit $CODEX_SANDBOX_UNAVAILABLE; "
                check + timeout + "codex exec --json --ephemeral --skip-git-repo-check " +
                    "--no-subagents --disable fast_mode --verbosity low --reasoning-summary none " +
                    "--sandbox $sandbox$config -c 'approval_policy=\"never\"'$model$effortArg -- $qWithRole"
            }
            "antigravity" -> {
                val perms = if (read) "--mode plan" else "--mode auto --dangerously-skip-permissions"
                // O ID do modelo do papel já fixa o esforço. A economia controla os cortes e a compactação.
                val env = if (agyEconomy) AgyEconomy.envPrefix() else ""
                val qWithRole = AgentRecipe.q(prefixedPrompt(role, prompt))
                env + timeout + "agy $perms$model -p $qWithRole"
            }
            "command-code" -> {
                // Em headless (-p), --permission-mode yolo não libera escrita: precisa de --yolo.
                val perms = if (read) "--permission-mode plan" else "--yolo"
                // Se o modelo foi trocado por override (ex.: :free ou escolha manual), omite --effort para evitar nível incompatível.
                val modelOverridden = manualOverride || (!commandCodeModel.isNullOrBlank() && commandCodeModel != role.model(agentId))
                val effortArg = if (modelOverridden) "" else effort?.let { " --effort ${AgentRecipe.q(it)}" }.orEmpty()
                val qWithRole = AgentRecipe.q(prefixedPrompt(role, prompt))
                timeout + "cmd -p $qWithRole --output-format text --no-session --skip-onboarding " +
                    "--max-turns $COMMAND_CODE_MAX_TURNS $perms$model$effortArg"
            }
            else -> null
        }
    }

    /**
     * Roda o turno em [cwd] e devolve a resposta. [onStart] recebe o processo (mesmo contrato de
     * LinuxEnv.run). Papel que escreve depende do Aprovar tudo; quem chama garante isso antes.
     */
    fun run(
        linux: LinuxEnv,
        agentId: String,
        role: AgentRoles.Role,
        cwd: String,
        prompt: String,
        onStart: ((Process) -> Unit)? = null,
        agyEconomy: Boolean = false,
        openCodeModel: String? = null,
        commandCodeModel: String? = null,
        modelOverride: String? = null,
        texts: CallTexts,
    ): Result = runWith(
        agentId = agentId,
        role = role,
        cwd = cwd,
        prompt = prompt,
        onStart = onStart,
        agyEconomy = agyEconomy,
        openCodeModel = openCodeModel,
        commandCodeModel = commandCodeModel,
        modelOverride = modelOverride,
        texts = texts,
        readOnlyConfig = {
            if (agentId == "opencode" && role.scope == AgentRoles.Scope.READ) readOnlyConfig(linux) else null
        },
        execute = { script, startCb, onLine ->
            linux.runBash(script, onStart = startCb, secrets = true, agentEnv = true, agentId = agentId, onLine = onLine)
        },
    )

    internal fun runWith(
        agentId: String,
        role: AgentRoles.Role,
        cwd: String,
        prompt: String,
        onStart: ((Process) -> Unit)? = null,
        agyEconomy: Boolean = false,
        openCodeModel: String? = null,
        commandCodeModel: String? = null,
        modelOverride: String? = null,
        texts: CallTexts,
        readOnlyConfig: () -> String?,
        execute: (script: String, onStart: (Process) -> Unit, onLine: (String) -> Unit) -> Int,
    ): Result {
        if (prompt.isBlank()) return Result(false, texts.of(R.string.call_error_empty))
        if (prompt.length > MAX_PROMPT) return Result(false, texts.of(R.string.call_error_too_long, MAX_PROMPT))
        val needsReadConfig = agentId == "opencode" && role.scope == AgentRoles.Scope.READ
        val config = if (needsReadConfig) readOnlyConfig() else null
        if (needsReadConfig && config == null) return Result(false, texts.of(R.string.call_error_read_config))
        val body = command(agentId, role, prompt, config, agyEconomy, openCodeModel, commandCodeModel, modelOverride)
            ?: return Result(false, texts.of(R.string.call_error_agent, agentId))
        val collector = OutputCollector(agentId)
        // O filho não pode chamar outro (profundidade 1) e fica com prioridade máxima de OOM
        // para o Linux encerrar este turno (ou subprocessos dele) antes do chat chamador e do app.
        val script = "cd ${AgentRecipe.q(cwd)} || exit 1; " +
            "{ echo 1000 > /proc/self/oom_score_adj; :; } 2>/dev/null; " +
            "export JANGADA_CALL_DEPTH=1; $body"
        var started: Process? = null
        val startCb: (Process) -> Unit = { process ->
            started = process
            registerProcess(process)
            onStart?.invoke(process)
        }
        val code = try {
            runCatching { execute(script, startCb) { line -> collector.accept(line) } }
                .getOrElse { return Result(false, texts.of(R.string.call_error_run, it.message.orEmpty())) }
        } finally {
            started?.let { unregisterProcess(it) }
        }
        val text = collector.finish()
        val structuredError = collector.structuredError()
        return when {
            agentId == "codex" && code == CODEX_SANDBOX_UNAVAILABLE ->
                Result(false, texts.of(R.string.call_error_codex))
            code != 0 -> {
                val detail = when (agentId) {
                    "codex", "opencode" -> structuredError.ifBlank { collector.stderrText() }
                    else -> collector.failureText().ifBlank { structuredError }
                }
                Result(false, detail.ifBlank { texts.of(R.string.call_error_exit, code) })
            }
            text.isNotBlank() -> Result(true, text)
            structuredError.isNotBlank() -> Result(false, structuredError)
            else -> Result(false, texts.of(R.string.call_error_silent))
        }
    }

    /** Grava a config de leitura do OpenCode e devolve o caminho como o OpenCode o vê. */
    private fun readOnlyConfig(linux: LinuxEnv): String? {
        val root = linux.rootfs.toPath()
        val file: Path = root.resolve("root/.config/opencode/jangada-leitura.json")
        return if (OpenCodePreset.writeFile(root, file, READ_ONLY_CONFIG) != null) READ_ONLY_GUEST else null
    }

    /** Extrai mensagem de um evento JSON de erro do Codex ou OpenCode (vazio se não houver). */
    private fun extractJsonError(event: JSONObject): String {
        val errorObj = event.optJSONObject("error")
        val candidates = listOf(
            errorObj?.optJSONObject("data")?.optString("message"),
            errorObj?.optString("message"),
            event.opt("error") as? String,
            errorObj?.optString("name"),
            event.optString("message"),
            event.optJSONObject("part")?.optString("text"),
            event.optJSONObject("part")?.optString("error"),
        )
        return candidates.firstOrNull { !it.isNullOrBlank() }.orEmpty()
    }

    /**
     * Limita o texto devolvido a [limit] caracteres. OpenCode e Codex emitem eventos JSON,
     * então só o texto do agente conta para o limite; eventos de erro e stderr ficam à parte
     * para diagnóstico e detecção de cota quando o processo falha.
     */
    internal class OutputCollector(
        private val agentId: String,
        private val limit: Int = MAX_OUTPUT,
    ) {
        private val out = StringBuilder()
        private val tail = StringBuilder()
        private var outTruncated = false
        var error = ""
            private set

        fun accept(line: String) {
            if (agentId == "codex") {
                val event = runCatching { JSONObject(line) }.getOrNull()
                if (event == null) {
                    appendTail(line)
                    return
                }
                when (event.optString("type")) {
                    "item.completed" -> {
                        val item = event.optJSONObject("item") ?: return
                        if (item.optString("type") != "agent_message") return
                        out.setLength(0)
                        appendLimited(item.optString("text"))
                    }
                    "turn.failed", "error" -> {
                        val msg = extractJsonError(event)
                        if (msg.isNotEmpty()) error = msg.take(limit)
                    }
                }
                return
            }
            if (agentId == "opencode") {
                val trimmed = line.trim()
                val event = if (trimmed.startsWith("{")) runCatching { JSONObject(trimmed) }.getOrNull() else null
                if (event == null) {
                    appendTail(line)
                    return
                }
                when (event.optString("type")) {
                    "text" -> {
                        val chunk = event.optJSONObject("part")?.optString("text").orEmpty()
                        if (chunk.isNotEmpty() && out.length < limit) appendLimited(chunk)
                    }
                    "error" -> {
                        val msg = extractJsonError(event)
                        if (msg.isNotEmpty()) error = msg.take(limit)
                    }
                }
                return
            }
            appendTail(line)
            if (out.length >= limit) {
                outTruncated = true
                return
            }
            appendLimited(line)
            appendLimited("\n")
        }

        fun finish(): String = clean(out.toString())

        fun structuredError(): String = clean(error)

        fun stderrText(): String = clean(tail.toString())

        /** Para agentes de texto puro em falha: preserva o final se a saída estourou [limit]. */
        fun failureText(): String = if (outTruncated) stderrText().ifBlank { finish() } else finish()

        private fun appendLimited(chunk: String) {
            val remaining = limit - out.length
            if (remaining <= 0) {
                if (chunk.isNotEmpty()) outTruncated = true
                return
            }
            if (chunk.isEmpty()) return
            if (chunk.length <= remaining) out.append(chunk)
            else {
                out.append(chunk, 0, remaining)
                outTruncated = true
            }
        }

        /** Mantém sempre os últimos [MAX_ERROR_FALLBACK] caracteres para não perder o erro final. */
        private fun appendTail(line: String) {
            val cap = minOf(limit, MAX_ERROR_FALLBACK)
            if (cap <= 0 || line.isBlank()) return
            if (tail.isNotEmpty()) tail.append('\n')
            if (line.length >= cap) {
                tail.setLength(0)
                tail.append(line, line.length - cap, line.length)
                return
            }
            tail.append(line)
            if (tail.length > cap) tail.delete(0, tail.length - cap)
        }

        companion object {
            private const val MAX_ERROR_FALLBACK = 4_000
        }
    }

    /** Texto final de uma saída do `opencode run --format json`: só as partes de texto do agente. */
    internal fun openCodeText(raw: String): String {
        val collector = OutputCollector("opencode")
        for (line in raw.lineSequence()) collector.accept(line)
        return collector.finish()
    }

    /** Tira códigos ANSI e espaços sobrando. */
    internal fun clean(raw: String): String =
        raw.replace(Regex("\u001B\\[[0-9;?]*[A-Za-z]"), "").trim()
}
