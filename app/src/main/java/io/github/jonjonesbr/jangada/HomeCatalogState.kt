package io.github.jonjonesbr.jangada

import io.github.jonjonesbr.jangada.agents.Versions
import java.util.Locale

/**
 * Lógica pura da lista de agentes da tela inicial: leitura da detecção, junção com o cache,
 * visibilidade/ordem dos cartões, necessidade de atualização e formatação de tamanho.
 */
internal object HomeCatalogState {

    const val FOUND_PREFIX = "JANGADA_FOUND "
    const val FOUND_END = "JANGADA_FOUND_END"
    const val VERSION_PREFIX = "JANGADA_VERSION "
    const val SIZE_PREFIX = "JANGADA_SIZE "

    /** Sem fonte de versão (npm), só volta a sugerir atualização após uma semana. */
    const val UPDATE_QUIET_MS = 7L * 24 * 60 * 60 * 1000

    /** Resultado bruto da leitura do script de detecção do Debian. */
    data class DetectionOutput(
        val found: Set<String>,
        val complete: Boolean,
        val versions: Map<String, String>,
        val sizes: Map<String, Long>,
    )

    /** Resultado final após combinar a rodada atual com versões e tamanhos guardados. */
    data class MergedDetection(
        val installed: Set<String>,
        val versions: Map<String, String>,
        val sizes: Map<String, Long>,
    )

    /** Estado simplificado de uma tarefa de agente (sem depender do serviço Android). */
    enum class TaskStatus { RUNNING, OK, FAILED }

    /** Foto pura de uma tarefa de agente para decisões da lista e dos cartões. */
    data class TaskSnapshot(
        val status: TaskStatus,
        val cancelled: Boolean = false,
        val updating: Boolean = false,
        val uninstalling: Boolean = false,
    )

    /** Metadados mínimos de uma receita necessários para calcular atualizações. */
    data class AgentEntry(
        val id: String,
        val command: String,
        val hasNpm: Boolean,
    )

    /** Interpreta as linhas emitidas pelo script `AgentCatalog.detectScript`. */
    fun parseDetectionOutput(lines: Iterable<String>): DetectionOutput {
        val found = LinkedHashSet<String>()
        val versions = HashMap<String, String>()
        val sizes = HashMap<String, Long>()
        var complete = false
        for (line in lines) {
            when {
                line == FOUND_END -> complete = true
                line.startsWith(FOUND_PREFIX) -> {
                    val cmd = line.removePrefix(FOUND_PREFIX).trim()
                    if (cmd.isNotEmpty()) found += cmd
                }
                line.startsWith(SIZE_PREFIX) -> {
                    val parts = line.removePrefix(SIZE_PREFIX).trim().split(' ')
                    val cmd = parts.getOrNull(0)
                    val kb = parts.getOrNull(1)?.toLongOrNull()
                    if (!cmd.isNullOrEmpty() && kb != null) sizes[cmd] = kb
                }
                line.startsWith(VERSION_PREFIX) -> {
                    val rest = line.removePrefix(VERSION_PREFIX)
                    val command = rest.substringBefore(' ')
                    if (command.isNotEmpty()) {
                        Versions.parse(rest.substringAfter(' ', ""))?.let { versions[command] = it }
                    }
                }
            }
        }
        return DetectionOutput(found, complete, versions, sizes)
    }

    /**
     * Combina a detecção atual com versões e tamanhos anteriores: mantém apenas comandos ainda
     * encontrados e, numa rodada completa ([slow]), sobrescreve com os valores novos recebidos.
     */
    fun mergeDetection(
        slow: Boolean,
        parsed: DetectionOutput,
        cachedVersions: Map<String, String>,
        cachedSizes: Map<String, Long>,
    ): MergedDetection {
        val finalVersions = HashMap(cachedVersions).apply { keys.retainAll(parsed.found) }
        val finalSizes = HashMap(cachedSizes).apply { keys.retainAll(parsed.found) }
        if (slow) {
            finalVersions.putAll(parsed.versions)
            finalSizes.putAll(parsed.sizes)
        }
        return MergedDetection(
            installed = parsed.found.toSet(),
            versions = finalVersions,
            sizes = finalSizes,
        )
    }

