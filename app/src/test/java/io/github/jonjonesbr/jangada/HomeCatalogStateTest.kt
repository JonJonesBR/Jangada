package io.github.jonjonesbr.jangada

import io.github.jonjonesbr.jangada.HomeCatalogState.AgentEntry
import io.github.jonjonesbr.jangada.HomeCatalogState.DetectionOutput
import io.github.jonjonesbr.jangada.HomeCatalogState.TaskSnapshot
import io.github.jonjonesbr.jangada.HomeCatalogState.TaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class HomeCatalogStateTest {

    @Test
    fun parseDetectionOutput_vazio() {
        val parsed = HomeCatalogState.parseDetectionOutput(emptyList())

        assertEquals(emptySet<String>(), parsed.found)
        assertFalse(parsed.complete)
        assertEquals(emptyMap<String, String>(), parsed.versions)
        assertEquals(emptyMap<String, Long>(), parsed.sizes)
    }

    @Test
    fun parseDetectionOutput_completoEComLinhasInvalidas() {
        val lines = listOf(
            "ruído inicial",
            "JANGADA_FOUND claude",
            "JANGADA_FOUND   ",
            "JANGADA_FOUND codex",
            "JANGADA_FOUND_END",
            "JANGADA_VERSION claude 2.1.312 (Claude Code)",
            "JANGADA_VERSION codex sem-numero",
            "JANGADA_SIZE claude 102400",
            "JANGADA_SIZE codex invalido",
        )

        val parsed = HomeCatalogState.parseDetectionOutput(lines)

        assertEquals(setOf("claude", "codex"), parsed.found)
        assertTrue(parsed.complete)
        assertEquals(mapOf("claude" to "2.1.312"), parsed.versions)
        assertEquals(mapOf("claude" to 102400L), parsed.sizes)
    }

    @Test
    fun parseDetectionOutput_semMarcaFinalFicaIncompleto() {
        val parsed = HomeCatalogState.parseDetectionOutput(listOf("JANGADA_FOUND agy"))

        assertEquals(setOf("agy"), parsed.found)
        assertFalse(parsed.complete)
    }

    @Test
    fun mergeDetection_rapidaRetemApenasInstaladosEMantemCache() {
        val parsed = DetectionOutput(
            found = setOf("claude"),
            complete = true,
            versions = mapOf("claude" to "9.9.9"),
            sizes = mapOf("claude" to 999L),
        )

        val merged = HomeCatalogState.mergeDetection(
            slow = false,
            parsed = parsed,
            cachedVersions = mapOf("claude" to "2.1.0", "codex" to "1.0.0"),
            cachedSizes = mapOf("claude" to 500L, "codex" to 800L),
        )

        assertEquals(setOf("claude"), merged.installed)
        assertEquals(mapOf("claude" to "2.1.0"), merged.versions)
        assertEquals(mapOf("claude" to 500L), merged.sizes)
    }

    @Test
    fun mergeDetection_lentaAtualizaComNovosValoresEPreservaSemResposta() {
        val parsed = DetectionOutput(
            found = setOf("claude", "codex"),
            complete = true,
            versions = mapOf("claude" to "2.2.0"),
            sizes = mapOf("codex" to 2048L),
        )

        val merged = HomeCatalogState.mergeDetection(
            slow = true,
            parsed = parsed,
            cachedVersions = mapOf("claude" to "2.1.0", "codex" to "1.0.0", "agy" to "1.5.0"),
            cachedSizes = mapOf("claude" to 500L, "agy" to 900L),
        )

        assertEquals(setOf("claude", "codex"), merged.installed)
        assertEquals(mapOf("claude" to "2.2.0", "codex" to "1.0.0"), merged.versions)
        assertEquals(mapOf("claude" to 500L, "codex" to 2048L), merged.sizes)
    }

    @Test
    fun shouldReprobe_soQuandoRapidaEDiferenteDoConhecido() {
        assertFalse(HomeCatalogState.shouldReprobe(slow = true, found = setOf("claude"), known = emptySet()))
        assertFalse(HomeCatalogState.shouldReprobe(slow = false, found = setOf("claude"), known = setOf("claude")))
        assertTrue(HomeCatalogState.shouldReprobe(slow = false, found = setOf("claude"), known = null))
        assertTrue(HomeCatalogState.shouldReprobe(slow = false, found = setOf("claude", "codex"), known = setOf("claude")))
        assertTrue(HomeCatalogState.shouldReprobe(slow = false, found = emptySet(), known = setOf("claude")))
    }

    @Test
    fun showsTaskError_respeitaCanceladaFilaETipoDeTarefa() {
        assertFalse(HomeCatalogState.showsTaskError(null, isInstalled = false, queued = false))
        assertFalse(HomeCatalogState.showsTaskError(TaskSnapshot(TaskStatus.RUNNING), isInstalled = false, queued = false))
        assertFalse(HomeCatalogState.showsTaskError(TaskSnapshot(TaskStatus.OK), isInstalled = false, queued = false))
        assertFalse(HomeCatalogState.showsTaskError(TaskSnapshot(TaskStatus.FAILED, cancelled = true), isInstalled = false, queued = false))
        assertFalse(HomeCatalogState.showsTaskError(TaskSnapshot(TaskStatus.FAILED), isInstalled = false, queued = true))
        // Instalação falhou mas comando já está instalado: não mostra erro de instalação
        assertFalse(HomeCatalogState.showsTaskError(TaskSnapshot(TaskStatus.FAILED), isInstalled = true, queued = false))

        assertTrue(HomeCatalogState.showsTaskError(TaskSnapshot(TaskStatus.FAILED), isInstalled = false, queued = false))
        assertTrue(HomeCatalogState.showsTaskError(TaskSnapshot(TaskStatus.FAILED, updating = true), isInstalled = true, queued = false))
        assertTrue(HomeCatalogState.showsTaskError(TaskSnapshot(TaskStatus.FAILED, uninstalling = true), isInstalled = true, queued = false))
    }

    @Test
    fun needsAgentCard_incluiRodandoNaFilaOuComErroVisivel() {
        assertTrue(HomeCatalogState.needsAgentCard("codex", installed = false, task = TaskSnapshot(TaskStatus.RUNNING), queuedIds = emptySet()))
        assertTrue(HomeCatalogState.needsAgentCard("codex", installed = false, task = null, queuedIds = setOf("codex")))
        assertTrue(HomeCatalogState.needsAgentCard("codex", installed = false, task = TaskSnapshot(TaskStatus.FAILED), queuedIds = emptySet()))
        assertFalse(HomeCatalogState.needsAgentCard("codex", installed = false, task = TaskSnapshot(TaskStatus.FAILED, cancelled = true), queuedIds = emptySet()))
        assertFalse(HomeCatalogState.needsAgentCard("codex", installed = false, task = TaskSnapshot(TaskStatus.OK), queuedIds = emptySet()))
    }

    @Test
    fun listedAgentIds_fallbackParaListaCompletaQuandoNadaInstalado() {
        val catalog = listOf("claude-code", "codex", "antigravity")

        assertEquals(catalog, HomeCatalogState.listedAgentIds(catalog, installed = null, tasks = emptyMap(), queuedIds = emptySet()))
        assertEquals(catalog, HomeCatalogState.listedAgentIds(catalog, installed = emptySet(), tasks = emptyMap(), queuedIds = emptySet()))
    }

    @Test
    fun listedAgentIds_instaladosPrimeiroEPreservaOrdemDoCatalogo() {
        val catalog = listOf("claude-code", "codex", "antigravity", "command-code", "freebuff")
        val tasks = mapOf(
            "claude-code" to TaskSnapshot(TaskStatus.RUNNING),
            "command-code" to TaskSnapshot(TaskStatus.FAILED),
        )
        val queued = setOf("freebuff")

        val listed = HomeCatalogState.listedAgentIds(
            catalogIds = catalog,
            installed = setOf("codex", "antigravity"),
            tasks = tasks,
            queuedIds = queued,
        )

        // Instalados primeiro (codex, antigravity) na ordem do catálogo;
        // depois os não instalados com tarefa ativa/erro/fila (claude-code, command-code, freebuff).
        assertEquals(listOf("codex", "antigravity", "claude-code", "command-code", "freebuff"), listed)
    }

    @Test
    fun needsUpdate_npmESemFonte() {
        val dayMs = 24L * 60 * 60 * 1000
        val now = 100L * dayMs

        assertFalse(HomeCatalogState.needsUpdate(isInstalled = false, hasNpm = true, "1.0.0", "2.0.0", 0L, now))
        assertFalse(HomeCatalogState.needsUpdate(isInstalled = true, hasNpm = true, null, "2.0.0", 0L, now))
        assertFalse(HomeCatalogState.needsUpdate(isInstalled = true, hasNpm = true, "1.0.0", null, 0L, now))
        assertFalse(HomeCatalogState.needsUpdate(isInstalled = true, hasNpm = true, "2.0.0", "2.0.0", 0L, now))
        assertFalse(HomeCatalogState.needsUpdate(isInstalled = true, hasNpm = true, "2.1.0", "2.0.0", 0L, now))
        assertTrue(HomeCatalogState.needsUpdate(isInstalled = true, hasNpm = true, "1.9.9", "2.0.0", 0L, now))

        // Sem npm: 7 dias exatos ainda não pede atualização; passou de 7 dias, pede
        assertFalse(HomeCatalogState.needsUpdate(isInstalled = true, hasNpm = false, null, null, now - HomeCatalogState.UPDATE_QUIET_MS, now))
        assertTrue(HomeCatalogState.needsUpdate(isInstalled = true, hasNpm = false, null, null, now - HomeCatalogState.UPDATE_QUIET_MS - 1L, now))
        assertTrue(HomeCatalogState.needsUpdate(isInstalled = true, hasNpm = false, null, null, 0L, now))
    }

    @Test
    fun updatableAgentIds_filtraSuporteRodandoEFila() {
        val catalog = listOf(
            AgentEntry("claude-code", "claude", hasNpm = true),
            AgentEntry("codex", "codex", hasNpm = true),
            AgentEntry("freebuff", "freebuff", hasNpm = false),
        )
        val installed = setOf("claude-code", "codex", "freebuff")
        val tasks = mapOf("codex" to TaskSnapshot(TaskStatus.RUNNING))
        val queued = setOf("freebuff")
        val now = 10L * HomeCatalogState.UPDATE_QUIET_MS

        assertEquals(
            emptyList<String>(),
            HomeCatalogState.updatableAgentIds(
                catalog = catalog,
                installedIds = installed,
                deviceSupported = false,
                tasks = emptyMap(),
                queuedIds = emptySet(),
                installedVersionsById = mapOf("claude-code" to "1.0.0"),
                latestVersionsById = mapOf("claude-code" to "2.0.0"),
                updatedAtById = emptyMap(),
                nowMs = now,
            ),
        )

        assertEquals(
            listOf("claude-code", "freebuff"),
            HomeCatalogState.updatableAgentIds(
                catalog = catalog,
                installedIds = installed,
                deviceSupported = true,
                tasks = tasks,
                queuedIds = queued,
                installedVersionsById = mapOf("claude-code" to "1.0.0", "codex" to "1.0.0"),
                latestVersionsById = mapOf("claude-code" to "2.0.0", "codex" to "2.0.0"),
                updatedAtById = mapOf("freebuff" to 0L),
                nowMs = now,
                excludeQueued = false,
            ),
        )

        assertEquals(
            listOf("claude-code"),
            HomeCatalogState.updatableAgentIds(
                catalog = catalog,
                installedIds = installed,
                deviceSupported = true,
                tasks = tasks,
                queuedIds = queued,
                installedVersionsById = mapOf("claude-code" to "1.0.0", "codex" to "1.0.0"),
                latestVersionsById = mapOf("claude-code" to "2.0.0", "codex" to "2.0.0"),
                updatedAtById = mapOf("freebuff" to 0L),
                nowMs = now,
                excludeQueued = true,
            ),
        )
    }

    @Test
    fun formatSize_mbEGb() {
        assertEquals("0 MB", HomeCatalogState.formatSize(0L, Locale.US))
        assertEquals("0 MB", HomeCatalogState.formatSize(511L, Locale.US))
        assertEquals("1 MB", HomeCatalogState.formatSize(512L, Locale.US))
        assertEquals("100 MB", HomeCatalogState.formatSize(102400L, Locale.US))
        assertEquals("1.0 GB", HomeCatalogState.formatSize(1024L * 1024L, Locale.US))
        assertEquals("1.5 GB", HomeCatalogState.formatSize(1536L * 1024L, Locale.US))
    }
}
