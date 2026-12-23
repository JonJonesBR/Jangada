package io.github.jonjonesbr.jangada.agents

import android.content.Context
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.linux.Workspace
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale

/**
 * Uma receita do catálogo (app/src/main/assets/agents/<id>.json).
 * Adicionar um agente ao Jangada é só criar mais um desses arquivos.
 */
data class AgentRecipe(
    val id: String,
    val order: Int,
    val name: String,
    val vendor: String,
    /** Comando que abre o agente no terminal. */
    val command: String,
    /** Script de instalação (roda dentro do Debian). */
    val install: String,
    /** Script de atualização; quando ausente, a instalação é repetida. */
    val update: String?,
    /** Pacotes do Debian necessários antes da instalação. */
    val requires: List<String>,
    val homepage: String?,
    private val description: Map<String, String>,
    private val note: Map<String, String>,
    /** Pacote no npm usado só para saber qual é a versão mais nova. */
    val npm: String? = null,
    /** Caminhos que contam no tamanho além da pasta do comando (ex.: o binário baixado na primeira execução). */
    val size: List<String> = emptyList(),
    /** O agente tem chat próprio no app (o Claude Code, pelo protocolo dele). */
    val chat: Boolean = false,
    /** Como abrir o agente no modo ACP, para o chat dos demais agentes. */
    val acp: AcpSpec? = null,
    /** Passos extras para desinstalar (além de apagar o próprio comando). */
    val uninstall: String? = null,
    /** Onde o agente lê as instruções globais (ver AgentInstructions). Null: o app não mexe nele. */
    val instructions: Instructions? = null,
    private val account: Map<String, String> = emptyMap(),
) {
    /** Tem chat no app (próprio ou via ACP). */
    val hasChat: Boolean get() = chat || acp != null

    fun description(): String = localized(description)
    fun note(): String? = localized(note).ifEmpty { null }
    /** Que conta, assinatura ou chave o agente pede, para a pessoa saber antes de instalar. */
    fun account(): String? = localized(account).ifEmpty { null }

    /** Instala (ou atualiza) e, dando certo, já abre o agente. Os avisos saem no idioma do app. */
    fun installScript(context: Context, updating: Boolean): String =
        installScript(
            updating,
            heading = context.getString(if (updating) R.string.install_heading_update else R.string.install_heading_install, name),
            ready = context.getString(R.string.install_ready, name),
            failed = context.getString(R.string.install_failed, "%s"),
        )

    /**
     * Instala os pacotes Debian de [requires] que faltam, pulando `npm` quando `npm` já está no
     * PATH (pacotes do NodeSource já incluem `npm` e declaram `Conflicts: npm`) e os já instalados.
     * Com tudo instalado não roda `apt-get update`: é o passo mais lento quando a lista está velha.
     */
    private fun aptSetup(): String = aptSetupFor(requires)

    /** [failed] leva um "%s" no lugar do código de saída. */
    fun installScript(updating: Boolean, heading: String, ready: String, failed: String): String {
        val steps = if (updating) update ?: install else install
        val apt = aptSetup()
        // printf com o texto como argumento, nunca como formato (exceto o "%s" do código).
        val failedFormat = failed.replace("%", "%%").replace("%%s", "%s")
        // pipefail: se o download do "curl | bash" falhar, o passo falha também (sem ele, vale só o "bash").
        return """
            $languageEnv
            printf '\n== %s ==\n\n' ${q(heading)}
            ( set -eo pipefail; $apt$steps )
            status=${'$'}?
            for f in /etc/profile ~/.profile ~/.bashrc; do [ -f "${'$'}f" ] && . "${'$'}f"; done 2>/dev/null; hash -r
            if [ "${'$'}status" -eq 0 ] && command -v ${q(command)} >/dev/null 2>&1; then
              printf '\n%s\n\n' ${q(ready)}; sleep 1; ${launchScript()}
            else
              printf '\n'; printf ${q(failedFormat)} "${'$'}status"; printf '\n'
            fi
        """.trimIndent()
    }

    /**
     * Versão para rodar em segundo plano, sem terminal: instala ou atualiza
     * e termina com código 0 só se o comando do agente passou a existir.
     */
    fun backgroundScript(updating: Boolean): String {
        val steps = if (updating) update ?: install else install
        val apt = aptSetup()
        return """
            $languageEnv
            export DEBIAN_FRONTEND=noninteractive
            ( set -eo pipefail; $apt$steps ) </dev/null
            status=${'$'}?
            for f in /etc/profile ~/.profile ~/.bashrc; do [ -f "${'$'}f" ] && . "${'$'}f"; done 2>/dev/null; hash -r
            if [ "${'$'}status" -eq 0 ] && command -v ${q(command)} >/dev/null 2>&1; then
              echo "JANGADA_OK"; exit 0
            fi
            echo "JANGADA_FAIL ${'$'}status"; exit 1
        """.trimIndent()
    }

    /**
     * Desinstala em segundo plano: roda os passos da receita e apaga o
     * comando do agente. Só apaga dentro das pastas onde as receitas instalam
     * (INSTALL_DIRS); o alvo de um link nunca é apagado se estiver em projetos
     * ou no celular, mesmo que o link esteja numa pasta de instalação.
     * Configurações e logins ficam guardados, para uma reinstalação futura.
     */
    fun uninstallScript(): String {
        val c = q(command)
        return """
            $languageEnv
            export DEBIAN_FRONTEND=noninteractive
            for f in /etc/profile ~/.profile ~/.bashrc; do [ -f "${'$'}f" ] && . "${'$'}f"; done 2>/dev/null
            ( ${uninstall ?: "true"} ) </dev/null || true
            for i in 1 2 3; do
              p=${'$'}(command -v $c 2>/dev/null) || break
              t=${'$'}(readlink -f "${'$'}p")
              case "${'$'}p" in $INSTALL_DIRS) rm -f "${'$'}p" ;; *) break ;; esac
              case "${'$'}t" in /root/projetos/*|/root/celular/*) ;; $INSTALL_DIRS) rm -f "${'$'}t" ;; esac
              hash -r
            done
            if command -v $c >/dev/null 2>&1; then echo "JANGADA_FAIL ${'$'}(command -v $c)"; exit 1; fi
            echo "JANGADA_OK"
        """.trimIndent()
    }

    /** Abre o agente na pasta de trabalho [cwd] (a raiz dos projetos por padrão), não na home. */
    fun launchScript(cwd: String = Workspace.ROOT): String = "${enterDir(cwd)} && ${wrap(command)}"

    /** Diz aos scripts das receitas em que língua escrever o andamento. */
    private val languageEnv: String get() = "export JANGADA_IDIOMA=" + if (Locale.getDefault().language == "pt") "pt" else "en"

    private fun localized(map: Map<String, String>): String {
        val lang = Locale.getDefault().language
        return map[lang] ?: map["en"] ?: map.values.firstOrNull() ?: ""
    }

    companion object {
        /** Aspas simples seguras para o shell. */
        fun q(text: String) = "'" + text.replace("'", "'\\''") + "'"

        /** Nome do wrapper instalado no Debian (assets/linux/jangada-agent, em /usr/local/bin). */
        const val AGENT_WRAPPER = "jangada-agent"

        /**
         * Padrões (de `case`) das pastas onde as receitas instalam o agente. O desinstalar só apaga
         * arquivos dentro delas. Quem criar receita com outra pasta precisa incluí-la aqui.
         */
        const val INSTALL_DIRS = "/root/.local/*|/root/.npm-global/*|/root/.bun/*|/root/.opencode/*|/usr/local/*|/usr/lib/node_modules/*"

        /**
         * Põe [command] (um agente) atrás do wrapper [AGENT_WRAPPER]: os comandos que o agente
         * roda ficam com prioridade para o OOM killer do Linux, e o agente fica por último.
         * Com [job], o wrapper grava a memória do trabalho em /var/lib/jangada/jobs/[job]
         * (o app lê esse arquivo para mostrar o uso); sem ele, nada é gravado.
         * [job] é o identificador do trabalho (ver ProcessChat.jobId); vai entre aspas.
         */
        fun wrap(command: String, job: String? = null): String =
            "$AGENT_WRAPPER " + (job?.let { "--job ${q(it)} " } ?: "") + command

        /** Entra na pasta [cwd]; a raiz dos projetos é criada se faltar (subpasta tem que existir). */
        fun enterDir(cwd: String): String =
            if (cwd == Workspace.ROOT) "mkdir -p ${q(cwd)} && cd ${q(cwd)}" else "cd ${q(cwd)}"

        /**
         * Entra em [cwd] e chama o Claude Code ([exec]: no lugar do shell), pelo wrapper
         * (ver [wrap], com o [job] do trabalho, se houver). Numa subpasta,
         * libera a pasta dos anexos (na raiz; criada se faltar). O --add-dir vem logo depois
         * de "claude": ele aceita vários caminhos e engoliria um argumento solto depois dele.
         */
        fun claudeIn(cwd: String, exec: Boolean, job: String? = null): String {
            val claude = (if (exec) "exec " else "") + wrap("claude", job)
            if (cwd == Workspace.ROOT) return "${enterDir(cwd)} && $claude"
            val attachments = q(Workspace.ATTACHMENTS)
            return "mkdir -p $attachments 2>/dev/null; ${enterDir(cwd)} && $claude --add-dir $attachments"
        }

        /**
         * Lê o campo "instructions". Um caminho que não começa com "~/" ou "/", ou que
         * tem "..", derruba o campo inteiro (vira null): o app não grava fora de lugar.
         */
        private fun parseInstructions(spec: JSONObject): Instructions? {
            fun list(key: String): List<String> =
                spec.optJSONArray(key)?.let { arr -> (0 until arr.length()).map { arr.getString(it) } } ?: emptyList()
            val files = list("files")
            val create = spec.optString("create").ifEmpty { null }
            val blockedBy = list("blockedBy")
            val all = files + listOfNotNull(create) + blockedBy
            val valid = all.all { (it.startsWith("~/") || it.startsWith("/")) && !it.contains("..") }
            if (files.isEmpty() || !valid) return null
            return Instructions(files, create, blockedBy)
        }

        fun parse(json: JSONObject): AgentRecipe {
            fun strings(key: String): Map<String, String> {
                val obj = json.optJSONObject(key) ?: return emptyMap()
                return obj.keys().asSequence().associateWith { obj.getString(it) }
            }
            val requires = json.optJSONArray("requires")
            return AgentRecipe(
                id = json.getString("id"),
                order = json.optInt("order", 1000),
                name = json.getString("name"),
                vendor = json.optString("vendor"),
                command = json.getString("command"),
                install = json.getString("install"),
                update = json.optString("update").ifEmpty { null },
                requires = requires?.let { arr -> (0 until arr.length()).map { arr.getString(it) } } ?: emptyList(),
                homepage = json.optString("homepage").ifEmpty { null },
                description = strings("description"),
                note = strings("note"),
                account = strings("account"),
                npm = json.optString("npm").ifEmpty { null },
                size = json.optJSONArray("size")?.let { arr -> (0 until arr.length()).map { arr.getString(it) } } ?: emptyList(),
                uninstall = json.optString("uninstall").ifEmpty { null },
                instructions = json.optJSONObject("instructions")?.let { parseInstructions(it) },
                chat = json.optBoolean("chat", false),
                acp = json.optJSONObject("acp")?.let { spec ->
                    val requires = spec.optJSONArray("requires")
                    AcpSpec(
                        command = spec.getString("command"),
                        bin = spec.optString("bin").ifEmpty { null },
                        install = spec.optString("install").ifEmpty { null },
                        requires = requires?.let { arr -> (0 until arr.length()).map { arr.getString(it) } } ?: emptyList(),
                        loginCommand = spec.optString("loginCommand").ifEmpty { null },
                    )
                },
            )
        }
    }
}