    /** A rodada rápida achou comando novo ou a menos em relação à lista conhecida: pede nova sonda. */
    fun shouldReprobe(slow: Boolean, found: Set<String>, known: Set<String>?): Boolean =
        !slow && found != known

    /**
     * Mostra erro no cartão quando a tarefa falhou sem cancelamento nem fila, e trata-se de
     * desinstalação, atualização ou instalação de agente ainda não instalado.
     */
    fun showsTaskError(task: TaskSnapshot?, isInstalled: Boolean, queued: Boolean): Boolean =
        task != null &&
            task.status == TaskStatus.FAILED &&
            !task.cancelled &&
            !queued &&
            (task.uninstalling || task.updating || !isInstalled)

    /** Tarefa que pede cartão visível mesmo para agente não instalado (rodando, na fila ou erro). */
    fun needsAgentCard(
        id: String,
        installed: Boolean,
        task: TaskSnapshot?,
        queuedIds: Set<String>,
    ): Boolean {
        if (task?.status == TaskStatus.RUNNING) return true
        val queued = id in queuedIds
        return queued || showsTaskError(task, isInstalled = installed, queued = queued)
    }

    /**
     * Ids dos agentes que devem aparecer na lista principal: instalados primeiro e, depois, os não
     * instalados com tarefa ativa/fila/erro (preservando a ordem do catálogo em cada grupo).
     * Sem detecção prévia ou sem nenhum instalado, cai para a lista completa do catálogo.
     */
    fun listedAgentIds(
        catalogIds: List<String>,
        installed: Set<String>?,
        tasks: Map<String, TaskSnapshot>,
        queuedIds: Set<String>,
    ): List<String> {
        if (installed.isNullOrEmpty()) return catalogIds
        val filtered = catalogIds.filter { id ->
            id in installed || needsAgentCard(id, installed = false, task = tasks[id], queuedIds = queuedIds)
        }
        return filtered.sortedBy { if (it in installed) 0 else 1 }
    }

    /**
     * Indica se um agente deve oferecer atualização: para receitas npm, compara via [Versions.isNewer];
     * sem fonte de versão, respeita o intervalo silencioso de [UPDATE_QUIET_MS] (7 dias).
     */
    fun needsUpdate(
        isInstalled: Boolean,
        hasNpm: Boolean,
        installedVersion: String?,
        latestVersion: String?,
        updatedAtMs: Long,
        nowMs: Long,
    ): Boolean {
        if (!isInstalled) return false
        if (hasNpm) {
            if (installedVersion == null || latestVersion == null) return false
            return Versions.isNewer(latestVersion, installedVersion)
        }
        return nowMs - updatedAtMs > UPDATE_QUIET_MS
    }

    /** Lista os ids dos agentes elegíveis para atualização na ordem do catálogo. */
    fun updatableAgentIds(
        catalog: List<AgentEntry>,
        installedIds: Set<String>?,
        deviceSupported: Boolean,
        tasks: Map<String, TaskSnapshot>,
        queuedIds: Set<String>,
        installedVersionsById: Map<String, String>,
        latestVersionsById: Map<String, String>,
        updatedAtById: Map<String, Long>,
        nowMs: Long,
        excludeQueued: Boolean = false,
    ): List<String> {
        if (installedIds == null || !deviceSupported) return emptyList()
        return catalog.mapNotNull { agent ->
            val isInstalled = agent.id in installedIds
            val running = tasks[agent.id]?.status == TaskStatus.RUNNING
            val queued = agent.id in queuedIds
            if (isInstalled &&
                !running &&
                (!excludeQueued || !queued) &&
                needsUpdate(
                    isInstalled = true,
                    hasNpm = agent.hasNpm,
                    installedVersion = installedVersionsById[agent.id],
                    latestVersion = latestVersionsById[agent.id],
                    updatedAtMs = updatedAtById[agent.id] ?: 0L,
                    nowMs = nowMs,
                )
            ) {
                agent.id
            } else {
                null
            }
        }
    }

    /** Formata o tamanho em KB do agente para exibição no cartão ("X MB" ou "X.Y GB"). */
    fun formatSize(kb: Long, locale: Locale = Locale.getDefault()): String =
        if (kb >= 1024L * 1024L) String.format(locale, "%.1f GB", kb / 1048576.0)
        else "${(kb + 512L) / 1024L} MB"
}
