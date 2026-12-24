package io.github.jonjonesbr.jangada.linux

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** O proot do app de verdade: fechar um agente que não sai sozinho precisa encerrar tudo que ele abriu. */
@RunWith(AndroidJUnit4::class)
class ProcessEndTest {
    companion object {
        /** Tempos que nenhum outro processo usa, para achar estes na lista do sistema. */
        private const val PARENT = "98761"
        private const val CHILD = "98762"
        private const val DETACHED = "98763"

        @JvmStatic
        @BeforeClass
        fun preparar() = LinuxFixture.ready
    }

    private val env = LinuxEnv(InstrumentationRegistry.getInstrumentation().targetContext)

    /** Processos do app com [argument] na linha de comando, sem contar o proot e o bash que levam o script inteiro. */
    private fun sleeping(argument: String): Int = File("/proc").listFiles().orEmpty().count { dir ->
        dir.name.all(Char::isDigit) &&
            runCatching { File(dir, "cmdline").readText().split('\u0000') }.getOrDefault(emptyList()).let { "sleep" in it && argument in it }
    }

    private fun waitCount(argument: String, expected: Int) {
        val end = System.currentTimeMillis() + 20_000
        while (sleeping(argument) != expected && System.currentTimeMillis() < end) Thread.sleep(200)
        assertEquals("processos com sleep $argument", expected, sleeping(argument))
    }

    @Test
    fun encerraOAgenteEOsComandosDele() {
        val process = env.startProcess("(setsid sleep $DETACHED &); sleep $CHILD & exec sleep $PARENT", login = false, secrets = false)
        try {
            waitCount(PARENT, 1)
            waitCount(CHILD, 1)
            waitCount(DETACHED, 1)
            process.outputStream.close()
            assertTrue("fechar a entrada bastou: o teste não prova nada", process.isAlive)
            ProcessEnd.now(process)
            assertFalse("o proot continuou vivo", process.isAlive)
            waitCount(PARENT, 0)
            waitCount(CHILD, 0)
            waitCount(DETACHED, 0)
        } finally {
            process.destroyForcibly()
        }
    }

    @Test
    fun pontoQueDemoraNaoEGuardadoDepois() {
        val late = File(env.rootfs, "tmp/ponto-atrasado")
        late.delete()
        val process = env.startProcess("sleep 3; touch /tmp/ponto-atrasado", login = false, secrets = false)
        assertEquals(null, Checkpoints.exitWithin(process, 1_000))
        assertFalse("o proot continuou vivo", process.isAlive)
        Thread.sleep(5_000)
        assertFalse("o script seguiu depois de o app desistir", late.exists())
    }
}
