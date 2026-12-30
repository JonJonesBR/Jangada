package io.github.jonjonesbr.jangada.chat

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.format.DateFormat
import android.text.method.LinkMovementMethod
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.URLSpan
import android.text.util.Linkify
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R
import java.time.LocalDate
import java.util.Locale
import java.util.WeakHashMap

/** Monta cada item da conversa (sem XML: são poucos tipos e bem simples). */
internal class ChatAdapter(private val activity: ChatActivity) : BaseAdapter() {
    /** Atalhos para a tela (texto, cor e dp), para as linhas não repetirem `activity.`. */
    private fun getString(id: Int) = activity.getString(id)

    private fun getString(id: Int, vararg args: Any) = activity.getString(id, *args)

    private fun getColor(id: Int) = activity.getColor(id)

    private fun dp(value: Int) = activity.dp(value)

    var snapshot: List<ChatItem> = emptyList()
        set(value) {
            field = value
            // Cartões de permissão e de subagente mostram dados de outros itens (posição na fila,
            // rótulo da filha): quando a sequência deles muda, todas as linhas são revalidadas.
            val pending = value.filter { it is ChatItem.Permission && it.chosen == null }
            val children = value.filterIsInstance<ChatItem.Child>()
            if (!sameByRef(pending, pendingPermissions) || !sameByRef(children, childItems)) renderGeneration++
            pendingPermissions = pending
            childItems = children
            // Só os cartões de subagente ainda presentes continuam no mapa (os outros não podem ficar presos).
            childCard.retainLive(value)
        }
    /** Trecho buscado na conversa (ver ChatSearch): marca as ocorrências nas mensagens; null = sem busca. */
    var highlight: String? = null
        set(value) {
            if (field != value) {
                field = value
                renderGeneration++
            }
        }
    /** Modo de visualização da tela (AppSettings.chatView), lido uma vez por redesenho. */
    var viewMode = AppSettings.VIEW_NORMAL
        set(value) {
            if (field != value) {
                field = value
                renderGeneration++
            }
        }
    /** Escala do texto da conversa (AppSettings.chatTextScale), lida uma vez por redesenho. */
    var chatScale = 1f
        set(value) {
            if (field != value) {
                field = value
                renderGeneration++
            }
        }

    /** Muda quando algo global (busca, modo, escala) exige reconstruir todas as linhas. */
    private var renderGeneration = 0
    private var pendingPermissions: List<ChatItem> = emptyList()
    private var childItems: List<ChatItem> = emptyList()

    private fun sameByRef(a: List<ChatItem>, b: List<ChatItem>): Boolean =
        a.size == b.size && a.indices.all { a[it] === b[it] }

    /** O que a linha montada mostra: se o item e a versão não mudaram, o ListView não remonta nada. */
    private class RowTag(val type: Int, val item: ChatItem, val version: Int, val generation: Int)

