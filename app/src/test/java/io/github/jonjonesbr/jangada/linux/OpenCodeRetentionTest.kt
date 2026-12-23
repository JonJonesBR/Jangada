package io.github.jonjonesbr.jangada.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeRetentionTest {
    private val cutoff = 1_000L

    private fun session(id: String, updated: Long, parent: String? = null, extra: String = "") =
        """{"id":"$id",${if (parent != null) "\"parentID\":\"$parent\"," else ""}"projectID":"p","time":{"created":1,"updated":$updated$extra}}"""

    private fun page(vararg sessions: String, next: String? = null) =
        """{"data":[${sessions.joinToString(",")}],"cursor":{"next":${if (next == null) "null" else "\"$next\""}}}"""

    /** OpenCode de mentira: responde as [pages] em ordem e anota os comandos. */
    private class Fake(private val pages: List<Pair<Int, String>>, private val deleteCode: Int = 0) {
        val commands = ArrayList<String>()
        private var next = 0
        val deleted get() = commands.filter { "session delete" in it }.map { it.substringAfter("delete '").substringBefore("'") }
        val run: (String) -> Pair<Int, String> = { command ->
            commands += command
            if ("session delete" in command) deleteCode to "" else pages[next++]
        }
    }

    @Test
    fun apagaSoAsVelhasDeTodasAsPaginas() {
        val fake = Fake(
            listOf(
                0 to "aviso do bash\n" + page(session("ses_nova", 5_000), session("ses_velha1", 10), next = "a+b/c="),
                0 to page(session("ses_velha2", 999), session("ses_limite", 1_000)),
            ),
        )
        assertEquals(listOf("ses_velha1", "ses_velha2"), OpenCodeRetention.clean(cutoff, { false }, fake.run))
        assertEquals(listOf("ses_velha1", "ses_velha2"), fake.deleted)
        assertTrue(fake.commands[1], "cursor=a%2Bb%2Fc%3D'" in fake.commands[1])
        // Nenhum servidor do OpenCode fica rodando depois.
        assertTrue(fake.commands.all { "--standalone" in it })
    }

    @Test
    fun ficaAConversaComSubagenteRecenteOuVistaHaPouco() {
        val sessions = listOf(
            session("ses_mae", 10), session("ses_filha", 20, "ses_mae"), session("ses_neta", 5_000, "ses_filha"),
            session("ses_vista", 10, extra = ""","viewed":5000"""),
            session("ses_mae2", 10), session("ses_filha2", 20, "ses_mae2"),
        )
        val fake = Fake(listOf(0 to page(*sessions.toTypedArray())))
        // A filha sai junto com a mãe: só a mãe é pedida.
        assertEquals(listOf("ses_mae2"), OpenCodeRetention.clean(cutoff, { false }, fake.run))
    }

    @Test
    fun semAListaInteiraNaoApagaNada() {
        val old = page(session("ses_velha", 10), next = "x")
        for (second in listOf(1 to "", 0 to "erro", 0 to """{"data":[{"id":"ses_x"}],"cursor":{}}""", 124 to page())) {
            val fake = Fake(listOf(0 to old, second))
            assertEquals(emptyList<String>(), OpenCodeRetention.clean(cutoff, { false }, fake.run))
            assertEquals(emptyList<String>(), fake.deleted)
        }
        assertNull(OpenCodeRetention.parsePage(""))
        assertNull(OpenCodeRetention.parsePage("command not found"))
    }

    @Test
    fun paraNoMeioQuandoAbremUmTrabalho() {
        val fake = Fake(listOf(0 to page(session("ses_a", 1), session("ses_b", 1), session("ses_c", 1))))
        val deleted = OpenCodeRetention.clean(cutoff, { fake.deleted.size == 2 }, fake.run)
        assertEquals(listOf("ses_a", "ses_b"), deleted)
    }

    @Test
    fun soContaOQueOOpenCodeApagouERecusaIdEstranho() {
        val refused = Fake(listOf(0 to page(session("ses_a", 1))), deleteCode = 1)
        assertEquals(emptyList<String>(), OpenCodeRetention.clean(cutoff, { false }, refused.run))
        val strange = Fake(listOf(0 to page(session("--help", 1), session("ses'; rm -rf /", 1))))
        assertEquals(emptyList<String>(), OpenCodeRetention.clean(cutoff, { false }, strange.run))
        assertEquals(emptyList<String>(), strange.deleted)
    }
}
