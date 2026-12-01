package io.github.jonjonesbr.jangada.chat

/** Consome um pedido de abertura somente quando o vínculo atual pode executá-lo. */
internal class AcpOpenRequestGate {
    private var consumed = false

    fun consume(started: Boolean, currentBinding: Boolean, folderBusy: Boolean): Boolean {
        if (consumed || !started || !currentBinding || folderBusy) return false
        consumed = true
        return true
    }
}
