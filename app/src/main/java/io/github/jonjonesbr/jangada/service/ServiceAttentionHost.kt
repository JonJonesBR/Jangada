package io.github.jonjonesbr.jangada.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.format.Formatter
import android.widget.Toast
import io.github.jonjonesbr.jangada.AppExecutors
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.HomeActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.SetupActivity
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.chat.AgentChat
import io.github.jonjonesbr.jangada.chat.Attachment
import io.github.jonjonesbr.jangada.chat.Attachments
import io.github.jonjonesbr.jangada.chat.ChatAttention
import io.github.jonjonesbr.jangada.chat.ChatItem
import io.github.jonjonesbr.jangada.chat.ChildAgents
import io.github.jonjonesbr.jangada.chat.LimitWindow
import io.github.jonjonesbr.jangada.chat.PermissionOption
import io.github.jonjonesbr.jangada.chat.formatLimitReset
import io.github.jonjonesbr.jangada.chat.limitKindName
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Setup

/**
 * Gerencia notificações do canal de atenção (permissões, fim/falha de chat, limites, pouca memória,
 * bloqueio LAN, fim de tarefa/setup) e as ações disparadas diretamente a partir dessas notificações.
 */
internal class ServiceAttentionHost(
    private val service: TerminalService,
    private val serviceNotifications: ServiceNotifications,
    private val chatsProvider: () -> Map<String, TerminalService.ChatSlot>,
    private val visibleChatProvider: () -> String?,
    private val onSessionsChanged: () -> Unit,
    private val onUpdateNotification: () -> Unit,
    private val onLeaveForegroundIfIdle: () -> Unit,
    private val onReopenChat: (agentId: String, folder: String, resume: String?) -> Unit,
) {
    /** Trabalhos (chaves de [TerminalService.chatKey]) cujo aviso atual é de pedido de permissão com botões. */
    private val permissionNotices = HashSet<String>()
    private var dismissNoticeReceiver: BroadcastReceiver? = null
    private val main = Handler(Looper.getMainLooper())

    fun registerDismissReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                intent?.getStringExtra(TerminalService.EXTRA_CHAT_KEY)?.let { permissionNotices -= it }
            }
        }
        val filter = IntentFilter(TerminalService.ACTION_DISMISS_NOTICE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            service.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            service.registerReceiver(receiver, filter)
        }
        dismissNoticeReceiver = receiver
    }

    fun unregisterDismissReceiver() {
        dismissNoticeReceiver?.let { runCatching { service.unregisterReceiver(it) } }
        dismissNoticeReceiver = null
    }

    fun clearPermissionNotice(key: String) {
        permissionNotices -= key
    }

    fun cancelChatNotice(key: String) {
        serviceNotifications.manager().cancel(key, NOTIFICATION_CHAT)
        permissionNotices -= key
    }

    fun cancelTaskNotice() {
        serviceNotifications.manager().cancel(NOTIFICATION_TASK)
    }

    /**
     * Aviso de um trabalho de chat (agente + pasta): o agente precisa de você ou terminou.
     * Com a tela desse trabalho aberta, não avisa. Cada trabalho tem a sua notificação.
     */
    fun onChatAttention(agentId: String, folder: String, attention: ChatAttention) {
        val key = TerminalService.chatKey(agentId, folder)
        if (visibleChatProvider() == key) return
        val name = chatName(agentId, folder)
        val (title, text) = when (attention) {
            ChatAttention.PERMISSION -> R.string.notify_permission_title to R.string.notify_permission_text
            ChatAttention.LOGIN -> R.string.notify_login_title to R.string.notify_login_text
            ChatAttention.FINISHED -> R.string.notify_finished_title to R.string.notify_finished_text
            ChatAttention.FAILED -> R.string.notify_failed_title to R.string.notify_failed_text
            ChatAttention.LIMIT -> R.string.notify_limit_title to R.string.notify_limit_text
        }
        val open = Intent(service, ChatActivity::class.java)
            .putExtra(ChatActivity.EXTRA_AGENT_ID, agentId)
            .putExtra(ChatActivity.EXTRA_FOLDER, folder)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val requestCode = key.hashCode()
        val chats = chatsProvider()
        if (attention == ChatAttention.LIMIT) {
            val limit = chats[key]?.chat?.limitCrossed ?: return
            serviceNotifications.notifyAttention(
                requestCode, NOTIFICATION_LIMIT, service.getString(title), limitText(chatName(agentId, ""), limit),
                open, tag = agentId,
            )
            return
        }
        val slot = chats[key]
        val pending = if (attention == ChatAttention.PERMISSION) slot?.let { pendingPermission(it.chat) } else null
        if (pending != null) {
            val asked = if (pending.summary.isEmpty()) {
                pending.title
            } else {
                service.getString(R.string.notify_permission_wants, pending.title, pending.summary)
            }
            val wants = pending.childSessionId?.let { childId ->
                val label = ChildAgents.label(childId, slot?.chat?.items?.toList().orEmpty(), pending.childTitle)
                service.getString(R.string.notify_permission_child, label.ifEmpty { service.getString(R.string.chat_child_title) }, asked)
            } ?: asked
            val full = if (pending.detail.isEmpty()) wants else wants + "\n" + pending.detail
            serviceNotifications.notifyAttention(
                requestCode, NOTIFICATION_CHAT, service.getString(title, name), clip(wants, NOTIFY_TEXT_MAX), open,
                tag = key, big = clip(full, NOTIFY_BIG_MAX),
                actions = serviceNotifications.permissionActions(key, pending, slot?.chat?.cwd),
            )
            permissionNotices += key
        } else {
            val actions = when (attention) {
                ChatAttention.FINISHED -> listOf(serviceNotifications.viewChangesAction(folder, key.hashCode() * 31 + 3))
                ChatAttention.FAILED -> listOf(serviceNotifications.retryChatAction(key, key.hashCode() * 31 + 4))
                else -> emptyList()
            }
            serviceNotifications.notifyAttention(
                requestCode, NOTIFICATION_CHAT, service.getString(title, name), service.getString(text), open,
                tag = key, actions = actions,
            )
            permissionNotices -= key
        }
        onSessionsChanged()
    }

    /** Aviso de pouca memória com agente rodando. Ao toque, abre esse chat; sem ele, a tela inicial. */
    fun notifyLowMemory(heaviest: Pair<String, Long>?) {
        val slot = heaviest?.let { chatsProvider()[it.first] }
        val text = if (heaviest != null && slot != null) {
            service.getString(
                R.string.notify_memory_text,
                chatName(slot.agentId, slot.folder),
                Formatter.formatShortFileSize(service, heaviest.second),
            )
        } else {
            service.getString(R.string.notify_memory_text_generic)
        }
        val open = if (slot != null) {
            Intent(service, ChatActivity::class.java)
                .putExtra(ChatActivity.EXTRA_AGENT_ID, slot.agentId)
                .putExtra(ChatActivity.EXTRA_FOLDER, slot.folder)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        } else {
            Intent(service, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        serviceNotifications.notifyAttention(
            REQUEST_MEMORY, NOTIFICATION_MEMORY, service.getString(R.string.notify_memory_title), text, open,
        )
    }

    fun cancelLowMemory() {
        serviceNotifications.manager().cancel(NOTIFICATION_MEMORY)
    }

    /** Aviso de PIN errado no painel LAN: um endereço passou do limite e ficou bloqueado por um tempo. */
    fun notifyLanLockout(address: String?, retryAfterSec: Int) {
        val duration = if (retryAfterSec >= 60) {
            service.getString(R.string.lan_lockout_minutes, retryAfterSec / 60)
        } else {
            service.getString(R.string.lan_lockout_seconds, retryAfterSec)
        }
        val text = if (address.isNullOrEmpty()) {
            service.getString(R.string.lan_lockout_text, duration)
        } else {
            service.getString(R.string.lan_lockout_text_address, address, duration)
        }
        val open = Intent(service, HomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        serviceNotifications.notifyAttention(
            REQUEST_LAN, NOTIFICATION_LAN, service.getString(R.string.lan_lockout_title), text, open,
        )
    }

    /** Some com o aviso de permissão cujo trabalho não tem mais pedido pendente. */
    fun dropStalePermissionNotices() {
        if (permissionNotices.isEmpty()) return
        val chats = chatsProvider()
        for (key in permissionNotices.toList()) {
            val chat = chats[key]?.chat
            if (chat == null || pendingPermission(chat) == null) {
                serviceNotifications.manager().cancel(key, NOTIFICATION_CHAT)
                permissionNotices -= key
            }
        }
    }

    /** Responde ao pedido de permissão tocado no aviso. */
    fun answerPermission(intent: Intent) {
        val key = intent.getStringExtra(TerminalService.EXTRA_CHAT_KEY) ?: return
        val requestId = intent.getStringExtra(TerminalService.EXTRA_REQUEST)
        val allow = intent.getBooleanExtra(TerminalService.EXTRA_ALLOW, false)
        val slot = chatsProvider()[key]
        val pending = slot?.chat?.let { chat ->
            chat.items.toList().filterIsInstance<ChatItem.Permission>()
                .firstOrNull { it.chosen == null && it.requestId.toString() == requestId }
        }
        if (slot != null && pending != null && slot.chat.running) {
            val kind = if (allow) PermissionOption.Kind.ALLOW_ONCE else PermissionOption.Kind.REJECT_ONCE
            pending.options.firstOrNull { it.kind == kind }?.let { slot.chat.answer(pending, it) }
        }
        if (slot != null && pendingPermission(slot.chat) != null) {
            onChatAttention(slot.agentId, slot.folder, ChatAttention.PERMISSION)
        } else {
            serviceNotifications.manager().cancel(key, NOTIFICATION_CHAT)
            permissionNotices -= key
            onSessionsChanged()
        }
    }

    /**
     * Executa o botão "Tentar de novo" do aviso de falha: reenvia a última mensagem com os anexos dela. Se algum
     * não estiver mais no celular, abre o chat para a pessoa decidir. [onDone]: na thread principal, ao terminar.
     */
    fun retryChatFromNotice(intent: Intent, onDone: () -> Unit) {
        val key = intent.getStringExtra(TerminalService.EXTRA_CHAT_KEY) ?: return onDone()
        serviceNotifications.manager().cancel(key, NOTIFICATION_CHAT)
        val slot = chatsProvider()[key] ?: return onDone()
        val message = slot.chat.items.toList().filterIsInstance<ChatItem.User>().lastOrNull { !it.auto }
        if (message == null || slot.chat.busy) return onDone()
        if (message.attachments.isEmpty()) {
            resend(key, message.text, emptyList())
            return onDone()
        }
        AppExecutors.io.execute {
            // A foto é lida e reduzida de novo: fora da thread principal.
            val files = runCatching {
                message.files.mapNotNull { Attachments.restore(LinuxEnv(service), it.name, it.guestPath, it.mimeType) }
            }.getOrDefault(emptyList())
            main.post {
                if (files.size == message.attachments.size) resend(key, message.text, files) else openWithoutFiles(slot)
                onDone()
            }
        }
    }

    private fun resend(key: String, text: String, files: List<Attachment>) {
        val slot = chatsProvider()[key] ?: return
        if (slot.chat.busy) return
        if (!slot.chat.running) onReopenChat(slot.agentId, slot.folder, slot.chat.sessionId)
        chatsProvider()[key]?.chat?.sendMessage(text, files)
    }

    private fun openWithoutFiles(slot: TerminalService.ChatSlot) {
        Toast.makeText(service, R.string.notify_retry_no_files, Toast.LENGTH_LONG).show()
        service.startActivity(
            Intent(service, ChatActivity::class.java)
                .putExtra(ChatActivity.EXTRA_AGENT_ID, slot.agentId)
                .putExtra(ChatActivity.EXTRA_FOLDER, slot.folder)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
    }

    /** Aviso do fim de uma instalação, atualização ou desinstalação de agente. */
    fun notifyTaskDone(task: TerminalService.AgentTask) {
        val name = task.recipe.name
        val title = when {
            task.state == TerminalService.AgentTask.State.FAILED -> service.getString(R.string.task_notify_failed, name)
            task.uninstalling -> service.getString(R.string.task_notify_uninstalled, name)
            task.updating -> service.getString(R.string.task_notify_updated, name)
            else -> service.getString(R.string.task_notify_installed, name)
        }
        val open = Intent(service, HomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        serviceNotifications.notifyAttention(
            REQUEST_HOME, NOTIFICATION_TASK, title, service.getString(R.string.task_notify_text), open,
        )
    }

    /** Fim da instalação do Linux: avisa (se a tela não estiver aberta), para de acompanhar e recalcula o primeiro plano. */
    fun finishSetup(state: Setup.State, setupListener: (Setup.State) -> Unit) {
        Setup.removeListener(setupListener)
        if (!SetupActivity.visible) {
            val title = service.getString(
                if (state is Setup.State.Failed) R.string.setup_notify_failed else R.string.setup_notify_done,
            )
            val open = Intent(service, SetupActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            serviceNotifications.notifyAttention(
                REQUEST_SETUP, NOTIFICATION_TASK, title, service.getString(R.string.task_notify_text), open,
            )
        }
        onUpdateNotification()
        onLeaveForegroundIfIdle()
    }

    private fun limitText(name: String, limit: LimitWindow): String {
        val what = limitKindName(service, limit)
        val reset = limit.resetsAtMs ?: return service.getString(R.string.notify_limit_text_noreset, name, what, limit.usedPercent)
        return service.getString(R.string.notify_limit_text, name, what, limit.usedPercent, formatLimitReset(service, reset))
    }

    private fun chatName(agentId: String, folder: String): String {
        val agent = AgentCatalog.load(service).firstOrNull { it.id == agentId }?.name ?: "Claude Code"
        return if (folder.isEmpty()) agent else "$agent · $folder"
    }

    private fun pendingPermission(chat: AgentChat): ChatItem.Permission? =
        chat.items.toList().filterIsInstance<ChatItem.Permission>().firstOrNull { it.chosen == null }

    private fun clip(text: String, max: Int) = if (text.length > max) text.take(max).trimEnd() + "…" else text

    companion object {
        private const val NOTIFICATION_CHAT = 3
        private const val NOTIFICATION_TASK = 4
        private const val NOTIFICATION_MEMORY = 6
        private const val NOTIFICATION_LIMIT = 7
        private const val NOTIFICATION_LAN = 8
        private const val REQUEST_HOME = 10
        private const val REQUEST_SETUP = 11
        private const val REQUEST_MEMORY = 13
        private const val REQUEST_LAN = 14
        private const val NOTIFY_TEXT_MAX = 200
        private const val NOTIFY_BIG_MAX = 1000
    }
}
