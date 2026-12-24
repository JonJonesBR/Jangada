package io.github.jonjonesbr.jangada.linux

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jonjonesbr.jangada.Backup
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.chat.ChatUi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * O que mexe nos projetos do usuário, no Debian de verdade: reinstalar, backup completo e voltar a um ponto.
 * Os repositórios têm links duros (git clone local), que o proot guarda fora da pasta do projeto.
 */
@RunWith(AndroidJUnit4::class)
class UserDataTest {
    companion object {
        private const val REPO = "dados-origem"
        private const val CLONE = "dados-clone"
        private const val LOOSE = "dados-soltos"
        private const val RENAMED = "dados-renomeados"

        @JvmStatic
        @BeforeClass
        fun preparar() = LinuxFixture.withFakes
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val env = LinuxEnv(context)

    private fun sh(script: String): String {
        val out = StringBuilder()
        val code = env.run("set -e; cd ~/projetos; $script") { out.append(it).append('\n') }
        assertEquals("comando: $script\nsaída: $out", 0, code)
        return out.toString().trim()
    }

    @Before
    fun criarProjetos() {
        ChatUi.closeAllChats()
        apagarProjetos()
        sh(
            """
            git init -q -b main $REPO; cd $REPO
            git config user.email teste@example.com; git config user.name Teste
            for i in 1 2 3 4 5; do echo "linha ${'$'}i" >> "arquivo ação.txt"; git add -A; git commit -qm "c${'$'}i"; done
            printf '*.log\n' > .gitignore; echo segredo > local.log; echo "sem commit" > novo.txt
            ln "arquivo ação.txt" duro.txt; ln -s novo.txt atalho
            cd ..; git clone -q --local $REPO $CLONE
            mkdir $LOOSE; echo um > $LOOSE/a.txt
            """.trimIndent(),
        )
    }

    @After
    fun apagarProjetos() {
        env.run("cd ~/projetos && rm -rf $REPO $CLONE $LOOSE $RENAMED ~/.local/share/jangada/pontos") {}
    }

    private fun conferirProjetos() {
        val out = sh(
            """
            for r in $REPO $CLONE; do git -C ${'$'}r fsck --full --strict --no-dangling 2>&1; git -C ${'$'}r log --oneline | wc -l; done
            tail -n 1 $REPO/"arquivo ação.txt"; tail -n 1 $REPO/duro.txt; cat $REPO/atalho $REPO/local.log $LOOSE/a.txt
            git -C $REPO status --porcelain
            """.trimIndent(),
        )
        assertEquals(
            listOf("5", "5", "linha 5", "linha 5", "sem commit", "segredo", "um", "?? .gitignore", "?? atalho", "?? duro.txt", "?? novo.txt"),
            out.lines().map { it.trim() }.filterNot { it.startsWith("Checking") || it.startsWith("notice") },
        )
    }

    @Test
    fun reinstalarMantemOsProjetos() {
        conferirProjetos()
        LinuxFixture.reinstallKeepingProjects()
        conferirProjetos()
        assertTrue("sobrou cópia guardada", !File(context.filesDir, "projetos-guardados").exists())
    }

    @Test
    fun backupCompletoVoltaInteiro() {
        val file = File(context.cacheDir, "teste.jangada")
        try {
            val uri = Uri.fromFile(file)
            val result = Backup.exportSealed(context, uri, "senha de teste")
            assertEquals("arquivos que não deu para ler", emptyList<String>(), result.unreadable)
            apagarProjetos()
            Backup.validateSealed(context, uri, "senha de teste")
            Backup.restoreSealed(context, uri, "senha de teste")
            conferirProjetos()
        } finally {
            file.delete()
        }
    }

    @Test
    fun soBackupInteiroZeraOLembrete() {
        fun last() = context.getSharedPreferences("backup_state", 0).getLong("last", 0L)
        val before = last()
        val blocked = File(env.rootfs, "root/projetos/$LOOSE/a.txt")
        assertTrue(blocked.setReadable(false, false))
        try {
            val partial = Backup.writeProjects(context, ByteArrayOutputStream())
            assertEquals(1, partial.unreadable.size)
            assertEquals("um backup com arquivo de fora não conta", before, last())
        } finally {
            blocked.setReadable(true, true)
        }
        assertEquals(emptyList<String>(), Backup.writeProjects(context, ByteArrayOutputStream()).unreadable)
        assertTrue("o backup inteiro não contou", last() > before)
    }

    @Test
    fun voltarAUmPontoDevolveOsArquivos() {
        for (folder in listOf(REPO, LOOSE)) {
            val head = if (folder == REPO) sh("git -C $REPO rev-parse HEAD") else ""
            sh("cd $folder; echo antes > meu.txt; echo apagado > sai.txt")
            val started = System.currentTimeMillis()
            assertTrue("o ponto de $folder não foi guardado", Checkpoints.save(env, folder, "minha mensagem"))
            val took = System.currentTimeMillis() - started
            assertTrue("guardar levou $took ms", took < 10_000)
            sh("cd $folder; echo depois > meu.txt; rm sai.txt; echo criado > extra.txt")

            val points = Checkpoints.list(env.rootfs, folder)
            val point = Checkpoints.forMessage(points, "minha mensagem", 0)
            assertNotNull("pontos de $folder: $points", point)
            val preview = Checkpoints.preview(env, folder, point!!)
            assertTrue("prévia de $folder: $preview", preview is Checkpoints.Preview.Ready)
            val changes = (preview as Checkpoints.Preview.Ready).changes
            assertEquals(listOf("meu.txt"), changes.changed)
            assertEquals(listOf("sai.txt"), changes.restored)
            assertEquals(listOf("extra.txt"), changes.removed)
            assertNull(Checkpoints.restore(env, folder, point, changes.now, "desfazer"))
            assertEquals("antes\napagado", sh("cd $folder; cat meu.txt sai.txt; test ! -e extra.txt"))

            // Dá para desfazer a volta.
            val undo = Checkpoints.forMessage(Checkpoints.list(env.rootfs, folder), "desfazer", 0)!!
            val back = Checkpoints.preview(env, folder, undo) as Checkpoints.Preview.Ready
            assertNull(Checkpoints.restore(env, folder, undo, back.changes.now, "de novo"))
            assertEquals("depois\ncriado", sh("cd $folder; cat meu.txt extra.txt; test ! -e sai.txt"))
            if (folder == REPO) {
                assertEquals(head, sh("git -C $REPO rev-parse HEAD"))
                assertEquals("segredo", sh("cat $REPO/local.log"))
                sh("cd $REPO; rm meu.txt extra.txt")
            } else {
                sh("cd $LOOSE; rm meu.txt extra.txt")
            }
        }
        conferirProjetos()
    }

    @Test
    fun pontosAcompanhamOProjeto() {
        sh("cd $LOOSE; echo antes > meu.txt")
        assertTrue(Checkpoints.save(env, LOOSE, "antes de renomear"))
        sh("cd $LOOSE; echo depois > meu.txt")
        assertEquals(Projects.Renamed.OK, Projects.rename(env, LOOSE, RENAMED))
        assertEquals(emptyList<Checkpoints.Point>(), Checkpoints.list(env.rootfs, LOOSE))
        val point = Checkpoints.list(env.rootfs, RENAMED).single()
        val preview = Checkpoints.preview(env, RENAMED, point) as Checkpoints.Preview.Ready
        assertNull(Checkpoints.restore(env, RENAMED, point, preview.changes.now, "desfazer"))
        assertEquals("antes", sh("cat $RENAMED/meu.txt"))

        // Apagado e criado de novo com o mesmo nome: nada do antigo aparece.
        val folder = Workspace.list(env).first { it.name == RENAMED }
        assertEquals(Projects.Deleted.Ok, Projects.delete(env, folder))
        assertTrue(Projects.create(env, RENAMED, gitInit = false) is Projects.Result.Created)
        assertEquals(emptyList<Checkpoints.Point>(), Checkpoints.list(env.rootfs, RENAMED))
        assertEquals("", sh("ls ~/.local/share/jangada/pontos | grep $RENAMED || true"))
    }

    /** Os comandos da validade das conversas passam inteiros pelo Debian até o OpenCode. */
    @Test
    fun validadeApagaSoAsConversasVelhasDoOpenCode() {
        sh(
            """
            mkdir -p ~/.local/share/opencode-fake
            echo '{"data":[{"id":"ses_nova","time":{"updated":5000}},{"id":"ses_velha","time":{"updated":10}}],"cursor":{}}' > ~/.local/share/opencode-fake/sessions.json
            """.trimIndent(),
        )
        val deleted = OpenCodeRetention.clean(1_000, { false }) { command ->
            val out = StringBuilder()
            env.runBash(command) { out.append(it).append('\n') } to out.toString()
        }
        assertEquals(listOf("ses_velha"), deleted)
        val log = sh("grep -E '^ARGV (api|session)' /var/log/jangada-fake/opencode.log | tail -n 2")
        assertEquals("ARGV api GET /api/session?limit=200 --standalone\nARGV session delete ses_velha --standalone", log)
    }

    @Test
    fun mensagemDoChatGuardaUmPonto() {
        ChatUi.open(TerminalService.CLAUDE, REPO).use {
            ChatUi.send("mensagem com ponto")
            ChatUi.waitText("Eco: ok", "claude")
        }
        val points = Checkpoints.list(env.rootfs, REPO)
        assertNotNull("pontos: $points", Checkpoints.forMessage(points, "mensagem com ponto", 0))
        conferirProjetos()
    }
}