/**
 * Onde um agente lê as instruções globais dele. O app grava o bloco no primeiro
 * arquivo de [files] com texto do usuário; sem nenhum, no que já existir ou cria
 * [create] (se houver), a menos que algum de [blockedBy] exista (ver AgentInstructions.target).
 */
data class Instructions(
    val files: List<String>,
    val create: String?,
    val blockedBy: List<String>,
)

/**
 * Modo ACP de um agente: [command] o inicia; quando ele depende de um
 * adaptador separado ([bin], instalado por [install]), o app instala na
 * primeira vez que o chat abre.
 */
data class AcpSpec(
    val command: String,
    val bin: String? = null,
    val install: String? = null,
    val requires: List<String> = emptyList(),
    /**
     * Comando base para o login no terminal, quando o agente anuncia `args` relativos
     * ao binário e não ao comando ACP (ex.: Command Code manda `["login"]` para `cmd login`).
     * Sem ele, o app usa [command], como determina o protocolo ACP.
     */
    val loginCommand: String? = null,
) {
    /** Script para instalar o adaptador (em segundo plano, sem terminal). */
    fun installScript(): String? {
        val steps = install ?: return null
        // Pula pacotes já instalados e o npm quando já está no PATH (nodejs do NodeSource traz o npm
        // e declara Conflicts: npm; instalar o npm do Debian tentava rebaixar o nodejs e falhava).
        val apt = aptSetupFor(requires)
        return "export DEBIAN_FRONTEND=noninteractive; set -eo pipefail; $apt$steps"
    }
}

