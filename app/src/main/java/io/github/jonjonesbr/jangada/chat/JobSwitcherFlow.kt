package io.github.jonjonesbr.jangada.chat

import android.app.Dialog
import android.text.format.Formatter
import android.widget.Toast
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.MemoryPolicy
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.jobMemoryText
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.linux.Worktrees
import io.github.jonjonesbr.jangada.stateText
import io.github.jonjonesbr.jangada.ui.Sheet
import io.github.jonjonesbr.jangada.ui.askCloneRepo
import io.github.jonjonesbr.jangada.ui.askNewProject
import io.github.jonjonesbr.jangada.ui.askWorktreeName
import io.github.jonjonesbr.jangada.ui.showCloneFailure
import io.github.jonjonesbr.jangada.ui.showCloneProgress
import io.github.jonjonesbr.jangada.AppExecutors

/**
 * Troca de trabalhos e pastas da [ChatActivity], controle de vagas/memória ([withRoom]) e
 * criação de projeto, clone e worktree. Fica fora da tela para enxugar a activity.
 */
internal class JobSwitcherFlow(private val activity: ChatActivity) {
    /** Os recursos e o estado ficam com a tela; lidos a cada uso. */
    private val linux: LinuxEnv get() = activity.linux
    private val service get() = activity.service
    private val engine get() = activity.engine
    private val folder get() = activity.folder
    private val agentId get() = activity.agentId
    private val chatKey get() = activity.chatKey

    private val agentNames by lazy { AgentCatalog.load(activity).associate { it.id to it.name } }

    /** Diálogo "já há agentes demais" aberto (evita abrir dois). */
    private var jobsFullDialog: Dialog? = null
    /** Painel de pouca memória aberto (evita abrir dois). */
    private var memoryLowDialog: Dialog? = null
    /** Evita abrir dois painéis de trabalhos ao tocar duas vezes enquanto o uso de memória é lido. */
    private var loadingJobs = false
    private var jobsGen = 0

    private fun getString(id: Int) = activity.getString(id)

    private fun getString(id: Int, vararg args: Any) = activity.getString(id, *args)

    /** Fecha diálogos de vaga/memória e cancela leitura pendente de trabalhos quando a tela para. */
    fun onStop() {
        jobsFullDialog?.dismiss()
        jobsFullDialog = null
        memoryLowDialog?.dismiss()
        memoryLowDialog = null
        cancelLoading()
    }

    /** Descarta leitura de memória de trabalhos em andamento ao desconectar do serviço. */
    fun cancelLoading() {
        loadingJobs = false
        jobsGen++
    }

    /**
     * Roda [open] se este trabalho pode abrir. Um par que já tem chat sempre pode; um novo
     * precisa de vaga (um agente parado pode dormir para liberá-la). Sem vaga, mostra os
     * trabalhos abertos para dormir ou fechar um antes. Com vaga, um agente novo ainda confere
     * a memória do celular (ver [checkMemory]).
     */
    fun withRoom(svc: TerminalService, open: () -> Unit) {
        val epoch = activity.lifecycleEpoch
        val guardedOpen = {
            if (activity.started && service === svc && activity.lifecycleEpoch == epoch && !activity.isFinishing && !activity.isDestroyed) {
                if (svc.folderBusy(folder)) {
                    Toast.makeText(activity, R.string.projects_folder_busy, Toast.LENGTH_LONG).show()
                    activity.finish()
                } else {
                    open()
                }
            }
        }
        // A pasta do trabalho isolado está saindo: nenhum chat novo nela.
        if (activity.worktrees.removing) return
        // Par rodando é substituído (não soma) e par dormindo só acorda: nenhum deles sobe agente novo.
        val existing = svc.chat(agentId, folder)
        val startsNew = existing?.running != true && existing?.asleep != true
        // Sem vaga, um parado dorme para liberá-la (freeSlotFor): troca um por outro, sem somar
        // agente, como ao escolher na lista de [showJobsFull]. Aí a memória não é conferida.
        val hadRoom = svc.canOpenChat(agentId, folder)
        when {
            !svc.makeRoomFor(agentId, folder) -> showJobsFull(svc, guardedOpen)
            startsNew && hadRoom -> checkMemory(svc, guardedOpen)
            else -> guardedOpen()
        }
    }

