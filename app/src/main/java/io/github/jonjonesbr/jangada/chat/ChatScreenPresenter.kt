package io.github.jonjonesbr.jangada.chat

/**
 * Regras puras de apresentação da tela de chat (visibilidade de estado vazio, botão continuar,
 * faixa de permissão e necessidade de reler mudanças git ao fim do turno).
 */
internal object ChatScreenPresenter {

    data class ViewState(
        val showEmpty: Boolean,
        val showContinueChip: Boolean,
        val showPermissionBar: Boolean,
        val shouldRefreshChanges: Boolean,
    )

    fun derive(
        visibleSnapshotCount: Int,
        chatBusy: Boolean,
        chatInterrupted: Boolean,
        previousBusy: Boolean,
        pendingPermissions: Int,
    ): ViewState = ViewState(
        showEmpty = visibleSnapshotCount == 0,
        showContinueChip = chatInterrupted && !chatBusy,
        showPermissionBar = pendingPermissions > 0,
        shouldRefreshChanges = previousBusy && !chatBusy,
    )
}
