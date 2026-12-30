package io.github.jonjonesbr.jangada.chat

import org.json.JSONObject
import java.time.LocalDate

/**
 * Ciclo de vida de uma ação do agente ([ChatItem.Tool]). CANCELLED é o turno parado antes de a ação
 * responder; REJECTED é o usuário recusando o pedido de permissão dela (os dois chegam como "failed").
 */
enum class ToolState { PENDING, RUNNING, DONE, FAILED, CANCELLED, REJECTED }

/**
 * Ciclo de vida de um subagente (sessão filha que o agente abriu): rodando, concluído, falhou ou
 * foi interrompido (o turno parou antes de ele terminar).
 */
enum class ChildState { RUNNING, DONE, FAILED, INTERRUPTED }

/** Um item da conversa mostrada no chat (igual para todos os agentes). */
sealed class ChatItem {
    /** Mensagem enviada pelo usuário; [timestampMs] é época em ms (0 = desconhecido, ex.: replay ACP antigo). */
    class User(val text: String, val attachments: List<String> = emptyList(), val timestampMs: Long = 0L) : ChatItem() {
        /** Na fila: ainda não foi enviada ao agente (espera o turno atual terminar). */
        var queued = false
        /** Descartada antes de ir ao agente (Parar, agente encerrado ou turno com erro); toque para editar. */
        var dropped = false
        /**
         * Mensagem que o app mandou ao agente sozinho (ex.: a cutucada de fim de turno, ver
         * [AcpChat.retryDangling]): não é da pessoa, então não vira bolha dela na tela (ver
         * [ChatView.arrange]), nem entra em exportação ou handoff.
         */
        var auto = false
        /** Os arquivos de [attachments], sem a imagem (ela é refeita do arquivo): servem para reenviar a mensagem. */
        var files: List<Attachment> = emptyList()
    }
    /** Resposta do agente; [timestampMs] é época em ms (0 = desconhecido), atualizado ao fim do streaming. */
    class Assistant(var text: String, var streaming: Boolean, var timestampMs: Long = 0L) : ChatItem()
    class Tool(val id: String, var name: String, var summary: String) : ChatItem() {
        var done = false
        var failed = false
        /** O que a ação devolveu (ver [ToolOutput]), mostrado num toque; null = nada. */
        var output: String? = null
        /** Estado do ciclo de vida (o protocolo informa o status; ver [AcpParse.toolState]). */
        var state = ToolState.PENDING
        /** elapsedRealtime de quando a ação começou a rodar (0 = ainda não rodou). */
        var startedAtMs = 0L
        /** elapsedRealtime de quando a ação terminou (0 = ainda não terminou). */
        var endedAtMs = 0L
        /** Nome da ferramenta como o agente a chama (ex.: "shell"); [name] é o rótulo humano. */
        var toolName = ""
        /** Tipo da ferramenta no protocolo (ex.: "execute", "edit"); vazio quando o agente não informa. */
        var kind = ""
        /** Agente filho que esta ação abriu (ex.: "explore"); só faz sentido no subagent. */
        var subagent = ""
        /** Sessão filha que esta ação abriu (rawOutput.metadata do subagent); vazio quando não há. */
        var childSessionId = ""
        /** O cartão da filha tomou o lugar desta ação: continua escondida mesmo se o cartão sair. */
        var hiddenByChild = false

        /**
         * Aplica um estado novo, com a hora recebida (função pura: a tela e os testes passam o [now]).
         * Os tempos são gravados uma vez só — o primeiro RUNNING marca o início e o primeiro estado
         * terminal marca o fim —, para a duração não mudar quando o agente repete a atualização.
         * [done] vale para todo estado terminal; [failed] só para FAILED (cancelado e recusado não são falha).
         */
        fun mark(state: ToolState, now: Long) {
            this.state = state
            when (state) {
                ToolState.RUNNING -> if (startedAtMs == 0L) startedAtMs = now
                ToolState.DONE, ToolState.FAILED, ToolState.CANCELLED, ToolState.REJECTED ->
                    if (endedAtMs == 0L) endedAtMs = now
                ToolState.PENDING -> Unit
            }
            done = state != ToolState.PENDING && state != ToolState.RUNNING
            failed = state == ToolState.FAILED
        }
    }

