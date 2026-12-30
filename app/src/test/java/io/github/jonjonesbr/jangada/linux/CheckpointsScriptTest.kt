package io.github.jonjonesbr.jangada.linux

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Roda o jangada-pontos de verdade, com o git do sistema. */
class CheckpointsScriptTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var rootfs: File
    private lateinit var home: File
    private lateinit var project: File
    private val script = File("src/main/assets/linux/jangada-pontos").absolutePath

    @Before
    fun montar() {
        rootfs = tmp.newFolder("rootfs")
        home = File(rootfs, "root")
        project = File(home, "projetos/app").apply { mkdirs() }
    }

    private fun run(vararg command: String): Pair<Int, String> {
        val process = ProcessBuilder(*command).directory(project).redirectErrorStream(true).apply {
            environment()["HOME"] = home.path
            environment()["GIT_CONFIG_NOSYSTEM"] = "1"
        }.start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS))
        return process.exitValue() to output
    }

    private fun git(vararg args: String): String {
        val (code, output) = run("git", "-c", "user.name=t", "-c", "user.email=t@t", *args)
        assertEquals(output, 0, code)
        return output
    }

    private fun points(vararg args: String) = run("bash", script, *args)

    private fun save(label: String) = assertEquals(0 to "", points("salvar", project.path, label))

    private fun list() = Checkpoints.parse(File(home, ".local/share/jangada/pontos/app.tsv").readText())

    private fun file(name: String) = File(project, name)

    /** Vê e volta, como a tela faz. */
    private fun goBack(point: Checkpoints.Point): Checkpoints.Changes {
        val (code, output) = points("ver", project.path, point.kind, point.tree)
        assertEquals(output, 0, code)
        val changes = Checkpoints.parseChanges(output)!!
        assertEquals(0 to "", points("voltar", project.path, point.kind, point.tree, changes.now, "antes de voltar"))
        return changes
    }

    @Test
    fun voltaNumRepositorioSemMexerNoGit() {
        git("init", "-q")
        file(".gitignore").writeText(".env\n")
        file("a.txt").writeText("um")
        file("some.txt").writeText("fica")
        git("add", "-A")
        git("commit", "-qm", "primeiro")
        file("novo sem commit.txt").writeText("rascunho")
        file(".env").writeText("CHAVE=1")
        val status = git("status", "--porcelain")
        val refs = git("for-each-ref")
        save("faça o\nprimeiro\tpedido")
        assertEquals("salvar não mexe no índice", status, git("status", "--porcelain"))
        assertEquals(refs, git("for-each-ref"))

        // O agente muda, apaga, cria e até faz commit.
        file("a.txt").writeText("dois")
        file("some.txt").delete()
        file("pasta").mkdir()
        file("pasta/criado.txt").writeText("x")
        file("novo sem commit.txt").writeText("estragado")
        file(".env").writeText("CHAVE=2")
        git("add", "-A")
        git("commit", "-qm", "do agente")

        val point = list().single()
        assertEquals("faça o primeiro pedido", point.label)
        val changes = goBack(point)
        assertEquals(setOf("a.txt", "novo sem commit.txt"), changes.changed.toSet())
        assertEquals(listOf("some.txt"), changes.restored)
        assertEquals(listOf("pasta/criado.txt"), changes.removed)

        assertEquals("um", file("a.txt").readText())
        assertEquals("fica", file("some.txt").readText())
        assertEquals("rascunho", file("novo sem commit.txt").readText())
        assertFalse(file("pasta").exists())
        assertEquals("o ignorado não é tocado", "CHAVE=2", file(".env").readText())
        assertTrue("o commit do agente continua no histórico", "do agente" in git("log", "--oneline"))

        // Dá para desfazer a volta.
        assertEquals(listOf("faça o primeiro pedido", "antes de voltar"), list().map { it.label })
        goBack(list().last())
        assertEquals("dois", file("a.txt").readText())
        assertTrue(file("pasta/criado.txt").exists())
    }

    @Test
    fun voltaNumaPastaSemGit() {
        file("index.html").writeText("um")
        file("node_modules/x").mkdirs()
        file("node_modules/x/y.js").writeText("1")
        save("primeiro")
        file("index.html").writeText("dois")
        file("node_modules/x/y.js").writeText("2")
        save("segundo")
        file("index.html").writeText("três")
        goBack(list().first())
        assertEquals("um", file("index.html").readText())
        assertEquals("2", file("node_modules/x/y.js").readText())
        assertFalse("não cria um repositório no projeto", file(".git").exists())
        // O projeto ganhou git depois: o ponto antigo ainda volta.
        git("init", "-q")
        file("index.html").writeText("quatro")
        goBack(list()[1])
        assertEquals("dois", file("index.html").readText())
    }

    @Test
    fun recusaQuandoAlgoMudouOuExpirou() {
        git("init", "-q")
        file("a.txt").writeText("um")
        save("x")
        file("a.txt").writeText("dois")
        val point = list().single()
        val now = Checkpoints.parseChanges(points("ver", project.path, point.kind, point.tree).second)!!.now
        file("a.txt").writeText("três")
        assertEquals(4, points("voltar", project.path, point.kind, point.tree, now, "y").first)
        assertEquals("três", file("a.txt").readText())
        assertEquals(5, points("ver", project.path, "git", "0123456789012345678901234567890123456789").first)

        // A árvore existe, mas o conteúdo de um arquivo já foi limpo: nada muda.
        val blob = git("ls-tree", point.tree, "a.txt").split(Regex("\\s+"))[2]
        val stored = file(".git/objects/${blob.take(2)}/${blob.drop(2)}")
        assertTrue(stored.delete())
        assertEquals(5, points("ver", project.path, point.kind, point.tree).first)
        assertEquals("três", file("a.txt").readText())
    }

    @Test
    fun arquivoGrandeFicaDeFora() {
        git("init", "-q")
        file("a.txt").writeText("um")
        file("-video grande.mp4").writeBytes(ByteArray(21 * 1024 * 1024))
        save("x")
        assertFalse("grande" in git("ls-tree", "-r", list().single().tree))
        file("a.txt").writeText("dois")
        goBack(list().single())
        assertEquals("um", file("a.txt").readText())
        assertTrue(file("-video grande.mp4").exists())
    }

    @Test
    fun arquivoGrandeRastreadoLimpoTambemFicaDeFora() {
        git("init", "-q")
        file("a.txt").writeText("um")
        file("video grande.bin").writeBytes(ByteArray(21 * 1024 * 1024))
        git("add", "-A")
        git("commit", "-qm", "large")
        save("x")
        val point = list().single()
        assertFalse("video grande.bin" in git("ls-tree", "-r", point.tree))
        file("a.txt").writeText("dois")
        goBack(point)
        assertEquals("um", file("a.txt").readText())
        assertTrue("o grande continua intacto", file("video grande.bin").exists())
    }

    @Test
    fun guardaSoOsUltimosCinquenta() {
        git("init", "-q")
        val list = File(home, ".local/share/jangada/pontos/app.tsv").apply { parentFile!!.mkdirs() }
        list.writeText((1..60).joinToString("") { "$it\tgit\t${"a".repeat(40)}\tp$it\n" })
        file("a.txt").writeText("um")
        save("último")
        assertEquals(50, list().size)
        assertEquals("último", list().last().label)
    }

    @Test
    fun quemDemoraDemaisEEncerradoAntesDeOAgenteComecar() {
        val late = File(tmp.root, "tarde")
        // Como o proot, ignora o pedido educado para sair.
        val slow = ProcessBuilder("bash", "-c", "trap '' TERM; read -t 1 < <(sleep 2); touch '${late.path}'").start()
        assertEquals(null, Checkpoints.exitWithin(slow, 200))
        assertFalse("continuou vivo", slow.isAlive)
        Thread.sleep(1500)
        assertFalse("guardou depois de o app desistir", late.exists())

        val quick = ProcessBuilder("bash", "-c", "exit 3").start()
        assertEquals(3, Checkpoints.exitWithin(quick, 10_000))
    }

    @Test
    fun sobraDeUmPontoInterrompidoNaoAtrapalha() {
        file("a.txt").writeText("um")
        File(store, "app.git.new/lixo").mkdirs()
        save("primeiro")
        file("a.txt").writeText("dois")
        goBack(list().single())
        assertEquals("um", file("a.txt").readText())
        assertEquals(setOf("app.git", "app.tsv"), stored())
    }

    // ---- Renomear, apagar e recriar um projeto ----

    private val store get() = File(home, ".local/share/jangada/pontos")

    private fun stored() = store.list().orEmpty().filterNot { it.endsWith(".lock") }.toSet()

    @Test
    fun renomearLevaOsPontosJunto() {
        for (withGit in listOf(false, true)) {
            if (withGit) git("init", "-q")
            file("a.txt").writeText("antes")
            save("mudar o a")
            file("a.txt").writeText("depois")
            // Sobra de um projeto apagado que tinha o nome novo.
            File(store, "novo.tsv").writeText("1\tapart\t${"0".repeat(40)}\tde outro\n")
            File(store, "novo.git").mkdirs()

            val renamed = File(project.parentFile, "novo")
            assertTrue(project.renameTo(renamed))
            Checkpoints.move(rootfs, "app", "novo")
            project = renamed

            assertEquals(emptyList<Checkpoints.Point>(), Checkpoints.list(rootfs, "app"))
            val point = Checkpoints.list(rootfs, "novo").single()
            assertEquals("mudar o a", point.label)
            assertEquals(listOf("a.txt"), goBack(point).changed)
            assertEquals("antes", file("a.txt").readText())

            // De volta ao começo para a outra rodada.
            Checkpoints.forget(rootfs, "novo")
            renamed.deleteRecursively()
            project = File(home, "projetos/app").apply { mkdirs() }
        }
    }

    @Test
    fun projetoNovoNaoHerdaOsPontosDoApagado() {
        file("antigo.txt").writeText("do projeto apagado")
        save("mensagem antiga")
        val other = File(home, "projetos/app2").apply { mkdirs() }
        File(other, "b.txt").writeText("fica")
        assertEquals(0 to "", points("salvar", other.path, "do outro"))

        project.deleteRecursively()
        Checkpoints.forget(rootfs, "app")
        project.mkdirs()

        assertEquals(emptyList<Checkpoints.Point>(), Checkpoints.list(rootfs, "app"))
        // Só os do projeto apagado saem.
        assertEquals(setOf("app2.tsv", "app2.git"), stored())
        assertEquals("do outro", Checkpoints.list(rootfs, "app2").single().label)
        // E o projeto novo começa do zero.
        file("novo.txt").writeText("novo")
        save("primeira")
        assertEquals("primeira", Checkpoints.list(rootfs, "app").single().label)
    }

    @Test
    fun vencidosDeProjetoQueNaoExisteMaisSaem() {
        store.mkdirs()
        val old = System.currentTimeMillis() - 20L * 24 * 60 * 60 * 1000
        for (name in listOf("sumiu", "app", "recente")) {
            File(store, "$name.git").mkdirs()
            File(store, "$name.tsv").apply { writeText("x"); if (name != "recente") setLastModified(old) }
        }
        Checkpoints.forget(rootfs, "qualquer")
        // "app" existe, e "recente" ainda pode voltar.
        assertEquals(setOf("app.git", "app.tsv", "recente.git", "recente.tsv"), stored())
    }

    @Test
    fun nuncaApagaAtravesDeLink() {
        val outside = tmp.newFolder("fora").apply { resolve("app.tsv").writeText("de fora") }
        store.parentFile!!.mkdirs()
        java.nio.file.Files.createSymbolicLink(store.toPath(), outside.toPath())
        Checkpoints.forget(rootfs, "app")
        Checkpoints.move(rootfs, "app", "novo")
        assertEquals("de fora", File(outside, "app.tsv").readText())
        // Nome que sairia da pasta não vale.
        Checkpoints.forget(rootfs, "../app")
        assertTrue(File(outside, "app.tsv").exists())
    }
}
