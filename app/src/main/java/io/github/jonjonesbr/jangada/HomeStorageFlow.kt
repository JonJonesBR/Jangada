package io.github.jonjonesbr.jangada

import android.Manifest
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.Settings
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import io.github.jonjonesbr.jangada.TerminalService.AgentTask
import io.github.jonjonesbr.jangada.linux.Breakdown
import io.github.jonjonesbr.jangada.linux.Fs
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.ProjectSize
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.linux.measure
import io.github.jonjonesbr.jangada.ui.Sheet
import io.github.jonjonesbr.jangada.ui.SpaceBar
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Fluxo de armazenamento e espaço da [HomeActivity]: permissão aos arquivos do celular, leitura de
 * espaço livre, detalhamento de uso do Linux e limpeza de caches.
 */
internal class HomeStorageFlow(private val activity: HomeActivity) {

    /** Flag do cálculo de espaço em andamento; vira true ao fechar o painel de espera ou a tela. */
    private var measuring: AtomicBoolean? = null
    var askedStorage = false
        private set
    private var allFilesOpened = false
    private var storageDenied = false

    private fun getString(id: Int) = activity.getString(id)
    private fun getString(id: Int, vararg args: Any) = activity.getString(id, *args)

    fun renderStorage() {
        val linux = activity.linux
        val granted = linux.hasStorageAccess
        if (granted) storageDenied = false
        activity.findViewById<TextView>(R.id.storage_text).setText(
            when {
                granted -> R.string.storage_ready
                storageDenied -> R.string.storage_denied
                else -> R.string.storage_ask
            },
        )
        activity.findViewById<Button>(R.id.storage_allow).apply {
            visibility = if (granted) View.GONE else View.VISIBLE
            setText(if (storageDenied) R.string.storage_open_settings else R.string.storage_allow)
        }
        activity.findViewById<View>(R.id.storage_card).visibility = if (linux.isReady) View.VISIBLE else View.GONE
        activity.findViewById<View>(R.id.storage_details).visibility = if (linux.isReady) View.VISIBLE else View.GONE
        activity.findViewById<View>(R.id.projects_open).visibility = if (linux.isReady) View.VISIBLE else View.GONE
        renderSpace()
        // Alerta do Sistema recolhido: só o pouco espaço; sem acesso aos arquivos tem o convite próprio.
        val lowSpace = phoneStat()?.let { spaceLine(it).second } == true
        activity.storageShort = linux.isReady && lowSpace
        activity.storageNeedsPermission = linux.isReady && !granted
        activity.renderSystem()
        if (linux.isReady) renderBackup()
    }

    /** A data do último backup, e o lembrete quando já faz tempo. Sem projetos, não há o que lembrar. */
    private fun renderBackup() {
        AppExecutors.io.execute {
            val hasProjects = runCatching { Workspace.list(activity.linux).isNotEmpty() }.getOrDefault(false)
            val state = if (hasProjects) BackupReminder.check(activity) else null
            activity.runOnUiThread {
                if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                val view = activity.findViewById<TextView>(R.id.storage_backup)
                view.visibility = if (state == null) View.GONE else View.VISIBLE
                view.setOnClickListener { activity.startActivity(SettingsActivity.backupIntent(activity)) }
                if (state != null) {
                    view.text = if (state.lastMs == 0L) getString(R.string.storage_backup_never)
                    else getString(R.string.storage_backup_last, DateUtils.formatDateTime(activity, state.lastMs, DateUtils.FORMAT_SHOW_DATE))
                    view.setTextColor(activity.getColor(if (state.due) R.color.setup_error_text else R.color.accent_text))
                }
                activity.backupDue = state?.due == true
                activity.renderSystem()
            }
        }
    }

    /** Espaço livre do celular (o Linux fica na memória interna). Abaixo de 1 GiB, aviso em vermelho. */
    private fun renderSpace() {
        val view = activity.findViewById<TextView>(R.id.storage_space)
        val stat = phoneStat()
        if (stat == null) {
            view.visibility = View.GONE
            return
        }
        val (text, low) = spaceLine(stat)
        view.text = text
        view.setTextColor(activity.getColor(if (low) R.color.setup_error_text else R.color.setup_muted_text))
        view.visibility = View.VISIBLE
    }