    /**
     * Pedido de permissão; [chosen] guarda a opção escolhida (null = esperando).
     * [summary] é o comando ou caminho; [detail] é a descrição extra que o agente mandou (opcional).
     * [diff] é o trecho que a ação altera num arquivo (ver [DiffText]), quando há.
     */
    class Permission(
        val requestId: Any,
        val title: String,
        val summary: String,
        val options: List<PermissionOption>,
        val input: JSONObject = JSONObject(),
        val toolName: String = "",
        val detail: String = "",
        val diff: String? = null,
        /** Perguntas do AskUserQuestion (cartão próprio, em vez do de permissão). */
        val questions: List<Question> = emptyList(),
        /** O resumo é Markdown (plano do ExitPlanMode). */
        val markdown: Boolean = false,
        /** Pasta de trabalho do pedido (o "cwd" que o agente mandou); null quando ele não informa. */
        val workdir: String? = null,
    ) : ChatItem() {
        var chosen: PermissionOption? = null
        /** Respostas enviadas (pergunta → resposta); null enquanto não respondeu. */
        var answers: Map<String, String>? = null
        /** elapsedRealtime de quando o pedido chegou (0 = desconhecido); base do tempo de espera. */
        var requestedAtMs: Long = 0L
        /** Sessão filha (subagente do opencode) que fez o pedido; null quando veio da sessão principal. */
        var childSessionId: String? = null
        /** Título da sessão filha, do meta do pedido (rotula o subagente quando o cartão ainda não existe). */
        var childTitle: String = ""
        /** Estado da tela: o cartão está aberto mostrando o comando/diff inteiro. */
        var expanded: Boolean = false
        /** Estado da tela: até quando (elapsedRealtime) o Permitir espera o segundo toque; 0 = sem confirmação. */
        var confirmUntilMs: Long = 0L
        /** Estado da tela (só na thread principal): pergunta → índices das opções marcadas. */
        val selected: MutableMap<Int, MutableSet<Int>> = HashMap()
        /** Estado da tela (só na thread principal): pergunta → texto de "Outra resposta". */
        val otherText: MutableMap<Int, String> = HashMap()
    }

    /**
     * Cartão de login: o agente precisa que o usuário entre na conta.
     * Cada opção é um jeito de entrar (pelo navegador, ou pela tela do agente).
     */
    class Login(val options: List<AuthOption>) : ChatItem() {
        enum class State { WAITING, WORKING, DONE, FAILED }
        var state = State.WAITING
        var message: String? = null
    }

    /** Plano de trabalho do agente (lista de tarefas que ele vai atualizando). */
    class Plan(var entries: List<PlanEntry>) : ChatItem()
    /**
     * [details]: texto técnico (ex.: saída de erro do agente), mostrado sob o link "Detalhes".
     * [url]: endereço aberto pelo link [urlLabel] (ex.: assinar um plano).
     */
    class Info(
        val text: String,
        val isError: Boolean = false,
        val details: String? = null,
        val url: String? = null,
        val urlLabel: String? = null,
        /** Mostra o link "Trocar de modelo" (cota do modelo esgotada). */
        val changeModel: Boolean = false,
        /** Mostra o link "Continuar" (o agente espera algo que o app não recebeu; ver [AgentChat.continueStuck]). */
        val continueAgent: Boolean = false,
        /** Mostra o link "Continuar com outro agente" (cota esgotada; ver [HandoffFlow]). Nunca envia nada sozinho. */
        val handoff: Boolean = false,
        /** Mostra o link "Continuar em conversa nova" no mesmo agente (ver [HandoffFlow.startFresh]). */
        val freshHandoff: Boolean = false,
        /** Mostra o aviso como cartão discreto com opção "Parar" quando há turno ativo (disjuntor humano). */
        val stopTurn: Boolean = false,
        /** Mostra o aviso como cartão com opção "Cancelar chamada" enquanto a chamada delegada estiver ativa. */
        var cancelCall: Boolean = false,
    ) : ChatItem()
    /** Raciocínio do agente: sempre guardado na conversa; a tela decide se mostra (ver [ChatView]). */
    class Thinking(var text: String) : ChatItem()
    /**
     * Ações seguidas agrupadas (modo Resumo). Só de exibição: nunca entra em
     * `chat.items`; [ChatView.arrange] monta na hora, a partir das ações de verdade.
     */
    class ToolGroup(val tools: List<Tool>) : ChatItem()
    /**
     * Separador de dia entre mensagens ("Hoje", "Ontem", "17 de nov."). Só de exibição: nunca entra
     * em `chat.items`; [ChatView.arrange] monta na hora a partir do horário das mensagens visíveis.
     */
    class DateHeader(val day: LocalDate) : ChatItem()

