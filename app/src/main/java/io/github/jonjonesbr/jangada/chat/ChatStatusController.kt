package io.github.jonjonesbr.jangada.chat

import android.os.SystemClock
import android.view.View
import android.widget.ListView
import android.widget.TextView
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.ui.Sheet

/**
 * Controla a faixa de status (estado do agente, tarefas em segundo plano, subagentes) e a faixa
 * fixa de pedido de permissão pendente na [ChatActivity].
 */
internal class ChatStatusController(
    private val activity: ChatActivity,
    private val adapter: ChatAdapter,
    private val onStartClock: () -> Unit,
    private val onStopClock: () -> Unit,
) {
    class Views(
        val list: ListView,
        val status: View,
        val statusText: TextView,
        val statusSpinner: View,
        val stopButton: View,
        val permissionBar: View,
        val permissionTitle: TextView,
        val permissionText: TextView,
    )

    private lateinit var views: Views
    private var lastSpokenStatus: List<Any>? = null
    /** Pedido de permissão que a faixa fixa mostra agora (o primeiro pendente); null = faixa escondida. */
    private var barPermission: ChatItem.Permission? = null
    /** Posição do cartão do [barPermission] na última montagem do snapshot (-1 se não está na tela). */
    private var permissionCardIndex = -1

    fun bind(views: Views) {
        this.views = views
    }

    fun onListScroll() {
        barPermission?.let {
            views.permissionBar.visibility = if (permissionCardVisible(permissionCardIndex)) View.GONE else View.VISIBLE
        }
    }

    fun updateStatus(chat: AgentChat, summary: ChatSummary? = null) {
        val resolvedSummary = summary ?: ChatSummary.of(chat.items.toList())
        val background = chat.background
        val children = chat.childAgents
        val runningChildren = children?.running ?: 0
        val watching = chat.watching && chat.running
        val state = AgentStatus.of(
            summary = resolvedSummary,
            busy = chat.busy,
            reloading = chat.reloading,
            running = chat.running,
            lastEventAtMs = chat.lastEventAtMs,
            turnStartedAtMs = chat.turnStartedAtMs,
            lastExitCode = chat.lastExitCode,
            now = SystemClock.elapsedRealtime(),
            stallMs = activity.settings.chatStallSeconds * 1000L,
        )
        views.status.visibility = if (state != AgentStatus.State.Idle || background.isNotEmpty() || runningChildren > 0 || watching) View.VISIBLE else View.GONE
        // Tocar na faixa só faz algo com tarefas em segundo plano (ver showBackgroundSheet).
        views.status.isClickable = background.isNotEmpty()
        // O relógio só gira se o agente está mesmo trabalhando: pedido de permissão, travamento ou queda
        // não podem dar a impressão de que algo anda (nem uma ação em andamento sem eventos, que é o travamento).
        val working = state is AgentStatus.State.Thinking || state is AgentStatus.State.Reloading ||
            (state is AgentStatus.State.Running && !state.stalled)
        views.statusSpinner.visibility = if (working || watching) View.VISIBLE else View.GONE
        // O relógio só corre enquanto o tempo anda: ocioso ou com o agente perdido, ele para — mas
        // com subagente rodando ele segue, para o tempo dos cartões deles andar.
        val clock = (state != AgentStatus.State.Idle && state !is AgentStatus.State.Lost) || runningChildren > 0
        if (clock && activity.resumed) onStartClock() else onStopClock()
        // Parar interrompe o turno; com o agente perdido não há o que parar.
        views.stopButton.visibility = if (chat.busy && state !is AgentStatus.State.Lost) View.VISIBLE else View.GONE
        val lines = statusLines(state, background, children).toMutableList()
        // Turno acabou, mas o agente segue com algo em segundo plano: sem isso o chat parece parado.
        if (watching && background.isEmpty()) lines += activity.getString(R.string.chat_watching)
        // O cronômetro muda a cada segundo. Anunciar só mudanças de estado.
        val stalled = when (state) {
            is AgentStatus.State.Thinking -> state.stalled
            is AgentStatus.State.Running -> state.stalled
            else -> false
        }
        val action = (state as? AgentStatus.State.Running)?.label.orEmpty()
        val spokenStatus = listOf(state.javaClass, action, stalled, background.size, runningChildren, watching)
        views.statusText.accessibilityLiveRegion = if (spokenStatus != lastSpokenStatus) {
            View.ACCESSIBILITY_LIVE_REGION_POLITE
        } else {
            View.ACCESSIBILITY_LIVE_REGION_NONE
        }
        lastSpokenStatus = spokenStatus
        val compact = activity.compactLayout
        views.statusText.maxLines = if (compact) 1 else 3
        views.statusText.text = lines.joinToString(if (compact) " · " else "\n")
    }

    /** Texto da faixa para o [state], as tarefas em [background] e os [children]; vazio quando não há o que dizer. */
    private fun statusLines(state: AgentStatus.State, background: List<BackgroundTask>, children: ChildSummary?): List<String> {
        val lines = mutableListOf<String>()
        val compact = activity.compactLayout
        when (state) {
            AgentStatus.State.Idle -> Unit
            AgentStatus.State.Reloading -> lines += activity.getString(R.string.chat_reloading)
            is AgentStatus.State.Thinking ->
                lines += activity.getString(R.string.chat_status_thinking, AgentStatus.elapsed(state.sinceMs))
            is AgentStatus.State.Running -> {
                val time = AgentStatus.elapsed(state.sinceMs)
                var line = if (state.others > 0) {
                    activity.getString(R.string.chat_status_running_many, state.label, state.others, time)
                } else {
                    activity.getString(R.string.chat_status_running, state.label, time)
                }
                // Sem mensagem do agente há um tempo: o tempo da ação pode esconder que ela parou.
                if (state.silentMs >= ChatActivity.SILENT_HINT_MS) {
                    line += " · " + activity.getString(R.string.chat_status_silent_suffix, AgentStatus.elapsed(state.silentMs))
                }
                if (state.stalled) line += " · " + activity.getString(R.string.chat_status_stalled_suffix)
                lines += line
            }
            is AgentStatus.State.Waiting ->
                lines += activity.getString(R.string.chat_status_waiting, state.count, AgentStatus.elapsed(state.sinceMs))
            is AgentStatus.State.Stalled -> {
                lines += activity.getString(R.string.chat_status_stalled, AgentStatus.elapsed(state.silentMs))
                // A dica não cabe na linha única do modo compacto.
                if (!compact) lines += activity.getString(R.string.chat_status_stalled_tip)
            }
            is AgentStatus.State.Lost -> lines += activity.getString(R.string.chat_status_lost, state.code)
        }
        if (background.size == 1) {
            val task = background[0]
            val what = listOfNotNull(task.description.ifBlank { null }, task.activity?.ifBlank { null })
                .distinct().joinToString(" · ").ifEmpty { activity.getString(R.string.chat_background_task) }
            lines += activity.getString(R.string.chat_background_one, what)
        } else if (background.size > 1) {
            val names = background.map { it.description.trim() }.filter { it.isNotEmpty() }
            val what = names.joinToString(", ").ifEmpty { activity.getString(R.string.chat_background_tasks) }
            lines += activity.getString(R.string.chat_background_many, background.size, what)
        }
        // Subagentes: quantos e quantos ainda rodam (a faixa aparece mesmo com o agente ocioso).
        if (children != null) {
            lines += activity.resources.getQuantityString(R.plurals.chat_child_summary, children.total, children.total, children.running)
        }
        // Com o agente ocioso, avisa que dá para tocar e parar. No compacto não cabe a dica.
        if (background.isNotEmpty() && state == AgentStatus.State.Idle && !compact) {
            lines += activity.getString(R.string.chat_background_tap)
        }
        return lines
    }

    /** Painel das tarefas em segundo plano: parar uma (a descrição é o que ela faz agora) ou todas. */
    fun showBackgroundSheet(chat: AgentChat) {
        val tasks = chat.background
        if (tasks.isEmpty()) return
        val rows = tasks.map { task ->
            Sheet.Row(
                title = activity.getString(R.string.chat_background_stop_one, task.description.ifBlank { task.activity ?: task.id }),
                description = task.activity,
                destructive = true,
            ) { chat.stopBackground(task.id) }
        }.toMutableList()
        if (tasks.size > 1) {
            rows += Sheet.Row(title = activity.getString(R.string.chat_background_stop_all), destructive = true) {
                tasks.forEach { chat.stopBackground(it.id) }
            }
        }
        Sheet(activity)
            .title(activity.getString(R.string.chat_background_title))
            .message(activity.getString(R.string.chat_background_message))
            .rows(rows)
            .show()
    }

    /**
     * Faixa fixa com o primeiro pedido de permissão pendente (o cartão completo continua na conversa
     * e é o único lugar com Permitir/Recusar). Some quando não há pedido.
     */
    fun updatePermissionBar(chat: AgentChat, summary: ChatSummary? = null) {
        val pending = (summary ?: ChatSummary.of(chat.items.toList())).pendingPermissions
        val first = pending.firstOrNull()
        barPermission = first
        permissionCardIndex = first?.let { item -> adapter.snapshot.indexOfFirst { it === item } } ?: -1
        views.permissionBar.visibility = if (first == null || permissionCardVisible(permissionCardIndex)) View.GONE else View.VISIBLE
        if (first == null) return
        views.permissionTitle.text = activity.getString(R.string.chat_permission_bar_count, 1, pending.size)
        views.permissionTitle.visibility = if (activity.compactLayout) View.GONE else View.VISIBLE
        views.permissionText.maxLines = 2
        views.permissionText.text = first.summary.ifBlank { first.title }
    }

    /** O cartão do pedido está inteiro na tela: a faixa seria só repetição. */
    private fun permissionCardVisible(index: Int): Boolean {
        if (index < 0) return false
        val child = views.list.getChildAt(index - views.list.firstVisiblePosition) ?: return false
        return child.top >= 0 && child.bottom <= views.list.height
    }

    /**
     * Detalhes da faixa: rola a lista até o cartão do pedido. Se o cartão não está na lista
     * (a visualização não o mostra), abre o pedido inteiro numa caixa.
     */
    fun showBarPermission() {
        val item = barPermission ?: return
        val index = adapter.snapshot.indexOfFirst { it === item }
        if (index >= 0) {
            views.list.smoothScrollToPositionFromTop(index, 0)
        } else {
            val body = listOf(item.title, item.summary, item.detail, item.diff.orEmpty())
                .filter { it.isNotBlank() }
                .joinToString("\n\n")
            activity.showDetails(R.string.chat_permission_full, body)
        }
    }
}
