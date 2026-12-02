package io.github.jonjonesbr.jangada

import io.github.jonjonesbr.jangada.chat.ChatState

/** Filtro da lista de trabalhos na tela inicial: todos, esperando você ou uma pasta específica. */
internal sealed class JobFilter {
    object All : JobFilter()
    object Waiting : JobFilter()
    data class Folder(val folder: String) : JobFilter()
}

/**
 * Lógica pura da seção de trabalhos em andamento, comparação de tarefas e regras do painel de
 * espaço/limpeza na tela inicial.
 */
internal object HomeJobsState {

    /** Quantidade mínima de linhas (trabalhos + terminais) para exibir a fileira de filtros. */
    const val FILTER_MIN_ROWS = 4

    /** Abaixo de 1 GiB livre no armazenamento, o aviso de espaço aparece em destaque. */
    const val LOW_SPACE_BYTES = 1_073_741_824L

    /** Foto pura de uma tarefa desenhada nos cartões, para detectar mudanças sem redesenhar à toa. */
    data class TaskMarkSnapshot(
        val token: Any,
        val status: HomeCatalogState.TaskStatus,
        val cancelled: Boolean,
    )

    /** Tarefa que impede a limpeza de caches agora (rodando tem prioridade sobre a fila). */
    data class CleanupBlocker(
        val agentId: String,
        val fromQueue: Boolean,
    )

    /** Prioridade do estado na lista de trabalhos (menor = mais no topo). */
    fun jobRank(state: ChatState, waitingPermission: Boolean = false): Int = when {
        waitingPermission || state == ChatState.WAITING -> 0
        state == ChatState.WORKING -> 1
        state == ChatState.READY -> 2
        state == ChatState.ASLEEP -> 3
        else -> 4
    }

    /** Ordena trabalhos por prioridade preservando a ordem relativa dentro de cada grupo. */
    fun <T> orderedJobs(
        jobs: List<T>,
        stateOf: (T) -> ChatState,
        waitingPermissionOf: (T) -> Boolean = { stateOf(it) == ChatState.WAITING },
    ): List<Pair<T, ChatState>> =
        jobs.map { it to stateOf(it) }
            .sortedBy { (item, state) -> jobRank(state, waitingPermissionOf(item)) }

    /** Decide se uma linha entra no filtro ativo; terminais nunca entram em [JobFilter.Waiting]. */
    fun inFilter(
        filter: JobFilter,
        isTerminal: Boolean,
        waitingPermission: Boolean,
        folder: String,
    ): Boolean = when (filter) {
        JobFilter.All -> true
        JobFilter.Waiting -> !isTerminal && waitingPermission
        is JobFilter.Folder -> folder == filter.folder
    }

    /**
     * Resolve o filtro ativo: volta para [JobFilter.All] quando há menos de [FILTER_MIN_ROWS] linhas
     * ou quando a pasta filtrada não está mais presente.
     */
    fun resolveActiveFilter(
        current: JobFilter,
        totalRows: Int,
        availableFolders: Set<String>,
    ): JobFilter {
        if (totalRows < FILTER_MIN_ROWS) return JobFilter.All
        if (current is JobFilter.Folder && current.folder !in availableFolders) return JobFilter.All
        return current
    }

    /** Indica se fila ou tarefas mudaram em relação ao último desenho dos cartões. */
    fun taskStatesChanged(
        currentTasks: Map<String, TaskMarkSnapshot>,
        drawnTasks: Map<String, TaskMarkSnapshot>,
        currentQueue: Set<String>,
        drawnQueue: Set<String>,
    ): Boolean {
        if (currentQueue != drawnQueue) return true
        if (currentTasks.size != drawnTasks.size) return true
        for ((id, current) in currentTasks) {
            val drawn = drawnTasks[id] ?: return true
            if (drawn != current) return true
        }
        return false
    }

    /** Seleciona o bloqueio da limpeza: tarefa rodando primeiro; sem ela, a primeira da fila. */
    fun selectCleanupBlocker(
        runningAgentId: String?,
        queuedAgentIds: List<String>,
    ): CleanupBlocker? = when {
        !runningAgentId.isNullOrEmpty() -> CleanupBlocker(runningAgentId, fromQueue = false)
        else -> queuedAgentIds.firstOrNull { it.isNotEmpty() }?.let { CleanupBlocker(it, fromQueue = true) }
    }

    /** Só permite limpar caches com o serviço ligado, sem limpeza rodando e sem tarefa bloqueando. */
    fun canCleanCaches(
        hasBlocker: Boolean,
        cleaning: Boolean,
        serviceBound: Boolean,
    ): Boolean = serviceBound && !hasBlocker && !cleaning

    /** Indica se o espaço livre no celular está abaixo de 1 GiB. */
    fun isLowSpace(freeBytes: Long): Boolean = freeBytes < LOW_SPACE_BYTES
}
