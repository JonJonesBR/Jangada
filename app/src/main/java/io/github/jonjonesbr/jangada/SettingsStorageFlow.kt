package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.widget.TextView
import android.widget.Toast
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Setup
import io.github.jonjonesbr.jangada.ui.ServiceBind
import io.github.jonjonesbr.jangada.ui.Sheet
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.concurrent.thread

/**
 * Fluxo de armazenamento e manutenção do ambiente Linux na [SettingsActivity]:
 * cálculo de tamanho, limpeza de caches, reparo básico e reinstalação completa.
 */
internal class SettingsStorageFlow(private val activity: SettingsActivity) {

    /** Último tamanho do Linux conhecido (null até a varredura terminar). Liberar espaço subtrai dele, sem nova varredura. */
    private var lastLinuxBytes: Long? = null

    /** Tamanho do Linux (calculado em segundo plano, sem seguir links). */
    fun showLinuxSize() {
        val label = activity.findViewById<TextView>(R.id.settings_linux_size)
        thread(name = "linux-size") {
            val bytes = linuxBytes()
            activity.runOnUiThread {
                if (!activity.isDestroyed) {
                    lastLinuxBytes = bytes
                    label.text = activity.getString(R.string.settings_linux_size, (bytes / 1_048_576).toString())
                }
            }
        }
    }

    private fun linuxBytes(): Long = runCatching {
        var total = 0L
        Files.walkFileTree(LinuxEnv(activity).linuxDir.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                total += attrs.size()
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE
        })
        total
    }.getOrDefault(0L)

    /** Libera espaço pela mesma limpeza da tela inicial (no serviço) e mostra quanto liberou. Sem varredura. */
    fun freeSpace() {
        val progress = AlertDialog.Builder(activity).setMessage(R.string.settings_cleaning).setCancelable(false).show()
        CacheCleaner(progress).start()
    }

    /** Reinstala só as ferramentas básicas, pela tela de preparação. */
    fun repairLinux() {
        LinuxEnv(activity).clearBaseMarker()
        Setup.reset()
        activity.startActivity(Intent(activity, SetupActivity::class.java))
        activity.finish()
    }

    fun confirmReinstall() {
        Sheet(activity)
            .title(activity.getString(R.string.settings_reinstall_title))
            .message(activity.getString(R.string.settings_reinstall_choose))
            .row(Sheet.Row(
                title = activity.getString(R.string.settings_reinstall_keep),
                description = activity.getString(R.string.settings_reinstall_keep_desc),
            ) { reinstallLinux(keepProjects = true) })
            .row(Sheet.Row(
                title = activity.getString(R.string.settings_reinstall_everything),
                description = activity.getString(R.string.settings_reinstall_everything_desc),
                destructive = true,
            ) { confirmEraseEverything() })
            .show()
    }

    private fun confirmEraseEverything() {
        AlertDialog.Builder(activity)
            .setTitle(R.string.settings_reinstall_title)
            .setMessage(R.string.settings_reinstall_message)
            .setPositiveButton(R.string.settings_reinstall_confirm) { _, _ -> reinstallLinux(keepProjects = false) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Fecha tudo, apaga o Linux e volta para a tela de preparação. Com [keepProjects], ~/projetos sai antes
     * e volta na preparação ([KeptProjects]); se não der para tirar, nada é apagado.
     */
    private fun reinstallLinux(keepProjects: Boolean) {
        val progress = AlertDialog.Builder(activity).setMessage(R.string.settings_erasing).setCancelable(false).show()
        ServiceCloser(activity) { resetService, resetToken ->
            val linux = LinuxEnv(activity)
            thread(name = "linux-erase") {
                val error = runCatching { linux.erase(keepProjects) }.exceptionOrNull()
                activity.runOnUiThread {
                    runCatching { progress.dismiss() }
                    if (error == null) Setup.reset()
                    if (resetService != null) resetService.resumeCallServerAfterReset(resetToken)
                    if (error != null) {
                        if (!activity.isDestroyed && !activity.isFinishing) {
                            AlertDialog.Builder(activity)
                                .setMessage(activity.getString(R.string.settings_reinstall_kept_failed, error.message.orEmpty()))
                                .setPositiveButton(android.R.string.ok, null)
                                .show()
                        }
                        return@runOnUiThread
                    }
                    if (!activity.isDestroyed) {
                        activity.startActivity(
                            Intent(activity, SetupActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                        activity.finish()
                    }
                }
            }
        }.start()
    }

    /**
     * Liga-se ao serviço e pede a limpeza. O bind dura até a limpeza acabar (senão o serviço
     * pode parar no meio). Se o serviço recusar (tarefa de agente ou outra limpeza), mostra
     * [R.string.storage_clean_busy]. Ao acabar, o que liberou vem do próprio script.
     */
    private inner class CacheCleaner(private val progress: AlertDialog) {
        private var finished = false
        private val appContext = activity.applicationContext
        private val link = ServiceBind(
            appContext,
            onConnected = { binder ->
                val service = (binder as? TerminalService.LocalBinder)?.service
                val started = service?.cleanCaches { freedKb -> finish(busy = false, freedKb = freedKb) } == true
                if (!started) finish(busy = true)
            },
            onDisconnected = { finish(busy = true) },
        )

        fun start() {
            if (!link.bind(Intent(appContext, TerminalService::class.java))) finish(busy = true)
        }

        private fun finish(busy: Boolean, freedKb: Long = 0L) {
            if (finished) return
            finished = true
            link.unbind()
            runCatching { progress.dismiss() }
            if (activity.isDestroyed) return
            if (busy) {
                Toast.makeText(activity, R.string.storage_clean_busy, Toast.LENGTH_SHORT).show()
                return
            }
            val freed = freedKb.coerceAtLeast(0L) * 1024
            val message = if (freed < 1_048_576) {
                activity.getString(R.string.settings_nothing_to_clean)
            } else {
                activity.getString(R.string.settings_cleaned, (freed / 1_048_576).toString())
            }
            AlertDialog.Builder(activity)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            // O tamanho mostrado sai do último valor medido, menos o que o script liberou (sem nova varredura).
            lastLinuxBytes?.let { before ->
                val left = (before - freed).coerceAtLeast(0L)
                lastLinuxBytes = left
                activity.findViewById<TextView>(R.id.settings_linux_size).text =
                    activity.getString(R.string.settings_linux_size, (left / 1_048_576).toString())
            }
        }
    }
}

/**
 * Liga-se ao serviço, manda encerrar tudo (sessões, chat, instalações) e só
 * então chama [then], na thread principal. O bind é desfeito uma vez só.
 * [then] roda mesmo se a tela já tiver sido destruída: quem usa a tela checa isDestroyed.
 */
internal class ServiceCloser(
    context: Context,
    private val then: (TerminalService?, Long) -> Unit,
) {
    private val appContext = context.applicationContext
    private var finished = false
    private var resetService: TerminalService? = null
    private var resetToken = 0L
    private val link = ServiceBind(
        appContext,
        onConnected = { binder ->
            val service = (binder as? TerminalService.LocalBinder)?.service
            if (service == null) done() else {
                resetService = service
                service.closeEverything { token ->
                    resetToken = token
                    done()
                }
            }
        },
        onDisconnected = { done() },
    )

    fun start() {
        // Pelo contexto do app: o bind sobrevive à tela e é desfeito pelo mesmo contexto em done().
        if (!link.bind(Intent(appContext, TerminalService::class.java))) done()
    }

    private fun done() {
        if (finished) return
        finished = true
        link.unbind()
        then(resetService, resetToken)
    }
}