    /**
     * Subagente que o agente abriu (sessão filha; hoje só o opencode manda). Só de exibição: o
     * cartão do pai ([parentTool]) some da conversa e dá lugar a este (ver [ChatView.arrange]).
     * [title] é o título da sessão filha (quase sempre automático, por isso não serve de descrição);
     * [description] e [agent] vêm do tool call do pai. Só a thread principal mexe neste item.
     */
    class Child(
        var title: String,
        val sessionId: String,
        val parentSessionId: String,
        val depth: Int,
    ) : ChatItem() {
        /** Agente filho (ex.: "explore"), do rawInput do tool call do pai. */
        var agent = ""
        /** O que o subagente faz (a descrição do tool call do pai). */
        var description = ""
        var state = ChildState.RUNNING
        /** elapsedRealtime de quando ele começou (0 = ainda não informado). */
        var startedAtMs = 0L
        /** elapsedRealtime de quando ele terminou (0 = ainda rodando). */
        var endedAtMs = 0L
        /** Mensagem de erro, quando falhou. */
        var error: String? = null
        /** Ações dele, na ordem em que chegaram (no máximo [ChildAgents.MAX_ACTIONS]). */
        val actions = mutableListOf<ChildAction>()
        /** O que ele respondeu (só aparece quando termina). */
        var result = ""
        /** messageId do trecho de resposta em [result]; um id novo recomeça o texto. */
        var resultMessageId: String? = null
        /** [result] já foi cortado no limite: o resto que chegar é ignorado. */
        var resultTruncated = false
        /** Estado da tela: o cartão está aberto (ações e resultado inteiro). */
        var expanded = false
        /** O cartão `subagent` do pai que abriu esta filha; null quando não deu para ligar. */
        var parentTool: Tool? = null
    }
}

/** Uma ação de um subagente ([ChatItem.Child]); nome e resumo são os do tool call da filha. */
class ChildAction(val id: String, var name: String, var summary: String, var state: ToolState)

/** Quantos subagentes a conversa tem e quantos ainda rodam (linha da faixa de status). */
class ChildSummary(val total: Int, val running: Int)

/** Quando o chat pede a atenção do usuário (o serviço decide se mostra um aviso). */
enum class ChatAttention { PERMISSION, LOGIN, FINISHED, FAILED, LIMIT }

/** Estado de um trabalho de chat, mostrado na lista da tela inicial. */
enum class ChatState { WORKING, WAITING, READY, ASLEEP, STOPPED }

/**
 * Estado do chat: parado (agente fora, mesmo com um cartão de login antigo na conversa),
 * dormindo (agente fechado de propósito para liberar memória; ver [AgentChat.sleep]),
 * espera você (permissão ou login sem resposta), trabalha (turno em andamento) ou está
 * pronto (agente rodando, sem turno).
 */
fun chatState(chat: AgentChat): ChatState {
    if (!chat.running) return if (chat.asleep) ChatState.ASLEEP else ChatState.STOPPED
    // Cópia da lista: ela muda na thread principal enquanto se percorre.
    val waiting = chat.items.toList().any { item ->
        (item is ChatItem.Permission && item.chosen == null) ||
            (item is ChatItem.Login && item.state == ChatItem.Login.State.WAITING)
    }
    return when {
        waiting -> ChatState.WAITING
        // Tarefas em segundo plano contam como trabalho, para não dormir nem parecer pronto.
        // Subagente rodando também: o turno do pai pode ter acabado enquanto ele continua.
        chat.busy || chat.watching || chat.background.isNotEmpty() || (chat.childAgents?.running ?: 0) > 0 -> ChatState.WORKING
        else -> ChatState.READY
    }
}

class PermissionOption(val id: String, val label: String, val kind: Kind) {
    /**
     * OTHER: tipo que o app não conhece (fora do protocolo). Aparece com o nome dado pelo agente,
     * por último, e nunca é escolhido pelos botões Permitir/Recusar da faixa ou do aviso.
     */
    enum class Kind { ALLOW_ONCE, ALLOW_ALWAYS, REJECT_ONCE, REJECT_ALWAYS, OTHER }
    val allows get() = kind == Kind.ALLOW_ONCE || kind == Kind.ALLOW_ALWAYS
}

/** [id]: número da tarefa, quando o agente muda uma de cada vez (ver [ClaudeTaskList]). */
class PlanEntry(val text: String, val status: String, val id: String? = null)

