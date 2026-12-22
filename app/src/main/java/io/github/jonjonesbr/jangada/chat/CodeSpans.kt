package io.github.jonjonesbr.jangada.chat

import android.content.Context
import android.text.Spannable
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import io.github.jonjonesbr.jangada.R

/** Pinta um texto com as marcas de [CodeHighlight], nas cores do tema. */
internal class CodeSpans(context: Context) {
    private val keyword = context.getColor(R.color.code_keyword)
    private val string = context.getColor(R.color.code_string)
    private val number = context.getColor(R.color.code_number)
    private val comment = context.getColor(R.color.code_comment)

    /** Classe própria: tirar as cores antigas do editor não pode levar outros estilos. */
    private class CodeColor(color: Int) : ForegroundColorSpan(color)

    /** Colore [text] inteiro, no lugar das cores postas antes por esta classe. */
    fun paint(text: Spannable, syntax: CodeHighlight.Syntax?) {
        clear(text)
        add(text, 0, CodeHighlight.tokens(text.toString(), syntax, MAX_TOKENS))
    }

    /** Aplica [tokens] a partir de [offset], sem mexer no resto. */
    fun add(text: Spannable, offset: Int, tokens: List<CodeHighlight.Token>) {
        for (token in tokens) {
            text.setSpan(
                CodeColor(colorOf(token.kind)), offset + token.start, offset + token.end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
    }

    fun clear(text: Spannable) {
        for (span in text.getSpans(0, text.length, CodeColor::class.java)) text.removeSpan(span)
    }

    private fun colorOf(kind: CodeHighlight.Kind): Int = when (kind) {
        CodeHighlight.Kind.KEYWORD -> keyword
        CodeHighlight.Kind.STRING -> string
        CodeHighlight.Kind.NUMBER -> number
        CodeHighlight.Kind.COMMENT -> comment
    }

    companion object {
        /** Cada marca vira um estilo que o Android percorre ao desenhar: acima disto, a rolagem pesa. */
        const val MAX_TOKENS = 4000
    }
}
