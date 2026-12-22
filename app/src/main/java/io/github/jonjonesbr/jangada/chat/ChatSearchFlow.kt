package io.github.jonjonesbr.jangada.chat

import android.app.AlertDialog
import android.graphics.Rect
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R

/**
 * Busca na conversa aberta (diálogo com contagem, prévia, destaque e rolagem até a ocorrência).
 */
internal class ChatSearchFlow(
    private val activity: ChatActivity,
    private val listProvider: () -> ListView,
    private val adapter: ChatAdapter,
) {
    fun open() {
        val field = EditText(activity).apply {
            hint = activity.getString(R.string.chat_search_hint)
            setSingleLine()
        }
        val count = TextView(activity).apply {
            setTextColor(activity.getColor(R.color.setup_muted_text))
            textSize = 13f
            setPadding(0, activity.dp(6), 0, 0)
            // "N de M" e "nada encontrado" são a única resposta da busca para quem usa leitor de tela.
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val snippet = TextView(activity).apply {
            setTextColor(activity.getColor(R.color.setup_muted_text))
            textSize = 13f
            setPadding(0, activity.dp(2), 0, 0)
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(20), activity.dp(4), activity.dp(20), 0)
            addView(field)
            addView(count)
            addView(snippet)
        }
        var hits = emptyList<ChatSearch.Hit>()
        var stableCount = -1
        var stableFirst: ChatItem? = null
        var stableLast: ChatItem? = null
        var at = -1
        fun clearMark() {
            if (adapter.highlight == null) return
            adapter.highlight = null
            adapter.notifyDataSetChanged()
        }
        // O snapshot ganha uma lista nova a cada redesenho; comparar tamanho e pontas evita refazer a
        // busca a cada token do streaming (o que voltaria sempre para o primeiro acerto).
        fun snapshotChanged(): Boolean =
            adapter.snapshot.size != stableCount ||
                adapter.snapshot.firstOrNull() !== stableFirst ||
                adapter.snapshot.lastOrNull() !== stableLast
        fun remember() {
            stableCount = adapter.snapshot.size
            stableFirst = adapter.snapshot.firstOrNull()
            stableLast = adapter.snapshot.lastOrNull()
            hits = ChatSearch.find(adapter.snapshot, field.text.toString())
            at = -1
        }
        fun jump(step: Int) {
            // Mensagem nova (ou item removido): a posição antiga não vale mais.
            if (snapshotChanged()) remember()
            if (hits.isEmpty()) return
            at = (at + step + hits.size) % hits.size
            val hit = hits[at]
            val needle = field.text.toString().trim()
            adapter.highlight = needle.ifEmpty { null }
            adapter.notifyDataSetChanged()
            val ordinal = hits.subList(0, at).count { it.position == hit.position }
            revealSearchHit(hit.position, needle, ordinal)
            count.text = activity.getString(R.string.chat_search_count, at + 1, hits.size)
            snippet.text = hit.snippet
        }
        fun update() {
            remember()
            if (hits.isEmpty()) {
                clearMark()
                snippet.text = ""
                if (field.text.isNullOrBlank()) count.text = "" else count.setText(R.string.chat_search_none)
            } else {
                jump(1)
            }
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = update()
        })
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.chat_search_title)
            .setView(box)
            .setPositiveButton(R.string.chat_search_next, null)
            .setNegativeButton(R.string.chat_search_previous, null)
            .setNeutralButton(android.R.string.cancel, null)
            .create()
        // Os botões não fecham o diálogo: dá para pular entre os acertos com ele aberto.
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { jump(1) }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { jump(-1) }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { dialog.dismiss() }
        }
        dialog.setOnDismissListener { clearMark() }
        dialog.show()
        field.requestFocus()
        // O teclado abre junto: o campo é o motivo do diálogo.
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        update()
    }

    /**
     * Mostra a mensagem do acerto e, depois do redesenho, rola até a linha do trecho dentro dela:
     * uma resposta longa é uma linha só da lista, então selecionar a mensagem não basta.
     * [ordinal] escolhe qual ocorrência da mensagem deve aparecer.
     */
    private fun revealSearchHit(position: Int, needle: String, ordinal: Int) {
        val list = listProvider()
        list.setSelection(position)
        if (needle.isEmpty()) return
        list.post {
            val child = list.getChildAt(position - list.firstVisiblePosition) ?: return@post
            val (view, offset) = findOccurrence(child, needle, ordinal) ?: return@post
            val layout = view.layout ?: return@post
            if (offset >= layout.text.length) return@post
            val line = layout.getLineForOffset(offset)
            // getLocationInWindow compara posições de fato: view.top é relativo ao pai, não à linha.
            val childAt = IntArray(2).also { child.getLocationInWindow(it) }
            val viewAt = IntArray(2).also { view.getLocationInWindow(it) }
            val top = viewAt[1] - childAt[1] + layout.getLineTop(line)
            val bottom = viewAt[1] - childAt[1] + layout.getLineBottom(line)
            child.requestRectangleOnScreen(Rect(0, top, child.width, bottom), true)
        }
    }

    /** Ocorrência [ordinal] do trecho na linha, na ordem de leitura das views de texto. */
    private fun findOccurrence(root: View, needle: String, ordinal: Int): Pair<TextView, Int>? {
        var remaining = ordinal
        fun walk(view: View): Pair<TextView, Int>? {
            if (view is TextView) {
                val text = view.text ?: return null
                var from = 0
                var found = 0
                while (from <= text.length - needle.length) {
                    val at = text.indexOf(needle, from, ignoreCase = true)
                    if (at < 0) break
                    if (found == remaining) return view to at
                    found++
                    from = at + needle.length
                }
                remaining -= found
                return null
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) walk(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        return walk(root)
    }
}
