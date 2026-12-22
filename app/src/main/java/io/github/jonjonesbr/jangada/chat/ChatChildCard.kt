package io.github.jonjonesbr.jangada.chat

import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R
import java.util.Collections
import java.util.IdentityHashMap

/** Cartão de subagente (sessão filha do opencode) e relógio da linha de estado. */
internal class ChatChildCard(
    private val activity: ChatActivity,
    private val chatScale: () -> Float,
    private val onChanged: () -> Unit,
) {
    private val scale: Float get() = chatScale()

    /**
     * Linha de estado de cada cartão de subagente montado (para o tempo andar sem redesenhar).
     * Vale só para a leitura atual: [retainLive] limpa o mapa, então cartões antigos não ficam presos
     * (o valor guarda o próprio item em `tag`, e um WeakHashMap não coletaria a entrada).
     */
    private val stateViews = HashMap<ChatItem.Child, TextView>()

    private fun getString(id: Int) = activity.getString(id)

    private fun getString(id: Int, vararg args: Any) = activity.getString(id, *args)

    private fun getColor(id: Int) = activity.getColor(id)

    private fun dp(value: Int) = activity.dp(value)

    /** Só os cartões de subagente ainda presentes no snapshot continuam no mapa (os outros não podem ficar presos). */
    fun retainLive(snapshot: List<ChatItem>) {
        if (stateViews.isEmpty()) return
        val live = Collections.newSetFromMap(IdentityHashMap<ChatItem, Boolean>())
        snapshot.forEach { if (it is ChatItem.Child) live.add(it) }
        stateViews.keys.retainAll(live)
    }

    /**
     * Cartão de um subagente (sessão filha do opencode): estado com o tempo, descrição, ações e,
     * ao terminar, o resultado. Só exibição: o toque abre e fecha as ações, sem mexer na conversa.
     */
    fun childCard(item: ChatItem.Child): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.card_bg)
            setPadding(dp(14), dp(12), dp(14), dp(10))
        }
        // Cabeçalho: "Subagente · explore" (o agente filho só quando o pai informa).
        val head = if (item.agent.isEmpty()) getString(R.string.chat_child_title)
        else getString(R.string.chat_child_title) + " · " + item.agent
        // Estado e tempo: "… Em andamento · 0:12"; o tempo para quando ele termina.
        val state = childStateLine(item, activity.engine?.items?.toList().orEmpty())
        card.addView(childText(head, 15f, R.color.setup_text).apply {
            setTypeface(typeface, Typeface.BOLD)
            contentDescription = getString(R.string.chat_child_description, head, state)
        })
        // A linha de estado é guardada para o relógio da faixa reescrever só ela (ver refreshChildTimes).
        val stateView = childText(state, 12f, R.color.setup_muted_text).apply { tag = item }
        stateViews[item] = stateView
        card.addView(stateView)
        if (item.description.isNotEmpty()) {
            card.addView(childText(item.description, 14f, R.color.setup_text).apply {
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(4), 0, 0)
            })
        }
        if (item.actions.isNotEmpty()) {
            val count = activity.resources.getQuantityString(R.plurals.chat_child_actions, item.actions.size, item.actions.size)
            // Fechado, a ação em andamento (ou a última) já aparece na linha.
            val current = item.actions.lastOrNull { it.state == ToolState.RUNNING } ?: item.actions.last()
            val detail = ToolText.label(activity, current.name) + "  " + current.summary
            card.addView(childText("$count · $detail", 12f, R.color.setup_muted_text).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(48)
                setPadding(dp(4), 0, dp(4), 0)
                setBackgroundResource(activity.selectableBackground)
                setOnClickListener {
                    item.expanded = !item.expanded
                    onChanged()
                }
                val hint = getString(if (item.expanded) R.string.chat_child_hide_actions else R.string.chat_child_show_actions)
                contentDescription = count + ". " + hint
            })
            if (item.expanded) {
                for (action in item.actions) {
                    card.addView(childText(actionMark(action.state) + " " + ToolText.label(activity, action.name) + "  " + action.summary, 12f, R.color.setup_muted_text).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(4), dp(2), dp(4), dp(2))
                    })
                }
            }
        }
        if (item.state != ChildState.RUNNING) {
            // O erro vem antes do resultado; o resultado aparece inteiro com o cartão aberto.
            item.error?.takeIf { it.isNotBlank() }?.let {
                card.addView(childText(it, 13f, R.color.setup_error_text).apply { setPadding(0, dp(6), 0, 0) })
            }
            if (item.result.isNotEmpty()) {
                card.addView(childText(item.result, 13f, R.color.setup_text).apply {
                    maxLines = if (item.expanded) Int.MAX_VALUE else 6
                    ellipsize = TextUtils.TruncateAt.END
                    setTextIsSelectable(true)
                    setPadding(0, dp(6), 0, 0)
                })
            }
        }
        return card
    }

    /** Linha de texto do cartão de subagente. */
    private fun childText(body: String, size: Float, color: Int) = TextView(activity).apply {
        text = body
        textSize = size * scale
        setTextColor(getColor(color))
    }

    /** Linha de estado do cartão de subagente: marca, estado e o tempo decorrido. */
    private fun childStateLine(item: ChatItem.Child, items: List<ChatItem>): String {
        val until = if (item.endedAtMs > 0) item.endedAtMs else SystemClock.elapsedRealtime()
        // Sem o início informado, o tempo conta de zero (e não desde o boot do aparelho).
        val since = if (item.startedAtMs > 0) item.startedAtMs else until
        // Rodando, mas esperando a permissão do usuário: diz isso, para não parecer travado.
        val label = when {
            ChildAgents.waitingPermission(item, items) -> R.string.chat_child_state_waiting
            else -> when (item.state) {
                ChildState.RUNNING -> R.string.chat_child_state_running
                ChildState.DONE -> R.string.chat_child_state_done
                ChildState.FAILED -> R.string.chat_child_state_failed
                ChildState.INTERRUPTED -> R.string.chat_child_state_interrupted
            }
        }
        return childMark(item.state) + " " + getString(label) + " · " + AgentStatus.elapsed(until - since)
    }

    /**
     * Reescreve só a linha de estado dos cartões que ainda rodam (chamado pelo relógio da faixa,
     * uma vez por segundo): nada de redesenhar a lista por causa do tempo.
     */
    fun refreshChildTimes() {
        if (stateViews.isEmpty()) return
        val items = activity.engine?.items?.toList().orEmpty()
        for ((card, view) in stateViews) {
            // A view pode ter sido reaproveitada para outro cartão (o tag diz de quem ela é).
            if (card.state != ChildState.RUNNING || view.tag !== card) continue
            view.text = childStateLine(card, items)
        }
    }

    /** Marca de um subagente: … rodando, ✓ terminou, ✕ falhou, – interrompido. */
    private fun childMark(state: ChildState) = when (state) {
        ChildState.RUNNING -> "…"
        ChildState.DONE -> "✓"
        ChildState.FAILED -> "✕"
        ChildState.INTERRUPTED -> "–"
    }

    /** Marca de uma ação do subagente (mesmo critério das ações do chat). */
    private fun actionMark(state: ToolState) = when (state) {
        ToolState.DONE -> "✓"
        ToolState.FAILED -> "✕"
        ToolState.CANCELLED, ToolState.REJECTED -> "–"
        ToolState.PENDING, ToolState.RUNNING -> "…"
    }
}