/** Probe do mesmo shell do agente: type -P ignora aliases/funções e -f/-x rejeitam falsos positivos. */
internal fun acpExecutableProbe(bin: String): String =
    "_p=\$(type -P ${AgentRecipe.q(bin)} 2>/dev/null) && [ -n \"\$_p\" ] && [ -f \"\$_p\" ] && [ -x \"\$_p\" ]"

/** Passos do apt para os pacotes de [requires] que faltam; vazio se não há nenhum. */
internal fun aptSetupFor(requires: List<String>): String {
    if (requires.isEmpty()) return ""
    val pkgs = requires.joinToString(" ") { AgentRecipe.q(it) }
    return "_pkgs=\"\"; for _p in $pkgs; do " +
        "if [ \"${'$'}_p\" = \"npm\" ] && command -v npm >/dev/null 2>&1; then continue; fi; " +
        "if dpkg-query -W -f='${'$'}{Status}' \"${'$'}_p\" 2>/dev/null | grep -q 'ok installed'; then continue; fi; " +
        "_pkgs=\"${'$'}_pkgs ${'$'}_p\"; done; " +
        "if [ -n \"${'$'}_pkgs\" ]; then apt-get update && apt-get install -y --no-install-recommends ${'$'}_pkgs; fi && "
}

object AgentCatalog {
    private const val DIR = "agents"