    /** Estatística do armazenamento onde fica o Linux, ou null se não dá para ler. */
    private fun phoneStat(): StatFs? = runCatching { StatFs(activity.linux.rootfs.path) }.getOrNull()

    /** Texto do espaço livre do celular, e se está abaixo de 1 GiB (aviso). Usado pelo cartão e pelo painel de espaço. */
    private fun spaceLine(stat: StatFs): Pair<String, Boolean> {
        val free = stat.availableBytes
        val low = HomeJobsState.isLowSpace(free)
        val text = getString(
            if (low) R.string.storage_space_low else R.string.storage_space,
            Formatter.formatShortFileSize(activity, free),
            Formatter.formatShortFileSize(activity, stat.totalBytes),
        )
        return text to low
    }

    /** Painel de espera; o cálculo roda em outra thread e, pronto, troca o painel pelo resultado. */
    fun showSpaceDetails() {
        measuring?.set(true) // um cálculo anterior ainda rodando já não interessa
        val cancelled = AtomicBoolean(false)
        measuring = cancelled
        val waiting = Sheet(activity)
            .title(getString(R.string.storage_details_title))
            .message(getString(R.string.storage_measuring))
            .onDismiss { cancelled.set(true) }
            .show() ?: return
        val rootfs = activity.linux.rootfs
        val projectsRoot = rootfs.toPath().resolve("root/${LinuxEnv.WORKSPACE}")
        thread(name = "jangada-espaco") {
            val breakdown = runCatching { measure(rootfs) { cancelled.get() } }.getOrNull()
            val artifacts = if (breakdown != null && !cancelled.get()) {
                runCatching { ProjectSize.workspaceArtifacts(projectsRoot) { cancelled.get() } }.getOrNull()
            } else null
            activity.mainHandler.post { showSpaceResult(breakdown, artifacts, cancelled, waiting) }
        }
    }