/** Uma pergunta do AskUserQuestion; [multiSelect] permite marcar mais de uma opção. */
class Question(val text: String, val header: String, val options: List<QuestionOption>, val multiSelect: Boolean)

class QuestionOption(val label: String, val description: String)

/** Quanto da janela de contexto a conversa ocupa: tokens usados, janela e métricas de cache (quando disponíveis). */
class ContextUsage(
    val used: Long,
    val size: Long,
    val inputTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val cacheCreateTokens: Long = 0L,
    val lastUsageAtMs: Long = 0L,
) {
    /** Percentual usado, de 0 a 100 (arredondado; 0 sem tamanho conhecido). */
    val percent: Int
        get() = if (size <= 0) 0 else ((used * 100 + size / 2) / size).toInt().coerceIn(0, 100)

    /** Uso aproximado em milhares de tokens, arredondado. */
    val usedK: Int
        get() = ((used + 500L) / 1000L).toInt().coerceAtLeast(0)

    /** Total de tokens de entrada (sem saída) para calcular a taxa de acerto do cache. */
    val totalInputTokens: Long
        get() = (inputTokens + cacheReadTokens + cacheCreateTokens).coerceAtLeast(0L)

    /** Verdadeiro quando o agente informou leitura ou criação de prompt cache nesta resposta. */
    val hasCacheStats: Boolean
        get() = (cacheReadTokens > 0L || cacheCreateTokens > 0L) && totalInputTokens > 0L

    /** Percentual da entrada servido do cache (0 a 100), ou null quando não há métricas de cache. */
    val cacheHitPercent: Int?
        get() = if (!hasCacheStats) null else ((cacheReadTokens * 100L + totalInputTokens / 2L) / totalInputTokens).toInt().coerceIn(0, 100)

    /** Verdadeiro quando a última resposta ocorreu dentro da janela de 1h do cache. */
    fun isCacheWarm(nowMs: Long = System.currentTimeMillis()): Boolean =
        lastUsageAtMs > 0L && nowMs >= lastUsageAtMs && nowMs - lastUsageAtMs < ConversationCost.CACHE_MS

    /** Mantém o uso e as métricas de cache trocando apenas o tamanho conhecido da janela. */
    fun withSize(newSize: Long): ContextUsage =
        ContextUsage(used, newSize, inputTokens, cacheReadTokens, cacheCreateTokens, lastUsageAtMs)

    /** Contexto alto pelo percentual ou pelo volume absoluto (janelas grandes, ex.: 1M). */
    fun isHigh(percentLimit: Int = HIGH_PERCENT, tokenLimit: Long = HIGH_TOKENS): Boolean =
        percent >= percentLimit || used >= tokenLimit

    companion object {
        const val HIGH_PERCENT = 80
        const val HIGH_TOKENS = 180_000L
    }
}

/**
 * Controla o aviso único de contexto alto (≥ 180K tokens) com histerese:
 * só volta a avisar depois que o uso cair abaixo da metade (ex.: compactação) ou no [reset].
 */
internal class HighContextAlert(private val limit: Long = ContextUsage.HIGH_TOKENS) {
    var warned: Boolean = false
        private set

    fun reset() {
        warned = false
    }

    /** Devolve true na primeira leitura em ou acima de [limit] fora do replay de histórico. */
    fun check(used: Long, loadingHistory: Boolean = false): Boolean {
        if (used < limit / 2) {
            warned = false
            return false
        }
        if (!warned && !loadingHistory && used >= limit) {
            warned = true
            return true
        }
        return false
    }
}

/**
 * Tarefa que o agente deixou rodando em segundo plano (um subagente ou um comando).
 * [activity] é o que ela faz agora (vem do progresso), ou null se ainda não informou.
 */
class BackgroundTask(val id: String, val description: String, val activity: String?)

/** Comando com "/" que o agente anuncia (ex.: "/review"); o chat sugere quando o usuário digita "/". */
data class SlashCommand(val name: String, val description: String)

/** Um jeito de entrar na conta do agente. */
class AuthOption(
    val id: String,
    val name: String,
    val description: String,
    val kind: Kind,
    /** Para TERMINAL: argumentos extras e variáveis para rodar o agente no modo de login. */
    val args: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap(),
) {
    enum class Kind {
        /** O próprio agente faz o login (abre o navegador) a pedido do app. */
        AGENT,
        /** O app abre o agente num terminal, no modo de login dele. */
        TERMINAL,
        /** Sem instruções do agente: abre a tela normal dele, onde o login acontece. */
        AGENT_SCREEN,
    }
}