    /** Receitas já lidas: os assets não mudam enquanto o app roda, então lê uma vez por processo. */
    private var cache: List<AgentRecipe>? = null

    @Synchronized
    fun load(context: Context): List<AgentRecipe> {
        cache?.let { return it }
        val assets = context.assets
        val recipes = (assets.list(DIR) ?: emptyArray())
            .filter { it.endsWith(".json") }
            .mapNotNull { file ->
                runCatching {
                    val text = assets.open("$DIR/$file").bufferedReader().use { it.readText() }
                    AgentRecipe.parse(JSONObject(text))
                }.getOrNull()
            }
            .sortedWith(compareBy({ it.order }, { it.name }))
        cache = recipes
        return recipes
    }

    /**
     * Script que lista quais agentes existem no Debian e, em seguida, a
     * versão de cada um. Saída: "JANGADA_FOUND cmd" e "JANGADA_VERSION cmd texto".
     *
     * A lista de instalados sai primeiro e é fechada por "JANGADA_FOUND_END": o app já
     * desenha os cartões ali, sem esperar as consultas de versão e tamanho (a de `cmd`,
     * por exemplo, passa de 20 s para ler `--version` e medir a pasta). Com [slow] false,
     * só a lista é procurada; o app usa versões e tamanhos guardados da rodada anterior.
     *
     * Versão: se o comando é um pacote do npm (o alvo do link fica numa pasta node_modules), lê o
     * `"version"` do package.json do pacote, sem rodar o comando (o `cmd --version` consulta a
     * rede e passa de 20 s). Só se essa leitura vier vazia, roda `--version` com limite de 20 s.
     */
    fun detectScript(recipes: List<AgentRecipe>, slow: Boolean = true): String {
        val names = recipes.joinToString(" ") { AgentRecipe.q(it.command) }
        val found = "exec 2>/dev/null; for f in ~/.profile ~/.bashrc; do [ -f \"\$f\" ] && . \"\$f\"; done; " +
            "for b in $names; do command -v \"\$b\" >/dev/null && echo \"JANGADA_FOUND \$b\"; done; " +
            "echo \"JANGADA_FOUND_END\"; "
        if (!slow) return found + "true"
        return found +
            "for b in $names; do command -v \"\$b\" >/dev/null || continue; " +
            "t=\$(readlink -f \"\$(command -v \"\$b\")\"); v=\"\"; " +
            "case \"\$t\" in */node_modules/*) d=\$(printf '%s' \"\$t\" | sed -E 's#(.*/node_modules/(@[^/]+/)?[^/]+).*#\\1#'); " +
            "v=\$(grep -m1 '\"version\"' \"\$d/package.json\" 2>/dev/null) ;; esac; " +
            "[ -n \"\$v\" ] || v=\$(timeout 20 \"\$b\" --version </dev/null 2>/dev/null | head -n 1); " +
            "echo \"JANGADA_VERSION \$b \$v\"; done; " +
            SIZE_FUNCTION +
            extraSizeFunction(recipes) +
            "for b in $names; do command -v \"\$b\" >/dev/null || continue; " +
            "k=\$(size_of \"\$b\"); x=\$(extra_size \"\$b\"); " +
            "echo \"JANGADA_SIZE \$b \$(( \${k:-0} + \${x:-0} ))\"; done; true"
    }

