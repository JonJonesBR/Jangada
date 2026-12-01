package io.github.jonjonesbr.jangada.agents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AcpExecutableProbeTest {
    @Test
    fun aceitaExecutavelNoPathESymlinkMasRejeitaArquivoSemExecucao() {
        val dir = Files.createTempDirectory("acp-probe").toFile()
        try {
            val executable = File(dir, "adapter").apply {
                writeText("#!/bin/sh\nexit 0\n")
                setExecutable(true)
            }
            File(dir, "noexec").apply {
                writeText("arquivo")
                setExecutable(false)
            }
            File(dir, "dircmd").apply { mkdir(); setExecutable(true) }
            File(dir, "link").apply { Files.createSymbolicLink(toPath(), executable.toPath()) }

            assertEquals(0, probe("adapter", dir))
            assertEquals(0, probe("link", dir))
            assertTrue(probe("noexec", dir) != 0)
            assertTrue(probe("dircmd", dir) != 0)
            assertTrue(probe("missing", dir) != 0)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aceitaCaminhoAbsolutoComEspacos() {
        val dir = Files.createTempDirectory("acp probe ").toFile()
        try {
            val executable = File(dir, "adapter bin").apply {
                writeText("#!/bin/sh\nexit 0\n")
                setExecutable(true)
            }
            assertEquals(0, probe(executable.absolutePath, File("/nonexistent")))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun ignoraFuncaoDoShell() {
        val script = "function fake() { :; }; ${acpExecutableProbe("fake")}"
        val result = ProcessBuilder("bash", "-c", script)
            .apply { environment()["PATH"] = "/nonexistent" }
            .start()
            .waitFor()
        assertTrue(result != 0)
    }

    private fun probe(bin: String, path: File): Int = ProcessBuilder("bash", "-c", acpExecutableProbe(bin))
        .apply { environment()["PATH"] = path.absolutePath }
        .start()
        .waitFor()
}
