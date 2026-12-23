package io.github.jonjonesbr.jangada.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import io.github.jonjonesbr.jangada.ChangesActivity
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.HomeActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.ReturnActivity
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.chat.ChatEngine
import io.github.jonjonesbr.jangada.chat.ChatItem
import io.github.jonjonesbr.jangada.chat.PermissionOption
import io.github.jonjonesbr.jangada.chat.PermissionRisk
import io.github.jonjonesbr.jangada.linux.Setup

/** Construtor de canais, notificações e ações do [TerminalService]. */
internal class ServiceNotifications(private val service: TerminalService) {

    fun manager(): NotificationManager = service.getSystemService(NotificationManager::class.java)

    fun createChannels() = createChannels(service)

    /** Um canal de notificação: id, nome (string), importância e selo do ícone. */
    internal data class ChannelSpec(
        val id: String,
        val nameRes: Int,
        val importance: Int,
        val showBadge: Boolean = true,
    )

    companion object {
        /** Definição única dos canais (serviço e BootReceiver usam os mesmos ajustes). */
        val CHANNELS = listOf(
            ChannelSpec(
                TerminalService.CHANNEL_SESSIONS,
                R.string.channel_sessions,
                NotificationManager.IMPORTANCE_LOW,
                showBadge = false,
            ),
            ChannelSpec(
                TerminalService.CHANNEL_LINKS,
                R.string.channel_links,
                NotificationManager.IMPORTANCE_HIGH,
            ),
            ChannelSpec(
                TerminalService.CHANNEL_ATTENTION,
                R.string.channel_attention,
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )

        /** Um aviso no canal de atenção que, ao toque, abre [target] e some; pode ser usado fora do serviço. */
        fun attention(context: Context, requestCode: Int, title: String, text: String, target: Intent): Notification.Builder =
            Notification.Builder(context, TerminalService.CHANNEL_ATTENTION)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(
                    PendingIntent.getActivity(
                        context, requestCode, target, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
                .setAutoCancel(true)

        /** Cria (ou atualiza) os canais do app; pode ser chamado fora do serviço. */
        fun createChannels(context: Context) {
            val mgr = context.getSystemService(NotificationManager::class.java) ?: return
            for (spec in CHANNELS) {
                mgr.createNotificationChannel(
                    NotificationChannel(spec.id, context.getString(spec.nameRes), spec.importance).apply {
                        if (!spec.showBadge) setShowBadge(false)
                    },
                )
            }
        }
    }

    fun buildForeground(
        slot: TerminalService.ChatSlot?,
        count: Int,
        runningTask: TerminalService.AgentTask?,
        cloning: TerminalService.CloneTask?,
        cleaningCaches: Boolean,
        foregroundHolds: Int,
        isLanRunning: Boolean,
    ): Notification {
        val open = PendingIntent.getActivity(
            service, 0,
            Intent(service, ReturnActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (slot != null) {
                    putExtra(ChatActivity.EXTRA_AGENT_ID, slot.agentId)
                    putExtra(ChatActivity.EXTRA_FOLDER, slot.folder)
                }
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val exit = PendingIntent.getActivity(
            service, 1,
            Intent(service, HomeActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(HomeActivity.EXTRA_CLOSE_ALL, true)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val setup = Setup.state as? Setup.State.Running
        val text = when {
            setup != null -> {
                val progress = setup.progress
                if (progress != null) service.getString(R.string.service_setup_progress, (progress * 100).toInt())
                else service.getString(R.string.service_setup)
            }
            cloning != null -> service.getString(
                if (cloning.source != null) R.string.projects_copy_running else R.string.clone_running,
                cloning.folder,
            )
            runningTask != null -> service.getString(
                when {
                    runningTask.uninstalling -> R.string.task_uninstalling
                    runningTask.updating -> R.string.task_updating
                    else -> R.string.task_installing
                },
                runningTask.recipe.name,
            )
            cleaningCaches -> service.getString(R.string.storage_cleaning)
            foregroundHolds > 0 && count == 0 -> service.getString(R.string.service_backup)
            isLanRunning && count == 0 -> service.getString(R.string.service_lan_active)
            isLanRunning -> service.getString(
                R.string.service_sessions_with_lan,
                service.resources.getQuantityString(R.plurals.service_sessions, count, count),
            )
            else -> service.resources.getQuantityString(R.plurals.service_sessions, count, count)
        }
        val builder = Notification.Builder(service, TerminalService.CHANNEL_SESSIONS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(service.getString(R.string.service_title))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(service, R.drawable.ic_notification),
                    service.getString(R.string.service_exit),
                    exit,
                ).build(),
            )
        when {
            setup != null -> {
                val p = setup.progress
                if (p != null) builder.setProgress(100, (p * 100).toInt().coerceIn(0, 100), false)
                else builder.setProgress(0, 0, true)
            }
            runningTask != null || cloning != null || cleaningCaches || foregroundHolds > 0 -> {
                builder.setProgress(0, 0, true)
            }
        }
        return builder.build()
    }

    fun permissionActions(key: String, pending: ChatItem.Permission, project: String?): List<Notification.Action> {
        // Pergunta e plano: o aviso só abre o chat (a resposta é nos campos do cartão; o plano se lê antes de aprovar).
        if (pending.questions.isNotEmpty() || pending.toolName == ChatEngine.PLAN_TOOL) return emptyList()
        val command = pending.summary.ifBlank { pending.title }
        // Edição/escrita não traz cwd: o próprio comando é o caminho do arquivo (vale para "fora do projeto").
        val risk = PermissionRisk.analyze(
            command,
            PermissionRisk.workPath(pending.workdir, pending.toolName, command),
            project,
        )
        val actions = mutableListOf<Notification.Action>()
        val requestId = pending.requestId.toString()
        if (!risk.high && pending.options.any { it.kind == PermissionOption.Kind.ALLOW_ONCE }) {
            actions += answerAction(key, requestId, allow = true, requestCode = key.hashCode() * 31 + 1)
        }
        if (pending.options.any { it.kind == PermissionOption.Kind.REJECT_ONCE }) {
            actions += answerAction(key, requestId, allow = false, requestCode = key.hashCode() * 31 + 2)
        }
        return actions
    }

    private fun answerAction(key: String, requestId: String, allow: Boolean, requestCode: Int): Notification.Action {
        val intent = Intent(service, TerminalService::class.java)
            .setAction(TerminalService.ACTION_ANSWER_PERMISSION)
            .putExtra(TerminalService.EXTRA_CHAT_KEY, key)
            .putExtra(TerminalService.EXTRA_REQUEST, requestId)
            .putExtra(TerminalService.EXTRA_ALLOW, allow)
        val pending = PendingIntent.getService(
            service, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Action.Builder(
            Icon.createWithResource(service, R.drawable.ic_notification),
            service.getString(if (allow) R.string.notify_action_allow else R.string.notify_action_deny),
            pending,
        )
        // Permitir pela tela bloqueada exige desbloquear o aparelho antes.
        if (allow && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setAuthenticationRequired(true)
        return builder.build()
    }

    fun viewChangesAction(folder: String, requestCode: Int): Notification.Action {
        val intent = Intent(service, ChangesActivity::class.java)
            .putExtra(ChangesActivity.EXTRA_FOLDER, folder)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            service, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(
            Icon.createWithResource(service, R.drawable.ic_notification),
            service.getString(R.string.notify_action_changes),
            pending,
        ).build()
    }

    fun retryChatAction(key: String, requestCode: Int): Notification.Action {
        val intent = Intent(service, TerminalService::class.java)
            .setAction(TerminalService.ACTION_RETRY_CHAT)
            .putExtra(TerminalService.EXTRA_CHAT_KEY, key)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val pending = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(service, requestCode, intent, flags)
        } else {
            PendingIntent.getService(service, requestCode, intent, flags)
        }
        return Notification.Action.Builder(
            Icon.createWithResource(service, R.drawable.ic_notification),
            service.getString(R.string.notify_action_retry),
            pending,
        ).build()
    }

    fun notifyAttention(
        requestCode: Int,
        id: Int,
        title: String,
        text: String,
        target: Intent,
        tag: String? = null,
        big: String? = null,
        actions: List<Notification.Action> = emptyList(),
    ) {
        val builder = attention(service, requestCode, title, text, target)
        if (tag != null) {
            val dismiss = Intent(TerminalService.ACTION_DISMISS_NOTICE)
                .setPackage(service.packageName)
                .putExtra(TerminalService.EXTRA_CHAT_KEY, tag)
            val deletePending = PendingIntent.getBroadcast(
                service, requestCode * 31 + 7, dismiss, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.setDeleteIntent(deletePending)
        }
        big?.let { builder.setStyle(Notification.BigTextStyle().bigText(it)) }
        actions.forEach { builder.addAction(it) }
        manager().notify(tag, id, builder.build())
    }
}