    /** Resultado do cálculo, na thread principal. Ignora se o painel foi fechado ou a tela saiu. */
    private fun showSpaceResult(
        breakdown: Breakdown?,
        artifacts: ProjectSize.WorkspaceArtifacts?,
        cancelled: AtomicBoolean,
        waiting: Dialog,
    ) {
        if (cancelled.get() || activity.isFinishing || activity.isDestroyed) return
        waiting.dismiss()
        val title = getString(R.string.storage_details_title)
        if (breakdown == null) {
            Sheet(activity).title(title).message(getString(R.string.storage_measure_failed)).show()
            return
        }
        fun size(bytes: Long) = Formatter.formatShortFileSize(activity, bytes)
        // As maiores pastas do "Linux e agentes" (só as com pelo menos 50 MB) vêm logo depois da linha do sistema.
        val minTopBytes = 50L * 1024 * 1024
        val topLines = breakdown.topDirs.filter { it.second >= minTopBytes }
            .takeIf { it.isNotEmpty() }
            ?.let { dirs -> listOf(getString(R.string.storage_top_dirs)) + dirs.map { (path, bytes) -> "  $path: ${size(bytes)}" } }
            ?: emptyList()
        // Barra e legenda no topo (SpaceBar); abaixo, as maiores pastas, o total e o espaço livre do celular.
        val blocks = buildList<String> {
            if (topLines.isNotEmpty()) add(topLines.joinToString("\n"))
            add(getString(R.string.storage_total, size(breakdown.linuxBytes)))
            phoneStat()?.let { add(spaceLine(it).first) }
        }
        val message = blocks.joinToString("\n\n")
        // Limpar só com caches para apagar e nenhum agente instalando, atualizando ou na fila.
        val svc = activity.service
        // Quem segura a limpeza: a tarefa rodando primeiro; sem ela, a primeira da fila.
        val runningTask = svc?.tasks?.values?.firstOrNull { it.state == AgentTask.State.RUNNING }
        val queuedIds = svc?.queuedIds()?.filter { svc.queued(it) != null }.orEmpty()
        val blockerSelection = HomeJobsState.selectCleanupBlocker(runningTask?.recipe?.id, queuedIds)
        val blocker = blockerSelection?.let { sel ->
            if (sel.fromQueue) svc?.queued(sel.agentId)?.recipe else runningTask?.recipe
        }
        val cleaning = svc?.cleaningCaches() == true
        val cleanable = breakdown.cachesBytes > 0 && HomeJobsState.canCleanCaches(
            hasBlocker = blockerSelection != null,
            cleaning = cleaning,
            serviceBound = svc != null,
        )
        // A descrição nomeia o agente para o usuário saber o que cancelar, em vez de só mandar esperar.
        val cleanDescription = when {
            svc == null -> getString(R.string.storage_clean_service_off)
            cleaning -> getString(R.string.storage_clean_busy)
            blocker != null -> getString(R.string.storage_clean_task_busy, blocker.name)
            breakdown.cachesBytes <= 0 -> getString(R.string.storage_clean_nothing)
            else -> getString(R.string.storage_clean_caches_desc)
        }
        val sheet = Sheet(activity).title(title)
        SpaceBar.build(activity, breakdown) { bytes -> size(bytes) }?.let { sheet.content(it) }
        sheet.message(message).row(
            Sheet.Row(
                title = getString(R.string.storage_clean_caches),
                description = cleanDescription,
                enabled = cleanable,
            ) { cleanCaches() },
        )
        if (artifacts != null && artifacts.bytes > 0L && artifacts.dirs.isNotEmpty()) {
            sheet.row(
                Sheet.Row(
                    title = getString(R.string.storage_clean_artifacts),
                    description = getString(
                        R.string.storage_clean_artifacts_desc,
                        size(artifacts.bytes),
                        artifacts.dirs.size,
                    ),
                ) { confirmCleanArtifacts(artifacts) },
            )
        }
        // Saída para o usuário: cancelar a tarefa que bloqueia (ou toda a fila), sem apagar arquivos.
        if (blocker != null) {
            val queued = svc?.hasQueue() == true
            val cancelTitle = if (queued) {
                getString(R.string.storage_clean_cancel_all_tasks)
            } else {
                getString(R.string.storage_clean_cancel_task, blocker.name)
            }
            sheet.row(
                Sheet.Row(
                    title = cancelTitle,
                    description = getString(R.string.storage_clean_cancel_desc),
                    destructive = true,
                ) {
                    if (activity.service?.hasQueue() == true) activity.service?.cancelAllTasks()
                    else activity.confirmCancel(blocker)
                },
            )
        }
        sheet.show()
    }