    /**
     * Funções do script de detecção que somam os caminhos de [AgentRecipe.size] aos do comando
     * (vazio quando nenhuma receita usa o campo). `extra_size` devolve 0 para os demais.
     */
    internal fun extraSizeFunction(recipes: List<AgentRecipe>): String {
        val cases = recipes.filter { it.size.isNotEmpty() }.joinToString("") { recipe ->
            val dirs = recipe.size.joinToString(" ") { "\"\$HOME/$it\"" }
            "${AgentRecipe.q(recipe.command)}) _t=\$(size_of_dir $dirs) ;; "
        }
        if (cases.isEmpty()) return "extra_size() { printf '%s' 0; }; "
        return "extra_size() { _t=\"\"; case \"\$1\" in $cases esac; printf '%s' \"\${_t:-0}\"; }; " +
            "size_of_dir() { _k=0; for _d in \"\$@\"; do _n=\$(du -sk \"\$_d\" 2>/dev/null | cut -f1); " +
            "_k=\$(( _k + \${_n:-0} )); done; printf '%s' \"\$_k\"; }; "
    }

    /**
     * Tamanho de um agente: a pasta onde ele foi instalado (ex.: ~/.opencode,
     * ~/.local/share/claude, o pacote em node_modules) ou o próprio arquivo.
     */
    private const val SIZE_FUNCTION =
        "size_of() { p=\$(command -v \"\$1\" 2>/dev/null) || return; t=\$(readlink -f \"\$p\"); d=\"\$t\"; " +
            "case \"\$t\" in " +
            "/root/.local/share/*) d=\$(printf '%s' \"\$t\" | cut -d/ -f1-5) ;; " +
            "/root/.local/*) d=\"\$t\" ;; " +
            "/root/.*/*) d=\$(printf '%s' \"\$t\" | cut -d/ -f1-3) ;; " +
            "*/node_modules/*) d=\$(printf '%s' \"\$t\" | sed -E 's#(.*/node_modules/(@[^/]+/)?[^/]+).*#\\1#') ;; " +
            "esac; du -sk \"\$d\" 2>/dev/null | cut -f1; }; "
}

/** Versões: ler, comparar e descobrir a mais nova no npm. */
object Versions {
    internal const val MAX_NPM_BYTES = 128 * 1024
    private val NUMBER = Regex("""(\d+)\.(\d+)\.(\d+)""")

    /** Primeiro "x.y.z" do texto (ex.: "2.1.312 (Claude Code)" -> "2.1.312"). */
    fun parse(text: String?): String? = text?.let { NUMBER.find(it)?.value }

    /** true se [latest] for mais nova que [installed]. */
    fun isNewer(latest: String, installed: String): Boolean {
        val a = NUMBER.find(latest)?.destructured?.toList()?.map { it.toLong() } ?: return false
        val b = NUMBER.find(installed)?.destructured?.toList()?.map { it.toLong() } ?: return false
        for (i in 0 until 3) if (a[i] != b[i]) return a[i] > b[i]
        return false
    }

    /** Lê UTF-8 do stream em blocos de 4 KB; devolve null se ultrapassar [maxBytes]. */
    internal fun readBoundedUtf8(input: InputStream, maxBytes: Int = MAX_NPM_BYTES): String? {
        if (maxBytes < 0) return null
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            if (read > maxBytes - total) return null
            out.write(buf, 0, read)
            total += read
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /** Versão mais nova publicada no npm, ou null se não der para saber. */
    fun latestOnNpm(pkg: String): String? = runCatching {
        val connection = java.net.URL("https://registry.npmjs.org/$pkg/latest").openConnection()
            as java.net.HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("User-Agent", "Jangada-Android")
        try {
            if (connection.responseCode != 200) return null
            val body = connection.inputStream.use { readBoundedUtf8(it) } ?: return null
            parse(JSONObject(body).optString("version"))
        } finally {
            connection.disconnect()
        }
    }.getOrNull()
}