    /**
     * Confere a memória antes de subir um agente novo. Com folga e memória de sobra para o pico que o
     * agente costuma usar (ou sem histórico dele), abre direto; senão mostra o painel de [showMemoryLow]
     * e o usuário decide.
     */
    private fun checkMemory(svc: TerminalService, open: () -> Unit) {
        val info = svc.memoryWatch.memoryInfo()
        val usable = (info.availMem - info.threshold).coerceAtLeast(0L)
        val peak = svc.memoryWatch.peaks.typicalBytes(agentId)
        val level = MemoryPolicy.level(info.availMem, info.threshold, info.lowMemory)
        if (level == MemoryPolicy.Level.OK && (peak == null || usable >= peak)) {
            open()
            return
        }
        val size = { bytes: Long -> Formatter.formatShortFileSize(activity, bytes) }
        // O texto do pico só quando é ele que não cabe; com o pico cabendo e o nível apertado, o aviso geral.
        val message = if (peak != null && usable < peak) {
            getString(R.string.memory_low_text_peak, size(usable), agentNameOf(agentId), size(peak))
        } else {
            getString(R.string.memory_low_text, size(info.availMem))
        }
        showMemoryLow(svc, message, open)
    }

    /**
     * Painel de pouca memória: pôr os parados para dormir e abrir (só aparece se há quem dorme), ou
     * abrir mesmo assim. Cancelar sai desta tela se ela não tem conversa para mostrar.
     */
    private fun showMemoryLow(svc: TerminalService, message: String, open: () -> Unit) {
        if (memoryLowDialog?.isShowing == true) return
        val rows = mutableListOf<Sheet.Row>()
        if (svc.memoryWatch.idleCandidates(chatKey) > 0) {
            rows += Sheet.Row(
                title = getString(R.string.memory_low_sleep_open),
                description = getString(R.string.memory_low_sleep_open_desc),
            ) {
                svc.memoryWatch.sleepIdleNow(chatKey)
                if (!activity.isDestroyed) open()
            }
        }
        rows += Sheet.Row(
            title = getString(R.string.memory_low_open),
            description = getString(R.string.memory_low_open_desc),
        ) {
            if (!activity.isDestroyed) open()
        }
        val dialogEpoch = activity.lifecycleEpoch
        memoryLowDialog = Sheet(activity)
            .title(getString(R.string.memory_low_title))
            .message(message)
            .rows(rows)
            .onDismiss { if (activity.lifecycleEpoch == dialogEpoch && engine == null) activity.finish() }
            .show()
    }

    /**
     * Já há [TerminalService.maxChats] agentes rodando (ou mais). Tocar num deles o põe para dormir (a conversa
     * continua na lista) ou, se ele não pode dormir, o fecha; então [open] roda. Cancelar (ou voltar)
     * sai desta tela se ela não tem conversa para mostrar.
     */
    private fun showJobsFull(svc: TerminalService, open: () -> Unit) {
        // A tela que para e volta pede de novo: um painel só.
        if (jobsFullDialog?.isShowing == true) return
        // Só os que rodam: um trabalho parado não ocupa vaga.
        val rows = svc.runningChats().map { slot ->
            // Dormir só vale com como retomar a conversa e sem turno em andamento.
            val canSleep = slot.chat.canResume && chatState(slot.chat) == ChatState.READY
            Sheet.Row(
                title = jobName(agentNameOf(slot.agentId), slot.folder),
                value = stateText(activity, chatState(slot.chat)),
                description = getString(if (canSleep) R.string.sheet_desc_sleep_job else R.string.sheet_desc_close_job),
                destructive = !canSleep,
            ) {
                val slept = slot.chat.sleep()
                if (slept) {
                    if (!activity.isDestroyed) open()
                } else if (!canSleep) {
                    svc.closeChat(slot.agentId, slot.folder) {
                        if (!activity.isDestroyed) open()
                    }
                }
                // Podia dormir e não dormiu (o agente ficou ocupado depois de a lista abrir): não fecha,
                // para não perder o turno. A lista da tela inicial mostra o estado de novo.
            }
        }
        // Cancelar, voltar ou tocar fora (sem escolher trabalho) sai desta tela se ela não tem conversa.
        // O título conta os que rodam, não o limite: se o limite baixou nos ajustes, podem ser mais.
        val running = rows.size
        val dialogEpoch = activity.lifecycleEpoch
        jobsFullDialog = Sheet(activity)
            .title(activity.resources.getQuantityString(R.plurals.chat_jobs_full_title, running, running))
            .message(getString(R.string.chat_jobs_full))
            .rows(rows)
            .onDismiss { if (activity.lifecycleEpoch == dialogEpoch && engine == null) activity.finish() }
            .show()
    }

