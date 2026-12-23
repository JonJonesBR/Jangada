package io.github.jonjonesbr.jangada.linux

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstProjectTest {
    @Test
    fun soNaPrimeiraConversaDeTodas() {
        assertTrue(FirstProject.isNeeded(folderChosen = false, folders = emptyList()))
        assertFalse(FirstProject.isNeeded(folderChosen = true, folders = emptyList()))
        assertFalse(FirstProject.isNeeded(folderChosen = false, folders = listOf(Workspace.Folder("site", "main", null))))
        // Não deu para ler a pasta: não cria nada.
        assertFalse(FirstProject.isNeeded(folderChosen = false, folders = null))
    }
}
