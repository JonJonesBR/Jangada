package io.github.jonjonesbr.jangada

import io.github.jonjonesbr.jangada.HomeCatalogState.TaskStatus
import io.github.jonjonesbr.jangada.HomeJobsState.CleanupBlocker
import io.github.jonjonesbr.jangada.HomeJobsState.TaskMarkSnapshot
import io.github.jonjonesbr.jangada.chat.ChatState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeJobsStateTest {

    @Test
    fun jobRank_priorizaWaitingEPermissaoAntesDosDemais() {
        assertEquals(0, HomeJobsState.jobRank(ChatState.WAITING, waitingPermission = false))
        assertEquals(0, HomeJobsState.jobRank(ChatState.WORKING, waitingPermission = true))
        assertEquals(1, HomeJobsState.jobRank(ChatState.WORKING, waitingPermission = false))
        assertEquals(2, HomeJobsState.jobRank(ChatState.READY, waitingPermission = false))
        assertEquals(3, HomeJobsState.jobRank(ChatState.ASLEEP, waitingPermission = false))
        assertEquals(4, HomeJobsState.jobRank(ChatState.STOPPED, waitingPermission = false))
    }

    @Test
    fun orderedJobs_preservaOrdemRelativaDentroDaMesmaPrioridade() {
        data class Job(val id: String, val state: ChatState, val perm: Boolean = false)

        val jobs = listOf(
            Job("stopped-1", ChatState.STOPPED),
            Job("ready-1", ChatState.READY),
            Job("working-1", ChatState.WORKING),
            Job("waiting-1", ChatState.WAITING),
            Job("ready-2", ChatState.READY),
            Job("working-perm", ChatState.WORKING, perm = true),
            Job("asleep-1", ChatState.ASLEEP),
        )

        val ordered = HomeJobsState.orderedJobs(
            jobs = jobs,
            stateOf = { it.state },
            waitingPermissionOf = { it.perm || it.state == ChatState.WAITING },
        )

        assertEquals(
            listOf("waiting-1", "working-perm", "working-1", "ready-1", "ready-2", "asleep-1", "stopped-1"),
            ordered.map { it.first.id },
        )
    }

    @Test
    fun inFilter_terminalNuncaEntraEmWaiting() {
        assertTrue(HomeJobsState.inFilter(JobFilter.All, isTerminal = false, waitingPermission = false, folder = "a"))
        assertTrue(HomeJobsState.inFilter(JobFilter.All, isTerminal = true, waitingPermission = false, folder = ""))

        assertTrue(HomeJobsState.inFilter(JobFilter.Waiting, isTerminal = false, waitingPermission = true, folder = "a"))
        assertFalse(HomeJobsState.inFilter(JobFilter.Waiting, isTerminal = false, waitingPermission = false, folder = "a"))
        assertFalse(HomeJobsState.inFilter(JobFilter.Waiting, isTerminal = true, waitingPermission = true, folder = "a"))

        assertTrue(HomeJobsState.inFilter(JobFilter.Folder("app"), isTerminal = true, waitingPermission = false, folder = "app"))
        assertTrue(HomeJobsState.inFilter(JobFilter.Folder(""), isTerminal = false, waitingPermission = false, folder = ""))
        assertFalse(HomeJobsState.inFilter(JobFilter.Folder("app"), isTerminal = false, waitingPermission = true, folder = "outro"))
    }

    @Test
    fun resolveActiveFilter_voltaParaAllComMenosDe4LinhasOuPastaAusente() {
        val folders = setOf("", "jangada")

        assertEquals(JobFilter.All, HomeJobsState.resolveActiveFilter(JobFilter.Waiting, totalRows = 3, availableFolders = folders))
        assertEquals(JobFilter.All, HomeJobsState.resolveActiveFilter(JobFilter.Folder("jangada"), totalRows = 3, availableFolders = folders))

        assertEquals(JobFilter.Waiting, HomeJobsState.resolveActiveFilter(JobFilter.Waiting, totalRows = 4, availableFolders = folders))
        assertEquals(JobFilter.Folder("jangada"), HomeJobsState.resolveActiveFilter(JobFilter.Folder("jangada"), totalRows = 4, availableFolders = folders))
        assertEquals(JobFilter.All, HomeJobsState.resolveActiveFilter(JobFilter.Folder("removida"), totalRows = 4, availableFolders = folders))
    }

    @Test
    fun taskStatesChanged_detectaFilaInstanciaEstadoECancelamento() {
        val taskA = Any()
        val taskA2 = Any()
        val base = mapOf("claude" to TaskMarkSnapshot(taskA, TaskStatus.RUNNING, cancelled = false))

        assertFalse(HomeJobsState.taskStatesChanged(base, base, setOf("codex"), setOf("codex")))
        assertTrue(HomeJobsState.taskStatesChanged(base, base, setOf("codex", "agy"), setOf("codex")))
        assertTrue(HomeJobsState.taskStatesChanged(base + ("agy" to TaskMarkSnapshot(Any(), TaskStatus.OK, false)), base, emptySet(), emptySet()))
        assertTrue(HomeJobsState.taskStatesChanged(mapOf("claude" to TaskMarkSnapshot(taskA, TaskStatus.OK, false)), base, emptySet(), emptySet()))
        assertTrue(HomeJobsState.taskStatesChanged(mapOf("claude" to TaskMarkSnapshot(taskA, TaskStatus.RUNNING, true)), base, emptySet(), emptySet()))
        assertTrue(HomeJobsState.taskStatesChanged(mapOf("claude" to TaskMarkSnapshot(taskA2, TaskStatus.RUNNING, false)), base, emptySet(), emptySet()))
    }

    @Test
    fun selectCleanupBlocker_priorizaTarefaRodandoDepoisFila() {
        assertNull(HomeJobsState.selectCleanupBlocker(null, emptyList()))
        assertNull(HomeJobsState.selectCleanupBlocker("", listOf("")))
        assertEquals(
            CleanupBlocker("claude-code", fromQueue = false),
            HomeJobsState.selectCleanupBlocker("claude-code", listOf("codex", "antigravity")),
        )
        assertEquals(
            CleanupBlocker("codex", fromQueue = true),
            HomeJobsState.selectCleanupBlocker(null, listOf("codex", "antigravity")),
        )
    }

    @Test
    fun canCleanCaches_exigeServicoSemBloqueioNemLimpezaEmCurso() {
        assertTrue(HomeJobsState.canCleanCaches(hasBlocker = false, cleaning = false, serviceBound = true))
        assertFalse(HomeJobsState.canCleanCaches(hasBlocker = true, cleaning = false, serviceBound = true))
        assertFalse(HomeJobsState.canCleanCaches(hasBlocker = false, cleaning = true, serviceBound = true))
        assertFalse(HomeJobsState.canCleanCaches(hasBlocker = false, cleaning = false, serviceBound = false))
    }

    @Test
    fun isLowSpace_limiarDe1GiB() {
        val oneGiB = HomeJobsState.LOW_SPACE_BYTES
        assertTrue(HomeJobsState.isLowSpace(0L))
        assertTrue(HomeJobsState.isLowSpace(oneGiB - 1L))
        assertFalse(HomeJobsState.isLowSpace(oneGiB))
        assertFalse(HomeJobsState.isLowSpace(oneGiB + 1024L))
    }
}