/** Arquivo anexado a uma mensagem. Imagens vão como imagem; o resto, como caminho no Linux. */
class Attachment(
    val name: String,
    /** Caminho dentro do Debian (ex.: /root/projetos/anexos/foto.jpg). */
    val guestPath: String,
    val mimeType: String,
    /** Imagem já reduzida, em base64, quando é foto/print. */
    val imageBase64: String? = null,
) {
    fun withoutImage() = if (imageBase64 == null) this else Attachment(name, guestPath, mimeType)
}

/**
 * O que a tela de chat precisa de qualquer agente: hoje há duas
 * implementações, [ChatEngine] (Claude Code) e [AcpChat] (os agentes
 * que falam o Agent Client Protocol).
 */
interface AgentChat {
    val items: MutableList<ChatItem>
    /** Pasta de trabalho do agente (caminho dentro do Debian). */
    val cwd: String
    val sessionId: String?
    /** Nome curto do modelo, quando o agente informa. */
    val model: String?
    val busy: Boolean
    val running: Boolean
    val interrupted: Boolean
    /**
     * O último turno foi parado pelo usuário (Parar) ou o agente foi fechado: o fim dele não é
     * "resposta pronta". Zera quando um turno novo começa.
     */
    val turnSilenced: Boolean get() = false
    /**
     * Uso da janela de contexto. Null enquanto o agente não informou, ou depois de compactar.
     * (Não se chama `context`: [ProcessChat] já tem um `context` Android.)
     */
    val contextUsage: ContextUsage?
    /** O agente lista as conversas anteriores. */
    val supportsHistory: Boolean
    /** O agente sabe bifurcar a conversa atual numa nova sessão (`session/fork` do ACP). */
    val supportsFork: Boolean get() = false
    /** Comandos de barra que o agente oferece (sugestões ao digitar "/"). */
    val commands: List<SlashCommand> get() = emptyList()
    /** Tarefas que o agente deixou rodando em segundo plano (subagentes, comandos). Vazia se não há ou se o agente não informa. */
    val background: List<BackgroundTask> get() = emptyList()
    /** O app está acompanhando em segundo plano o que o agente deixou rodando (agy: relê a sessão; ver AcpCatchUp). */
    val watching: Boolean get() = false
    /** Subagentes da conversa (cartões próprios); null quando não há nenhum ou o agente não informa. */
    val childAgents: ChildSummary? get() = null
    /** Para uma tarefa em segundo plano (ver [background]). Sem efeito se o agente não sabe parar tarefas. */
    fun stopBackground(taskId: String) {}
    /** Acrescenta um aviso do app à conversa (ex.: o resultado de um agente chamado pelo próprio agente). */
    fun addInfo(text: String, isError: Boolean = false) {}
    /** Acrescenta um aviso completo [ChatItem.Info] (com detalhes ou ação) à conversa. */
    fun addInfo(item: ChatItem.Info) = addInfo(item.text, item.isError)
    /** Cutuca o agente que ficou esperando uma aprovação fora de turno (agy): manda uma mensagem curta. Sem efeito nos outros. */
    fun continueStuck() {}
    /** O agente está recarregando a conversa anterior (session/load): ainda não aceita turno; mensagens ficam na fila. */
    val reloading: Boolean get() = false
    /** Dormindo: o agente foi fechado de propósito para liberar memória, e a próxima mensagem o acorda. */
    val asleep: Boolean get() = false
    /**
     * Precisa do processador acordado mesmo com a tela apagada (turno, subagente, tarefa em segundo
     * plano ou vigia). Um chat só aberto, esperando o usuário, não conta (ver [chatNeedsCpu]).
     */
    val needsCpu: Boolean get() = false
    /** Enviar uma mensagem agora retoma a mesma conversa (e não abre outra). */
    val canResume: Boolean get() = false
    /** elapsedRealtime de quando o chat ficou parado (sem turno em andamento). */
    val idleSinceMs: Long get() = 0L
    /** elapsedRealtime da última mensagem recebida do agente (0 = nenhuma ainda). */
    val lastEventAtMs: Long get() = 0L
    /** elapsedRealtime de quando o turno atual começou (0 = sem turno nesta execução). */
    val turnStartedAtMs: Long get() = 0L
    /**
     * Código de saída de uma queda inesperada do agente (erro ou no meio da resposta); null quando o
     * usuário parou ou não houve saída. Ver [AgentStatus.State.Lost].
     */
    val lastExitCode: Int? get() = null
    /** Identificador do trabalho para o relatório de memória (ver JobMemory); null se não há. */
    val jobId: String? get() = null
    /** Janela do plano que passou de 90% no último aviso [ChatAttention.LIMIT]; null se não há. */
    val limitCrossed: LimitWindow? get() = null
    var onChanged: (() -> Unit)?
    /** Ouvintes adicionais (ex.: servidor LAN); chamados na thread principal junto com [onChanged]. */
    fun addChangeListener(listener: () -> Unit) {}
    fun removeChangeListener(listener: () -> Unit) {}
    /**
     * Avisos para o usuário (chamado na thread principal): pedido de permissão,
     * login, fim de um turno ou falha.
     */
    var onAttention: ((ChatAttention) -> Unit)?
    /**
     * Aviso efêmero (erro, dormir, parada forçada) para persistir e reexibir no painel da LAN.
     * Os chats que não falam o protocolo simplesmente não chamam.
     */
    var onNotice: ((ChatItem.Info) -> Unit)?
        get() = null
        set(value) {}

