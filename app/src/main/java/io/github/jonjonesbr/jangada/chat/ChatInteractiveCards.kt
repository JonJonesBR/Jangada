package io.github.jonjonesbr.jangada.chat

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.SystemClock
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R

/** Cartões interativos da conversa (permissão, plano, perguntas do usuário e login). */
internal class ChatInteractiveCards(
    private val activity: ChatActivity,
    private val chatScale: () -> Float,
    private val onChanged: () -> Unit,
) {
    private val scale: Float get() = chatScale()

    private fun getString(id: Int) = activity.getString(id)

    private fun getString(id: Int, vararg args: Any) = activity.getString(id, *args)

    private fun getColor(id: Int) = activity.getColor(id)

    private fun dp(value: Int) = activity.dp(value)

    /**
     * Cartão do pedido de permissão: o único lugar com Permitir e Recusar (a faixa fixa só mostra o
     * pedido). Mostra o comando inteiro, encadeado, a pasta de trabalho, o risco e a fila de pedidos;
     * em alto risco o Permitir pede um segundo toque.
     */
    fun permissionCard(item: ChatItem.Permission): View {
        if (item.questions.isNotEmpty()) return questionCard(item)
        // Plano: cartão próprio (Markdown, aprovação no cartão), como sempre foi.
        if (item.markdown || item.toolName == ChatEngine.PLAN_TOOL) return planCard(item)
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.card_bg)
            setPadding(dp(14), dp(12), dp(14), dp(10))
        }
        card.addView(TextView(activity).apply {
            text = getString(R.string.chat_permission_wants, activity.agentName)
            setTextColor(getColor(R.color.setup_text))
            textSize = 15f * scale
            setTypeface(typeface, Typeface.BOLD)
        })
        // Pedido de um subagente (sessão filha): diz qual, logo abaixo de "X quer permissão".
        item.childSessionId?.let { childId ->
            val label = ChildAgents.label(childId, activity.engine?.items?.toList().orEmpty(), item.childTitle)
            card.addView(TextView(activity).apply {
                text = if (label.isEmpty()) getString(R.string.chat_child_title)
                else getString(R.string.chat_permission_child, label)
                setTextColor(getColor(R.color.setup_muted_text))
                textSize = 12f * scale
                setTextIsSelectable(true)
                setPadding(0, dp(2), 0, 0)
            })
        }
        // De que ferramenta é o pedido: o nome do protocolo vira o rótulo humano (ex.: "shell" → Rodar comando).
        card.addView(TextView(activity).apply {
            text = ToolText.label(activity, item.toolName.ifEmpty { item.title })
            setTextColor(getColor(R.color.setup_muted_text))
            textSize = 13f * scale
            setPadding(0, dp(2), 0, 0)
        })
        val command = item.summary.ifBlank { item.title }
        // Edição/escrita não traz cwd: o próprio comando é o caminho do arquivo (vale para "fora do projeto").
        val analysis = PermissionRisk.analyze(
            command,
            PermissionRisk.workPath(item.workdir, item.toolName, command),
            activity.engine?.cwd,
        )
        val expanded = item.expanded
        // Leigo: só o essencial (o que o agente quer fazer, em até 2 linhas). Detalhes abre o resto.
        if (!expanded && command.isNotBlank()) {
            card.addView(TextView(activity).apply {
                text = command
                textSize = 14f * scale
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(getColor(R.color.setup_text))
                setPadding(0, dp(6), 0, dp(2))
            })
        }
        if (expanded && analysis.lines.isNotEmpty()) {
            card.addView(TextView(activity).apply {
                text = analysis.lines.joinToString("\n")
                typeface = Typeface.MONOSPACE
                textSize = 12f * scale
                setTextColor(getColor(R.color.setup_muted_text))
                setTextIsSelectable(true)
                setPadding(0, dp(6), 0, dp(2))
            })
        }
        if (expanded) {
            item.diff?.let { card.addView(diffView(it)) }
            if (item.detail.isNotEmpty()) {
                card.addView(TextView(activity).apply {
                    text = item.detail
                    textSize = 12f * scale
                    setTextColor(getColor(R.color.setup_muted_text))
                    setPadding(0, 0, 0, dp(4))
                })
            }
            if (!item.workdir.isNullOrBlank()) {
                card.addView(TextView(activity).apply {
                    text = getString(R.string.chat_permission_workdir, item.workdir)
                    typeface = Typeface.MONOSPACE
                    textSize = 11f * scale
                    setTextColor(getColor(R.color.setup_muted_text))
                    setPadding(0, dp(2), 0, dp(2))
                })
            }
        }
        if (item.chosen == null) {
            card.addView(Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
                text = getString(if (expanded) R.string.chat_permission_hide_full else R.string.chat_permission_show_full)
                isAllCaps = false
                textSize = 13f * scale
                minHeight = dp(48)
                setTextColor(getColor(R.color.accent_text))
                setOnClickListener {
                    item.expanded = !item.expanded
                    // Só o adaptador: um refresh() da tela pularia a rolagem da conversa.
                    onChanged()
                }
            })
        }
        if (analysis.high) {
            card.addView(TextView(activity).apply {
                text = getString(
                    R.string.chat_permission_risk,
                    analysis.reasons.joinToString(", ") { activity.riskReason(it) },
                )
                textSize = 13f * scale
                setTextColor(getColor(R.color.setup_error_text))
                setPadding(0, dp(4), 0, dp(2))
            })
        }
        val chosen = item.chosen
        if (chosen != null) {
            card.addView(TextView(activity).apply {
                text = activity.optionLabel(item, chosen)
                setTextColor(getColor(if (chosen.allows) R.color.setup_done_text else R.color.setup_error_text))
                textSize = 13f * scale
                setPadding(0, dp(4), 0, 0)
            })
            return card
        }
        // Fila: só o primeiro pedido pendente tem botões; os outros esperam a resposta dele.
        val pending = activity.pendingPermissions()
        val position = pending.indexOfFirst { it === item } + 1
        if (pending.size > 1 && position > 0) {
            card.addView(TextView(activity).apply {
                text = getString(R.string.chat_permission_queue, position, pending.size)
                textSize = 12f * scale
                setTextColor(getColor(R.color.setup_muted_text))
                setPadding(0, dp(2), 0, 0)
            })
        }
        if (position > 1) {
            card.addView(TextView(activity).apply {
                text = getString(R.string.chat_permission_wait_previous, 1, pending.size)
                textSize = 12f * scale
                setTextColor(getColor(R.color.setup_muted_text))
                setPadding(0, dp(4), 0, 0)
            })
        } else {
            addPermissionButtons(card, item, analysis)
        }
        return card
    }

    /**
     * Permitir e Recusar lado a lado (só o primeiro pedido pendente), com as demais opções como
     * botões de texto embaixo. "Sempre" some no ACP e em alto risco.
     */
    private fun addPermissionButtons(
        card: LinearLayout,
        item: ChatItem.Permission,
        analysis: PermissionRisk.Analysis,
    ) {
        val allow = item.options.firstOrNull { it.kind == PermissionOption.Kind.ALLOW_ONCE }
        val deny = item.options.firstOrNull { it.kind == PermissionOption.Kind.REJECT_ONCE }
        if (allow != null || deny != null) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            if (allow != null) {
                val confirming = item.confirmUntilMs > SystemClock.elapsedRealtime()
                val button = Button(activity).apply {
                    text = if (confirming) getString(R.string.chat_permission_confirm) else activity.optionLabel(item, allow)
                    isAllCaps = false
                    textSize = 14f * scale
                    minHeight = dp(48)
                    backgroundTintList = ColorStateList.valueOf(getColor(R.color.key_active))
                    setTextColor(getColor(R.color.setup_on_accent))
                    setOnClickListener { activity.askPermission(item, allow, analysis) }
                }
                row.addView(
                    button,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) },
                )
            }
            if (deny != null) {
                val button = Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
                    text = getString(R.string.chat_deny)
                    isAllCaps = false
                    textSize = 14f * scale
                    minHeight = dp(48)
                    setTextColor(getColor(R.color.setup_error_text))
                    setOnClickListener { activity.engine?.answer(item, deny) }
                }
                row.addView(
                    button,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
            }
            card.addView(
                row,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        val hideAlways = activity.engine is AcpChat || analysis.high
        val extra = item.options.filter { option ->
            when (option.kind) {
                PermissionOption.Kind.ALLOW_ONCE, PermissionOption.Kind.REJECT_ONCE -> false
                PermissionOption.Kind.ALLOW_ALWAYS -> !hideAlways
                // Tipo fora do protocolo no ACP pode liberar amplo (allow_session), e em alto risco
                // não passaria pelo segundo toque: não vira botão.
                PermissionOption.Kind.OTHER -> activity.engine !is AcpChat && !analysis.high
                PermissionOption.Kind.REJECT_ALWAYS -> true
            }
        }
        if (extra.isEmpty()) return
        val more = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        for (option in extra) {
            val button = Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
                text = activity.optionLabel(item, option)
                isAllCaps = false
                textSize = 14f * scale
                setTextColor(getColor(if (option.allows) R.color.accent_text else R.color.setup_error_text))
                setOnClickListener { activity.engine?.answer(item, option) }
            }
            more.addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        card.addView(more)
    }

    /** Plano do ExitPlanMode: resumo em Markdown e aprovação no cartão (sem risco nem fila). */
    private fun planCard(item: ChatItem.Permission): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.card_bg)
            setPadding(dp(14), dp(12), dp(14), dp(10))
        }
        card.addView(TextView(activity).apply {
            text = getString(R.string.chat_plan_wants, activity.agentName)
            setTextColor(getColor(R.color.setup_text))
            textSize = 15f * scale
            setTypeface(typeface, Typeface.BOLD)
        })
        if (item.summary.isNotEmpty()) {
            card.addView(TextView(activity).apply {
                text = Markdown.render(item.summary, getColor(R.color.code_bg))
                textSize = 14f * scale
                maxLines = 25
                setTextColor(getColor(R.color.setup_text))
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(6), 0, dp(4))
                // Texto cortado (reticências na última linha): tocar mostra o plano inteiro.
                setOnClickListener {
                    val lay = this.layout
                    if (lay != null && lay.getEllipsisCount(lay.lineCount - 1) > 0) {
                        activity.showDetails(R.string.chat_permission_full, item.summary)
                    }
                }
            })
        }
        // Fila: fora a vez, só o cabeçalho e o resumo; a aprovação é do primeiro pedido pendente.
        if (item.chosen == null && !activity.isFirstPending(item)) {
            card.addView(TextView(activity).apply {
                text = getString(R.string.chat_permission_wait_previous, 1, activity.pendingPermissions().size)
                textSize = 12f * scale
                setTextColor(getColor(R.color.setup_muted_text))
                setPadding(0, dp(4), 0, 0)
            })
            return card
        }
        if (item.detail.isNotEmpty()) {
            card.addView(TextView(activity).apply {
                text = item.detail
                textSize = 12f * scale
                setTextColor(getColor(R.color.setup_muted_text))
                setPadding(0, 0, 0, dp(4))
            })
        }
        val chosen = item.chosen
        if (chosen != null) {
            card.addView(TextView(activity).apply {
                text = activity.optionLabel(item, chosen)
                setTextColor(getColor(if (chosen.allows) R.color.setup_done_text else R.color.setup_error_text))
                textSize = 13f * scale
                setPadding(0, dp(4), 0, 0)
            })
            return card
        }
        val buttons = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        // Permitir primeiro e em destaque; as outras opções como botões de texto.
        for (option in item.options.sortedBy { it.kind.ordinal }) {
            // Tipo fora do protocolo no ACP pode liberar amplo (allow_session): não vira botão.
            if (option.kind == PermissionOption.Kind.OTHER && activity.engine is AcpChat) continue
            val primary = option.kind == PermissionOption.Kind.ALLOW_ONCE
            val button = if (primary) Button(activity) else Button(activity, null, android.R.attr.borderlessButtonStyle)
            button.text = activity.optionLabel(item, option)
            button.isAllCaps = false
            button.textSize = 14f * scale
            if (primary) {
                button.backgroundTintList = ColorStateList.valueOf(getColor(R.color.key_active))
                button.setTextColor(getColor(R.color.setup_on_accent))
            } else {
                button.setTextColor(getColor(if (option.allows) R.color.accent_text else R.color.setup_error_text))
            }
            button.setOnClickListener { activity.engine?.answer(item, option) }
            buttons.addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        card.addView(buttons)
        return card
    }

    /**
     * Cartão das perguntas do AskUserQuestion. Todo o estado (opções marcadas e texto livre) fica
     * em [ChatItem.Permission.selected] e [ChatItem.Permission.otherText]: a lista redesenha a qualquer
     * momento, então a tela nunca guarda seleção só na View.
     */
    private fun questionCard(item: ChatItem.Permission): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.card_bg)
            setPadding(dp(14), dp(12), dp(14), dp(10))
        }
        card.addView(TextView(activity).apply {
            text = getString(R.string.chat_question_wants, activity.agentName)
            setTextColor(getColor(R.color.setup_text))
            textSize = 15f * scale
            setTypeface(typeface, Typeface.BOLD)
        })
        val chosen = item.chosen
        val answers = item.answers
        if (chosen != null && !chosen.allows) {
            card.addView(TextView(activity).apply {
                text = getString(R.string.chat_question_skipped)
                setTextColor(getColor(R.color.setup_error_text))
                textSize = 13f * scale
                setPadding(0, dp(4), 0, 0)
            })
            return card
        }
        if (chosen != null) {
            // Já respondida: pergunta e resposta, sem as opções.
            for (question in item.questions) {
                card.addView(TextView(activity).apply {
                    text = question.text + "\n→ " + answers?.get(question.text).orEmpty()
                    setTextColor(getColor(R.color.setup_text))
                    textSize = 14f * scale
                    setPadding(0, dp(6), 0, dp(2))
                })
            }
            return card
        }
        // Fila: fora a vez, só o título da pergunta; opções e o botão Responder ficam para o primeiro.
        if (!activity.isFirstPending(item)) {
            for (question in item.questions) {
                if (question.header.isNotEmpty()) {
                    card.addView(TextView(activity).apply {
                        text = question.header
                        setTextColor(getColor(R.color.setup_muted_text))
                        textSize = 12f * scale
                        setPadding(0, dp(8), 0, 0)
                    })
                }
                card.addView(TextView(activity).apply {
                    text = question.text
                    setTextColor(getColor(R.color.setup_text))
                    textSize = 15f * scale
                    setPadding(0, dp(4), 0, dp(2))
                })
            }
            card.addView(TextView(activity).apply {
                text = getString(R.string.chat_permission_wait_previous, 1, activity.pendingPermissions().size)
                textSize = 12f * scale
                setTextColor(getColor(R.color.setup_muted_text))
                setPadding(0, dp(4), 0, 0)
            })
            return card
        }
        item.questions.forEachIndexed { q, question ->
            if (question.header.isNotEmpty()) {
                card.addView(TextView(activity).apply {
                    text = question.header
                    setTextColor(getColor(R.color.setup_muted_text))
                    textSize = 12f * scale
                    setPadding(0, dp(8), 0, 0)
                })
            }
            card.addView(TextView(activity).apply {
                text = question.text
                setTextColor(getColor(R.color.setup_text))
                textSize = 15f * scale
                setPadding(0, dp(4), 0, dp(2))
            })
            val marked = item.selected[q].orEmpty()
            val otherText = item.otherText[q]
            question.options.forEachIndexed { o, option ->
                val on = marked.contains(o)
                val mark = when {
                    question.multiSelect -> if (on) "☑ " else "☐ "
                    else -> if (on) "◉ " else "○ "
                }
                card.addView(questionRow(mark + option.label, option.description, on, option.label) {
                    if (question.multiSelect) {
                        val set = item.selected.getOrPut(q) { HashSet() }
                        if (!set.add(o)) set.remove(o)
                    } else {
                        item.selected[q] = mutableSetOf(o)
                        item.otherText.remove(q)
                    }
                    onChanged()
                })
            }
            if (otherText != null) {
                val mark = if (question.multiSelect) "☑ " else "◉ "
                card.addView(questionRow(mark + otherText, "", true, otherText) { editOther(item, q, question.multiSelect) })
            }
            card.addView(questionRow(getString(R.string.chat_question_other), "", false, getString(R.string.chat_question_other)) {
                editOther(item, q, question.multiSelect)
            })
        }
        val buttons = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val answer = Button(activity).apply {
            text = getString(R.string.chat_question_answer)
            isAllCaps = false
            textSize = 14f * scale
            backgroundTintList = ColorStateList.valueOf(getColor(R.color.key_active))
            setTextColor(getColor(R.color.setup_on_accent))
            setOnClickListener { sendQuestionAnswers(item) }
        }
        val skip = Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
            text = getString(R.string.chat_question_skip)
            isAllCaps = false
            textSize = 14f * scale
            setTextColor(getColor(R.color.setup_error_text))
            setOnClickListener { activity.engine?.answer(item, item.options.first { it.kind == PermissionOption.Kind.REJECT_ONCE }) }
        }
        buttons.addView(answer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        buttons.addView(skip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(buttons)
        return card
    }

    /** Uma opção do cartão de perguntas: linha clicável com a marca, o rótulo e a descrição (se houver). */
    private fun questionRow(label: String, description: String, on: Boolean, spoken: String, onClick: () -> Unit) =
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(activity.selectableBackground)
            setPadding(dp(4), dp(6), dp(4), dp(6))
            isClickable = true
            isFocusable = true
            minimumHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = if (description.isBlank()) spoken else "$spoken, $description"
            val stateLabel = if (on) R.string.chat_question_selected else R.string.chat_question_not_selected
            ViewCompat.setStateDescription(this, getString(stateLabel))
            addView(TextView(activity).apply {
                text = label
                setTextColor(getColor(R.color.setup_text))
                textSize = 14f * scale
            })
            if (description.isNotEmpty()) {
                addView(TextView(activity).apply {
                    text = description
                    setTextColor(getColor(R.color.setup_muted_text))
                    textSize = 12f * scale
                })
            }
            setOnClickListener { onClick() }
        }

    /** Abre o campo de "Outra resposta" da pergunta [q], preenchido com o texto atual. */
    private fun editOther(item: ChatItem.Permission, q: Int, multiSelect: Boolean) {
        val field = EditText(activity).apply {
            setText(item.otherText[q].orEmpty())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val content = LinearLayout(activity).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(field)
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.chat_question_other)
            .setView(content)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val text = field.text.toString().trim()
                if (text.isEmpty()) return@setPositiveButton
                item.otherText[q] = text
                if (!multiSelect) item.selected.remove(q)
                onChanged()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Responder: junta as escolhas de cada pergunta; se faltar alguma, avisa e não envia. */
    private fun sendQuestionAnswers(item: ChatItem.Permission) {
        val answers = LinkedHashMap<String, String>()
        for ((q, question) in item.questions.withIndex()) {
            val parts = mutableListOf<String>()
            question.options.forEachIndexed { o, option ->
                if (item.selected[q]?.contains(o) == true) parts += option.label
            }
            item.otherText[q]?.let { parts += it }
            if (parts.isEmpty()) {
                Toast.makeText(activity, R.string.chat_question_missing, Toast.LENGTH_SHORT).show()
                return
            }
            answers[question.text] = parts.joinToString(", ")
        }
        (activity.engine as? ChatEngine)?.answerQuestions(item, answers)
    }

    /** Trecho de edição (linhas "- " em vermelho e "+ " em verde) com o fundo dos blocos de código. */
    private fun diffView(diff: String) = TextView(activity).apply {
        typeface = Typeface.MONOSPACE
        textSize = 12f * scale
        setTextColor(getColor(R.color.setup_text))
        setBackgroundResource(R.drawable.compose_bg)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(2); bottomMargin = dp(6) }
        setLineSpacing(0f, 1.1f)
        text = SpannableStringBuilder().apply {
            for ((index, line) in diff.lines().withIndex()) {
                if (index > 0) append('\n')
                val start = length
                append(line)
                val color = when {
                    line.startsWith("- ") -> R.color.setup_error_text
                    line.startsWith("+ ") -> R.color.setup_done_text
                    else -> R.color.setup_muted_text
                }
                setSpan(ForegroundColorSpan(getColor(color)), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    /** Cartão que guia o primeiro login do agente. */
    fun loginCard(item: ChatItem.Login): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.card_bg)
            setPadding(dp(16), dp(14), dp(16), dp(12))
        }
        card.addView(TextView(activity).apply {
            text = getString(R.string.login_title, activity.agentName)
            setTextColor(getColor(R.color.setup_text))
            textSize = 16f * scale
            setTypeface(typeface, Typeface.BOLD)
        })
        val viaBrowser = item.options.any { it.kind == AuthOption.Kind.AGENT }
        card.addView(TextView(activity).apply {
            text = getString(if (viaBrowser) R.string.login_browser_hint else R.string.login_screen_hint)
            setTextColor(getColor(R.color.setup_muted_text))
            textSize = 14f * scale
            setLineSpacing(0f, 1.15f)
            setPadding(0, dp(6), 0, dp(8))
        })
        when (item.state) {
            ChatItem.Login.State.WORKING -> {
                card.addView(TextView(activity).apply {
                    setText(R.string.login_waiting)
                    setTextColor(getColor(R.color.accent_text))
                    textSize = 14f * scale
                })
                card.addView(
                    Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
                        setText(R.string.chat_login_cancel)
                        isAllCaps = false
                        textSize = 14f * scale
                        setTextColor(getColor(R.color.accent_text))
                        setOnClickListener { (activity.engine as? AcpChat)?.cancelLogin(item) }
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )
            }
            ChatItem.Login.State.DONE -> card.addView(TextView(activity).apply {
                setText(R.string.login_done)
                setTextColor(getColor(R.color.setup_done_text))
                textSize = 14f * scale
            })
            else -> {
                item.message?.let { message ->
                    card.addView(TextView(activity).apply {
                        text = message
                        setTextColor(getColor(R.color.setup_error_text))
                        textSize = 13f * scale
                        setPadding(0, 0, 0, dp(6))
                    })
                }
                for ((index, option) in item.options.withIndex()) {
                    val primary = index == 0
                    val button = if (primary) Button(activity) else Button(activity, null, android.R.attr.borderlessButtonStyle)
                    button.text = when (option.kind) {
                        AuthOption.Kind.AGENT -> option.name
                        AuthOption.Kind.TERMINAL -> getString(R.string.login_in_terminal, option.name)
                        AuthOption.Kind.AGENT_SCREEN -> getString(R.string.login_open_screen, activity.agentName)
                    }
                    button.isAllCaps = false
                    button.textSize = 14f * scale
                    if (primary) {
                        button.backgroundTintList = ColorStateList.valueOf(getColor(R.color.key_active))
                        button.setTextColor(getColor(R.color.setup_on_accent))
                    } else {
                        button.setTextColor(getColor(R.color.accent_text))
                    }
                    button.setOnClickListener { activity.startLogin(item, option) }
                    card.addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
            }
        }
        return card
    }
}
