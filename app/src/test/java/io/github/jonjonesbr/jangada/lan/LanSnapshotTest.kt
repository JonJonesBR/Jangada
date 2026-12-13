package io.github.jonjonesbr.jangada.lan

import io.github.jonjonesbr.jangada.chat.ChatItem
import io.github.jonjonesbr.jangada.chat.PermissionOption
import org.junit.Assert.assertEquals
import org.junit.Test

class LanSnapshotTest {

    @Test
    fun conversaCurtaVaiInteira() {
        val items = listOf(ChatItem.User("oi"), ChatItem.Assistant("olá", streaming = false))
        assertEquals(0, LanSnapshot.itemsStart(items))
    }

    @Test
    fun conversaLongaComecaNoTrechoQueCabe() {
        val items = List(4) { ChatItem.Assistant("x".repeat(100_000), streaming = false) }
        assertEquals(1, LanSnapshot.itemsStart(items))
    }

    @Test
    fun pedidoPendenteAntigoEntraJunto() {
        val items = buildList {
            add(
                ChatItem.Permission(
                    requestId = 1,
                    title = "Bash",
                    summary = "ls",
                    options = listOf(PermissionOption("a", "Permitir", PermissionOption.Kind.ALLOW_ONCE)),
                ),
            )
            repeat(4) { add(ChatItem.Assistant("x".repeat(100_000), streaming = false)) }
        }
        // O cartão sem resposta não pode ficar de fora do trecho: o painel contaria um pedido sem cartão.
        assertEquals(0, LanSnapshot.itemsStart(items))
    }
}
