package io.github.jonjonesbr.jangada.linux

import android.util.Log
import io.github.jonjonesbr.jangada.agents.AgentRecipe

/**
 * Trabalhos isolados (git worktree) de um repositório de ~/projetos: uma cópia de trabalho
 * numa branch própria (jangada/<nome>). Quem chama [create] roda fora da thread principal:
 * ele roda o git e espera o processo terminar.
 */
object Worktrees {

    private const val TAG = "Worktrees"

    /**
     * Arquivos locais que o trabalho novo herda quando o repositório não tem `.worktreeinclude`
     * (mesmos padrões que o Claude Code usa).
     */
    private val DEFAULT_LOCAL = listOf("CLAUDE.md", "CLAUDE.local.md", "AGENTS.md", ".claude/", ".mcp.json")

    /** Resultado de [create]: a pasta nova, ou a saída do git quando não deu certo. */
    sealed class Result {
        class Created(val folder: String) : Result()
        class Failed(val output: String) : Result()
    }

    /** Repositório que pode ser a base de um trabalho isolado: pasta git que não é worktree. */
    fun canBeBase(item: Workspace.Folder): Boolean = item.branch != null && item.worktreeOf == null

    /**
     * Pode ser a base de um trabalho novo: [canBeBase] e o nome do repositório cabe em
     * "<repo>--<nome>" (pasta válida). Só confere textos: pode rodar na thread principal.
     */
    fun canStart(item: Workspace.Folder): Boolean =
        canBeBase(item) && Workspace.worktreeFolder(item.name, "x") != null

    /**
     * Cria o trabalho [name] do repositório [repo] (`git worktree add -b jangada/<name> <pasta>`).
     * Fora da thread principal: espera o git terminar. Um nome que não vira pasta válida dá
     * Failed sem saída; quem chama confere antes com [Workspace.worktreeFolder].
     *
     * Depois que o git cria a pasta (só então), o trabalho novo herda da pasta base:
     * - os arquivos locais ignorados pelo git que casam com `.worktreeinclude` (sintaxe do
     *   .gitignore) ou, sem ele, com CLAUDE.md, CLAUDE.local.md, AGENTS.md, .claude/ e .mcp.json.
     *   Arquivo que o git não ignora fica de fora (não aparece como mudança na cópia); `.claude/worktrees/`
     *   e repositórios aninhados não são copiados; links são copiados como links e nada é escrito
     *   fora do trabalho;
     * - a configuração de MCP e a confiança do Claude de escopo local da base (~/.claude.json), sem
     *   sobrescrever o que o trabalho já tem (ver [LinuxEnv.inheritClaudeProject]).
     * Falha na herança só vai para o log: o trabalho continua criado.
     */
    fun create(linux: LinuxEnv, repo: String, name: String): Result {
        val folder = Workspace.worktreeFolder(repo, name) ?: return Result.Failed("")
        val made = Git.run(linux, Workspace.path(repo), "worktree", "add", "-b", "jangada/$name", Workspace.path(folder))
        if (made.code != 0) return Result.Failed(made.shown)
        Checkpoints.forget(linux.rootfs, folder)
        inherit(linux, Workspace.path(repo), Workspace.path(folder))
        return Result.Created(folder)
    }

    /** Herança do trabalho novo (arquivos locais e MCP do Claude): nunca lança para quem chama. */
    private fun inherit(linux: LinuxEnv, from: String, to: String) {
        runCatching {
            val code = linux.runBash(copyLocalScript(from, to)) { _ -> }
            if (code != 0) Log.w(TAG, "cópia de arquivos locais terminou com código $code")
        }.onFailure { Log.w(TAG, "cópia de arquivos locais falhou", it) }
        runCatching { linux.inheritClaudeProject(from, to) }
            .onFailure { Log.w(TAG, "MCP local do Claude não foi herdado", it) }
    }

    /**
     * Script bash (no Debian) que copia de [repoPath] para [destPath] os arquivos locais ignorados
     * pelo git. Sempre termina com 0: falhas em um arquivo não param os outros nem o trabalho.
     */
    internal fun copyLocalScript(repoPath: String, destPath: String): String {
        // Padrões presos à raiz, e a busca limitada a esses caminhos: sem isso o git varreria
        // pastas grandes não rastreadas (node_modules) e copiaria CLAUDE.md/AGENTS.md de pacotes.
        val padroes = DEFAULT_LOCAL.joinToString(" ") { AgentRecipe.q("--exclude=/$it") }
        val caminhos = DEFAULT_LOCAL.joinToString(" ") { AgentRecipe.q(it.trimEnd('/')) }
        return listOf(
            "cd ${AgentRecipe.q(repoPath)} || exit 0",
            // Com .worktreeinclude (arquivo comum, não link), ele manda; senão, os padrões padrão.
            "if [ -f .worktreeinclude ] && [ ! -L .worktreeinclude ]; then",
            "  set -- --exclude-from=.worktreeinclude",
            "else",
            "  set -- $padroes -- $caminhos",
            "fi",
            "dest=${AgentRecipe.q(destPath)}",
            "base=\$(realpath -m -- \"\$dest\") || exit 0",
            "git ls-files -z --others --ignored \"\$@\" 2>/dev/null | git check-ignore -z --stdin 2>/dev/null | while IFS= read -r -d '' f; do",
            // Repositório aninhado (termina em /) e .claude/worktrees (de outros trabalhos) ficam de fora.
            "  case \"\$f\" in */) continue ;; esac",
            "  case \"/\$f\" in */.claude/worktrees/*) continue ;; esac",
            "  dst=\"\$dest/\$f\"",
            "  if [ -e \"\$dst\" ] || [ -L \"\$dst\" ]; then continue; fi",
            // Pasta do trabalho que link da árvore desvia para fora: não copia.
            "  real=\$(realpath -m -- \"\$dst\") || continue",
            "  case \"\$real\" in \"\$base\"/*) ;; *) continue ;; esac",
            "  mkdir -p -- \"\$(dirname -- \"\$dst\")\" 2>/dev/null || continue",
            "  cp -a -- \"\$f\" \"\$dst\" 2>/dev/null",
            "done",
            "exit 0",
        ).joinToString("\n")
    }
}
