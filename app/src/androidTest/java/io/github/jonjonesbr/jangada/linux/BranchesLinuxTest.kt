package io.github.jonjonesbr.jangada.linux

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Criar, trocar e listar branches com o git do Debian, sem perder mudança que ainda não tem commit. */
@RunWith(AndroidJUnit4::class)
class BranchesLinuxTest {
    companion object {
        private const val FOLDER = "branches-teste"
        private const val CWD = "/root/projetos/$FOLDER"

        @JvmStatic
        @BeforeClass
        fun preparar() = LinuxFixture.ready
    }

    private val env = LinuxEnv(InstrumentationRegistry.getInstrumentation().targetContext)
    private val file get() = File(LinuxFixture.rootfs, "root/projetos/$FOLDER/a.txt")

    @Before
    fun repositorio() {
        limpar()
        val script = """
            set -e
            git init -q -b main $CWD
            cd $CWD
            git config user.name t; git config user.email t@t
            echo base > a.txt; git add a.txt; git commit -q -m "Primeiro commit"
        """.trimIndent()
        assertEquals(0, env.run(script) { })
    }

    @After
    fun limpar() = Fs.deleteTree(file.parentFile!!.toPath())

    private fun current() = Branches.list(env, CWD)?.single { it.current }?.name

    @Test
    fun criaTrocaEMostraOHistorico() {
        file.writeText("em andamento\n")
        assertEquals(0, Branches.create(env, CWD, "melhoria/tela").code)
        assertEquals("melhoria/tela", current())
        // A mudança sem commit veio junto.
        assertEquals("em andamento\n", file.readText())
        assertEquals(0, env.run("cd $CWD && git commit -qam 'Muda a tela'") { })
        assertEquals(0, Branches.switch(env, CWD, "main").code)
        assertEquals("base\n", file.readText())
        assertEquals(listOf("Primeiro commit"), Branches.log(env, CWD)?.map { it.subject })
        assertEquals(setOf("main", "melhoria/tela"), Branches.list(env, CWD)?.map { it.name }?.toSet())
        val commit = Branches.log(env, CWD)!!.single()
        assertTrue(Branches.describe(env, CWD, commit).output.contains("a.txt"))
    }

    @Test
    fun trocaQueApagariaMudancaERecusada() {
        assertEquals(0, Branches.create(env, CWD, "outra").code)
        file.writeText("da outra\n")
        assertEquals(0, env.run("cd $CWD && git commit -qam outra") { })
        file.writeText("sem commit\n")
        assertNotEquals(0, Branches.switch(env, CWD, "main").code)
        assertEquals("outra", current())
        assertEquals("sem commit\n", file.readText())
    }
}
