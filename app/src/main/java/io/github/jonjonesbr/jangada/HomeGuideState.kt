package io.github.jonjonesbr.jangada

/** Em que ponto do primeiro uso a pessoa está. Puro, para os testes. */
internal sealed interface HomeGuideState {
    /** Falta escolher o agente (ou a instalação dele não deu certo). */
    object Choose : HomeGuideState
    data class Installing(val agentId: String) : HomeGuideState
    /** Há um agente com chat pronto: falta a primeira conversa. */
    data class Ready(val agentId: String) : HomeGuideState

    companion object {
        /**
         * [chosen]: o agente escolhido no guia ("" = nenhum). [chatAgents]: ids dos agentes com chat, na ordem do
         * catálogo. [installed]: os instalados; [busy]: os que estão instalando ou na fila.
         */
        fun of(chosen: String, chatAgents: List<String>, installed: Set<String>, busy: Set<String>): HomeGuideState {
            if (chosen in chatAgents && chosen in busy && chosen !in installed) return Installing(chosen)
            // O escolhido vem primeiro; quem instalou outro pela lista também segue adiante.
            val order = listOf(chosen).filter { it in chatAgents } + chatAgents
            order.firstOrNull { it in installed && it !in busy }?.let { return Ready(it) }
            order.firstOrNull { it in busy }?.let { return Installing(it) }
            return Choose
        }
    }
}