    /**
     * Confirma e remove pastas de dependências/build dos projetos (sem seguir links nem tocar no código). As dos
     * projetos com um agente ou terminal trabalhando ficam: apagá-las quebraria o comando no meio.
     */
    private fun confirmCleanArtifacts(artifacts: ProjectSize.WorkspaceArtifacts) {
        val projects = activity.linux.rootfs.toPath().resolve("root/${LinuxEnv.WORKSPACE}")
        fun cleanable() = activity.service?.let { ProjectSize.cleanable(artifacts.dirs, projects, it.workingFolders()) }.orEmpty()
        val free = cleanable()
        if (free.isEmpty()) {
            Toast.makeText(activity, R.string.storage_artifacts_in_use, Toast.LENGTH_LONG).show()
            return
        }
        val kept = artifacts.dirs.size - free.size
        val question = getString(R.string.storage_clean_artifacts_confirm, Formatter.formatShortFileSize(activity, artifacts.bytes), free.size)
        AlertDialog.Builder(activity)
            .setTitle(R.string.storage_clean_artifacts)
            .setMessage(if (kept == 0) question else getString(R.string.storage_clean_artifacts_some, free.size, kept))
            .setPositiveButton(R.string.storage_clean_artifacts_action) { _, _ ->
                // Um agente pode ter começado com a pergunta na tela.
                val now = cleanable()
                Toast.makeText(activity, R.string.storage_cleaning_artifacts, Toast.LENGTH_SHORT).show()
                thread(name = "jangada-limpa-builds") {
                    val freed = now.sumOf { dir -> ProjectSize.dirBytes(dir) { false }.also { runCatching { Fs.deleteTree(dir) } } }
                    activity.mainHandler.post {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            Toast.makeText(
                                activity,
                                getString(R.string.storage_artifacts_cleaned, Formatter.formatShortFileSize(activity, freed)),
                                Toast.LENGTH_SHORT,
                            ).show()
                            renderStorage()
                        }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Apaga os caches dentro do Linux (nunca do lado Android, ver TerminalService.cleanCaches) e atualiza o cartão. */
    private fun cleanCaches() {
        val started = activity.service?.cleanCaches {
            if (!activity.isFinishing && !activity.isDestroyed) {
                Toast.makeText(activity, R.string.storage_cleaned, Toast.LENGTH_SHORT).show()
                renderStorage()
            }
        } == true
        // Entre o painel e o toque, uma tarefa de agente pode ter começado (ou o serviço desligado).
        Toast.makeText(activity, if (started) R.string.storage_cleaning else R.string.storage_clean_busy, Toast.LENGTH_SHORT).show()
    }

    /**
     * Pede acesso à memória do celular: primeiro a permissão comum do
     * Android; se ela não liberar a escrita (algumas versões 11+), abre a
     * tela "Acesso a todos os arquivos" do Jangada. O resultado é conferido
     * quando a tela volta (onResume), sem depender de callbacks.
     */
    fun requestStorage() {
        if (storageDenied) {
            askedStorage = true
            allFilesOpened = true
            openStorageSettings()
            return
        }
        askedStorage = true
        allFilesOpened = false
        // No Android 13+ as permissões legadas não liberam nada: vai direto ao "Acesso a todos os arquivos".
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            afterStorageRequest()
            return
        }
        activity.requestPermissions(
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
            REQUEST_STORAGE,
        )
        // Se o Android nem mostrar a pergunta (negada antes), segue sozinho.
        activity.window.decorView.postDelayed(
            { if (askedStorage && !activity.paused && !activity.isDestroyed && !activity.isFinishing) afterStorageRequest() },
            800,
        )
    }

    /** Abre a tela de permissões do Jangada nos Ajustes do Android ("Acesso a todos os arquivos" no Android 11+, ou detalhes do app). */
    private fun openStorageSettings() {
        val packageUri = Uri.parse("package:${activity.packageName}")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri)
            if (runCatching { activity.startActivity(intent) }.isSuccess) return
            if (runCatching { activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }.isSuccess) return
        }
        runCatching {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
        }
    }

    fun afterStorageRequest() {
        val linux = activity.linux
        if (linux.hasStorageAccess) {
            askedStorage = false
            thread(name = "jangada-integration") { runCatching { linux.refreshIntegration() } }
            if (activity.service?.sessions?.isNotEmpty() == true) {
                Toast.makeText(activity, R.string.storage_new_sessions, Toast.LENGTH_LONG).show()
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !allFilesOpened) {
            allFilesOpened = true // continua "askedStorage" para conferir na volta
            openStorageSettings()
            return
        } else {
            askedStorage = false
            storageDenied = true
            AlertDialog.Builder(activity)
                .setTitle(R.string.storage_title)
                .setMessage(R.string.storage_denied)
                .setPositiveButton(R.string.storage_open_settings) { _, _ -> openStorageSettings() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        renderStorage()
    }

    /** Cancela qualquer medição de espaço em andamento ao destruir a tela. */
    fun destroy() {
        measuring?.set(true)
        measuring = null
    }

    companion object {
        private const val REQUEST_STORAGE = 42
    }
}
