package io.github.jonjonesbr.jangada.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProcessEndTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun process(pid: Int, parent: Int, tracer: Int) =
        File(tmp.newFolder("$pid"), "status").writeText("Name:\tnode\nPid:\t$pid\nPPid:\t$parent\nTracerPid:\t$tracer\n")

    @Test
    fun achaOsDeDentroDoProotMesmoSemOPaiOriginal() {
        process(pid = 100, parent = 50, tracer = 0)
        process(pid = 101, parent = 100, tracer = 100)
        process(pid = 102, parent = 1, tracer = 100)
        process(pid = 201, parent = 200, tracer = 200)
        tmp.newFolder("300")
        tmp.newFolder("self")
        assertEquals(setOf(101, 102), ProcessEnd.tracedBy(100, tmp.root))
        assertEquals(emptySet<Int>(), ProcessEnd.tracedBy(100, File(tmp.root, "nao-existe")))
    }

    @Test
    fun forcarEncerraUmProcessoComum() {
        val process = ProcessBuilder("sleep", "30").start()
        ProcessEnd.force(process)
        process.waitFor()
        assertFalse(process.isAlive)
    }
}
