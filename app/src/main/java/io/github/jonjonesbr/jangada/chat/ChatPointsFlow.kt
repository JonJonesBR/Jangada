package io.github.jonjonesbr.jangada.chat

import android.app.AlertDialog
import android.text.format.DateUtils
import android.widget.Toast
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.linux.Checkpoints
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.ui.Sheet
import io.github.jonjonesbr.jangada.AppExecutors

/**
 * "Voltar a um ponto": devolve os arquivos do projeto ao que eram antes de uma mensagem ([Checkpoints]).
 * Só os arquivos voltam; a conversa continua, e um aviso para o agente fica pronto na caixa.
 */
internal class ChatPointsFlow(private val activity: ChatActivity) {
    private var working = false

    /** Todos os pontos desta pasta, do mais novo para o mais antigo. */
    fun show() = load { points ->
        val sheet = Sheet(activity).title(activity.getString(R.string.points_title))
        if (points.isEmpty()) {
            val why = if (Checkpoints.isSkipped(activity.folder)) R.string.points_too_big else R.string.points_none
            sheet.message(activity.getString(why))
        } else {
            sheet.message(activity.getString(R.string.points_intro))
        }
        sheet.rows(points.asReversed().map { point ->
            Sheet.Row(title = point.label, description = timeOf(point)) { preview(point) }
        }).show()
    }

    /** Volta a antes da mensagem [item]. */
    fun showFor(item: ChatItem.User) = load { points ->
        val point = Checkpoints.forMessage(points, labelOf(item), item.timestampMs)
        if (point == null) toast(R.string.points_missing) else preview(point)
    }

    private fun load(then: (List<Checkpoints.Point>) -> Unit) {
        val folder = activity.folder
        val rootfs = LinuxEnv(activity).rootfs
        AppExecutors.io.execute {
            val points = runCatching { Checkpoints.list(rootfs, folder) }.getOrDefault(emptyList())
            activity.onUi { then(points) }
        }
    }

    private fun timeOf(point: Checkpoints.Point): CharSequence =
        DateUtils.getRelativeDateTimeString(activity, point.timeMs, DateUtils.MINUTE_IN_MILLIS, DateUtils.WEEK_IN_MILLIS, 0)

    /** Um agente trabalhando na pasta (ou a pasta reservada/copiada) mudaria os arquivos no meio da volta. */
    private fun folderBusy(): Boolean {
        val svc = activity.service ?: return false
        val folder = activity.folder
        return svc.folderBusy(folder) ||
            svc.chats.values.any { it.folder == folder && it.chat.busy } ||
            svc.clones.values.any {
                it.state == TerminalService.CloneTask.State.RUNNING && (it.folder == folder || it.source == folder)
            }
    }

    private fun preview(point: Checkpoints.Point) {
        if (folderBusy()) return toast(R.string.points_busy)
        work({ linux, folder -> Checkpoints.preview(linux, folder, point) }) { result ->
            when (result) {
                null -> toast(R.string.points_failed)
                is Checkpoints.Preview.Failed -> toast(message(result.reason))
                is Checkpoints.Preview.Ready -> if (result.changes.total == 0) toast(R.string.points_same) else confirm(point, result.changes)
            }
        }
    }

    private fun confirm(point: Checkpoints.Point, changes: Checkpoints.Changes) {
        val text = buildString {
            append(activity.getString(R.string.points_confirm_intro, point.label))
            for ((title, paths) in listOf(
                R.string.points_changed to changes.changed,
                R.string.points_restored to changes.restored,
                R.string.points_removed to changes.removed,
            )) {
                if (paths.isEmpty()) continue
                append("\n\n").append(activity.getString(title, paths.size))
                for (path in paths.take(MAX_SHOWN)) append("\n• ").append(path)
                if (paths.size > MAX_SHOWN) append("\n…")
            }
            append("\n\n").append(activity.getString(R.string.points_confirm_note))
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.points_confirm_title)
            .setMessage(text)
            .setPositiveButton(R.string.points_confirm) { _, _ -> restore(point, changes) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun restore(point: Checkpoints.Point, changes: Checkpoints.Changes) {
        if (folderBusy()) return toast(R.string.points_busy)
        val undo = activity.getString(R.string.points_undo_label, point.label)
        // Falha dentro do trabalho vira OTHER: null aqui quer dizer que deu certo.
        work({ linux, folder ->
            runCatching { Checkpoints.restore(linux, folder, point, changes.now, undo) }.getOrDefault(Checkpoints.Failure.OTHER)
        }) { failure ->
            if (failure != null) return@work toast(message(failure))
            toast(R.string.points_done)
            activity.suggestText(activity.getString(R.string.points_tell_agent, point.label))
        }
    }

    private fun <T> work(block: (LinuxEnv, String) -> T, then: (T?) -> Unit) {
        if (working) return
        val svc = activity.service
        val folder = activity.folder
        if (folderBusy()) return toast(R.string.points_busy)
        if (svc != null && !svc.reserveProjectFiles(folder)) return toast(R.string.points_busy)
        working = true
        val linux = LinuxEnv(activity)
        val progress = try {
            AlertDialog.Builder(activity).setMessage(R.string.points_working).setCancelable(false).show()
        } catch (e: RuntimeException) {
            working = false
            if (svc != null) svc.releaseFolder(folder)
            return
        }
        AppExecutors.io.execute {
            val result = runCatching { block(linux, folder) }.getOrNull()
            activity.runOnUiThread {
                working = false
                if (svc != null) svc.releaseFolder(folder)
                runCatching { progress.dismiss() }
                if (!activity.isDestroyed && !activity.isFinishing) then(result)
            }
        }
    }

    private fun message(failure: Checkpoints.Failure): Int = when (failure) {
        Checkpoints.Failure.EXPIRED -> R.string.points_expired
        Checkpoints.Failure.CHANGED -> R.string.points_changed_meanwhile
        Checkpoints.Failure.OTHER -> R.string.points_failed
    }

    private fun toast(message: Int) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()

    companion object {
        private const val MAX_SHOWN = 6

        /** O texto que identifica a mensagem na lista de pontos; só com anexos, os nomes deles. */
        fun labelOf(item: ChatItem.User): String =
            Checkpoints.label(item.text).ifEmpty { Checkpoints.label(item.attachments.joinToString(", ")) }
    }
}
