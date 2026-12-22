package io.github.jonjonesbr.jangada.linux

import io.github.jonjonesbr.jangada.linux.ProcessLimit.Fix
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProcessLimitTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun cadaVersaoDoAndroidTemOSeuCaminho() {
        assertEquals(Fix.NONE, ProcessLimit.fix(30))
        assertEquals(Fix.ADB_12, ProcessLimit.fix(31))
        assertEquals(Fix.ADB_13, ProcessLimit.fix(32))
        assertEquals(Fix.ADB_13, ProcessLimit.fix(33))
        assertEquals(Fix.DEVELOPER_OPTION, ProcessLimit.fix(34))
        assertEquals(Fix.DEVELOPER_OPTION, ProcessLimit.fix(37))
    }

    @Test
    fun comandoSoQuandoNaoHaOpcaoNaTela() {
        assertNull(ProcessLimit.adbCommand(Fix.NONE))
        assertNull(ProcessLimit.adbCommand(Fix.DEVELOPER_OPTION))
        assertNotNull(ProcessLimit.adbCommand(Fix.ADB_12))
        assertNotNull(ProcessLimit.adbCommand(Fix.ADB_13))
    }

    @Test
    fun contaSoProcessosSemOProprioApp() {
        for (name in listOf("100", "101", "102", "self", "meminfo")) tmp.newFolder(name)
        assertEquals(2, ProcessLimit.count(selfPid = 100, proc = tmp.root))
        assertNull(ProcessLimit.count(selfPid = 100, proc = File(tmp.root, "nao-existe")))
    }

    @Test
    fun avisaPertoDoLimite() {
        assertFalse(ProcessLimit.near(10))
        assertTrue(ProcessLimit.near(ProcessLimit.MAX))
    }
}