    /** Nome do agente pelo id (para as linhas de trabalho); o catálogo é lido uma vez. */
    private fun agentNameOf(id: String): String = agentNames[id] ?: getString(R.string.chat_title)

    /**
     * Trabalhos abertos (agente · pasta · estado), com ● no início do desta tela. Tocar em
     * outro abre a tela dele; "Novo trabalho…" escolhe uma pasta para o mesmo agente.
     */
    fun showJobs() {
        if (loadingJobs) return
        val svc = service ?: return
        loadingJobs = true
        val gen = ++jobsGen
        svc.memoryWatch.readUsageByKey { usage ->
            if (gen != jobsGen) return@readUsageByKey
            loadingJobs = false
            if (!activity.started || activity.isDestroyed || activity.isFinishing) return@readUsageByKey
            val current = service ?: return@readUsageByKey
            val slots = current.chats.values.toList()
            val rows = slots.map { slot ->
                Sheet.Row(
                    title = jobName(agentNameOf(slot.agentId), slot.folder),
                    value = stateText(activity, chatState(slot.chat)),
                    description = jobMemoryText(activity, slot.chat, usage[TerminalService.chatKey(slot.agentId, slot.folder)]),
                    checked = slot.agentId == agentId && slot.folder == folder,
                ) {
                    if (slot.agentId != agentId || slot.folder != folder) activity.openJobScreen(slot.agentId, slot.folder)
                }
            } + Sheet.Row(title = getString(R.string.chat_jobs_new), icon = "＋") {
                activity.chatSettings.loadFolders { folders -> chooseFolder(folders) }
            }
            Sheet(activity).title(getString(R.string.chat_jobs)).rows(rows).show()
        }
    }

    /** Nome de um trabalho na lista: o agente e, se não for a raiz, a pasta. */
    private fun jobName(agent: String, jobFolder: String): String =
        if (jobFolder.isEmpty()) agent else "$agent · $jobFolder"

    /** Linha "Pasta: ..." dos ajustes: o nome (ou "Todos os projetos") e o branch, se a pasta tiver git. */
    fun folderLabel(folders: List<Workspace.Folder>): String {
        val label = Workspace.label(folder, getString(R.string.chat_folder_root))
        val branch = folders.firstOrNull { it.name == folder }?.branch
        return if (branch == null) label else "$label · $branch"
    }

    /**
     * Escolha da pasta: a raiz, cada subpasta (com o branch), criar uma nova e, se há
     * repositório para isso, um trabalho isolado (worktree).
     */
    fun chooseFolder(folders: List<Workspace.Folder>) {
        val rows = mutableListOf<Sheet.Row>()
        rows += Sheet.Row(title = getString(R.string.chat_folder_root), checked = folder.isEmpty()) { pickFolder("") }
        for (item in folders) {
            rows += Sheet.Row(title = item.name, description = Workspace.describe(activity, item), checked = item.name == folder) {
                pickFolder(item.name)
            }
        }
        rows += Sheet.Row(
            title = getString(R.string.project_new),
            icon = "＋",
            description = getString(R.string.project_new_desc),
        ) { newProject() }
        rows += Sheet.Row(
            title = getString(R.string.clone_new),
            icon = "⇣",
            description = getString(R.string.clone_new_desc),
        ) { startClone() }
        if (folders.any { Worktrees.canStart(it) }) rows += Sheet.Row(
            title = getString(R.string.chat_worktree_new),
            icon = "⎇",
            description = getString(R.string.sheet_desc_worktree),
        ) { chooseWorktreeBase(folders) }
        Sheet(activity).title(getString(R.string.chat_setting_folder)).rows(rows).show()
    }

