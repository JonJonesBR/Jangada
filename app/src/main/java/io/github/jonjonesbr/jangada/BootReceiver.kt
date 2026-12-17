package io.github.jonjonesbr.jangada

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Avisa o usuário após o reinício do aparelho quando o Jangada tinha trabalhos em aberto
 * que foram encerrados com o desligamento.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!WorkMarker.hasInterruptedWork(context)) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ATTENTION,
                context.getString(R.string.channel_attention),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
        val open = Intent(context, HomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            context, REQUEST_BOOT, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL_ATTENTION)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.boot_notify_title))
            .setContentText(context.getString(R.string.boot_notify_text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(NOTIFICATION_BOOT, notification) }
    }

    companion object {
        private const val CHANNEL_ATTENTION = "attention"
        private const val NOTIFICATION_BOOT = 9001
        private const val REQUEST_BOOT = 9001
    }
}
