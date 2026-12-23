package io.github.jonjonesbr.jangada.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BranchesTest {
    private val s = '\u001f'

    @Test
    fun leAsBranchesEMarcaAAbertaEmOutraCopia() {
        val output = "main$s*$s/root/projetos/app${s}Primeiro\nmelhoria$s $s/root/projetos/app-copia${s}Ideia\nvelha$s $s$s\n\n"
        assertEquals(
            listOf(
                Branches.Branch("main", current = true, elsewhere = false, subject = "Primeiro"),
                Branches.Branch("melhoria", current = false, elsewhere = true, subject = "Ideia"),
                Branches.Branch("velha", current = false, elsewhere = false, subject = ""),
            ),
            Branches.parseBranches(output),
        )
    }

    @Test
    fun leOHistoricoEIgnoraAvisos() {
        val output = "warning: algo\nabc123${s}1700000000${s}Ana${s}Corrige a tela\n"
        assertEquals(listOf(Branches.Commit("abc123", 1_700_000_000_000, "Ana", "Corrige a tela")), Branches.parseLog(output))
    }

    @Test
    fun nomesDeBranch() {
        listOf("melhoria", "feature/tela-nova", "v1.2", "correção").forEach { assertTrue(it, Branches.validName(it)) }
        listOf("", "-d", "a b", "a..b", "a/", "/a", "a//b", ".a", "a/.b", "a.lock", "a.", "a~1", "a^", "a:b", "a?", "a*", "a[", "a\\b", "@", "a@{b", "HEAD")
            .forEach { assertFalse(it, Branches.validName(it)) }
    }
}
