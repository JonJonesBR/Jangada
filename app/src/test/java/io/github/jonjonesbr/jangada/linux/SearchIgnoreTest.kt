package io.github.jonjonesbr.jangada.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

class SearchIgnoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun rootfs(): Path {
        val root = tmp.newFolder().toPath()
        Files.createDirectories(root.resolve("root"))
        return root
    }

    private fun Path.text() = String(Files.readAllBytes(this), Charsets.UTF_8)

    @Test
    fun criaIgnoreERipgreprcComPermissaoRestrita() {
        val root = rootfs()
        assertTrue(SearchIgnore.ensure(root))

        val ignore = root.resolve("root").resolve(SearchIgnore.IGNORE_FILE)
        val rc = root.resolve("root").resolve(SearchIgnore.RIPGREPRC_FILE)
        assertTrue(Files.isRegularFile(ignore))
        assertTrue(Files.isRegularFile(rc))
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(ignore)))
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(rc)))
        assertTrue(ignore.text().contains("package-lock.json"))
        assertTrue(ignore.text().contains("*.min.js"))
        assertTrue(rc.text().contains("--ignore-file=${SearchIgnore.GUEST_IGNORE}"))
    }

    @Test
    fun preservaEdicoesDoUsuario() {
        val root = rootfs()
        val dir = root.resolve("root").resolve(SearchIgnore.CONFIG_DIR)
        Files.createDirectories(dir)
        val ignore = root.resolve("root").resolve(SearchIgnore.IGNORE_FILE)
        val rc = root.resolve("root").resolve(SearchIgnore.RIPGREPRC_FILE)
        val customIgnore = "# meu ignore\nmeu-arquivo.lock\n"
        val customRc = "--smart-case\n"
        Files.write(ignore, customIgnore.toByteArray(Charsets.UTF_8))
        Files.write(rc, customRc.toByteArray(Charsets.UTF_8))

        assertTrue(SearchIgnore.ensure(root))
        assertEquals(customIgnore, ignore.text())
        assertEquals(customRc, rc.text())
    }

    @Test
    fun recusaLinksSimbolicos() {
        val outside = tmp.newFolder().toPath()

        val rootLinkConfig = rootfs()
        Files.createSymbolicLink(rootLinkConfig.resolve("root/.config"), outside)
        assertFalse(SearchIgnore.ensure(rootLinkConfig))

        val rootLinkFile = rootfs()
        val dir = rootLinkFile.resolve("root").resolve(SearchIgnore.CONFIG_DIR)
        Files.createDirectories(dir)
        val target = outside.resolve("alvo")
        Files.write(target, "intocado".toByteArray(Charsets.UTF_8))
        Files.createSymbolicLink(rootLinkFile.resolve("root").resolve(SearchIgnore.IGNORE_FILE), target)
        assertFalse(SearchIgnore.ensure(rootLinkFile))
        assertEquals("intocado", target.text())
    }

    @Test
    fun falhaSemPastaRoot() {
        val empty = tmp.newFolder().toPath()
        assertFalse(SearchIgnore.ensure(empty))
    }
}
