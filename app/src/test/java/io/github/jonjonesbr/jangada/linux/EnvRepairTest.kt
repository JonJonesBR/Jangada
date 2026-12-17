package io.github.jonjonesbr.jangada.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class EnvRepairTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun scriptsDeReparoContemComandosEsperados() {
        assertTrue(EnvRepair.installSshScript().contains("openssh-client"))
        assertTrue(EnvRepair.createSshKeyScript().contains("ssh-keygen -t ed25519"))
        assertTrue(EnvRepair.updateDebianScript().contains("apt-get upgrade"))
    }

    @Test
    fun leChavePublicaIgnorandoLinksSimbolicos() {
        val rootfs = tmp.newFolder("rootfs")
        assertNull(EnvRepair.readPublicKey(rootfs))

        val pub = File(rootfs, EnvRepair.SSH_PUB_REL)
        pub.parentFile?.mkdirs()
        pub.writeText("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest user@phone\n")
        assertEquals("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest user@phone", EnvRepair.readPublicKey(rootfs))

        // Link simbólico não deve ser seguido.
        pub.delete()
        val outside = tmp.newFile("outside.pub").apply { writeText("ssh-ed25519 LEAK") }
        Files.createSymbolicLink(pub.toPath(), outside.toPath())
        assertNull(EnvRepair.readPublicKey(rootfs))
    }
}