    /** Modos de permissão que o agente oferece (id e nome); vazia quando ele não oferece nenhum. */
    val modeChoices: List<Pair<String, String>> get() = emptyList()
    /** Id do modo de permissão em uso; null quando o agente não oferece modos. */
    val currentMode: String? get() = null
    /** Troca o modo de permissão (só vale para ids de [modeChoices]). */
    fun setMode(id: String) {}
    /**
     * "Aprovar tudo" ligado: responde sozinho aos pedidos de permissão (ver [AutoApprove]).
     * Desligado por padrão; não é guardado em disco, então some com o objeto do chat.
     */
    val autoApprove: Boolean get() = false
    /** Liga ou desliga o "Aprovar tudo" desta conversa. Ligar não responde os cartões já pendentes. */
    fun setAutoApprove(on: Boolean) {}

    fun sendMessage(text: String, attachments: List<Attachment> = emptyList())
    fun interrupt()
    fun answer(item: ChatItem.Permission, option: PermissionOption)
    fun stop(then: (() -> Unit)? = null)
    /**
     * Fecha o agente de forma limpa para liberar memória, mantendo a conversa (a próxima mensagem a retoma).
     * Só na thread principal. Devolve false (e não faz nada) se não é o caso: agente ocupado,
     * sem como retomar a conversa, ou com pedido de permissão ou login sem resposta.
     */
    fun sleep(): Boolean = false
    /** O agente sabe reler os limites sem esperar uma mensagem (Codex, OpenCode e agy). */
    val canRefreshLimits: Boolean get() = false
    /**
     * Relê os limites agora, ignorando o intervalo normal (pedido explícito no painel). Devolve false,
     * sem fazer nada, quando o agente não informa limites fora de uma resposta (ex.: Claude).
     */
    fun refreshLimitsNow(): Boolean = false
}

/**
 * Cópia que pode ser lida fora da thread principal: só o cartão de subagente tem listas mutáveis
 * (ações) que estariam mudando enquanto o JSON ou o Markdown é montado.
 */
internal fun ChatItem.readOnlyCopy(): ChatItem = if (this !is ChatItem.Child) this else
    ChatItem.Child(title, sessionId, parentSessionId, depth).also { copy ->
        copy.agent = agent
        copy.description = description
        copy.state = state
        copy.startedAtMs = startedAtMs
        copy.endedAtMs = endedAtMs
        copy.error = error
        copy.actions.addAll(actions.map { ChildAction(it.id, it.name, it.summary, it.state) })
        copy.result = result
        copy.resultMessageId = resultMessageId
        copy.resultTruncated = resultTruncated
        copy.expanded = expanded
        copy.parentTool = parentTool
    }

/** Ao reabrir o histórico, só sugere continuar. Nunca repete uma ação por conta própria. */
internal fun List<ChatItem>.hasInterruptedTurn(): Boolean {
    val last = lastOrNull {
        it !is ChatItem.Thinking && (it !is ChatItem.User || (!it.queued && !it.dropped))
    }
    return when (last) {
        is ChatItem.User, is ChatItem.Tool, is ChatItem.ToolGroup -> true
        is ChatItem.Plan -> last.entries.any { it.status == "in_progress" }
        is ChatItem.Child -> last.state == ChildState.RUNNING || last.state == ChildState.INTERRUPTED
        else -> false
    }
}