    override fun getCount() = snapshot.size
    override fun getItem(position: Int): Any = snapshot[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun isEnabled(position: Int) = false

    /** Respostas já separadas em partes e formatadas, por item (cache do adaptador). */
    private val answers = WeakHashMap<ChatItem.Assistant, ChatRender.Rendered>()

    /**
     * Última resposta em streaming e as partes já formatadas. A resposta cresce a cada aviso;
     * reaproveitar as partes concluídas evita reformatar o texto inteiro (O(n²)) a cada 150 ms.
     */
    private var streamItem: ChatItem.Assistant? = null
    private var streamRendered: ChatRender.Rendered? = null

    private val interactiveCards = ChatInteractiveCards(activity, { chatScale }, { notifyDataSetChanged() })
    private val childCard = ChatChildCard(activity, { chatScale }, { notifyDataSetChanged() })

    /** Um tipo de linha para cada tipo de item (o Android reaproveita só dentro do mesmo tipo). */
    override fun getViewTypeCount() = 11

    override fun getItemViewType(position: Int): Int = when (snapshot[position]) {
        is ChatItem.User -> 0
        is ChatItem.Assistant -> 1
        is ChatItem.Tool -> 2
        is ChatItem.Permission -> 3
        is ChatItem.Plan -> 4
        is ChatItem.Login -> 5
        is ChatItem.Info -> 6
        is ChatItem.Thinking -> 7
        is ChatItem.ToolGroup -> 8
        is ChatItem.Child -> 9
        is ChatItem.DateHeader -> 10
    }

    /**
     * Reaproveita a linha (e a view de texto dentro dela, quando o tipo
     * permite). Cada uso refaz todos os campos e listeners: nada do item
     * anterior fica na tela.
     */
    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val item = snapshot[position]
        val type = getItemViewType(position)
        val version = versionOf(item)
        val convert = convertView as? LinearLayout
        val tag = convert?.tag as? RowTag
        // Mesma linha, mesmo conteúdo: o ListView reusa a view sem refazer os filhos (o streaming
        // só remonta a resposta que mudou).
        if (tag != null && tag.type == type && tag.item === item && tag.version == version &&
            tag.generation == renderGeneration
        ) {
            return convert
        }
        val row = convert?.takeIf { tag?.type == type } ?: LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        row.setPadding(0, dp(4), 0, dp(4))
        // A view antiga é do mesmo tipo, e o construtor de cada tipo redefine todos os campos e listeners
        // dela (setOnClickListener(null) aqui a deixaria clicável e engoliria toques).
        val old = row.getChildAt(0)
        row.removeAllViews()
        row.addView(
            when (item) {
                is ChatItem.User -> userBubble(item, old as? LinearLayout)
                is ChatItem.Assistant -> assistantView(item, old as? LinearLayout)
                is ChatItem.Tool -> toolLine(item, old as? TextView)
                is ChatItem.Permission -> interactiveCards.permissionCard(item)
                is ChatItem.Plan -> planView(item, old as? TextView)
                is ChatItem.Login -> interactiveCards.loginCard(item)
                is ChatItem.Info -> infoView(item, old as? LinearLayout)
                is ChatItem.Thinking -> thinkingView(item, old as? TextView)
                is ChatItem.ToolGroup -> toolGroupLine(item, old as? TextView)
                is ChatItem.Child -> childCard.childCard(item)
                is ChatItem.DateHeader -> dateHeaderView(item, old as? TextView)
            },
        )
        row.tag = RowTag(type, item, version, renderGeneration)
        return row
    }

    /**
     * Versão barata do item: muda quando qualquer campo mostrado muda. Textos são comparados por
     * identidade (o agente os substitui ao atualizar), então não há hash de respostas grandes.
     */
    private fun versionOf(item: ChatItem): Int {
        var h = item.javaClass.name.hashCode()
        fun add(v: Int) {
            h = h * 31 + v
        }
        fun text(s: String?) = System.identityHashCode(s)
        when (item) {
            is ChatItem.User -> {
                add(text(item.text)); add(item.attachments.hashCode()); add(item.timestampMs.hashCode())
                add(item.queued.hashCode()); add(item.dropped.hashCode()); add(item.auto.hashCode())
            }
            is ChatItem.Assistant -> {
                add(text(item.text)); add(item.streaming.hashCode()); add(item.timestampMs.hashCode())
            }
            is ChatItem.Tool -> {
                add(text(item.id)); add(text(item.name)); add(text(item.summary)); add(text(item.output))
                add(item.state.ordinal); add(item.done.hashCode()); add(item.failed.hashCode())
                add(item.startedAtMs.hashCode()); add(item.endedAtMs.hashCode())
                add(text(item.toolName)); add(text(item.kind)); add(text(item.subagent))
                add(text(item.childSessionId)); add(item.hiddenByChild.hashCode())
            }
            is ChatItem.Permission -> {
                add(System.identityHashCode(item.requestId)); add(text(item.title)); add(text(item.summary))
                add(text(item.detail)); add(text(item.diff)); add(item.chosen?.id?.hashCode() ?: 0)
                add(item.answers?.hashCode() ?: 0); add(item.requestedAtMs.hashCode())
                add(text(item.childSessionId)); add(text(item.childTitle)); add(item.expanded.hashCode())
                add(item.confirmUntilMs.hashCode()); add(item.selected.hashCode()); add(item.otherText.hashCode())
            }
            is ChatItem.Login -> {
                add(item.state.ordinal); add(text(item.message))
            }
            is ChatItem.Plan -> {
                add(System.identityHashCode(item.entries)); add(item.entries.size)
                item.entries.forEach { add(text(it.text)); add(text(it.status)) }
            }
            is ChatItem.Info -> Unit
            is ChatItem.Thinking -> add(text(item.text))
            is ChatItem.ToolGroup -> item.tools.forEach { add(versionOf(it)) }
            is ChatItem.DateHeader -> add(item.day.hashCode())
            is ChatItem.Child -> {
                add(text(item.title)); add(text(item.agent)); add(text(item.description))
                add(item.state.ordinal); add(item.startedAtMs.hashCode()); add(item.endedAtMs.hashCode())
                add(text(item.error)); add(item.actions.size)
                item.actions.forEach {
                    add(text(it.id)); add(text(it.name)); add(text(it.summary)); add(it.state.ordinal)
                }
                add(text(item.result)); add(text(item.resultMessageId))
                add(item.resultTruncated.hashCode()); add(item.expanded.hashCode())
                add(System.identityHashCode(item.parentTool))
            }
        }
        return h
    }

