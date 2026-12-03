package io.github.jonjonesbr.jangada.linux

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class WorktreesTest {

    /** Roda o comando na pasta [dir]; true se saiu com 0. */
    private fun rodar(dir: File?, vararg comando: String): Boolean = runCatching {
        val p = ProcessBuilder(*comando).directory(dir).redirectErrorStream(true).start()
        p.inputStream.readBytes()
        p.waitFor(60, TimeUnit.SECONDS) && p.exitValue() == 0
    }.getOrDefault(false)

    private fun temPrograma(nome: String): Boolean = rodar(null, nome, "--version")

    @Test
    fun herdaMcpEConfiancaSemSobrescrever() {
        val json = JSONObject(
            """{"projects":{"/a":{"mcpServers":{"x":{}},"enableAllProjectMcpServers":true,
            "hasTrustDialogAccepted":true,"lastCost":1.5,"allowedTools":[]},
            "/a--b":{"mcpServers":{"ja":{}}}}}""",
        )
        assertTrue(LinuxEnv.inheritProject(json, "/a", "/a--b"))
        val destino = json.getJSONObject("projects").getJSONObject("/a--b")
        assertTrue(destino.getBoolean("enableAllProjectMcpServers"))
        assertTrue(destino.getBoolean("hasTrustDialogAccepted"))
        assertTrue(destino.getJSONObject("mcpServers").has("ja"))
        assertFalse(destino.getJSONObject("mcpServers").has("x"))
        assertFalse(destino.has("lastCost"))
        assertFalse(destino.has("allowedTools"))
    }

    @Test
    fun origemAusenteNaoMudaNada() {
        val json = JSONObject("""{"projects":{"/outra":{"mcpServers":{}}}}""")
        assertFalse(LinuxEnv.inheritProject(json, "/a", "/a--b"))
        assertFalse(json.getJSONObject("projects").has("/a--b"))
    }

    @Test
    fun criaDestinoSoSeHouverOQueCopiar() {
        val semNada = JSONObject("""{"projects":{"/a":{"lastCost":2}}}""")
        assertFalse(LinuxEnv.inheritProject(semNada, "/a", "/a--b"))
        assertFalse(semNada.getJSONObject("projects").has("/a--b"))

        val comMcp = JSONObject("""{"projects":{"/a":{"mcpServers":{"x":{}}}}}""")
        assertTrue(LinuxEnv.inheritProject(comMcp, "/a", "/a--b"))
        assertTrue(comMcp.getJSONObject("projects").getJSONObject("/a--b").has("mcpServers"))
    }

    @Test
    fun destinoJaCompletoNaoMudaNada() {
        val json = JSONObject(
            """{"projects":{"/a":{"hasTrustDialogAccepted":true},"/a--b":{"hasTrustDialogAccepted":false}}}""",
        )
        assertFalse(LinuxEnv.inheritProject(json, "/a", "/a--b"))
    }

    @Test
    fun scriptTemPadroesPadraoEUsaWorktreeinclude() {
        val script = Worktrees.copyLocalScript("/r", "/d")
        assertTrue(script.contains("'--exclude=/CLAUDE.md'"))
        assertTrue(script.contains("'--exclude=/.mcp.json'"))
        assertTrue(script.contains("--exclude-from=.worktreeinclude"))
        assertTrue(script.contains("*/.claude/worktrees/*"))
        assertTrue(script.contains("check-ignore"))
    }

    @Test
    fun scriptCopiaSoOIgnoradoEPulaWorktrees() {
        assumeTrue(temPrograma("bash") && temPrograma("git"))
        val base = Files.createTempDirectory("wt-base").toFile()
        val destino = Files.createTempDirectory("wt-dest").toFile()
        try {
            assumeTrue(rodar(base, "git", "init", "-q"))
            File(base, ".gitignore").writeText("CLAUDE.md\n.claude/\nnode_modules/\n")
            File(base, "CLAUDE.md").writeText("regras")
            File(base, "AGENTS.md").writeText("não ignorado")
            File(base, ".claude/worktrees/outro").mkdirs()
            File(base, ".claude/settings.json").writeText("{}")
            File(base, ".claude/worktrees/outro/x.txt").writeText("outro trabalho")
            // CLAUDE.md de pacote (fora da raiz) não é regra do projeto.
            File(base, "node_modules/pacote").mkdirs()
            File(base, "node_modules/pacote/CLAUDE.md").writeText("do pacote")
            assertTrue(rodarScript(Worktrees.copyLocalScript(base.absolutePath, destino.absolutePath)))
            assertTrue(File(destino, "CLAUDE.md").isFile)
            assertTrue(File(destino, ".claude/settings.json").isFile)
            assertFalse(File(destino, "AGENTS.md").exists())
            assertFalse(File(destino, ".claude/worktrees").exists())
            assertFalse(File(destino, "node_modules").exists())
        } finally {
            base.deleteRecursively()
            destino.deleteRecursively()
        }
    }

    @Test
    fun worktreeincludeSubstituiOsPadroes() {
        assumeTrue(temPrograma("bash") && temPrograma("git"))
        val base = Files.createTempDirectory("wt-base").toFile()
        val destino = Files.createTempDirectory("wt-dest").toFile()
        try {
            assumeTrue(rodar(base, "git", "init", "-q"))
            File(base, ".gitignore").writeText(".env.local\nCLAUDE.md\n")
            File(base, ".worktreeinclude").writeText(".env.local\n")
            File(base, ".env.local").writeText("x=1")
            File(base, "CLAUDE.md").writeText("regras")
            assertTrue(rodarScript(Worktrees.copyLocalScript(base.absolutePath, destino.absolutePath)))
            assertTrue(File(destino, ".env.local").isFile)
            assertFalse(File(destino, "CLAUDE.md").exists())
        } finally {
            base.deleteRecursively()
            destino.deleteRecursively()
        }
    }

    /** Roda o script no bash do host (os caminhos são de teste, não do Debian). */
    private fun rodarScript(script: String): Boolean = rodar(null, "bash", "-c", script)


    @Test
    fun repositorioComBranchEhBase() {
        val repo = Workspace.Folder("jangada", "main", null)
        assertTrue(Worktrees.canBeBase(repo))
        assertTrue(Worktrees.canStart(repo))
    }

    @Test
    fun pastaSemBranchNaoEhBase() {
        // HEAD solto (detached): não tem branch para o trabalho novo partir.
        val solta = Workspace.Folder("jangada", null, null)
        assertFalse(Worktrees.canBeBase(solta))
        assertFalse(Worktrees.canStart(solta))
    }

    @Test
    fun worktreeNaoEhBaseDeOutroTrabalho() {
        val trabalho = Workspace.Folder("jangada--tarefa", "jangada/tarefa", "jangada")
        assertFalse(Worktrees.canBeBase(trabalho))
        assertFalse(Worktrees.canStart(trabalho))
    }

    @Test
    fun raizNaoComecaTrabalho() {
        // Mesmo com branch, a raiz não tem nome de pasta: "--x" sozinho não é um nome válido.
        val raiz = Workspace.Folder("", "main", null)
        assertFalse(Worktrees.canStart(raiz))
    }

    @Test
    fun nomeDoRepositorioQueEstouraOLimiteNaoComeca() {
        // "<repo>--<nome>" tem que caber em 64 caracteres: com 61 de repo sobra 1 para o nome.
        assertEquals(1, Workspace.maxWorktreeName("a".repeat(61)))
        assertTrue(Worktrees.canStart(Workspace.Folder("a".repeat(61), "main", null)))
        assertFalse(Worktrees.canStart(Workspace.Folder("a".repeat(62), "main", null)))
    }

    @Test
    fun nomeDoRepositorioInvalidoNaoComeca() {
        assertFalse(Worktrees.canStart(Workspace.Folder("com espaço", "main", null)))
        assertFalse(Worktrees.canStart(Workspace.Folder("anexos", "main", null)))
        assertFalse(Worktrees.canStart(Workspace.Folder(".oculto", "main", null)))
    }
}
