package io.github.jonjonesbr.jangada.linux

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitTest {
    @Test
    fun diffNoIndexConsideraCodigoUmComoDiferencaEAcimaComoFalha() {
        assertTrue(!Git.diffFailed(0, noIndex = true))
        assertTrue(!Git.diffFailed(1, noIndex = true))
        assertTrue(Git.diffFailed(1, noIndex = true, output = "error: Could not access path"))
        assertTrue(Git.diffFailed(1, noIndex = true, output = "fatal: bad object"))
        assertTrue(!Git.diffFailed(1, noIndex = true, output = "+error: this is file content"))
        assertTrue(Git.diffFailed(2, noIndex = true))
        assertTrue(!Git.diffFailed(0, noIndex = false))
        assertTrue(Git.diffFailed(1, noIndex = false))
    }


    @Test
    fun preservaQuebrasDeLinhaNosCaminhosInclusiveEmRenomeacao() {
        val name = "a\rb\r\nc\n"
        val out = StringBuilder()
        assertFalse(Git.readOutput("R  $name\u0000\n\u0000".reader(), out))
        val change = Git.parseStatus(out.toString()).single()
        assertEquals(name, change.path)
        assertEquals("\n", change.from)
        assertEquals(listOf(name, "\n"), Git.parseNul("$name\u0000\n\u0000"))
    }

    @Test
    fun limitaSaidaSemQuebraDeLinhaMasLeAteOFim() {
        val limit = "x".repeat(200 * 1024)
        assertFalse(Git.readOutput(limit.reader(), StringBuilder()))
        val reader = (limit + "y".repeat(10000)).reader()
        val out = StringBuilder()
        assertTrue(Git.readOutput(reader, out))
        assertEquals(limit, out.toString())
        assertEquals(-1, reader.read())
    }

    /** Compatibilidade com a saída antiga, que acrescentava LF após o último NUL. */
    private fun z(vararg entries: String) = entries.joinToString("") { "$it\u0000" } + "\n"

    @Test
    fun statusLeCodigosDeDoisLetrasECaminho() {
        val changes = Git.parseStatus(z(" M a.kt", "M  b.kt", "?? c.txt", "A  d.kt", " D e.kt"))
        assertEquals(listOf(" M", "M ", "??", "A ", " D"), changes.map { it.code })
        assertEquals(listOf("a.kt", "b.kt", "c.txt", "d.kt", "e.kt"), changes.map { it.path })
        assertTrue(changes.all { it.from == null })
    }

    @Test
    fun renomeacaoUsaOCaminhoNovoEOAntigoVemNaEntradaSeguinte() {
        val changes = Git.parseStatus(z("R  novo.kt", "antigo.kt", " M outro.kt"))
        assertEquals(2, changes.size)
        assertEquals("novo.kt", changes[0].path)
        assertEquals("antigo.kt", changes[0].from)
        assertEquals("R ", changes[0].code)
        assertEquals("outro.kt", changes[1].path)
    }

    @Test
    fun caminhoComSetaEspacoEAspasNaoEConfundido() {
        // Com -z o git não põe aspas nem " -> ": o nome chega como está.
        val changes = Git.parseStatus(z(" M a -> b.kt", "?? pasta com espaço/\"x\" \$y.kt"))
        assertEquals("a -> b.kt", changes[0].path)
        assertEquals("pasta com espaço/\"x\" \$y.kt", changes[1].path)
    }

    @Test
    fun pastaNaoRastreadaTerminaEmBarra() {
        val changes = Git.parseStatus(z("?? node_modules/", "?? a.txt"))
        assertTrue(changes[0].isUntrackedDir)
        assertFalse(changes[1].isUntrackedDir)
    }

    @Test
    fun statusIgnoraVaziosEOFinalDeLinha() {
        assertEquals(1, Git.parseStatus("\u0000\u0000 M a.kt\u0000\n").size)
        assertTrue(Git.parseStatus("").isEmpty())
        assertTrue(Git.parseStatus("\n").isEmpty())
    }

    @Test
    fun renomeacaoCortadaNoFimNaoQuebra() {
        val changes = Git.parseStatus("R  novo.kt\u0000")
        assertEquals(1, changes.size)
        assertNull(changes[0].from)
    }

    @Test
    fun listaSeparadaPorNul() {
        assertEquals(listOf("a/b.txt", "a/c d.txt"), Git.parseNul("a/b.txt\u0000a/c d.txt\u0000\n"))
        assertTrue(Git.parseNul("\n").isEmpty())
    }

    @Test
    fun branchConfiavelOuNull() {
        assertEquals("jangada/x", Git.branchName("jangada/x\n"))
        assertNull(Git.branchName("-x"))
        assertNull(Git.branchName("--upload-pack=y"))
        assertNull(Git.branchName("a b"))
        assertNull(Git.branchName("\n"))
        assertNull(Git.branchName(Git.Result(1, "")))
        assertEquals("main", Git.branchName(Git.Result(0, "main\n")))
    }

    @Test
    fun identidadeFaltandoEReconhecida() {
        assertTrue(Git.identityMissing("Author identity unknown\n\n*** Please tell me who you are.\n"))
        assertTrue(Git.identityMissing("fatal: unable to auto-detect email address"))
        assertFalse(Git.identityMissing("nothing to commit, working tree clean"))
    }

    @Test
    fun commitDosEscolhidosDeixaORestoComoEstava() {
        val repo = java.nio.file.Files.createTempDirectory("git-commit").toFile()
        fun git(vararg args: String): Git.Result {
            val process = ProcessBuilder("git", "-c", "user.name=teste", "-c", "user.email=teste@teste", *args)
                .directory(repo).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            return Git.Result(process.waitFor(), output)
        }
        try {
            org.junit.Assume.assumeTrue(git("init", "-q").code == 0)
            for (name in listOf("mudou", "fora", "apagado", "apagado-no-indice", "velho", "x[1]")) File(repo, name).writeText("$name\n")
            git("add", "-A")
            assertEquals(0, git("commit", "-q", "-m", "inicial").code)

            File(repo, "mudou").appendText("2\n")
            File(repo, "fora").appendText("2\n")
            git("add", "fora")
            File(repo, "apagado").delete()
            git("rm", "-q", "apagado-no-indice")
            git("mv", "velho", "novo nome")
            File(repo, "x[1]").appendText("2\n")
            File(repo, "pasta").mkdir()
            File(repo, "pasta/a.txt").writeText("a\n")

            val selected = Git.parseStatus(git("status", "--porcelain=v1", "-z").output).filter { it.path != "fora" }
            val list = File(repo, ".git/lista")
            list.writeText(Git.pathsToAdd(selected).joinToString("") { "$it\u0000" })
            val added = git(*Git.addArgs(list.path))
            assertEquals(added.output, 0, added.code)
            list.writeText(Git.pathsToCommit(selected).joinToString("") { "$it\u0000" })
            val done = git(*Git.commitArgs("mensagem com 'aspas' e \$HOME", list.path))
            assertEquals(done.output, 0, done.code)

            assertEquals("M  fora\n", git("status", "--porcelain").output)
            assertEquals("mensagem com 'aspas' e \$HOME\n", git("log", "-1", "--format=%s").output)
            val tree = git("ls-tree", "-r", "--name-only", "HEAD").output.lines().filter { it.isNotEmpty() }.toSet()
            assertEquals(setOf("fora", "mudou", "novo nome", "pasta/a.txt", "x[1]"), tree)
        } finally {
            repo.deleteRecursively()
        }
    }
}
