package io.github.jonjonesbr.jangada.lan

import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.linux.Git
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanGitHandlerTest {

    @Test
    fun pullUsaFastForwardEEnviaAcaoValida() {
        val pull = LanGitHandler.syncCommand("pull").toList()
        assertTrue(pull.contains("pull"))
        assertTrue(pull.contains("--ff-only"))
        assertEquals("push", LanGitHandler.syncCommand("push").last())
        assertFalse(LanGitHandler.syncCommand("push").contains("--ff-only"))
    }

    @Test
    fun dicaDePullLocalizadaEmFalha() {
        val diverged = "fatal: Not possible to fast-forward, aborting."
        assertEquals(R.string.remote_pull_diverged, LanGitHandler.syncHintRes("pull", 1, diverged))
        assertEquals(R.string.remote_pull_dirty, LanGitHandler.syncHintRes("pull", 1, "error: The following untracked working tree files would be overwritten"))
        assertEquals(null, LanGitHandler.syncHintRes("push", 1, diverged))
        assertEquals(R.string.clone_hint_auth, LanGitHandler.syncHintRes("push", 1, "fatal: could not read Username"))
        assertEquals(null, LanGitHandler.syncHintRes("pull", 0, diverged))

        val response = LanGitHandler.syncResponse(Git.Result(1, diverged), "Peça merge")
        assertEquals(false, response.getBoolean("ok"))
        assertEquals("Peça merge\n\n$diverged", response.getString("output"))
    }

    @Test
    fun commitMostraOrientacaoQuandoFaltaIdentidade() {
        val missing = Git.Result(1, "Author identity unknown\n\nPlease tell me who you are.\n")
        val response = LanGitHandler.commitResponse(missing, "Configure nome e e-mail")
        assertEquals(false, response.getBoolean("ok"))
        assertEquals(true, response.getBoolean("identityMissing"))
        assertTrue(response.getString("output").startsWith("Configure nome e e-mail\n\n"))
        assertTrue(response.getString("output").contains("Please tell me who you are"))

        val ok = LanGitHandler.commitResponse(Git.Result(0, "", false), "Configure nome e e-mail")
        assertEquals(true, ok.getBoolean("ok"))
        assertEquals(false, ok.getBoolean("identityMissing"))
        assertEquals("", ok.getString("output"))
    }

    @Test
    fun statusCortadoDescartaAUltimaEntrada() {
        val cut = Git.Result(1, " M a.txt\u0000?? b", cut = true)
        assertEquals(listOf("a.txt"), LanGitHandler.statusChanges(cut).map { it.path })
        val whole = Git.Result(1, " M a.txt\u0000?? b.txt\u0000", cut = false)
        assertEquals(listOf("a.txt", "b.txt"), LanGitHandler.statusChanges(whole).map { it.path })
        val empty = Git.Result(1, "", cut = true)
        assertEquals(emptyList<String>(), LanGitHandler.statusChanges(empty).map { it.path })
    }
}
