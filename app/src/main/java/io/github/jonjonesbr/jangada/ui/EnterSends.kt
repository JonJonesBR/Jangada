package io.github.jonjonesbr.jangada.ui

import android.text.Editable

/**
 * "Enter envia" do terminal e do chat: guarda a posição do Enter recém-digitado e, com o ajuste
 * ligado, apaga a quebra de linha e manda o texto. A tela dona do campo decide o que fazer no resto.
 */
internal class EnterSends(
    private val enabled: () -> Boolean,
    private val onSend: () -> Unit,
) {
    private var at = -1

    fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
        at = if (count == 1 && before == 0 && s?.getOrNull(start) == '\n') start else -1
    }

    /** Devolve true quando o Enter virou envio (a tela deve parar o tratamento do texto). */
    fun afterTextChanged(s: Editable?): Boolean {
        val hit = at
        at = -1
        if (hit < 0 || s == null || s.length <= 1 || hit >= s.length || !enabled()) return false
        s.delete(hit, hit + 1)
        onSend()
        return true
    }
}
