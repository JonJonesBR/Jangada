package io.github.jonjonesbr.jangada.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class FileMentionSuggestionsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun reconheceMencaoNoInicioNoMeioEComDelimitador() {
        assertEquals(
            FileMentionSuggestions.MentionToken(0, 5, "Chat"),
            FileMentionSuggestions.activeMention("@Chat", 5),
        )
        assertEquals(
            FileMentionSuggestions.MentionToken(5, 13, "src/App"),
            FileMentionSuggestions.activeMention("olhe @src/App agora", 13),
        )
        assertEquals(
            FileMentionSuggestions.MentionToken(6, 10, "foo"),
            FileMentionSuggestions.activeMention("veja (@foo)", 10),
        )
        assertEquals(
            FileMentionSuggestions.MentionToken(0, 1, ""),
            FileMentionSuggestions.activeMention("@", 1),
        )
    }

    @Test
    fun ignoraEmailECaminhosInvalidos() {
        assertNull(FileMentionSuggestions.activeMention("envie para user@dominio.com", 27))
        assertNull(FileMentionSuggestions.activeMention("caminho @../segredo", 19))
        assertNull(FileMentionSuggestions.activeMention("caminho @/etc/passwd", 20))
        assertNull(FileMentionSuggestions.activeMention("caminho @a\\b", 12))
        assertNull(FileMentionSuggestions.activeMention("sem mencao", 10))
    }

    @Test
    fun reconheceAplicaEFormataCaminhoComEspaco() {
        val text = "veja @docs/meu\\ arquivo.md agora"
        val cursor = "veja @docs/meu\\ arquivo.md".length
        val token = FileMentionSuggestions.activeMention(text, cursor)!!
        assertEquals(FileMentionSuggestions.MentionToken(5, cursor, "docs/meu arquivo.md"), token)

        val partial = "veja @docs/meu\\ ar"
        val partToken = FileMentionSuggestions.activeMention(partial, partial.length)!!
        val (after, afterCursor) = FileMentionSuggestions.applyMention(partial, partToken, "docs/meu arquivo.md")
        assertEquals("veja @docs/meu\\ arquivo.md ", after)
        assertEquals(after.length, afterCursor)
        assertEquals("@docs/meu\\ arquivo.md", FileMentionSuggestions.formatMention("docs/meu arquivo.md"))
    }

    @Test
    fun filtraERanqueiaPorNomeECaminho() {
        val paths = listOf(
            "docs/chat_notes.md",
            "app/src/ChatActivity.kt",
            "app/src/MyChatHelper.kt",
            "chat.txt",
        )
        val ranked = FileMentionSuggestions.filterPaths(paths, "chat", limit = 6)
        assertEquals(
            listOf(
                "chat.txt",
                "docs/chat_notes.md",
                "app/src/ChatActivity.kt",
                "app/src/MyChatHelper.kt",
            ),
            ranked,
        )
        assertEquals(2, FileMentionSuggestions.filterPaths(paths, "chat", limit = 2).size)
    }

    @Test
    fun aplicaMencaoMantendoRestoDoTextoECursor() {
        val text = "revise @Cha agora"
        val token = FileMentionSuggestions.activeMention(text, 11)!!
        val (after, cursor) = FileMentionSuggestions.applyMention(text, token, "app/Chat.kt")
        assertEquals("revise @app/Chat.kt agora", after)
        assertEquals("revise @app/Chat.kt".length, cursor)

        val tail = "revise @Cha"
        val tailToken = FileMentionSuggestions.activeMention(tail, tail.length)!!
        val (afterTail, cursorTail) = FileMentionSuggestions.applyMention(tail, tailToken, "app/Chat.kt")
        assertEquals("revise @app/Chat.kt ", afterTail)
        assertEquals(afterTail.length, cursorTail)
    }

    @Test
    fun listaArquivosIgnorandoPastasLockfilesELinksSimbolicos() {
        val root = tmp.newFolder("proj").toPath()
        val outside = tmp.newFolder("fora").toPath()
        val secret = Files.write(outside.resolve("segredo.txt"), "nao".toByteArray())

        Files.write(root.resolve("README.md"), "ok".toByteArray())
        Files.write(root.resolve("package-lock.json"), "{}".toByteArray())
        Files.write(root.resolve("debug.log"), "x".toByteArray())
        Files.createDirectories(root.resolve("src"))
        Files.write(root.resolve("src/Main.kt"), "fun main() {}".toByteArray())
        Files.createDirectories(root.resolve(".git"))
        Files.write(root.resolve(".git/HEAD"), "ref: refs/heads/main".toByteArray())
        Files.createDirectories(root.resolve("node_modules/pkg"))
        Files.write(root.resolve("node_modules/pkg/index.js"), "x".toByteArray())
        Files.createDirectories(root.resolve(Attachments.DIR))
        Files.write(root.resolve("${Attachments.DIR}/foto.png"), "x".toByteArray())

        Files.createSymbolicLink(root.resolve("link.txt"), secret)
        Files.createSymbolicLink(root.resolve("linkdir"), outside)

        val listed = FileMentionSuggestions.listProjectFiles(root)
        assertEquals(listOf("README.md", "src/Main.kt"), listed)
        assertFalse(listed.any { it.contains("link") || it.contains("segredo") || it.contains(".git") })
        assertTrue(listed.contains("src/Main.kt"))
    }
}