    /** Mensagem do usuário; na fila ou descartada, uma linha pequena embaixo diz o que houve; com hora, ela vai discreta no canto. */
    private fun userBubble(item: ChatItem.User, old: LinearLayout?): View {
        val box = (old ?: LinearLayout(activity)).apply {
            removeAllViews()
            orientation = LinearLayout.VERTICAL
            // Na fila ou não enviada, a bolha fica mais apagada; as views são reaproveitadas, então isto vale em todo uso.
            alpha = if (item.queued || item.dropped) 0.6f else 1f
            setBackgroundResource(R.drawable.bubble_user)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { gravity = Gravity.END; leftMargin = dp(40) }
            setOnLongClickListener { activity.copy(item.text); true }
            contentDescription = null
            if (item.dropped) {
                // Não enviada: toque devolve o texto para a caixa, para editar e enviar de novo.
                setOnClickListener {
                    // Já há texto na caixa: não apaga, acrescenta numa linha nova.
                    val typed = activity.input.text.toString().trimEnd()
                    activity.input.setText(if (typed.isEmpty()) item.text else typed + "\n" + item.text)
                    activity.input.setSelection(activity.input.text.length)
                    activity.input.requestFocus()
                }
                isClickable = true
            } else {
                // Mesmo cuidado de toolLine: uma view reaproveitada não pode ficar clicável à toa.
                setOnClickListener(null)
                isClickable = false
            }
        }
        val body = item.text + item.attachments.joinToString("") { "\n📎 $it" }
        val note = when {
            item.queued -> getString(R.string.chat_queued)
            item.dropped -> getString(R.string.chat_dropped)
            else -> null
        }
        val shown = SpannableStringBuilder(body).apply {
            if (note != null) {
                append("\n")
                val start = length
                append(note)
                setSpan(RelativeSizeSpan(0.8f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val maxTextWidth = ((activity.contentWidthPx() * 0.82).toInt() - dp(28)).coerceAtLeast(dp(120))
        // WRAP_CONTENT explícito: o padrão de LinearLayout vertical é MATCH_PARENT, o que faz o
        // LinearLayout medir a bolha só pela largura do horário (WRAP_CONTENT) e espremer o texto.
        box.addView(
            TextView(activity).apply {
                text = marked(shown)
                setTextColor(getColor(R.color.key_text))
                textSize = 16f * chatScale
                maxWidth = maxTextWidth
                // Seleção parcial (copiar um comando ou trecho). Na mensagem não enviada o toque
                // devolve o texto à caixa: ali a seleção sairia com esse clique.
                setTextIsSelectable(!item.dropped)
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { gravity = Gravity.END }
        }
        if (!item.dropped && item.timestampMs > 0L) {
            footer.addView(TextView(activity).apply {
                text = formatTime(item.timestampMs)
                setTextColor(getColor(R.color.key_text))
                alpha = 0.85f
                textSize = 11.5f * chatScale
            })
        }
        footer.addView(copyButton(item.text.ifBlank { body.trimStart() }, R.string.chat_copy_user_desc, R.color.key_text))
        if (activity.canShowMessageActions(item)) footer.addView(messageActionsButton(item, R.color.key_text))
        box.addView(footer)
        return box
    }

    /** Resposta: texto com Markdown, blocos de código com botão Copiar e hora discreta ao terminar. */
    private fun assistantView(item: ChatItem.Assistant, old: LinearLayout?): View {
        val answer = answerOf(item)
        // Durante streaming de texto comum, atualiza só o último TextView in-place para não perder seleção nem piscar.
        if (item.streaming && old != null && old.tag === item && old.childCount == answer.parts.size && answer.parts.isNotEmpty()) {
            val lastBody = answer.bodies.last()
            val lastChild = old.getChildAt(old.childCount - 1)
            if (lastBody != null && lastChild is TextView) {
                lastChild.text = lastBody
                return old
            }
        }
        val box = (old ?: LinearLayout(activity)).apply {
            removeAllViews()
            orientation = LinearLayout.VERTICAL
            tag = if (item.streaming) item else null
            setOnLongClickListener { activity.copy(item.text); true }
        }
        for ((index, part) in answer.parts.withIndex()) {
            val body = answer.bodies[index]
            val last = index == answer.parts.size - 1
            if (body == null) box.addView(codeBlock(part)) else box.addView(prose(body, item, last))
        }
        val canActions = activity.canShowMessageActions(item)
        if (!item.streaming && (item.timestampMs > 0L || canActions)) {
            val footer = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            if (item.timestampMs > 0L) {
                footer.addView(TextView(activity).apply {
                    text = formatTime(item.timestampMs)
                    setTextColor(getColor(R.color.setup_muted_text))
                    textSize = 11.5f * chatScale
                    setPadding(dp(4), dp(2), dp(4), 0)
                })
            }
            footer.addView(copyButton(item.text, R.string.chat_copy_answer_desc, R.color.accent_text))
            if (canActions) footer.addView(messageActionsButton(item, R.color.accent_text))
            box.addView(footer)
        }
        return box
    }

    private fun copyButton(message: String, description: Int, textColor: Int) = TextView(activity).apply {
        setText(R.string.chat_copy_answer)
        setTextColor(getColor(textColor))
        textSize = 11.5f * chatScale
        gravity = Gravity.CENTER
        minWidth = dp(48)
        minHeight = dp(48)
        setPadding(dp(8), 0, dp(4), 0)
        contentDescription = getString(description)
        setOnClickListener { activity.copy(message) }
    }

    private fun messageActionsButton(item: ChatItem, color: Int) = TextView(activity).apply {
        text = "⋯"
        setTextColor(getColor(color))
        textSize = 18f
        gravity = Gravity.CENTER
        minWidth = dp(48)
        minHeight = dp(48)
        contentDescription = getString(R.string.chat_message_actions)
        setOnClickListener { activity.showMessageActions(item) }
    }

    /** Separador de dia discreto (Hoje, Ontem, 17 de nov.), centralizado em pílula. */
    private fun dateHeaderView(item: ChatItem.DateHeader, old: TextView?) = (old ?: TextView(activity)).apply {
        text = formatDay(item.day)
        setTextColor(getColor(R.color.setup_muted_text))
        textSize = 12f * chatScale
        setBackgroundResource(R.drawable.chip_bg)
        setPadding(dp(12), dp(4), dp(12), dp(4))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(8); bottomMargin = dp(4) }
    }

    private fun formatTime(timestampMs: Long): String =
        ChatTime.timeLabel(timestampMs, DateFormat.is24HourFormat(activity), locale = Locale.getDefault())

    private fun formatDay(day: LocalDate): String {
        val locale = Locale.getDefault()
        return ChatTime.dayLabel(
            day = day,
            today = LocalDate.now(),
            todayLabel = getString(R.string.chat_date_today),
            yesterdayLabel = getString(R.string.chat_date_yesterday),
            locale = locale,
            sameYearPattern = DateFormat.getBestDateTimePattern(locale, "MMMd"),
            otherYearPattern = DateFormat.getBestDateTimePattern(locale, "yMMMd"),
        )
    }

    /** Resposta já separada e formatada. Só guarda no cache o que não está em streaming. */
    private fun answerOf(item: ChatItem.Assistant): ChatRender.Rendered {
        if (item.streaming) return renderAnswer(item)
        if (streamItem === item) {
            streamItem = null
            streamRendered = null
        }
        answers[item]?.takeIf { it.text == item.text }?.let { return it }
        return renderAnswer(item).also { answers[item] = it }
    }

    /**
     * Markdown de cada parte de texto (null nas partes de código); os links já ficam marcados.
     * Em streaming, as partes que já terminaram (tudo menos a última) vêm do desenho anterior:
     * só a parte que ainda cresce é reformatada.
     */
    private fun renderAnswer(item: ChatItem.Assistant): ChatRender.Rendered {
        val parts = ChatRender.splitCode(item.text)
        val cached = streamRendered?.takeIf { item.streaming && streamItem === item }
        val bodies = ArrayList<CharSequence?>(parts.size)
        var reused = 0
        if (cached != null) {
            // A última parte pode estar mudando; só as anteriores são estáveis.
            val limit = minOf(cached.parts.size, parts.size) - 1
            while (reused < limit) {
                val before = cached.parts[reused]
                val now = parts[reused]
                if (before.text != now.text || before.isCode != now.isCode || before.language != now.language) break
                reused++
            }
        }
        for (index in parts.indices) {
            if (index < reused) {
                bodies += cached!!.bodies[index]
                continue
            }
            val part = parts[index]
            bodies += if (part.isCode) {
                null
            } else {
                SpannableStringBuilder(Markdown.render(part.text.trim('\n'), getColor(R.color.code_bg))).also {
                    if (!item.streaming) linkifyPreservingExisting(it)
                }
            }
        }
        val rendered = ChatRender.Rendered(item.text, parts, bodies)
        if (item.streaming) {
            streamItem = item
            streamRendered = rendered
        }
        return rendered
    }

    /**
     * Roda [Linkify.addLinks] para URLs soltas sem apagar os [URLSpan] já criados pelo [Markdown]
     * (`Linkify.addLinks` remove os `URLSpan` existentes antes de procurar novos).
     */
    private fun linkifyPreservingExisting(text: SpannableStringBuilder) {
        val existing = text.getSpans(0, text.length, URLSpan::class.java).map { span ->
            Triple(span, text.getSpanStart(span), text.getSpanEnd(span))
        }
        Linkify.addLinks(text, Linkify.WEB_URLS)
        for ((span, start, end) in existing) {
            if (start < 0 || end <= start || end > text.length) continue
            for (clash in text.getSpans(start, end, URLSpan::class.java)) {
                text.removeSpan(clash)
            }
            text.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun prose(body: CharSequence, item: ChatItem.Assistant, last: Boolean) = TextView(activity).apply {
        val visible = if (highlight.isNullOrBlank()) body else marked(SpannableStringBuilder(body))
        text = if (item.streaming && last) SpannableStringBuilder(visible).append(" ▍") else visible
        setTextColor(getColor(R.color.setup_text))
        textSize = 16f * chatScale
        setLineSpacing(0f, 1.2f)
        setPadding(dp(4), dp(4), dp(4), dp(4))
        setLinkTextColor(getColor(R.color.accent_text))
        // Seleção parcial do texto (copiar um comando ou trecho); segurar fora do texto ainda
        // copia a resposta toda (o listener do cartão).
        setTextIsSelectable(true)
        // Links abrem ao toque; a seleção continua valendo no clique longo.
        movementMethod = if (body is Spanned && body.getSpans(0, body.length, URLSpan::class.java).isNotEmpty()) {
            LinkMovementMethod.getInstance()
        } else {
            null
        }
    }

    private val codeSpans by lazy { CodeSpans(activity) }

    private fun codeBlock(part: ChatRender.Part): View {
        val block = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.compose_bg)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(4); bottomMargin = dp(4) }
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        header.addView(TextView(activity).apply {
            text = part.language
            textSize = 12f * chatScale
            setTextColor(getColor(R.color.setup_muted_text))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(TextView(activity).apply {
            setText(R.string.chat_copy_code)
            textSize = 13f * chatScale
            setTextColor(getColor(R.color.accent_text))
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { activity.copy(part.text) }
        })
        block.addView(header)
        block.addView(HorizontalScrollView(activity).apply {
            addView(TextView(activity).apply {
                val code = SpannableStringBuilder(part.text.trimEnd('\n'))
                codeSpans.paint(code, CodeHighlight.forLanguage(part.language))
                text = marked(code)
                typeface = Typeface.MONOSPACE
                textSize = 13f * chatScale
                setTextColor(getColor(R.color.setup_text))
                setHorizontallyScrolling(true)
                setPadding(dp(12), 0, dp(12), dp(10))
            })
        })
        return block
    }

    private fun toolLine(item: ChatItem.Tool, old: TextView?) = (old ?: TextView(activity)).apply {
        val output = item.output
        val line = activity.toolLineText(item)
        // Falha: a primeira linha do erro já aparece; o resto (e a saída de quem deu certo) abre num toque.
        val firstError = output?.takeIf { item.failed }?.lineSequence()?.firstOrNull { it.isNotBlank() }
        // Detalhado: o começo da saída fica embaixo da linha (a primeira linha de uma falha já é o erro).
        val excerpt = output?.takeIf { viewMode == AppSettings.VIEW_DETAILED }
            ?.lineSequence()?.dropWhile { it.isBlank() }?.take(ChatActivity.TOOL_EXCERPT_LINES)?.toList()?.takeIf { it.isNotEmpty() }
        text = when {
            output == null -> line
            excerpt != null -> "$line  ›\n" + excerpt.joinToString("\n")
            else -> "$line  ›" + firstError?.let { "\n$it" }.orEmpty()
        }
        maxLines = when {
            excerpt != null -> excerpt.size + 2
            firstError != null -> 3
            else -> 2
        }
        ellipsize = TextUtils.TruncateAt.END
        typeface = Typeface.MONOSPACE
        textSize = 12f * chatScale
        setTextColor(getColor(if (item.failed) R.color.setup_error_text else R.color.setup_muted_text))
        setPadding(dp(4), dp(2), dp(4), dp(2))
        gravity = Gravity.CENTER_VERTICAL
        if (output != null) {
            // Alvo de toque de 48dp (mínimo recomendado pelo Android).
            minHeight = dp(48)
            setBackgroundResource(activity.selectableBackground)
            setOnClickListener { activity.showDetails(R.string.chat_tool_output, "$line\n\n$output") }
            contentDescription = getString(R.string.chat_tool_output_description, listOfNotNull(line, firstError).joinToString(". "))
        } else {
            // setOnClickListener(null) deixaria a linha clicável (engolindo toques): desliga de vez.
            setOnClickListener(null)
            isClickable = false
            minHeight = 0
            background = null
            contentDescription = null
        }
    }

    /** Raciocínio do agente (só no modo Detalhado): itálico e discreto; o toque lê tudo. */
    private fun thinkingView(item: ChatItem.Thinking, old: TextView?) = (old ?: TextView(activity)).apply {
        text = getString(R.string.chat_thinking) + ": " + item.text
        // Linha reaproveitada: o estilo é refeito sempre, para não herdar o de outra linha.
        setTypeface(null, Typeface.ITALIC)
        textSize = 13f * chatScale
        setTextColor(getColor(R.color.setup_muted_text))
        maxLines = 6
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(4), dp(2), dp(4), dp(2))
        minHeight = dp(48)
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundResource(activity.selectableBackground)
        setOnClickListener { activity.showDetails(R.string.chat_thinking, item.text) }
        contentDescription = getString(R.string.chat_thinking_description)
    }

    /** Modo Resumo: ações seguidas numa linha só (contagem e as mais usadas); o toque lista cada uma. */
    private fun toolGroupLine(item: ChatItem.ToolGroup, old: TextView?) = (old ?: TextView(activity)).apply {
        val tools = item.tools
        // A última ação ainda em andamento aparece embaixo, para ver o que está rodando.
        val running = tools.lastOrNull { it.state == ToolState.RUNNING } ?: tools.lastOrNull { !it.done }
        // Só falha pinta o grupo de vermelho; cancelado/recusado é neutro.
        val failed = tools.any { it.state == ToolState.FAILED }
        val mark = when {
            failed -> "✕"
            running != null -> "…"
            // Cancelado ou recusado não é sucesso nem falha: marca neutra.
            tools.any { it.state == ToolState.CANCELLED || it.state == ToolState.REJECTED } -> "–"
            else -> "✓"
        }
        val counts = tools.groupBy { activity.toolLabel(it) }
            .entries.sortedByDescending { it.value.size }
            .take(3)
            .joinToString(", ") { "${it.value.size}× ${it.key}" }
        val summary = resources.getQuantityString(R.plurals.chat_tool_group, tools.size, tools.size) + " · " + counts
        val second = running?.let { "\n" + activity.toolLabel(it) + "  " + it.summary }
        text = "$mark $summary  ›" + second.orEmpty()
        // A linha de cima pode quebrar em duas; com a ação em andamento embaixo, cabem três.
        maxLines = if (second != null) 3 else 2
        ellipsize = TextUtils.TruncateAt.END
        typeface = Typeface.MONOSPACE
        textSize = 12f * chatScale
        setTextColor(getColor(if (failed) R.color.setup_error_text else R.color.setup_muted_text))
        setPadding(dp(4), dp(2), dp(4), dp(2))
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(48)
        setBackgroundResource(activity.selectableBackground)
        setOnClickListener { activity.showToolGroup(item) }
        contentDescription = getString(R.string.chat_tool_group_description, summary + running?.let { ". " + activity.toolLabel(it) + " " + it.summary }.orEmpty())
    }

    /**
     * Marca as ocorrências da busca (cor de destaque e negrito). Recebe uma cópia quando o texto
     * vem do cache, para a marcação não ficar guardada nele.
     */
    private fun marked(text: SpannableStringBuilder): SpannableStringBuilder {
        val needle = highlight?.trim().orEmpty()
        if (needle.isEmpty()) return text
        var from = 0
        while (from <= text.length - needle.length) {
            val at = text.indexOf(needle, from, ignoreCase = true)
            if (at < 0) break
            val end = at + needle.length
            text.setSpan(ForegroundColorSpan(getColor(R.color.accent_text)), at, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(StyleSpan(Typeface.BOLD), at, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            from = end
        }
        return text
    }

    /**
     * Reescreve só a linha de estado dos cartões que ainda rodam (chamado pelo relógio da faixa,
     * uma vez por segundo): nada de redesenhar a lista por causa do tempo.
     */
    fun refreshChildTimes() {
        childCard.refreshChildTimes()
    }

    private fun planView(item: ChatItem.Plan, old: TextView?) = (old ?: TextView(activity)).apply {
        text = getString(R.string.chat_plan) + "\n" + item.entries.joinToString("\n") { entry ->
            val mark = when (entry.status) { "completed" -> "☑"; "in_progress" -> "◐"; else -> "☐" }
            "$mark ${entry.text}"
        }
        textSize = 14f * chatScale
        setTextColor(getColor(R.color.setup_muted_text))
        setBackgroundResource(R.drawable.card_bg)
        setPadding(dp(14), dp(10), dp(14), dp(10))
    }

    /** Aviso da conversa; ações (link, Parar, Continuar, Trocar de modelo, outro agente, Detalhes) viram botões de 48 dp. */
    private fun infoView(item: ChatItem.Info, old: LinearLayout?): View {
        val box = (old ?: LinearLayout(activity)).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            removeAllViews()
            if (item.stopTurn || item.cancelCall) {
                setBackgroundResource(R.drawable.card_bg)
                setPadding(dp(14), dp(10), dp(14), dp(10))
            } else {
                background = null
                setPadding(dp(12), dp(6), dp(12), dp(6))
            }
        }
        val label = TextView(activity).apply {
            text = item.text
            gravity = Gravity.CENTER
            textSize = 13f * chatScale
            setTextColor(getColor(if (item.isError) R.color.setup_error_text else R.color.setup_muted_text))
            setOnLongClickListener { activity.copy(item.text); true }
        }
        box.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        fun action(title: String, colorRes: Int = R.color.accent_text, onClick: () -> Unit) {
            val button = Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
                text = title
                isAllCaps = false
                textSize = 13f * chatScale
                minHeight = dp(48)
                minimumHeight = dp(48)
                setTextColor(getColor(colorRes))
                setOnClickListener { onClick() }
            }
            box.addView(
                button,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        }
        val details = item.details
        val url = item.url
        if (url != null) action(item.urlLabel ?: url) { activity.openInfoUrl(url) }
        if (item.stopTurn && activity.engine?.busy == true) action(getString(R.string.chat_stop), R.color.setup_error_text) { activity.stopTurn() }
        if (item.cancelCall && activity.hasActiveAgentCall()) action(getString(R.string.call_cancel), R.color.setup_error_text) { activity.cancelAgentCall() }
        if (item.continueAgent) action(getString(R.string.chat_stuck_continue)) { activity.continueAgent() }
        // Outro agente primeiro: com a cota no fim, é o que continua o trabalho.
        if (item.handoff) action(getString(R.string.chat_handoff)) { activity.startHandoff() }
        if (item.freshHandoff) action(getString(R.string.chat_handoff_fresh)) { activity.startFreshHandoff() }
        if (item.changeModel) {
            val labelRes = if (item.stopTurn) R.string.chat_change_model_or_effort else R.string.chat_change_model
            action(getString(labelRes)) { activity.showModelSheet() }
        }
        if (details != null) action(getString(R.string.chat_error_details)) { activity.showDetails(R.string.chat_error_details, details) }
        return box
    }
}