    /** Escolha do repositório base do novo trabalho isolado. */
    private fun chooseWorktreeBase(folders: List<Workspace.Folder>) {
        val bases = folders.filter { Worktrees.canStart(it) }
        Sheet(activity)
            .title(getString(R.string.chat_worktree_pick_base))
            .rows(bases.map { base ->
                Sheet.Row(title = base.name, description = Workspace.describe(activity, base)) { newWorktreeDialog(base) }
            })
            .show()
    }

    /** Nome do novo trabalho isolado (diálogo compartilhado com a tela inicial); depois, cria o trabalho. */
    private fun newWorktreeDialog(base: Workspace.Folder) {
        activity.askWorktreeName(base.name) { name, done -> createWorktree(base.name, name, done) }
    }

    /**
     * Cria a cópia de trabalho (Worktrees.create) fora da thread principal. Deu certo, fecha o
     * diálogo e abre o trabalho nela; falhou, mostra a saída e o diálogo volta para tentar de novo.
     */
    private fun createWorktree(baseName: String, name: String, done: (Boolean) -> Unit) {
        AppExecutors.io.execute {
            val made = Worktrees.create(linux, baseName, name)
            activity.onUi {
                when (made) {
                    is Worktrees.Result.Created -> {
                        done(true)
                        pickFolder(made.folder)
                    }
                    is Worktrees.Result.Failed -> {
                        done(false)
                        activity.showDetails(R.string.git_failed_title, made.output.ifBlank { getString(R.string.git_failed_title) })
                    }
                }
            }
        }
    }

    /**
     * Trocar de pasta abre o trabalho deste agente na pasta escolhida. O trabalho desta
     * tela continua rodando na lista de trabalhos.
     */
    private fun pickFolder(name: String) {
        if (name == folder) return
        activity.openJobScreen(agentId, name)
    }

    /**
     * Novo projeto: pasta nova na raiz dos projetos (com git init, se marcado) e o trabalho abre
     * nela. Se o git falhou, a pasta fica e um aviso sai antes de trocar de pasta.
     */
    private fun newProject() {
        activity.askNewProject(linux) { created, gitOutput, hostOutput ->
            if (hostOutput != null) {
                Toast.makeText(activity, R.string.host_new_failed, Toast.LENGTH_LONG).show()
            } else if (gitOutput != null) {
                Toast.makeText(activity, R.string.project_git_failed, Toast.LENGTH_LONG).show()
            }
            pickFolder(created)
        }
    }

    /**
     * Clonar um repositório para uma pasta nova de ~/projetos (deste agente): acompanha o clone e,
     * terminando bem, o trabalho abre nela. Falhou, mostra o motivo e fica nesta pasta.
     */
    private fun startClone() {
        if (service == null) return
        activity.askCloneRepo(linux.rootfs) { url, name ->
            // A tela pode ter saído e voltado com o diálogo aberto: usa o serviço ligado agora.
            val svc = service ?: return@askCloneRepo
            val task = svc.runClone(agentId, url, name)
            if (task == null) {
                Toast.makeText(activity, R.string.clone_busy, Toast.LENGTH_LONG).show()
                return@askCloneRepo
            }
            activity.showCloneProgress(svc, task) { done ->
                if (done.state == TerminalService.CloneTask.State.OK) pickFolder(done.folder)
                else activity.showCloneFailure(done)
            }
        }
    }
}
