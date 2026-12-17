package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListPopupWindow
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.agents.acpExecutableProbe
import io.github.jonjonesbr.jangada.chat.AcpChat
import io.github.jonjonesbr.jangada.chat.AcpOpenRequestGate
import io.github.jonjonesbr.jangada.chat.AgentChat
import io.github.jonjonesbr.jangada.chat.AgentStatus
import io.github.jonjonesbr.jangada.chat.ModeText
import io.github.jonjonesbr.jangada.chat.Attachment
import io.github.jonjonesbr.jangada.chat.AttachmentTooLargeException
import io.github.jonjonesbr.jangada.chat.AutoCompact
import io.github.jonjonesbr.jangada.chat.AppCommand
import io.github.jonjonesbr.jangada.chat.ChatSettingsFlow
import io.github.jonjonesbr.jangada.chat.CommandSuggestion
import io.github.jonjonesbr.jangada.chat.JobSwitcherFlow
import io.github.jonjonesbr.jangada.chat.SlashSendAction
import io.github.jonjonesbr.jangada.chat.classifySlashSend
import io.github.jonjonesbr.jangada.chat.claudeLaunchScript as wrapClaudeLaunchScript
import io.github.jonjonesbr.jangada.chat.commandLabel
import io.github.jonjonesbr.jangada.chat.planAnnouncements
import io.github.jonjonesbr.jangada.chat.resolveClaudeCodeMode
import io.github.jonjonesbr.jangada.chat.resolveModelChip
import io.github.jonjonesbr.jangada.chat.shouldConfirmHighRisk
import io.github.jonjonesbr.jangada.chat.suggestionsFor as computeCommandSuggestions
import io.github.jonjonesbr.jangada.chat.toolMark
import io.github.jonjonesbr.jangada.chat.Conciseness
import io.github.jonjonesbr.jangada.chat.ContextUsage
import io.github.jonjonesbr.jangada.chat.PlanLimits
import io.github.jonjonesbr.jangada.chat.PlanLimitsParser
import io.github.jonjonesbr.jangada.chat.PlanLimitsStore
import io.github.jonjonesbr.jangada.chat.formatLimitReset
import io.github.jonjonesbr.jangada.chat.freeAmount
import io.github.jonjonesbr.jangada.chat.limitName
import io.github.jonjonesbr.jangada.chat.limitsSummary
import io.github.jonjonesbr.jangada.chat.AuthOption
import io.github.jonjonesbr.jangada.chat.Attachments
import io.github.jonjonesbr.jangada.chat.BackgroundTask
import io.github.jonjonesbr.jangada.chat.ChatAdapter
import io.github.jonjonesbr.jangada.chat.ChatDrafts
import io.github.jonjonesbr.jangada.chat.ChatExport
import io.github.jonjonesbr.jangada.chat.ChatHandoff
import io.github.jonjonesbr.jangada.chat.ChatEngine
import io.github.jonjonesbr.jangada.chat.ChatItem
import io.github.jonjonesbr.jangada.chat.readOnlyCopy
import io.github.jonjonesbr.jangada.chat.ChatSearch
import io.github.jonjonesbr.jangada.chat.ChatSummary
import io.github.jonjonesbr.jangada.chat.LocalMessageEdits
import io.github.jonjonesbr.jangada.chat.ChildSummary
import io.github.jonjonesbr.jangada.chat.HandoffFlow
import io.github.jonjonesbr.jangada.chat.HistoryFlow
import io.github.jonjonesbr.jangada.chat.OpenCodeDialogs
import io.github.jonjonesbr.jangada.chat.OpenCodeStats
import io.github.jonjonesbr.jangada.chat.WorktreeFlow
import io.github.jonjonesbr.jangada.chat.ChatView
import io.github.jonjonesbr.jangada.chat.Markdown
import io.github.jonjonesbr.jangada.chat.PermissionOption
import io.github.jonjonesbr.jangada.chat.PermissionRisk
import io.github.jonjonesbr.jangada.chat.SlashCommand
import io.github.jonjonesbr.jangada.chat.ToolText
import io.github.jonjonesbr.jangada.linux.Git
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.OpenCodeAuth
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.ui.ServiceBind
import io.github.jonjonesbr.jangada.ui.EnterSends
import io.github.jonjonesbr.jangada.ui.Sheet
import java.io.File
import io.github.jonjonesbr.jangada.ui.showBatchSelection
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Chat com um agente (Modo Simples): balões, permissões com botões,
 * anexos e a troca para a tela de terminal pelo botão do topo.
 * O Claude Code usa o protocolo dele; os outros agentes, o ACP.
 */
class ChatActivity : JangadaActivity() {

    override val maxContentWidthDp = 840

    private lateinit var list: ListView
    private lateinit var listFrame: View
    private lateinit var jumpEnd: View
    private lateinit var empty: TextView
    private lateinit var status: View
    private lateinit var statusText: TextView
    private var lastSpokenStatus: List<Any>? = null
    /** Só gira enquanto o agente trabalha: em pedido de permissão ou travamento a faixa não pode parecer ativa. */
    private lateinit var statusSpinner: View
    private lateinit var stopButton: View
    internal lateinit var input: EditText
    /** Nome do agente acima do subtítulo; some no modo compacto (ver [applyCompact]). */
    private lateinit var titleView: TextView
    private lateinit var subtitle: TextView
    private lateinit var titleBlock: View
    private lateinit var continueChip: TextView
    /** Atalhos acima da caixa (ver [updateQuickbar]): a barra e os cinco chips, criados no layout. */
    private lateinit var quickbar: View
    private lateinit var chipFolder: TextView
    private lateinit var chipModel: TextView
    private lateinit var chipMode: TextView
    private lateinit var chipCodeMode: TextView
    private lateinit var chipView: TextView
    private lateinit var chipContext: TextView
    private lateinit var chipLimits: TextView
    private lateinit var chipChanges: TextView
    /** Faixa fixa do pedido de permissão pendente (acima dos atalhos; ver [updatePermissionBar]). */
    private lateinit var permissionBar: View
    private lateinit var permissionTitle: TextView
    private lateinit var permissionText: TextView
    private lateinit var permissionDetails: Button
    private lateinit var attachmentsRow: LinearLayout
    private lateinit var prepareActions: LinearLayout
    private lateinit var sendButton: View
    internal lateinit var settings: AppSettings
    internal lateinit var linux: LinuxEnv
    internal lateinit var agentId: String
        private set
    internal var recipe: AgentRecipe? = null
        private set
    private val adapter = ChatAdapter(this)
    private val messageEdits by lazy { LocalMessageEdits(this) }
    private val messageSources = java.util.IdentityHashMap<ChatItem, ChatItem>()
    private val handler = Handler(Looper.getMainLooper())

    /**
     * Relógio da faixa de status (ver [updateStatus]): a cada segundo reescreve só o texto dela, para o
     * tempo ("há 0:12") andar sem mensagem nova, e o tempo dos cartões de subagente que ainda rodam
     * (ver `ChatAdapter.refreshChildTimes`). Nunca redesenha a lista da conversa. Roda entre
     * onResume e onPause; um só para a tela, não um por item. Só fica agendado enquanto o tempo anda.
     */
    private val statusClock = object : Runnable {
        override fun run() {
            // Cada updateStatus decide se o relógio continua (startStatusClock) ou para (stopStatusClock).
            // O resumo é o do último redesenho: o relógio não copia nem varre a conversa por segundo.
            engine?.let { chat -> updateStatus(chat, lastSummary.takeIf { lastSummaryChat === chat }) }
            adapter.refreshChildTimes()
        }
    }

    /** Resumo (e a conversa a que pertence) do último redesenho, reaproveitado pelo [statusClock]. */
    private var lastSummary: ChatSummary? = null
    private var lastSummaryChat: AgentChat? = null

    /** Liga o relógio da faixa (um só para a tela; o updateStatus o mantém enquanto o tempo anda). */
    private fun startStatusClock() {
        handler.removeCallbacks(statusClock)
        handler.postDelayed(statusClock, STATUS_CLOCK_MS)
    }

    /** Para o relógio da faixa (ocioso ou agente perdido: não há tempo andando). */
    private fun stopStatusClock() {
        handler.removeCallbacks(statusClock)
    }

    internal var service: TerminalService? = null
    /** A tela está iniciada (entre onStart e onStop). */
    internal var started = false
        private set
    /** A tela está em primeiro plano (entre onResume e onPause). */
    private var resumed = false
    /** Turno em andamento na última leitura da conversa (para ver o fim do turno). */
    private var lastBusy = false
    /** Primeira leitura depois de [attach]: só guarda o estado, sem anunciar nada. */
    private var primed = false
    /** Pedidos de permissão já vistos nesta conversa (pela identidade do item). */
    private val seenPermissions: MutableSet<ChatItem> = Collections.newSetFromMap(IdentityHashMap<ChatItem, Boolean>())
    /** Erros da conversa já vistos (pela identidade do item), como os pedidos acima. */
    private val seenErrors: MutableSet<ChatItem> = Collections.newSetFromMap(IdentityHashMap<ChatItem, Boolean>())
    /** Um pedido de abrir o chat (feito ao ligar no serviço) espera o adaptador ficar pronto. */
    private var opening = false
    /** Invalida continuações quando a tela para ou troca de vínculo. */
    internal var lifecycleEpoch = 0
        private set

    /** Diálogos do OpenCode (contas, chaves e consumo), fora desta tela; ver [OpenCodeDialogs]. */
    internal val openCode = OpenCodeDialogs(this)
    /** Trabalho isolado desta tela (encerrar, juntar, descartar e tirar); fora desta tela, ver [WorktreeFlow]. */
    internal val worktrees = WorktreeFlow(this)
    /** Histórico de conversas (lista, busca e apagar), fora desta tela; ver [HistoryFlow]. */
    internal val history = HistoryFlow(this)
    /** "Continuar com outro agente" (resumo para outro agente da mesma pasta); ver [HandoffFlow]. */
    internal val handoff = HandoffFlow(this)
    /** Menu (⋮), ajustes da conversa e chips de modo/modelo/visualização; ver [ChatSettingsFlow]. */
    internal val chatSettings = ChatSettingsFlow(this)
    /** Troca de trabalhos/pastas e controle de vagas/memória; ver [JobSwitcherFlow]. */
    internal val jobSwitcher = JobSwitcherFlow(this)
    /** Pasta do trabalho desta tela (nome dentro de ~/projetos; "" = a raiz); validada em onCreate. */
    internal var folder = ""
        private set
    /** Branch do git da pasta (null = não é repositório, ou ainda não foi lido); lido fora da thread principal. */
    internal var folderBranch: String? = null
        private set
    /** Repositório de origem, se a pasta é um trabalho isolado (worktree). */
    internal var folderWorktreeOf: String? = null
        private set
    /** Arquivos alterados da pasta (git status); null = não lido ou sem git. */
    private var changedFiles: Int? = null
    /** Número da leitura de mudanças mais nova: resultado de uma leitura anterior é descartado. */
    private var changesGeneration = 0
    /** Última contagem e a "impressão" do índice do git: voltar ao chat não sobe o proot sem mudança. */
    private data class ChangesCache(val folder: String, val stamp: String, val count: Int?)
    @Volatile private var changesCache: ChangesCache? = null
    private var folderInfoGeneration = 0
    private var readingFolderInfo = false
    private var menuPending = false
    /** busy do último redesenho (a contagem de mudanças é relida quando o turno acaba). */
    private var changesBusy = false
    /** Tela baixa (teclado aberto ou paisagem): os atalhos saem e a faixa de permissão encolhe. */
    private var compactLayout = false
    /** Pedido de permissão que a faixa fixa mostra agora (o primeiro pendente); null = faixa escondida. */
    private var barPermission: ChatItem.Permission? = null
    /** Posição do cartão do [barPermission] na última montagem do snapshot (-1 se não está na tela). */
    private var permissionCardIndex = -1
    internal var engine: AgentChat? = null
        private set
    private val enterSends = EnterSends(enabled = { settings.enterSends }, onSend = { send() })
    /** Sobrevive à rotação desta tela, sem manter imagens numa tabela global nem no Bundle. */
    class AttachmentDraft : ViewModel() {
        var key: String? = null
        val files = mutableListOf<Attachment>()
    }

    private val attachmentDraft by viewModels<AttachmentDraft>()
    private val pendingAttachments get() = attachmentDraft.files
    private var restoringAttachments = emptyList<Triple<String, String, String>>()
    /** Texto pedido por [EXTRA_SEND] (ex.: pedir o commit), enviado quando o chat deste trabalho estiver ligado. */
    private var pendingSend: String? = null
    private var pendingHistory = false
    private var historyWakeAttempted = false
    /** Seletor de arquivos do sistema (vários arquivos, qualquer tipo). */
    private val attachPicker = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) prepareAttachments(uris)
    }
    /** Texto da conversa à espera de o usuário escolher onde salvar (ver [exportConversation]). */
    private var pendingExport: String? = null
    /** Onde salvar a conversa exportada (arquivo Markdown escolhido pelo usuário). */
    private val exportPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val text = pendingExport
        pendingExport = null
        if (uri == null || text == null) return@registerForActivityResult
        thread(name = "chat-export") {
            val saved = runCatching {
                val stream = contentResolver.openOutputStream(uri) ?: error("no output stream")
                stream.use { it.write(text.toByteArray()) }
            }.isSuccess
            runOnUiThread {
                if (!isDestroyed) Toast.makeText(
                    this,
                    if (saved) R.string.chat_export_done else R.string.chat_export_failed,
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    /** Adaptador ACP ainda não pronto (instalando, ou falhou): campo de texto e Enviar desligados. */
    private var preparing = false
    private var attachmentJobs = 0
    private var attachmentEpoch = 0

    /** Sugestões de comandos "/" (do app e do agente), acima da caixa de texto. */
    private var commandPopup: ListPopupWindow? = null
    /** Sugestões que o popup mostra agora (mesma ordem da lista). */
    private var commandMatches: List<CommandSuggestion> = emptyList()

    internal val isClaude get() = agentId == TerminalService.CLAUDE
    internal val agentName get() = recipe?.name ?: getString(R.string.chat_title)
    /** Pasta de trabalho do chat (caminho dentro do Debian). */
    internal val chatCwd: String get() = engine?.cwd ?: Workspace.path(folder)
    /** Chave do trabalho desta tela (agente + pasta), como no serviço. */
    internal val chatKey: String get() = TerminalService.chatKey(agentId, folder)
    /** Rascunhos da caixa de texto, um por trabalho (o texto não enviado sobrevive a sair da tela). */
    private val drafts by lazy { ChatDrafts(this) }
    private val limitsStore by lazy { PlanLimitsStore(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_chat)
        settings = AppSettings(this)
        linux = LinuxEnv(this)
        agentId = intent.getStringExtra(EXTRA_AGENT_ID) ?: TerminalService.CLAUDE
        recipe = AgentCatalog.load(this).firstOrNull { it.id == agentId }

        list = findViewById(R.id.chat_list)
        listFrame = findViewById(R.id.chat_list_frame)
        jumpEnd = findViewById(R.id.chat_jump_end)
        empty = findViewById(R.id.chat_empty)
        status = findViewById(R.id.chat_status)
        statusText = findViewById(R.id.chat_status_text)
        statusSpinner = findViewById(R.id.chat_status_spinner)
        stopButton = findViewById(R.id.chat_stop)
        input = findViewById(R.id.chat_input)
        titleView = findViewById(R.id.chat_title)
        subtitle = findViewById(R.id.chat_subtitle)
        titleBlock = findViewById(R.id.chat_title_block)
        continueChip = findViewById(R.id.chat_continue)
        quickbar = findViewById(R.id.chat_quickbar)
        chipFolder = findViewById(R.id.chat_chip_folder)
        chipModel = findViewById(R.id.chat_chip_model)
        chipMode = findViewById(R.id.chat_chip_mode)
        chipCodeMode = findViewById(R.id.chat_chip_code_mode)
        chipView = findViewById(R.id.chat_chip_view)
        chipContext = findViewById(R.id.chat_chip_context)
        chipLimits = findViewById(R.id.chat_chip_limits)
        chipChanges = findViewById(R.id.chat_chip_changes)
        permissionBar = findViewById(R.id.chat_permission_bar)
        permissionTitle = findViewById(R.id.chat_permission_title)
        permissionText = findViewById(R.id.chat_permission_text)
        permissionDetails = findViewById(R.id.chat_permission_details)
        attachmentsRow = findViewById(R.id.chat_attachments)
        prepareActions = findViewById(R.id.chat_prepare_actions)
        sendButton = findViewById(R.id.chat_send)
        list.adapter = adapter
        // Pasta do trabalho: a pedida (terminal, lista de trabalhos, compartilhar) ou a última usada.
        // Pasta que não existe mais (apagada fora do app) ou que virou link volta para a raiz.
        val requested = intent.getStringExtra(EXTRA_FOLDER) ?: settings.chatFolder
        pendingHistory = intent.getBooleanExtra(EXTRA_SHOW_HISTORY, false)
        intent.removeExtra(EXTRA_FOLDER)
        folder = Workspace.existing(linux.rootfs, requested)
        updateTitle()
        empty.text = emptyText()
        input.hint = getString(R.string.chat_hint_agent, agentName)
        // Rascunho deste trabalho (o que ficou na caixa ao sair). Girar a tela não entra aqui: o próprio
        // campo restaura o texto. Vem antes do "Enter envia" (mais abaixo), para uma quebra de linha
        // do rascunho não mandar a mensagem sozinha.
        if (savedInstanceState == null) {
            drafts.get(chatKey).takeIf { it.isNotEmpty() }?.let {
                input.setText(it)
                input.setSelection(input.text.length)
            }
        }

        // Pedido de envio (Mudanças). Girar a tela não repete o extra: vale o que ficou guardado.
        pendingSend = if (savedInstanceState != null) {
            savedInstanceState.getString(STATE_PENDING_SEND)
        } else {
            intent.getStringExtra(EXTRA_SEND)
        }
        intent.removeExtra(EXTRA_SEND)
        if (attachmentDraft.key != chatKey) {
            pendingAttachments.clear()
            attachmentDraft.key = chatKey
        }
        // Após morte do processo, só os caminhos do rascunho sobrevivem.
        if (pendingAttachments.isNotEmpty()) renderAttachments()
        restoreDraftAttachments()
        findViewById<View>(R.id.chat_home).setOnClickListener { goHome() }
        sendButton.setOnClickListener { send() }
        findViewById<View>(R.id.chat_attach).setOnClickListener { pickAttachment() }
        stopButton.setOnClickListener { engine?.interrupt() }
        jumpEnd.setOnClickListener { scrollToEnd() }
        // O botão de ir ao fim acompanha a rolagem.
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, scrollState: Int) = Unit
            override fun onScroll(view: AbsListView, firstVisibleItem: Int, visibleItemCount: Int, totalItemCount: Int) {
                updateJumpButton()
                barPermission?.let { permissionBar.visibility = if (permissionCardVisible(permissionCardIndex)) View.GONE else View.VISIBLE }
            }
        })
        // Tocar na faixa com tarefas em segundo plano abre o painel para pará-las (isClickable em updateStatus).
        status.setOnClickListener { engine?.let { showBackgroundSheet(it) } }
        findViewById<View>(R.id.chat_lan_access).setOnClickListener {
            val svc = service ?: return@setOnClickListener
            io.github.jonjonesbr.jangada.ui.LanAccessSheet.show(this, svc, chatKey = chatKey) { updateLanButton() }
        }
        findViewById<View>(R.id.chat_terminal).setOnClickListener { switchToTerminal() }
        findViewById<View>(R.id.chat_menu).setOnClickListener {
            // Toques durante a leitura de onResume abrem um único menu quando a pasta estiver pronta.
            if (readingFolderInfo) menuPending = true else chatSettings.showMenu()
        }
        continueChip.setOnClickListener { sendAwake(getString(R.string.chat_continue_prompt)) }
        // Agente e pasta formam um só alvo de toque: tocar abre os trabalhos (trocar de pasta ou de agente).
        titleBlock.setOnClickListener { jobSwitcher.showJobs() }
        chipFolder.setOnClickListener { jobSwitcher.showJobs() }
        chipModel.setOnClickListener { showModelSheet() }
        chipMode.setOnClickListener { chatSettings.showModeSheet() }
        chipCodeMode.setOnClickListener { chatSettings.chooseCodeMode() }
        chipView.setOnClickListener { chatSettings.chooseView() }
        chipContext.setOnClickListener { engine?.let { showContextSheet(it) } }
        chipLimits.setOnClickListener { showLimitsSheet() }
        chipChanges.setOnClickListener { openChanges() }
        permissionDetails.setOnClickListener { showBarPermission() }
        // A faixa inteira também leva ao cartão (o botão Detalhes é só o convite).
        permissionBar.setOnClickListener { showBarPermission() }
        // Teclado aberto (adjustResize) ou janela baixa (paisagem): a conversa tem prioridade.
        // Só a altura não bastava: com o teclado aberto a janela ainda passa de 420dp em muitos celulares,
        // e com fonte grande a caixa come a tela. Não depende do que está dentro da janela, então não há vai e volta.
        findViewById<View>(android.R.id.content).addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ ->
            val ime = ViewCompat.getRootWindowInsets(v)?.isVisible(WindowInsetsCompat.Type.ime()) == true
            val compact = ime || (bottom - top) < dp(COMPACT_HEIGHT_DP)
            if (compact != compactLayout) {
                compactLayout = compact
                // Mexer na visibilidade dentro do próprio layout não vale: adia para depois dele.
                v.post {
                    if (isDestroyed) return@post
                    applyCompact()
                }
            }
        }
        onBackPressedDispatcher.addCallback(this) { goHome() }

        // "Enter envia" (configurações): o Enter do teclado manda a mensagem.
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                enterSends.onTextChanged(s, start, before, count)
            }
            override fun afterTextChanged(s: Editable?) {
                enterSends.afterTextChanged(s)
                updateCommandSuggestions()
            }
        })
        // Tela recriada: a intent volta com os extras originais (o removeExtra vale só para a cópia daqui), e
        // os anexos dela já vieram do rascunho. Ler de novo os duplicaria.
        if (savedInstanceState == null) takeShared(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Pedido (aviso, por exemplo) de outro trabalho com esta tela no topo: como no ⇄, abre a
        // tela dele e sai desta, para não empilhar telas de chat. Os extras vão junto.
        val otherAgent = intent.getStringExtra(EXTRA_AGENT_ID) ?: agentId
        val otherFolder = intent.getStringExtra(EXTRA_FOLDER)?.let { Workspace.existing(linux.rootfs, it) } ?: folder
        if (otherAgent != agentId || otherFolder != folder) {
            if (isFinishing) return
            startActivity(
                Intent(intent)
                    .setClass(this, ChatActivity::class.java)
                    .setFlags(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(EXTRA_FOLDER, otherFolder),
            )
            finish()
            overridePendingTransition(0, 0)
            return
        }
        // Mesmo trabalho: a pasta já é a desta tela.
        intent.removeExtra(EXTRA_FOLDER)
        setIntent(intent)
        // O pedido de envio vale só para este trabalho (a troca de trabalho acima leva o extra junto).
        intent.getStringExtra(EXTRA_SEND)?.let { pendingSend = it }
        intent.removeExtra(EXTRA_SEND)
        takeShared(intent)
        flushPendingSend()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PENDING_SEND, pendingSend)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        service?.visibleChat = chatKey
        applyTextScale()
        // O branch e as mudanças podem ter mudado no terminal enquanto a tela estava em segundo plano
        // (as mudanças são lidas quando o branch chega: só pasta git conta).
        readFolderInfo()
        // Ao voltar com "/..." na caixa, as sugestões reaparecem (depois da janela estar pronta).
        input.post { updateCommandSuggestions() }
        // Faixa de status: um relógio só, a cada segundo, para o tempo andar (ver statusClock).
        startStatusClock()
        showRequestedHistory()
    }

    override fun onPause() {
        resumed = false
        menuPending = false
        stopStatusClock()
        // Só larga o aviso se ele ainda for o deste trabalho.
        if (service?.visibleChat == chatKey) service?.visibleChat = null
        // O texto não enviado vira rascunho deste trabalho: ir à tela inicial, trocar de trabalho,
        // abrir o terminal ou ir para outro app não o perde. Os anexos pendentes também (nome e caminho;
        // a imagem é refeita ao voltar, em [restoreDraftAttachments]).
        drafts.put(chatKey, input.text.toString())
        // Outra rotação durante a leitura não pode apagar os caminhos ainda em restauração.
        val prepared = pendingAttachments.map { Triple(it.name, it.guestPath, it.mimeType) }
        drafts.putAttachments(chatKey, (prepared + restoringAttachments).distinctBy { it.second })
        dismissCommandSuggestions()
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        started = true
        val intent = Intent(this, TerminalService::class.java)
        startService(intent)
        // Mesmo quando bindService devolve false, a ligação fica registrada e precisa do unbindService.
        connection.bind(intent)
    }

    private val lanSessionsListener: () -> Unit = { updateLanButton() }
    /** IP novo do painel: só esta tela limpa o aviso se ainda for dona do slot (ver onStop). */
    private val lanAddressListener: (String) -> Unit = { url ->
        io.github.jonjonesbr.jangada.ui.LanAccessSheet.notifyAddressChanged(this, url)
    }

    private fun updateLanButton() {
        val btn = findViewById<android.widget.ImageView?>(R.id.chat_lan_access) ?: return
        val active = service?.isLanRunning == true
        btn.setColorFilter(
            androidx.core.content.ContextCompat.getColor(
                this,
                if (active) R.color.setup_done else R.color.setup_muted_text,
            ),
        )
    }

    override fun onStop() {
        started = false
        lifecycleEpoch++
        opening = false
        jobSwitcher.onStop()
        service?.let {
            if (it.screenLinkOpener === linkOpener) it.screenLinkOpener = null
            // O slot pode já ser da Home (Chat → Home): só limpa se ainda for nosso.
            if (it.onLanAddressChanged === lanAddressListener) it.onLanAddressChanged = null
        }
        service?.removeSessionsListener(lanSessionsListener)
        engine?.onChanged = null
        // Sempre desfaz o bind feito em onStart, mesmo que o serviço ainda não tenha respondido.
        connection.unbind()
        service = null
        updateLanButton()
        super.onStop()
    }

    override fun onDestroy() {
        // Nada que esperava a tela (instalação, por exemplo) roda depois que ela sai.
        handoff.destroy()
        stopStatusClock()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /**
     * Links que o agente pede para abrir (login pelo navegador, por exemplo). Sem isto, com o chat
     * na tela o link só virava uma notificação, e o login do Codex parecia não fazer nada.
     */
    private val linkOpener: (String) -> Boolean = { url ->
        if (resumed) {
            try {
                startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                true
            } catch (e: android.content.ActivityNotFoundException) {
                false
            }
        } else {
            false
        }
    }

    /** Ligação ao serviço (onStart liga, onStop desliga). */
    private val connection = ServiceBind(
        this,
        // Pode chegar depois de a tela ter parado: nesse caso, só desfaz o bind.
        wanted = { started },
        onConnected = { binder ->
            val svc = (binder as TerminalService.LocalBinder).service
            service = svc
            svc.screenLinkOpener = linkOpener
            svc.addSessionsListener(lanSessionsListener)
            // O painel no navegador não descobre o IP novo sozinho: avisa que o link/QR mudou.
            svc.onLanAddressChanged = lanAddressListener
            updateLanButton()
            // Se a tela já estava em primeiro plano quando o serviço chegou, o onResume não pôde avisar.
            if (resumed) svc.visibleChat = chatKey
            // Tirando o trabalho isolado: não reabre o chat da pasta que vai sumir. Uma remoção que
            // esperava o serviço (a tela estava parada) começa agora.
            if (worktrees.removing) {
                worktrees.resumeRemoval(svc)
                return@ServiceBind
            }
            // A pasta está sendo excluída ou renomeada (tela Projetos): o chat dela não abre agora.
            if (!started || service !== svc || svc.folderBusy(folder)) {
                if (svc.folderBusy(folder)) {
                    Toast.makeText(this@ChatActivity, R.string.projects_folder_busy, Toast.LENGTH_LONG).show()
                    finish()
                }
                return@ServiceBind
            }
            // Um pedido anterior (de antes de a tela parar e voltar) ainda espera o adaptador: ele abre o chat.
            if (opening) return@ServiceBind
            val resume = intent.getStringExtra(EXTRA_RESUME)
            val fresh = intent.getBooleanExtra(EXTRA_NEW, false)
            val freshIfNone = intent.getBooleanExtra(EXTRA_NEW_IF_NONE, false)
            val requestEpoch = lifecycleEpoch
            val requestGate = AcpOpenRequestGate()
            val consumeRequest = {
                if (requestGate.consume(
                        started = started && lifecycleEpoch == requestEpoch,
                        currentBinding = service === svc,
                        folderBusy = svc.folderBusy(folder),
                    )) {
                    intent.removeExtra(EXTRA_RESUME)
                    intent.removeExtra(EXTRA_NEW)
                    intent.removeExtra(EXTRA_NEW_IF_NONE)
                    true
                } else false
            }
            // O chat aberto deste agente e pasta é reaproveitado.
            val current = svc.chat(agentId, folder)
            when {
                resume != null -> openWhenReady(svc, requestEpoch) {
                    withRoom(svc) { if (consumeRequest()) attach(svc.openChat(agentId, folder = folder, resume = resume, restart = true)) }
                }
                fresh -> openWhenReady(svc, requestEpoch) {
                    withRoom(svc) {
                        if (!consumeRequest()) return@withRoom
                        val active = svc.chat(agentId, folder)
                        if (active != null && busyBlocks(R.string.chat_new_wait, active)) {
                            attach(active)
                        } else {
                            attach(svc.openChat(agentId, folder = folder, restart = true))
                        }
                    }
                }
                current != null -> {
                    if (!freshIfNone || consumeRequest()) attach(current)
                }
                freshIfNone -> openWhenReady(svc, requestEpoch) { withRoom(svc) { if (consumeRequest()) attach(svc.openChat(agentId, folder = folder)) } }
                else -> openWhenReady(svc, requestEpoch) {
                    withRoom(svc) {
                        if (!consumeRequest()) return@withRoom
                        // No Claude, continua a conversa mais recente (se houver; o chat confere fora da thread principal).
                        // Com o terminal do Claude aberto, ele pode estar gravando essa mesma conversa: abre uma nova.
                        // Cada pasta tem as próprias conversas: só conta o terminal da mesma pasta.
                        val terminalBusy = isClaude && svc.hasClaudeTerminal(folder)
                        if (terminalBusy) Toast.makeText(this@ChatActivity, R.string.chat_terminal_busy_new, Toast.LENGTH_LONG).show()
                        attach(svc.openChat(agentId, folder = folder, continueLast = isClaude && !terminalBusy))
                    }
                }
            }
        },
        onDisconnected = {
            lifecycleEpoch++
            opening = false
            service?.removeSessionsListener(lanSessionsListener)
            service?.let { if (it.onLanAddressChanged === lanAddressListener) it.onLanAddressChanged = null }
            service = null
            updateLanButton()
            jobSwitcher.cancelLoading()
        },
    )

    /**
     * Abre o chat ao ligar no serviço, depois do adaptador pronto. Se a tela
     * para e volta durante a preparação, a nova ligação não cria um segundo
     * pedido: o primeiro (que pode ser uma conversa a retomar) segue valendo.
     */
    private fun openWhenReady(svc: TerminalService, epoch: Int, open: () -> Unit) {
        opening = true
        ensureAdapter {
            if (!started || service !== svc || lifecycleEpoch != epoch || isFinishing || isDestroyed) return@ensureAdapter
            opening = false
            if (svc.folderBusy(folder)) {
                Toast.makeText(this, R.string.projects_folder_busy, Toast.LENGTH_LONG).show()
                finish()
                return@ensureAdapter
            }
            open()
        }
    }

    /**
     * Roda [open] se este trabalho pode abrir (vaga e memória). Delegado ao [JobSwitcherFlow]
     * e mantido aqui como ponto único para os fluxos que abrem/reabrem o chat.
     */
    internal fun withRoom(svc: TerminalService, open: () -> Unit) = jobSwitcher.withRoom(svc, open)

    /**
     * Alguns agentes falam ACP por um adaptador separado (como o Codex). Na
     * primeira vez, ele é instalado aqui mesmo, com aviso na tela. Se outra
     * tela já estiver instalando o mesmo adaptador, esta só espera o fim.
     */
    private fun ensureAdapter(then: () -> Unit) {
        // Cada pedido roda o que vem depois uma vez só, e nunca depois de a tela ser destruída
        // (a tela pode parar e voltar durante a instalação, e as esperas se cruzariam).
        val epoch = lifecycleEpoch
        fun isCurrent() = started && lifecycleEpoch == epoch && !isDestroyed && !isFinishing
        var ran = false
        val once: () -> Unit = {
            if (!ran && isCurrent()) {
                ran = true
                then()
            }
        }
        val spec = recipe?.acp
        val bin = spec?.bin
        val script = spec?.installScript()
        if (isClaude || bin == null) {
            once()
            return
        }
        showPreparing()
        if (!startInstall()) {
            waitForInstall {
                ensureAdapter(once)
            }
            return
        }
        val id = agentId
        thread(name = "acp-adapter") {
            val log = StringBuilder()
            val phase = try {
                if (adapterAvailable(bin)) {
                    0
                } else if (script == null) {
                    -2
                } else {
                    val code = runCatching { linux.runBash(script) { line -> log.append(line).append('\n') } }.getOrDefault(-1)
                    if (code == 0 && adapterAvailable(bin)) 0 else if (code == 0) -2 else code
                }
            } finally {
                finishInstall(id)
            }
            runOnUiThread {
                if (!isCurrent()) return@runOnUiThread
                if (phase == 0) {
                    showReady()
                    once()
                } else {
                    if (phase == -2) log.append(getString(R.string.chat_prepare_adapter_missing, bin)).append('\n')
                    showPrepareFailure(log.toString(), once)
                }
            }
        }
    }

    /** Detecta nomes, caminhos absolutos e symlinks como o próprio shell do ACP os resolveria. */
    private fun adapterAvailable(bin: String): Boolean {
        return runCatching { linux.runBash(acpExecutableProbe(bin)) {} == 0 }.getOrDefault(false)
    }

    /** Adaptador em instalação: texto de "preparando" e campo de texto desligado. */
    private fun showPreparing() {
        setPreparing(true)
        empty.visibility = View.VISIBLE
        listFrame.visibility = View.GONE
        prepareActions.visibility = View.GONE
        empty.text = getString(R.string.chat_preparing, agentName)
    }

    /** Adaptador pronto (ou já instalado): volta ao estado normal da tela. */
    private fun showReady() {
        setPreparing(false)
        prepareActions.visibility = View.GONE
        empty.text = emptyText()
    }

    /**
     * Texto do chat vazio: diz a pasta real do trabalho — a raiz, uma subpasta ou a cópia isolada
     * (worktree) e de qual repositório ela veio.
     */
    private fun emptyText(): String {
        val origin = folderWorktreeOf
        return when {
            folder.isEmpty() -> getString(R.string.chat_empty, agentName)
            origin != null -> getString(R.string.chat_empty_worktree, agentName, folder, origin)
            else -> getString(R.string.chat_empty_folder, agentName, folder)
        }
    }

    /** Falha: últimas linhas do log, com Tentar de novo e Detalhes. O campo segue desligado até dar certo. */
    private fun showPrepareFailure(log: String, then: () -> Unit) {
        setPreparing(true)
        empty.visibility = View.VISIBLE
        listFrame.visibility = View.GONE
        empty.text = getString(R.string.chat_prepare_failed, agentName) + "\n\n" + log.lines().takeLast(6).joinToString("\n")
        prepareActions.visibility = View.VISIBLE
        findViewById<Button>(R.id.chat_prepare_retry).setOnClickListener { ensureAdapter(then) }
        findViewById<Button>(R.id.chat_prepare_details).setOnClickListener { showPrepareDetails(log) }
    }

    /** Log completo da instalação, em texto selecionável (para copiar e mandar para o suporte). */
    private fun showPrepareDetails(log: String) = showDetails(
        R.string.chat_prepare_details,
        log.trimEnd().ifBlank { getString(R.string.chat_prepare_failed, agentName) },
    )

    /** Texto longo (log ou erro do agente) numa caixa que se pode selecionar e copiar. */
    /** Abre no navegador o endereço de um aviso (só https); sem navegador, avisa. */
    internal fun openInfoUrl(url: String) {
        if (!url.startsWith("https://")) return
        val opened = runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        }.isSuccess
        if (!opened) Toast.makeText(this, url, Toast.LENGTH_LONG).show()
    }

    internal fun showDetails(title: Int, body: String) {
        val view = TextView(this).apply {
            text = body
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(getColor(R.color.setup_text))
            setTextIsSelectable(true)
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /** Rótulo humano da ferramenta: o nome do protocolo (ex.: "shell") quando o título é genérico. */
    internal fun toolLabel(tool: ChatItem.Tool): String =
        ToolText.label(this, tool.toolName.ifEmpty { tool.name })

    /** Linha de uma ação: marca, rótulo e o comando ou arquivo envolvido. */
    internal fun toolLineText(tool: ChatItem.Tool) = "${toolMark(tool.state, tool.done)} ${toolLabel(tool)}  ${tool.summary}"

    /** Modo Resumo: as ações do grupo, uma por linha; a que tem saída abre num toque. */
    internal fun showToolGroup(item: ChatItem.ToolGroup) {
        // Cada ação: rótulo e resumo, com a marca (…, ✕, ✓) como ícone; a que tem saída abre num toque.
        val rows = item.tools.map { tool ->
            Sheet.Row(
                title = toolLabel(tool) + "  " + tool.summary,
                icon = toolMark(tool.state, tool.done),
                enabled = tool.output != null,
            ) {
                tool.output?.let { showDetails(R.string.chat_tool_output, "${toolLineText(tool)}\n\n$it") }
            }
        }
        Sheet(this).title(getString(R.string.chat_tool_group_title)).rows(rows).show()
    }

    internal fun setPreparing(on: Boolean) {
        preparing = on
        input.isEnabled = !on
        updateSendButton()
    }

    private fun updateSendButton() {
        val enabled = !preparing && attachmentJobs == 0
        sendButton.isEnabled = enabled
        sendButton.alpha = if (enabled) 1f else 0.4f
    }

    // A restauração do rascunho e novas seleções podem terminar em qualquer ordem.
    private fun trackAttachments(starting: Boolean) {
        if (starting) {
            attachmentEpoch++
            attachmentJobs++
        } else {
            attachmentJobs--
        }
        findViewById<View>(R.id.chat_attachment_progress).visibility =
            if (attachmentJobs > 0) View.VISIBLE else View.GONE
        updateSendButton()
    }

    /** Marca o adaptador deste agente como em instalação; false se outra tela já a está fazendo. */
    private fun startInstall(): Boolean = synchronized(installing) { installing.add(agentId) }

    private fun finishInstall(id: String) {
        synchronized(installing) { installing.remove(id) }
    }

    private fun isInstalling(): Boolean = synchronized(installing) { agentId in installing }

    /** Confere a cada segundo até a outra instalação terminar, e então segue. */
    private fun waitForInstall(then: () -> Unit) {
        val epoch = lifecycleEpoch
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (!started || lifecycleEpoch != epoch || isDestroyed || isFinishing) return
                if (isInstalling()) handler.postDelayed(this, 1000) else then()
            }
        }, 1000)
    }

    internal fun attach(chat: AgentChat) {
        engine = chat
        // A última pasta usada é a deste trabalho (a tela só abre trabalhos da própria pasta).
        settings.chatFolder = folder
        // O aviso deste trabalho fica calado enquanto a tela o mostra (a pasta pode ter acabado de mudar).
        if (resumed) service?.visibleChat = chatKey
        updateTitle()
        // Parada, a tela não se registra no chat (o onStop já desfez isso); ao voltar, o onStart a liga de novo.
        if (started) chat.onChanged = { refresh() }
        // Nova ligação com a conversa: o próximo redesenho só guarda o estado (ver announceChanges).
        primed = false
        seenPermissions.clear()
        seenErrors.clear()
        refresh()
        readChanges()
        input.requestFocus()
        flushPendingSend()
    }

    /**
     * Envia o pedido de [EXTRA_SEND] pelo mesmo caminho do botão Enviar, quando o chat deste
     * trabalho está ligado. Com texto já digitado (ou anexos) na caixa, o pedido vai para o fim dela,
     * em linha nova, e não é enviado.
     */
    private fun flushPendingSend() {
        val text = pendingSend ?: return
        if (engine == null || service == null || preparing) return
        pendingSend = null
        val typed = input.text.toString().trimEnd()
        // Texto digitado ou anexos pendentes: o pedido não pode levá-los junto ao agente sem o usuário ver.
        if (typed.isNotBlank() || pendingAttachments.isNotEmpty() || attachmentJobs > 0) {
            input.setText(if (typed.isBlank()) text else typed + "\n" + text)
            input.setSelection(input.text.length)
            return
        }
        input.setText(text)
        input.setSelection(input.text.length)
        send()
    }

    /**
     * Título: o agente na primeira linha; na segunda, a pasta em que ele trabalha ("~/projetos" na
     * raiz, senão a pasta e o branch do git) e a seta que indica o toque para trocar de trabalho.
     */
    private fun updateTitle() {
        titleView.text = agentName
        val branch = folderBranch
        val place = when {
            folder.isEmpty() -> displayPath(Workspace.ROOT)
            branch != null -> "$folder · $branch"
            else -> folder
        }
        subtitle.text = "$place ▾"
        titleBlock.contentDescription = when {
            folder.isEmpty() -> getString(R.string.chat_title_description_plain, agentName, getString(R.string.chat_folder_root))
            branch != null -> getString(R.string.chat_title_description, agentName, folder, branch)
            else -> getString(R.string.chat_title_description_plain, agentName, folder)
        }
    }

    /**
     * Lê o branch e o repositório de origem da pasta (só arquivos do git, sem o programa) fora da
     * thread principal, e atualiza o título. Chamado ao voltar para a tela.
     */
    private fun readFolderInfo() {
        readingFolderInfo = true
        val generation = ++folderInfoGeneration
        val dir = Workspace.hostPath(linux.rootfs, Workspace.path(folder))
        thread(name = "chat-folder-info") {
            val branch = Workspace.gitBranch(linux.rootfs, dir)
            val worktreeOf = Workspace.worktreeOf(dir)
            runOnUiThread {
                if (isDestroyed || isFinishing || generation != folderInfoGeneration) return@runOnUiThread
                folderBranch = branch
                folderWorktreeOf = worktreeOf
                readingFolderInfo = false
                updateTitle()
                // O vazio segue o texto informativo; "preparando" e falha de instalação não são sobrescritos.
                if (!preparing) empty.text = emptyText()
                updateQuickbar()
                // Edição de conteúdo não mexe no índice nem no HEAD: a "impressão" não a pega,
                // então voltar para a tela conta os arquivos de novo, sem esperar o fim do turno.
                readChanges(force = true)
                if (menuPending) {
                    menuPending = false
                    chatSettings.showMenu()
                }
            }
        }
    }

    /**
     * Anúncios para o leitor de tela e vibração: o turno terminou (busy passou de true para false),
     * apareceu um pedido de permissão novo ou um erro novo. Só com a tela em primeiro plano; o que
     * chegou em segundo plano ou já estava na conversa ao ligar a tela conta como visto, sem anúncio.
     * Parar, erro e login não contam como resposta pronta. Vários pedidos de uma vez: só o primeiro.
     */
    private fun announceChanges(chat: AgentChat, summary: ChatSummary) {
        val plan = planAnnouncements(
            lastBusy = lastBusy,
            busy = chat.busy,
            primed = primed,
            resumed = resumed,
            turnSilenced = chat.turnSilenced,
            summary = summary,
            seenPermissions = seenPermissions,
            seenErrors = seenErrors,
        )
        lastBusy = plan.nextBusy
        primed = plan.nextPrimed
        if (!resumed) return
        val messages = mutableListOf<String>()
        if (plan.announceFinished) {
            messages += getString(R.string.chat_announce_finished)
            if (settings.hapticOnFinish) {
                list.performHapticFeedback(
                    if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY,
                )
            }
        }
        plan.error?.let { error -> messages += error.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty() }
        plan.permission?.let { request ->
            messages += when {
                // Pergunta e plano não são "pedido de permissão"; o plano inteiro não é lido (cortaria as falas seguintes).
                request.questions.isNotEmpty() -> getString(R.string.chat_question_wants, agentName)
                request.toolName == ChatEngine.PLAN_TOOL -> getString(R.string.chat_plan_wants, agentName)
                else -> {
                    val what = listOf(request.title, request.summary.take(ANNOUNCE_MAX)).filter { it.isNotBlank() }.joinToString(": ")
                    getString(R.string.chat_announce_permission, what)
                }
            }
        }
        // Uma só fala: dois anúncios seguidos fariam o segundo cortar o primeiro.
        val text = messages.filter { it.isNotBlank() }.joinToString(". ")
        if (text.isNotEmpty()) list.announceForAccessibility(text)
    }

    /** Tamanho do texto (ajustes do chat): a caixa e as linhas da conversa seguem a escolha. */
    private fun applyTextScale() {
        val scale = settings.chatTextScale
        input.textSize = INPUT_TEXT_SP * scale
        for (chip in listOf(chipFolder, chipModel, chipMode, chipCodeMode, chipView, chipContext, chipLimits, chipChanges)) chip.textSize = CHIP_TEXT_SP * scale
        if (adapter.chatScale != scale) {
            adapter.chatScale = scale
            adapter.notifyDataSetChanged()
        }
    }

    /** Caminho para mostrar ao usuário: "~/projetos/jangada" em vez de "/root/projetos/jangada". */
    private fun displayPath(cwd: String) = cwd.replaceFirst("/root/", "~/")

    internal fun refresh() {
        val chat = engine ?: return
        val mode = settings.chatView
        adapter.viewMode = mode
        adapter.chatScale = settings.chatTextScale
        // A lista mostra uma cópia; assim ela nunca vê a conversa mudar
        // "por baixo" entre um redesenho e outro (o que derrubava o app).
        // A mesma cópia alimenta os avisos e as faixas, em vez de copiar a lista quatro vezes por atualização.
        val items = chat.items.toList()
        val summary = ChatSummary.of(items)
        lastSummary = summary
        lastSummaryChat = chat
        val visible = messageEdits.apply(messageSession(), items, messageSources)
        adapter.snapshot = ArrayList(ChatView.arrange(visible, mode))
        adapter.notifyDataSetChanged()
        announceChanges(chat, summary)
        // O turno que acabou pode ter editado arquivos: a contagem do atalho de mudanças é lida de novo.
        if (changesBusy && !chat.busy) readChanges(force = true)
        changesBusy = chat.busy
        // Vazia é o que a tela mostra (só raciocínio, no Normal, não deve deixar a lista em branco).
        val isEmpty = adapter.snapshot.isEmpty()
        empty.visibility = if (isEmpty) View.VISIBLE else View.GONE
        listFrame.visibility = if (isEmpty) View.GONE else View.VISIBLE
        list.post { updateJumpButton() }
        updateStatus(chat, summary)
        continueChip.visibility = if (chat.interrupted && !chat.busy) View.VISIBLE else View.GONE
        updatePermissionBar(chat, summary)
        updateQuickbar(chat, summary)
        // Comandos que o agente acabou de anunciar também podem entrar na sugestão.
        updateCommandSuggestions()
        showRequestedHistory()
    }

    private fun showRequestedHistory() {
        val svc = service ?: return
        val chat = engine ?: return
        if (!pendingHistory || !resumed || !started || isFinishing) return
        if (chat is AcpChat) {
            if (chat.running && !chat.sessionReady) return
            if (!chat.running && chat.supportsHistory && !historyWakeAttempted) {
                historyWakeAttempted = true
                withRoom(svc) { wake(svc) }
                return
            }
        }
        pendingHistory = false
        intent.removeExtra(EXTRA_SHOW_HISTORY)
        history.showHistory()
    }

    internal fun requestHistory() {
        pendingHistory = true
        historyWakeAttempted = false
        showRequestedHistory()
    }

    /** A lista mostra o fim da conversa: o último item visível e inteiro até a borda de baixo. */
    private fun atEnd(): Boolean {
        val count = list.count
        if (count == 0) return true
        if (list.lastVisiblePosition < count - 1) return false
        val last = list.getChildAt(list.childCount - 1) ?: return true
        // Folga de alguns pixels para arredondamentos da rolagem.
        return last.bottom <= list.height - list.paddingBottom + END_SLACK_PX
    }

    /** O botão de ir ao fim aparece só quando a lista está visível e longe do fim. */
    private fun updateJumpButton() {
        jumpEnd.visibility = if (listFrame.visibility == View.VISIBLE && !atEnd()) View.VISIBLE else View.GONE
    }

    /**
     * Rola até o fim da conversa: a borda de baixo do último item encostada na de baixo da lista.
     * Mede em vez de estimar (o smoothScrollToPosition erra com itens mais altos que a tela, e com o
     * último item já à vista alinhava o topo dele, subindo a lista). Com o último item na tela e pouco
     * a rolar, rola suave; senão salta até ele e acerta o fim (ver [showEndOfLast]).
     */
    private fun scrollToEnd() {
        val last = list.count - 1
        if (last < 0) return
        // Para uma rolagem em andamento (fling), que brigaria com a nova.
        list.smoothScrollBy(0, 0)
        if (list.lastVisiblePosition == last) {
            val delta = endDelta()
            if (delta in 1 until list.height) list.smoothScrollBy(delta, JUMP_SCROLL_MS) else showEndOfLast()
            return
        }
        list.setSelection(last)
        // Depois do layout do setSelection: um item mais alto que a tela fica com o topo à vista; mostra o fim.
        list.post { showEndOfLast() }
    }

    /**
     * Rola, sem animação, até o fim do último item. O scrollListBy anda no máximo quase uma altura da
     * lista por chamada (o AbsListView descarta o resto), então vai em passos até não faltar nada.
     */
    private fun showEndOfLast() {
        if (isDestroyed) return
        val step = list.height - list.paddingTop - list.paddingBottom - 1
        if (step <= 0) return
        var previous = Int.MAX_VALUE
        // Limite só por segurança; cada passo anda quase uma tela.
        repeat(END_MAX_STEPS) {
            val delta = endDelta()
            // Sem nada a rolar, ou sem avanço desde o passo anterior: terminou.
            if (delta <= 0 || delta >= previous) return
            previous = delta
            list.scrollListBy(minOf(delta, step))
        }
    }

    /** Quanto o último item passa da borda de baixo da lista; 0 se ele não está na tela ou já cabe. */
    private fun endDelta(): Int {
        val last = list.count - 1
        if (last < 0 || list.lastVisiblePosition != last) return 0
        val child = list.getChildAt(list.childCount - 1) ?: return 0
        return child.bottom - (list.height - list.paddingBottom)
    }

    /**
     * Aplica o modo compacto (teclado aberto ou tela baixa): faixas de status e de permissão em uma
     * linha, atalhos reduzidos ao modo de permissão e aos limites, caixa de texto de até 3 linhas e sem o nome do
     * agente no título (fica o subtítulo com a pasta). Fora dele, tudo volta ao normal.
     */
    private fun applyCompact() {
        engine?.let {
            updatePermissionBar(it)
            updateStatus(it)
        }
        updateQuickbar()
        input.maxLines = if (compactLayout) 3 else 6
        titleView.visibility = if (compactLayout) View.GONE else View.VISIBLE
    }

    /**
     * Faixa de status com o que o chat está fazendo agora ([AgentStatus]): pensando, executando uma ação
     * (com o tempo dela e, se houver, outras ao mesmo tempo), esperando sua permissão, recarregando, sem
     * eventos (possível travamento) ou com a conexão perdida. Ocioso não tem texto: a faixa só aparece
     * para mostrar tarefas em segundo plano (subagentes, comandos), mesmo depois do turno.
     * O relógio gira só quando o agente trabalha de fato, e Parar some quando ele sumiu.
     * No modo compacto (ver [applyCompact]) a faixa tem uma linha só: as partes vão separadas por " · ".
     */
    private fun updateStatus(chat: AgentChat, summary: ChatSummary? = null) {
        val summary = summary ?: ChatSummary.of(chat.items.toList())
        val background = chat.background
        val children = chat.childAgents
        val runningChildren = children?.running ?: 0
        val watching = chat.watching && chat.running
        val state = AgentStatus.of(
            summary = summary,
            busy = chat.busy,
            reloading = chat.reloading,
            running = chat.running,
            lastEventAtMs = chat.lastEventAtMs,
            turnStartedAtMs = chat.turnStartedAtMs,
            lastExitCode = chat.lastExitCode,
            now = SystemClock.elapsedRealtime(),
            stallMs = settings.chatStallSeconds * 1000L,
        )
        status.visibility = if (state != AgentStatus.State.Idle || background.isNotEmpty() || runningChildren > 0 || watching) View.VISIBLE else View.GONE
        // Tocar na faixa só faz algo com tarefas em segundo plano (ver showBackgroundSheet).
        status.isClickable = background.isNotEmpty()
        // O relógio só gira se o agente está mesmo trabalhando: pedido de permissão, travamento ou queda
        // não podem dar a impressão de que algo anda (nem uma ação em andamento sem eventos, que é o travamento).
        val working = state is AgentStatus.State.Thinking || state is AgentStatus.State.Reloading ||
            (state is AgentStatus.State.Running && !state.stalled)
        statusSpinner.visibility = if (working || watching) View.VISIBLE else View.GONE
        // O relógio só corre enquanto o tempo anda: ocioso ou com o agente perdido, ele para — mas
        // com subagente rodando ele segue, para o tempo dos cartões deles andar.
        val clock = (state != AgentStatus.State.Idle && state !is AgentStatus.State.Lost) || runningChildren > 0
        if (clock && resumed) startStatusClock() else stopStatusClock()
        // Parar interrompe o turno; com o agente perdido não há o que parar.
        stopButton.visibility = if (chat.busy && state !is AgentStatus.State.Lost) View.VISIBLE else View.GONE
        val lines = statusLines(state, background, children).toMutableList()
        // Turno acabou, mas o agente segue com algo em segundo plano: sem isso o chat parece parado.
        if (watching && background.isEmpty()) lines += getString(R.string.chat_watching)
        // O cronômetro muda a cada segundo. Anunciar só mudanças de estado.
        val stalled = when (state) {
            is AgentStatus.State.Thinking -> state.stalled
            is AgentStatus.State.Running -> state.stalled
            else -> false
        }
        val action = (state as? AgentStatus.State.Running)?.label.orEmpty()
        val spokenStatus = listOf(state.javaClass, action, stalled, background.size, runningChildren, watching)
        statusText.accessibilityLiveRegion = if (spokenStatus != lastSpokenStatus) {
            View.ACCESSIBILITY_LIVE_REGION_POLITE
        } else {
            View.ACCESSIBILITY_LIVE_REGION_NONE
        }
        lastSpokenStatus = spokenStatus
        statusText.maxLines = if (compactLayout) 1 else 3
        statusText.text = lines.joinToString(if (compactLayout) " · " else "\n")
    }

    /** Texto da faixa para o [state], as tarefas em [background] e os [children]; vazio quando não há o que dizer. */
    private fun statusLines(state: AgentStatus.State, background: List<BackgroundTask>, children: ChildSummary?): List<String> {
        val lines = mutableListOf<String>()
        when (state) {
            AgentStatus.State.Idle -> Unit
            AgentStatus.State.Reloading -> lines += getString(R.string.chat_reloading)
            is AgentStatus.State.Thinking ->
                lines += getString(R.string.chat_status_thinking, AgentStatus.elapsed(state.sinceMs))
            is AgentStatus.State.Running -> {
                val time = AgentStatus.elapsed(state.sinceMs)
                var line = if (state.others > 0) {
                    getString(R.string.chat_status_running_many, state.label, state.others, time)
                } else {
                    getString(R.string.chat_status_running, state.label, time)
                }
                // Sem mensagem do agente há um tempo: o tempo da ação pode esconder que ela parou.
                if (state.silentMs >= SILENT_HINT_MS) {
                    line += " · " + getString(R.string.chat_status_silent_suffix, AgentStatus.elapsed(state.silentMs))
                }
                if (state.stalled) line += " · " + getString(R.string.chat_status_stalled_suffix)
                lines += line
            }
            is AgentStatus.State.Waiting ->
                lines += getString(R.string.chat_status_waiting, state.count, AgentStatus.elapsed(state.sinceMs))
            is AgentStatus.State.Stalled -> {
                lines += getString(R.string.chat_status_stalled, AgentStatus.elapsed(state.silentMs))
                // A dica não cabe na linha única do modo compacto.
                if (!compactLayout) lines += getString(R.string.chat_status_stalled_tip)
            }
            is AgentStatus.State.Lost -> lines += getString(R.string.chat_status_lost, state.code)
        }
        if (background.size == 1) {
            val task = background[0]
            // Sem descrição nenhuma, o rótulo genérico: a faixa nunca fica "Em segundo plano: " vazio.
            val what = listOfNotNull(task.description.ifBlank { null }, task.activity?.ifBlank { null })
                .distinct().joinToString(" · ").ifEmpty { getString(R.string.chat_background_task) }
            lines += getString(R.string.chat_background_one, what)
        } else if (background.size > 1) {
            // Descrições em branco não entram na lista (nada de ", ,"); se nenhuma tem texto, o rótulo genérico.
            val names = background.map { it.description.trim() }.filter { it.isNotEmpty() }
            val what = names.joinToString(", ").ifEmpty { getString(R.string.chat_background_tasks) }
            lines += getString(R.string.chat_background_many, background.size, what)
        }
        // Subagentes: quantos e quantos ainda rodam (a faixa aparece mesmo com o agente ocioso).
        if (children != null) {
            lines += resources.getQuantityString(R.plurals.chat_child_summary, children.total, children.total, children.running)
        }
        // Com o agente ocioso, avisa que dá para tocar e parar. No compacto não cabe a dica.
        if (background.isNotEmpty() && state == AgentStatus.State.Idle && !compactLayout) {
            lines += getString(R.string.chat_background_tap)
        }
        return lines
    }

    /** Painel das tarefas em segundo plano: parar uma (a descrição é o que ela faz agora) ou todas. */
    private fun showBackgroundSheet(chat: AgentChat) {
        val tasks = chat.background
        if (tasks.isEmpty()) return
        val rows = tasks.map { task ->
            Sheet.Row(
                title = getString(R.string.chat_background_stop_one, task.description.ifBlank { task.activity ?: task.id }),
                description = task.activity,
                destructive = true,
            ) { chat.stopBackground(task.id) }
        }.toMutableList()
        if (tasks.size > 1) {
            rows += Sheet.Row(title = getString(R.string.chat_background_stop_all), destructive = true) {
                tasks.forEach { chat.stopBackground(it.id) }
            }
        }
        Sheet(this)
            .title(getString(R.string.chat_background_title))
            .message(getString(R.string.chat_background_message))
            .rows(rows)
            .show()
    }

    /**
     * Faixa fixa com o primeiro pedido de permissão pendente (o cartão completo continua na conversa
     * e é o único lugar com Permitir/Recusar). Some quando não há pedido.
     */
    private fun updatePermissionBar(chat: AgentChat, summary: ChatSummary? = null) {
        // O resumo já veio numa passada só (ver [refresh]): não depende da conversa mudar.
        val pending = (summary ?: ChatSummary.of(chat.items.toList())).pendingPermissions
        val first = pending.firstOrNull()
        barPermission = first
        permissionCardIndex = first?.let { item -> adapter.snapshot.indexOfFirst { it === item } } ?: -1
        permissionBar.visibility = if (first == null || permissionCardVisible(permissionCardIndex)) View.GONE else View.VISIBLE
        if (first == null) return
        permissionTitle.text = getString(R.string.chat_permission_bar_count, 1, pending.size)
        // Tela baixa: sem a linha do título, e o comando em até duas linhas (a faixa não empurra a conversa para fora).
        permissionTitle.visibility = if (compactLayout) View.GONE else View.VISIBLE
        permissionText.maxLines = 2
        // O comando inteiro fica no cartão; aqui cabe só o começo, para a faixa não crescer.
        permissionText.text = first.summary.ifBlank { first.title }
    }

    /** O cartão do pedido está inteiro na tela: a faixa seria só repetição. */
    private fun permissionCardVisible(index: Int): Boolean {
        if (index < 0) return false
        val child = list.getChildAt(index - list.firstVisiblePosition) ?: return false
        return child.top >= 0 && child.bottom <= list.height
    }

    /**
     * Detalhes da faixa: rola a lista até o cartão do pedido. Se o cartão não está na lista
     * (a visualização não o mostra), abre o pedido inteiro numa caixa.
     */
    private fun showBarPermission() {
        val item = barPermission ?: return
        // Posição no que a lista mostra (no Resumo os itens são reagrupados), não na conversa.
        val index = adapter.snapshot.indexOfFirst { it === item }
        if (index >= 0) {
            // O começo do cartão no topo da lista (um cartão alto, com o diff, não fica cortado em cima).
            list.smoothScrollToPositionFromTop(index, 0)
        } else {
            val body = listOf(item.title, item.summary, item.detail, item.diff.orEmpty())
                .filter { it.isNotBlank() }
                .joinToString("\n\n")
            showDetails(R.string.chat_permission_full, body)
        }
    }

    /**
     * Atalhos acima da caixa: pasta, limites, modo, mudanças, modelo, visualização e contexto. As
     * views são criadas no layout; aqui só mudam texto, descrição e visibilidade (sem recriar nada
     * a cada redesenho). No compacto (teclado aberto) só o modo de permissão e os limites ficam na barra.
     */
    private fun updateQuickbar(chat: AgentChat? = null, summary: ChatSummary? = null) {
        val chat = chat ?: engine ?: return
        val summary = summary ?: ChatSummary.of(chat.items.toList())
        val branch = folderBranch

        // Pasta (e branch): a raiz mostra ~/projetos.
        val name = if (folder.isEmpty()) displayPath(Workspace.ROOT) else folder
        val label = if (branch == null) name else "$name · $branch"
        chipFolder.text = "📁 $label"
        chipFolder.contentDescription = when {
            folder.isEmpty() -> getString(R.string.chat_chip_folder_plain, getString(R.string.chat_folder_root))
            branch != null -> getString(R.string.chat_chip_folder_description, folder, branch)
            else -> getString(R.string.chat_chip_folder_plain, folder)
        }
        chipFolder.visibility = View.VISIBLE

        // Modelo e esforço: no Claude sempre; no ACP, só quando o agente oferece opções.
        val acp = chat as? AcpChat
        val options = acp?.configOptions.orEmpty()
        val modelChip = resolveModelChip(
            isClaude = isClaude,
            claudeModel = if (isClaude) chat.model else null,
            claudeEffortLabel = if (isClaude) settings.chatEffort.takeIf { it.isNotEmpty() }?.let { chatSettings.effortLabel(it) } else null,
            acpModel = acp?.model,
            acpConfigOptions = options,
            defaultModelLabel = getString(R.string.chat_chip_model_default),
        )
        chipModel.visibility = if (modelChip.visible) View.VISIBLE else View.GONE
        if (modelChip.visible) {
            chipModel.text = modelChip.text
            chipModel.contentDescription = if (isClaude) {
                getString(R.string.chat_chip_model_description, modelChip.modelLabel, modelChip.effortLabel ?: getString(R.string.chat_effort_default))
            } else if (modelChip.effortLabel == null) {
                getString(R.string.chat_chip_model_plain, modelChip.modelLabel)
            } else {
                getString(R.string.chat_chip_model_description, modelChip.modelLabel, modelChip.effortLabel)
            }
        }

        // Modo de permissão: o do agente, ou "Aprovar tudo" (vermelho) quando ligado. Sem modos,
        // aparece depois do primeiro pedido de permissão, para dar para ligar o "Aprovar tudo".
        val modeId = chat.currentMode
        val modeName = modeId?.let { id -> ModeText.label(this, id, chat.modeChoices.firstOrNull { it.first == id }?.second.orEmpty()) }
        val approveAll = chat.autoApprove
        val askedPermission = summary.hasPermission
        val showMode = modeName != null || approveAll || askedPermission
        chipMode.visibility = if (showMode) View.VISIBLE else View.GONE
        if (showMode) {
            val name = when {
                approveAll -> getString(R.string.chat_auto_approve)
                modeName != null -> modeName
                else -> getString(R.string.chat_mode_ask)
            }
            chipMode.text = "🛡 $name"
            val risky = approveAll || (modeId != null && ModeText.isRisky(modeId))
            chipMode.setTextColor(getColor(if (risky) R.color.setup_error_text else R.color.setup_text))
            chipMode.contentDescription = getString(R.string.chat_chip_mode_description, name)
        }

        // Code Mode (só no Claude): aparece quando a conversa usa o modo. "Code Mode ✓" depois que o Claude
        // chamou uma ferramenta do modo. Atualizado no mesmo ponto dos outros chips (a cada changed() do engine).
        val codeModeChat = if (isClaude) engine as? ChatEngine else null
        val codeModeOn = codeModeChat?.codeModeActive == true
        val codeModeUsed = codeModeOn && codeModeChat?.codeModeConfirmed == true
        chipCodeMode.visibility = if (codeModeOn) View.VISIBLE else View.GONE
        if (codeModeOn) {
            chipCodeMode.text = getString(if (codeModeUsed) R.string.code_mode_chip_confirmed else R.string.code_mode_chip)
            chipCodeMode.contentDescription = getString(
                if (codeModeUsed) R.string.code_mode_chip_confirmed_description else R.string.code_mode_chip_description,
            )
        }

        // Visualização: o modo atual, como nos ajustes.
        val viewLabel = getString(chatSettings.viewLabelRes(settings.chatView))
        chipView.text = "👁 $viewLabel"
        chipView.contentDescription = getString(R.string.chat_chip_view_description, viewLabel)
        chipView.visibility = View.VISIBLE

        // Contexto: só quando o agente informa. Com 80% ou mais (ou >=180K tokens), o chip fica em destaque.
        val usage = chat.contextUsage
        chipContext.visibility = if (usage == null) View.GONE else View.VISIBLE
        if (usage != null) {
            val percent = usage.percent
            val high = usage.isHigh(COMPACT_PERCENT, ContextUsage.HIGH_TOKENS)
            chipContext.text = getString(if (high) R.string.chat_chip_context_high else R.string.chat_chip_context, percent)
            chipContext.setTextColor(getColor(if (high) R.color.setup_error_text else R.color.setup_text))
            chipContext.contentDescription = getString(R.string.chat_chip_context_description, percent)
        }

        // Limites do plano: o último valor conhecido do agente (vale para a conta), só para os que informam.
        val limits = limitsStore.load(agentId)?.let { PlanLimitsParser.current(it, System.currentTimeMillis()) }
        updateLimitsChip(limits)

        // Mudanças: só numa pasta git com arquivos alterados (a contagem vem de readChanges).
        val changes = changedFiles ?: 0
        val showChanges = branch != null && changes > 0
        chipChanges.visibility = if (showChanges) View.VISIBLE else View.GONE
        if (showChanges) {
            chipChanges.text = resources.getQuantityString(R.plurals.chat_quick_changes, changes, changes)
            chipChanges.contentDescription = resources.getQuantityString(R.plurals.chat_quick_changes_description, changes, changes)
        }

        // Compacto (teclado aberto): a barra fica só com o modo de permissão (o mais sensível) e os
        // limites do plano, que precisam continuar à vista. Com a tela normal voltam todos os chips.
        if (compactLayout) {
            chipFolder.visibility = View.GONE
            chipModel.visibility = View.GONE
            chipCodeMode.visibility = View.GONE
            chipView.visibility = View.GONE
            chipContext.visibility = View.GONE
            chipChanges.visibility = View.GONE
            // Sem o chip de modo (ainda sem pedido de permissão) nem o de limites a barra vazia não aparece.
            val any = chipMode.visibility == View.VISIBLE || chipLimits.visibility == View.VISIBLE
            quickbar.visibility = if (any) View.VISIBLE else View.GONE
        } else {
            quickbar.visibility = View.VISIBLE
        }
    }

    /**
     * Conta os arquivos alterados da pasta (git status) fora da thread principal. Só a leitura mais
     * nova vale: uma anterior que termina depois é descartada pelo contador de geração.
     */
    private fun readChanges(force: Boolean = false) {
        val generation = ++changesGeneration
        // Sem branch conhecido a pasta não é repositório git: não há o que contar (e o git nem roda).
        if (folderBranch == null) {
            changesCache = null
            if (changedFiles != null) {
                changedFiles = null
                updateQuickbar()
            }
            return
        }
        val folder = folder
        thread(name = "chat-changes") {
            val stamp = changesStamp(folder)
            val cached = changesCache
            if (!force && cached != null && cached.folder == folder && cached.stamp == stamp) {
                runOnUiThread {
                    if (isDestroyed || isFinishing || generation != changesGeneration) return@runOnUiThread
                    changedFiles = cached.count
                    updateQuickbar()
                }
                return@thread
            }
            val result = Git.status(linux, Workspace.path(folder))
            val count = if (result.code != 0) {
                null
            } else {
                val entries = Git.parseStatus(result.output)
                // Com a saída cortada, a última entrada pode estar pela metade: não entra na conta.
                (if (result.cut) entries.size - 1 else entries.size).coerceAtLeast(0)
            }
            runOnUiThread {
                if (isDestroyed || isFinishing || generation != changesGeneration) return@runOnUiThread
                changesCache = ChangesCache(folder, stamp, count)
                changedFiles = count
                updateQuickbar()
            }
        }
    }

    /** Índice, HEAD e a ponta do branch: se nada disso mudou, o `git status` seria o mesmo. */
    private fun changesStamp(folder: String): String {
        // Leitura na thread `chat-changes`: falha de I/O não pode derrubar o app.
        val stamp = runCatching {
            val dir = Workspace.hostPath(linux.rootfs, Workspace.path(folder))
            // Worktree tem o .git em arquivo: a pasta de verdade é a que ele aponta (ver Workspace).
            val git = Workspace.gitDirOf(linux.rootfs, dir) ?: return@runCatching null
            listOf("index", "HEAD", "packed-refs", "refs/heads/${folderBranch.orEmpty()}")
                .joinToString("/") { File(git, it).lastModified().toString() }
        }.getOrNull()
        // Sem saber onde está o git, nenhuma "impressão" vale: o `git status` roda em toda leitura.
        return stamp ?: System.nanoTime().toString()
    }

    /** Toque no chip de modelo: no Claude, as linhas Modelo e Esforço; no ACP, as opções que o agente oferece. */
    /** Link "Continuar" do aviso de ação esperando aprovação (agy fora de turno). */
    internal fun continueAgent() {
        engine?.continueStuck()
    }

    /** Link "Continuar com outro agente" do aviso de cota esgotada; é o mesmo fluxo do item do menu. */
    internal fun startHandoff() {
        handoff.start()
    }

    /** Link "Continuar em conversa nova" do aviso de contexto grande; abre resumo editável no mesmo agente. */
    internal fun startFreshHandoff() {
        if (!busyBlocks()) handoff.startFresh()
    }

    /** Fecha a conversa atual e abre uma nova no mesmo agente com o resumo no campo (sem enviar sozinho). */
    internal fun reopenWithSummary(text: String) {
        if (busyBlocks()) return
        val svc = service ?: return
        reopenChat(svc, after = {
            val trimmed = text.trim()
            if (trimmed.isNotEmpty()) {
                input.setText(trimmed)
                input.setSelection(input.text.length)
                drafts.put(chatKey, trimmed)
            }
        }) { svc.openChat(agentId, folder = folder, restart = true) }
    }

    /** Toque no chip de modelo (ou no link do cartão): painel delegado ao [ChatSettingsFlow]. */
    internal fun showModelSheet() = chatSettings.showModelSheet()

    /**
     * Toque no chip de contexto: quanto da memória da conversa já está em uso, e compactar (quando o
     * agente aceita). Compactar fica indisponível enquanto há um turno rodando.
     */
    private fun showContextSheet(chat: AgentChat) {
        val usage = chat.contextUsage ?: return
        val canCompact = isClaude || (chat as? AcpChat)?.commands?.any { it.name == "compact" } == true
        val canFresh = !chat.busy && ChatHandoff.hasConversation(chat.items.toList())
        val rows = mutableListOf<Sheet.Row>()
        if (canCompact) rows += Sheet.Row(title = getString(R.string.chat_compact_now), enabled = !chat.busy) { sendAwake("/compact") }
        rows += Sheet.Row(
            title = getString(R.string.chat_handoff_fresh),
            description = getString(R.string.chat_handoff_fresh_desc),
            enabled = canFresh,
        ) { handoff.startFresh() }
        rows += chatSettings.autoCompactRow()
        rows += chatSettings.concisenessRow()
        if (recipe?.id == OpenCodeAuth.AGENT_ID) rows += chatSettings.openCodeEconomyRow()
        if (recipe?.id == AcpChat.AGY_ID) rows += chatSettings.agyEconomyRow()
        if (isClaude) rows += chatSettings.codeModeRow()
        Sheet(this)
            .title(getString(R.string.chat_context_title))
            .message(getString(R.string.chat_context_explain_tokens, usage.percent, usage.usedK))
            .rows(rows)
            .show()
    }

    /**
     * Chip de limites: uso das janelas de 5 horas, semanal e mensal (as que existirem); sem nenhuma,
     * o consumo local (quando houver). Com 80% ou mais, em destaque. Sem nada para mostrar, o chip
     * some (janelas "outras" só aparecem no painel).
     */
    private fun updateLimitsChip(limits: PlanLimits?) {
        val summary = limitsSummary(this, limits)
        if (summary == null) {
            chipLimits.visibility = View.GONE
            return
        }
        chipLimits.visibility = View.VISIBLE
        chipLimits.text = summary.text
        chipLimits.setTextColor(getColor(if (summary.high) R.color.setup_error_text else R.color.setup_text))
        chipLimits.contentDescription = getString(
            if (summary.usage) R.string.chat_chip_usage_description else R.string.chat_chip_limits_description,
            summary.names,
        )
    }

    /**
     * Toque no chip de limites: uma linha por janela, com quando renova; o consumo local quando houver;
     * e quando foi atualizado.
     */
    private fun showLimitsSheet() {
        val now = System.currentTimeMillis()
        val limits = limitsStore.load(agentId)?.let { PlanLimitsParser.current(it, now) } ?: return
        val lines = limits.windows.joinToString("\n") { w ->
            listOfNotNull(limitName(this, w), w.resetsAtMs?.let { getString(R.string.chat_limit_resets, formatLimitReset(this, it)) })
                .joinToString(" · ")
        }
        val locale = Locale.getDefault()
        val usage = limits.usage
        val usageLines = listOfNotNull(
            usage?.takeIf { it.zenCost > 0 }?.let { getString(R.string.chat_usage_zen, OpenCodeStats.dollars(it.zenCost, locale), it.days) },
            usage?.takeIf { it.freeTokens > 0 }?.let { getString(R.string.chat_usage_free, freeAmount(this, it.freeTokens, locale), it.days) },
        ).joinToString("\n")
        // O texto relativo vem com maiúscula ("Há 2 minutos"); no meio da frase fica com minúscula.
        val updated = DateUtils.getRelativeTimeSpanString(limits.updatedAtMs, now, DateUtils.SECOND_IN_MILLIS)
            .toString().let { it.take(1).lowercase(Locale.getDefault()) + it.drop(1) }
        val text = listOfNotNull(
            lines.takeIf { it.isNotEmpty() },
            usageLines.takeIf { it.isNotEmpty() },
            getString(R.string.chat_limits_usage_note).takeIf { usageLines.isNotEmpty() },
            getString(R.string.chat_limits_updated, updated),
            getString(R.string.chat_limits_explain),
        ).joinToString("\n\n")
        val sheet = Sheet(this).title(getString(R.string.chat_limits_title)).message(text)
        // Pedido explícito: só nos agentes que sabem reler sem esperar uma resposta (ver CheapLimits).
        val chat = engine
        if (chat?.canRefreshLimits == true) {
            sheet.row(
                Sheet.Row(
                    title = getString(R.string.chat_limits_refresh_now),
                    description = getString(R.string.chat_limits_refresh_now_desc),
                ) {
                    if (chat.refreshLimitsNow()) {
                        Toast.makeText(this, R.string.chat_limits_refreshing, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, R.string.chat_limits_refresh_unsupported, Toast.LENGTH_LONG).show()
                    }
                },
            )
        }
        sheet.show()
    }

    // ---- Sugestões de comandos "/" (do app e do agente) ----

    /**
     * Mostra até 6 sugestões (comandos do app, depois os do agente) que começam como o texto
     * digitado, enquanto o texto começa com "/" e não tem espaço. Fecha quando não há o que sugerir.
     */
    private fun updateCommandSuggestions() {
        val text = input.text.toString()
        val chat = engine
        // Só com a tela em primeiro plano: em segundo plano o popup fica para o próximo onResume.
        val matches = if (resumed && chat != null && input.width > 0) {
            computeCommandSuggestions(text, chat.supportsHistory, chat.commands, COMMAND_SUGGESTIONS)
        } else {
            emptyList()
        }
        if (matches.isEmpty()) {
            dismissCommandSuggestions()
            return
        }
        val popup = commandPopup ?: ListPopupWindow(this).also {
            it.setAnchorView(input)
            // Não modal (não rouba o foco): a pessoa continua digitando na caixa.
            it.isModal = false
            // Fica junto da caixa de texto, nunca por cima do teclado.
            it.inputMethodMode = ListPopupWindow.INPUT_METHOD_NEEDED
            it.setBackgroundDrawable(getDrawable(R.drawable.card_bg))
            it.setOnItemClickListener { _, _, position, _ -> pickSuggestion(commandMatches[position]) }
            commandPopup = it
        }
        // Se a lista já está aberta com esses mesmos comandos, não redesenha.
        if (popup.isShowing && matches == commandMatches) return
        commandMatches = matches
        popup.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, matches.map { suggestionLabel(it) }))
        popup.width = input.width
        // Altura fixa e deslocada para cima: o popup fica sobre a caixa, não embaixo (teclado).
        val height = matches.size * dp(COMMAND_ROW_DP)
        popup.height = height
        popup.setVerticalOffset(-(input.height + height))
        popup.show()
    }

    private fun suggestionLabel(suggestion: CommandSuggestion): String = when (suggestion) {
        is CommandSuggestion.App -> "/${suggestion.command.command} — ${getString(appCommandDescRes(suggestion.command))}"
        is CommandSuggestion.Agent -> commandLabel(suggestion.command)
    }

    private fun appCommandDescRes(cmd: AppCommand): Int = when (cmd) {
        AppCommand.NEW -> R.string.chat_cmd_new
        AppCommand.CLEAR -> R.string.chat_cmd_clear
        AppCommand.RESET -> R.string.chat_cmd_reset
        AppCommand.RESUME -> R.string.chat_cmd_resume
        AppCommand.COMPACT -> R.string.chat_cmd_compact
    }

    /** Toque numa sugestão: comando do app o executa aqui; comando do agente preenche a caixa. */
    private fun pickSuggestion(suggestion: CommandSuggestion) {
        dismissCommandSuggestions()
        when (suggestion) {
            is CommandSuggestion.Agent -> applyCommand(suggestion.command)
            is CommandSuggestion.App -> when (suggestion.command) {
                AppCommand.NEW, AppCommand.CLEAR, AppCommand.RESET -> startNewConversationFromBox()
                AppCommand.RESUME -> openHistoryFromBox()
                AppCommand.COMPACT -> {
                    // Sem o serviço ligado, nada enviaria: o texto fica na caixa.
                    if (service == null) return
                    input.setText("")
                    drafts.put(chatKey, "")
                    drafts.putAttachments(chatKey, emptyList())
                    sendAwake("/compact")
                }
            }
        }
    }

    /** Toque numa sugestão: preenche "/nome " na caixa (o espaço fecha o popup). */
    private fun applyCommand(command: SlashCommand) {
        dismissCommandSuggestions()
        input.setText("/${command.name} ")
        input.setSelection(input.text.length)
    }

    private fun dismissCommandSuggestions() {
        commandPopup?.dismiss()
        commandMatches = emptyList()
    }

    /** /new no campo (ou na sugestão): começa uma conversa nova, se o agente não está respondendo. */
    private fun startNewConversationFromBox() {
        // Mesmo critério do ＋ do menu ⋮ (ver [busyBlocks]).
        if (busyBlocks(R.string.chat_new_wait)) return
        // Sem o serviço ligado, nada abriria: o texto fica na caixa.
        if (service == null) return
        input.setText("")
        drafts.put(chatKey, "")
        drafts.putAttachments(chatKey, emptyList())
        newConversation()
    }

    /** /resume no campo (ou na sugestão): abre o Histórico, sem mandar o comando ao agente. */
    private fun openHistoryFromBox() {
        input.setText("")
        drafts.put(chatKey, "")
        drafts.putAttachments(chatKey, emptyList())
        requestHistory()
    }

    private fun send() {
        dismissCommandSuggestions()
        if (preparing || attachmentJobs > 0) return
        val text = input.text.toString().trim()
        if (text.isEmpty() && pendingAttachments.isEmpty()) return
        // /new, /clear, /reset e /resume sem anexos viram ações do próprio app (ver [classifySlashSend]).
        when (classifySlashSend(text, pendingAttachments.isNotEmpty())) {
            SlashSendAction.NEW_CONVERSATION -> {
                startNewConversationFromBox()
                return
            }
            SlashSendAction.OPEN_HISTORY -> {
                openHistoryFromBox()
                return
            }
            SlashSendAction.SEND_NORMAL -> Unit
        }
        val svc = service ?: return
        val running = engine?.takeIf { it.running }
        if (running != null) {
            deliver(running)
            return
        }
        val epoch = attachmentEpoch
        // Chat parado: só abre depois que o adaptador estiver pronto (instala na primeira vez).
        // O texto fica no campo até lá; se a instalação falhar, nada se perde.
        ensureAdapter {
            if (isDestroyed) return@ensureAdapter
            // Trabalho novo precisa de vaga; o que já existe (parado ou dormindo) é reaberto.
            withRoom(svc) {
                // Se chegaram anexos durante a instalação, pedir novo envio pelo botão.
                if (epoch == attachmentEpoch) deliver(wake(svc))
            }
        }
    }

    /**
     * O chat deste trabalho rodando: o atual, ou um novo que retoma a mesma conversa. Não confere
     * vaga: quem chama confere (ver [withRoom]).
     */
    private fun wake(svc: TerminalService): AgentChat {
        // A conversa parada só é retomada na pasta dela.
        val resume = engine?.takeIf { it.cwd == Workspace.path(folder) }?.sessionId
        return engine?.takeIf { it.running }
            ?: svc.openChat(agentId, folder = folder, resume = resume, restart = true).also { attach(it) }
    }

    /**
     * Manda um texto que não vem da caixa (chip de continuar, Compactar agora). Se o agente dorme
     * ou parou, confere a vaga e o acorda como no envio, para não passar do limite de agentes.
     */
    private fun sendAwake(text: String) {
        val svc = service ?: return
        val chat = engine ?: return
        if (chat.running) {
            chat.sendMessage(text)
            list.post { scrollToEnd() }
            return
        }
        withRoom(svc) {
            wake(svc).sendMessage(text)
            list.post { scrollToEnd() }
        }
    }

    /** Manda o texto e os anexos pendentes para o chat e limpa o campo. */
    private fun deliver(chat: AgentChat) {
        val text = input.text.toString().trim()
        val files = pendingAttachments.toList()
        input.setText("")
        // Enviado: o rascunho sai já, para não voltar se o app morrer antes do onPause.
        drafts.put(chatKey, "")
        drafts.putAttachments(chatKey, emptyList())
        pendingAttachments.clear()
        renderAttachments()
        chat.sendMessage(text, files)
        // Enviou: a lista vai até a mensagem, e a resposta aparece embaixo dela.
        list.post { scrollToEnd() }
    }

    // ---- Anexos ----

    private fun pickAttachment() {
        runCatching { attachPicker.launch("*/*") }.onFailure { err ->
            android.util.Log.w("ChatActivity", "Falha ao abrir seletor de anexo", err)
            Toast.makeText(this, R.string.chat_attach_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** Prepara os arquivos fora da thread principal e os põe na fila de anexos. */
    private fun prepareAttachments(uris: List<Uri>) {
        if (uris.isEmpty()) return
        trackAttachments(true)
        thread(name = "attachments") {
            val failures = mutableListOf<Throwable>()
            val prepared = uris.mapNotNull { uri ->
                runCatching { Attachments.prepare(this, linux, uri) }.onFailure { failures += it }.getOrNull()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                trackAttachments(false)
                when {
                    failures.any { it is AttachmentTooLargeException } -> Toast.makeText(
                        this, getString(R.string.chat_attach_too_large, Attachments.MAX_ATTACHMENT_BYTES / (1024 * 1024)), Toast.LENGTH_LONG
                    ).show()
                    prepared.size < uris.size -> Toast.makeText(this, R.string.chat_attach_failed, Toast.LENGTH_SHORT).show()
                }
                pendingAttachments += prepared
                renderAttachments()
            }
        }
    }

    /**
     * Conteúdo vindo de "Compartilhar" (pela ShareActivity): o texto vai para o
     * campo, sem enviar, e os arquivos viram anexos. Os extras são retirados do
     * Intent para não repetir ao girar a tela.
     */
    private fun takeShared(source: Intent) {
        val text = source.getStringExtra(EXTRA_SHARED_TEXT)
        @Suppress("DEPRECATION")
        val uris = source.getParcelableArrayListExtra<Uri>(EXTRA_SHARED_URIS)
        source.removeExtra(EXTRA_SHARED_TEXT)
        source.removeExtra(EXTRA_SHARED_URIS)
        if (!text.isNullOrBlank()) {
            val current = input.text.toString().trimEnd()
            input.setText(if (current.isBlank()) text.trim() else current + "\n" + text.trim())
            input.setSelection(input.text.length)
        }
        if (!uris.isNullOrEmpty()) prepareAttachments(uris)
    }

    private var lastAttachmentSignature: List<String>? = null

    private fun renderAttachments() {
        val current = pendingAttachments.toList()
        val signature = current.map { "${it.path}|${it.name}|${it.imageBase64 != null}" }
        (attachmentsRow.parent as View).visibility = if (current.isEmpty()) View.GONE else View.VISIBLE
        if (signature == lastAttachmentSignature && attachmentsRow.childCount == current.size) return
        lastAttachmentSignature = signature
        attachmentsRow.removeAllViews()
        for (attachment in current) {
            attachmentsRow.addView(TextView(this).apply {
                text = (if (attachment.imageBase64 != null) "🖼 " else "📎 ") + attachment.name + "  ✕"
                contentDescription = getString(R.string.chat_remove_attachment, attachment.name)
                setTextColor(getColor(R.color.setup_text))
                textSize = 13f
                maxLines = 1
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(48)
                setBackgroundResource(R.drawable.card_bg)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { marginEnd = dp(6) }
                setOnClickListener {
                    pendingAttachments.remove(attachment)
                    renderAttachments()
                }
            })
        }
    }

    // ---- Conversas ----

    internal fun newConversation() {
        val svc = service ?: return
        reopenChat(svc) { svc.openChat(agentId, folder = folder, restart = true) }
    }

    /**
     * Fecha o chat deste trabalho, espera o agente sair e liga a tela no que [open] abrir.
     * Com o agente parado, reabrir soma um rodando: precisa de vaga.
     */
    internal fun reopenChat(svc: TerminalService, after: () -> Unit = {}, open: () -> AgentChat) {
        withRoom(svc) {
            svc.closeChat(agentId, folder) {
                if (!isDestroyed) {
                    attach(open())
                    after()
                }
            }
        }
    }

    /**
     * Trocar de conversa, modelo, esforço ou compactação reinicia o agente: com um turno em andamento
     * (a fila e as permissões pendentes só existem com turno), cortaria a resposta; com tarefas em
     * segundo plano, pararia o que o agente ainda faz (o `sleep` também recusa). Nesses casos mostra
     * o aviso e devolve true (não reabre nem salva nada). [busyMessage] é o aviso do turno em andamento.
     */
    internal fun busyBlocks(busyMessage: Int = R.string.chat_wait_turn, chat: AgentChat? = engine): Boolean {
        if (chat == null) return false
        val message = when {
            chat.busy -> busyMessage
            chat.running && chat.background.isNotEmpty() -> R.string.chat_wait_background
            else -> return false
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        return true
    }

    /** Anexos guardados no rascunho deste trabalho: refaz os que ainda estão em ~/projetos/anexos. */
    private fun restoreDraftAttachments() {
        val ready = pendingAttachments.mapTo(HashSet()) { it.guestPath }
        val saved = drafts.getAttachments(chatKey).filterNot { it.second in ready }
        if (saved.isEmpty()) return
        restoringAttachments = saved
        trackAttachments(true)
        thread(name = "chat-draft-attachments") {
            val restored = saved.mapNotNull { (name, path, mime) ->
                runCatching { Attachments.restore(linux, name, path, mime) }.getOrNull()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                restoringAttachments = emptyList()
                trackAttachments(false)
                val have = pendingAttachments.mapTo(HashSet()) { it.name }
                val missing = restored.filter { it.name !in have }
                if (missing.isNotEmpty()) {
                    pendingAttachments += missing
                    renderAttachments()
                }
            }
        }
    }

    /**
     * Busca dentro da conversa mostrada (menu ⋮): conta os acertos, marca o trecho e salta entre eles.
     * A busca usa a mesma leitura do adaptador, então a posição do item é a da lista na tela.
     */
    internal fun searchConversation() {
        val field = EditText(this).apply {
            hint = getString(R.string.chat_search_hint)
            setSingleLine()
        }
        val count = TextView(this).apply {
            setTextColor(getColor(R.color.setup_muted_text))
            textSize = 13f
            setPadding(0, dp(6), 0, 0)
            // "N de M" e "nada encontrado" são a única resposta da busca para quem usa leitor de tela.
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val snippet = TextView(this).apply {
            setTextColor(getColor(R.color.setup_muted_text))
            textSize = 13f
            setPadding(0, dp(2), 0, 0)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), 0)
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
            count.text = getString(R.string.chat_search_count, at + 1, hits.size)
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
        val dialog = AlertDialog.Builder(this)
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

    /**
     * Salva a conversa deste trabalho como Markdown, no arquivo que o usuário escolher. O texto é
     * montado fora da thread principal e vai para [pendingExport] antes de abrir o seletor (ver [exportPicker]).
     */
    internal fun exportConversation() {
        val items = engine?.items?.toList().orEmpty().map { it.readOnlyCopy() }
        val session = messageSession()
        val place = if (folder.isEmpty()) displayPath(Workspace.ROOT) else folder
        val title = "$agentName · $place"
        val you = getString(R.string.chat_export_you)
        val agent = agentName
        val stamp = SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date())
        thread(name = "chat-export-text") {
            val edited = messageEdits.apply(session, items)
            val text = if (edited.isEmpty()) null else ChatExport.markdown(title, edited, you, agent)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (text == null) {
                    Toast.makeText(this, R.string.chat_export_empty, Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                pendingExport = text
                runCatching { exportPicker.launch("conversa-$stamp.md") }.onFailure {
                    // Sem app de arquivos para escolher o destino: nada foi salvo.
                    pendingExport = null
                    Toast.makeText(this, R.string.chat_export_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** Mudanças (git) da pasta do trabalho: arquivos alterados, diff e commit. */
    internal fun openChanges(openReview: Boolean = false, reviewBase: String? = null) {
        startActivity(
            Intent(this, ChangesActivity::class.java)
                .putExtra(ChangesActivity.EXTRA_FOLDER, folder)
                .putExtra(ChangesActivity.EXTRA_OPEN_REVIEW, openReview)
                .putExtra(ChangesActivity.EXTRA_REVIEW_BASE, reviewBase)
                .putExtra(EXTRA_AGENT_ID, agentId),
        )
    }

    /** Roda [block] na thread principal, se a tela ainda existir (nada de diálogo em tela morta). */
    internal fun onUi(block: () -> Unit) = runOnUiThread { if (!isDestroyed && !isFinishing) block() }

    /**
     * Abre a tela de um trabalho (agente e pasta) e sai desta, sem animação. O trabalho
     * desta tela segue rodando; a tela nova o encontra aberto ou o abre.
     */
    internal fun openJobScreen(agent: String, jobFolder: String) {
        if (isDestroyed || isFinishing) return
        startActivity(
            Intent(this, ChatActivity::class.java)
                .putExtra(EXTRA_AGENT_ID, agent)
                .putExtra(EXTRA_FOLDER, jobFolder),
        )
        finish()
        overridePendingTransition(0, 0)
    }

    /**
     * Mesma conversa na tela de terminal (Claude Code). Para os agentes
     * ACP, o terminal abre a tela do próprio agente. Espera o chat fechar
     * antes, para os dois não gravarem as configurações ao mesmo tempo.
     */
    private fun switchToTerminal() {
        val svc = service ?: return
        val recipe = recipe
        val id = engine?.sessionId
        val wasBusy = engine?.busy == true
        val script: String
        if (isClaude) {
            // Sem id (conversa nova, ainda sem mensagens), abre o Claude numa conversa nova.
            // Se ele estava no meio de uma resposta, o terminal já pede para continuar.
            val resume = when {
                id == null -> ""
                wasBusy -> " --resume ${AgentRecipe.q(id)} " + AgentRecipe.q(getString(R.string.chat_continue_prompt))
                else -> " --resume ${AgentRecipe.q(id)}"
            }
            val model = settings.chatModel.takeIf { it.isNotEmpty() }?.let { " --model $it" } ?: ""
            val effort = settings.chatEffort.takeIf { it.isNotEmpty() }?.let { " --effort $it" } ?: ""
            script = claudeLaunchScript(model + effort + resume)
        } else {
            script = recipe?.launchScript(Workspace.path(folder)) ?: return
            Toast.makeText(this, getString(R.string.chat_terminal_note, agentName), Toast.LENGTH_LONG).show()
        }
        openTerminal(svc, script, conversation = if (isClaude) id else null)
    }

    /**
     * Comando que abre o Claude Code na pasta de trabalho do chat; [args] vai depois do comando.
     * Sem [withCodeMode] (login), o Claude abre sem o Code Mode: a confirmação dele não fica na frente do login.
     */
    private fun claudeLaunchScript(args: String, withCodeMode: Boolean = true): String {
        // Compactação automática do trabalho: vale só para este Claude (o shell da aba segue aberto depois).
        val autoCompact = settings.autoCompactFor(chatKey)
        // Code Mode: a conversa com sessão decide (é fixo nela); sem sessão, vale o ajuste do trabalho.
        val chat = engine as? ChatEngine
        val codeMode = resolveClaudeCodeMode(
            withCodeMode = withCodeMode,
            hasSession = chat?.sessionId != null,
            codeModeKnown = chat?.codeModeKnown == true,
            codeModeActive = chat?.codeModeActive == true,
            settingCodeMode = settings.codeModeFor(chatKey),
        )
        val baseScript = AutoCompact.claudeEnvPrefix(autoCompact) +
            AgentRecipe.claudeIn(Workspace.path(folder), exec = false) + args +
            // A conversa aberta no terminal mantém o nível de concisão deste chat.
            Conciseness.chatArg(settings.conciseness, settings.concisenessOfJob(chatKey)) +
            AutoCompact.claudeEnvSuffix(autoCompact)
        return wrapClaudeLaunchScript(baseScript, codeMode)
    }

    /**
     * Fecha o chat e abre a tela de terminal com o [script], na pasta do chat;
     * esta tela termina em seguida.
     */
    internal fun openTerminal(svc: TerminalService, script: String, conversation: String? = null, login: Boolean = false) {
        svc.closeChat(agentId, folder) {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_TITLE, agentName)
                    .putExtra(MainActivity.EXTRA_AGENT, agentId)
                    .putExtra(MainActivity.EXTRA_SCRIPT, script)
                    .putExtra(MainActivity.EXTRA_FOLDER, folder)
                    .apply {
                        if (conversation != null) putExtra(MainActivity.EXTRA_CONVERSATION, conversation)
                        if (login) putExtra(MainActivity.EXTRA_LOGIN, true)
                    },
            )
            finish()
        }
    }

    /**
     * Login: pelo navegador (o agente faz e o app só espera) ou pela tela
     * do agente no terminal. Neste caso, o chat fecha; depois do login, o
     * botão Chat no topo do terminal traz de volta para cá.
     */
    internal fun startLogin(card: ChatItem.Login, option: AuthOption) {
        if (option.kind == AuthOption.Kind.AGENT) {
            (engine as? AcpChat)?.login(card, option)
            return
        }
        val svc = service ?: return
        val script = when {
            option.kind == AuthOption.Kind.TERMINAL -> (engine as? AcpChat)?.terminalLoginScript(option)
            isClaude -> claudeLaunchScript("", withCodeMode = false)
            else -> recipe?.launchScript(Workspace.path(folder))
        } ?: return
        Toast.makeText(this, getString(R.string.login_come_back), Toast.LENGTH_LONG).show()
        openTerminal(svc, script, login = true)
    }

    private fun goHome() {
        startActivity(Intent(this, HomeActivity::class.java))
        finish()
    }

    internal fun copy(text: String) {
        // Texto enorme (resposta de centenas de KB) pode estourar o limite do Binder: avisa em vez de cair.
        val copied = runCatching {
            getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(agentName, text))
        }.isSuccess
        Toast.makeText(this, if (copied) R.string.chat_copied else R.string.chat_copy_failed, Toast.LENGTH_SHORT).show()
    }

    private fun messageSession(): String? =
        engine?.sessionId?.takeIf { it.isNotBlank() }?.let { LocalMessageEdits.sessionKey(agentId, it) }

    internal fun canManageMessage(item: ChatItem): Boolean =
        messageSession() != null && engine?.reloading != true && LocalMessageEdits.textOf(item) != null

    internal fun canShowMessageActions(item: ChatItem): Boolean =
        LocalMessageEdits.textOf(item) != null

    private fun shareText(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        val shared = runCatching {
            startActivity(Intent.createChooser(send, getString(R.string.chat_share_answer)))
        }.isSuccess
        if (!shared) Toast.makeText(this, R.string.chat_share_failed, Toast.LENGTH_SHORT).show()
    }

    internal fun showMessageActions(item: ChatItem) {
        val text = LocalMessageEdits.textOf(item) ?: return
        // Compartilhar e copiar não dependem de edição: a mensagem pode estar em recarga ou sem sessão local.
        if (!canManageMessage(item)) {
            Sheet(this).title(getString(R.string.chat_message_actions)).rows(listOf(
                Sheet.Row(getString(R.string.chat_copy_answer)) { copy(text) },
                Sheet.Row(getString(R.string.chat_share_answer)) { shareText(text) },
            )).show()
            return
        }
        val session = messageSession() ?: return
        val source = messageSources[item] ?: item
        val key = messageEdits.keyOf(engine?.items?.toList().orEmpty(), source) ?: return
        val save = { replacement: String? ->
            if (messageSession() == session && messageEdits.keyOf(engine?.items?.toList().orEmpty(), source) == key) {
                messageEdits.save(session, key, replacement)
                refresh()
            }
        }
        Sheet(this).title(getString(R.string.chat_message_actions)).rows(listOf(
            Sheet.Row(getString(R.string.chat_copy_answer)) { copy(text) },
            Sheet.Row(getString(R.string.chat_share_answer)) { shareText(text) },
            Sheet.Row(getString(R.string.chat_message_edit)) {
                val input = android.widget.EditText(this).apply {
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    gravity = android.view.Gravity.TOP or android.view.Gravity.START
                    minLines = 4
                    maxLines = 12
                    setText(text)
                    setSelection(length())
                }
                val dialog = AlertDialog.Builder(this)
                    .setTitle(R.string.chat_message_edit)
                    .setMessage(R.string.chat_message_local_note)
                    .setView(input)
                    .setPositiveButton(R.string.chat_message_save, null)
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val replacement = input.text.toString()
                    if (replacement.isNotBlank()) {
                        save(replacement)
                        dialog.dismiss()
                    } else {
                        input.error = getString(R.string.chat_message_empty)
                    }
                }
            },
            Sheet.Row(getString(R.string.chat_message_delete), destructive = true) {
                AlertDialog.Builder(this)
                    .setTitle(R.string.chat_message_delete_confirm)
                    .setMessage(R.string.chat_message_local_note)
                    .setPositiveButton(R.string.chat_delete) { _, _ -> save(null) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            },
        )).show()
    }

    internal fun hasDeletableMessages(): Boolean {
        val session = messageSession() ?: return false
        val chat = engine ?: return false
        return !chat.reloading && messageEdits.visibleMessages(session, chat.items.toList()).any()
    }

    internal fun showDeleteMessages() {
        val session = messageSession() ?: return
        val chat = engine ?: return
        if (chat.reloading) return
        val messages = messageEdits.visibleMessages(session, chat.items.toList()).toList().asReversed()
        showBatchSelection(
            this, R.string.chat_messages_select_title, R.string.batch_delete_selection, messages,
            label = { message ->
                val author = if (message.fromUser) getString(R.string.chat_message_preview_you) else agentName
                val preview = message.text.trim().take(120).replace('\n', ' ')
                getString(R.string.chat_message_preview, author, preview)
            },
        ) { selected ->
            AlertDialog.Builder(this)
                .setTitle(resources.getQuantityString(R.plurals.chat_messages_delete_selected, selected.size, selected.size))
                .setMessage(R.string.chat_message_local_note)
                .setPositiveButton(R.string.chat_delete) { _, _ ->
                    if (engine !== chat || messageSession() != session || chat.reloading) return@setPositiveButton
                    val currentKeys = messageEdits.visibleMessages(session, chat.items.toList()).map { it.key }.toSet()
                    messageEdits.save(session, selected.map { it.key }.filter { it in currentKeys }, null)
                    refresh()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    internal fun hasLocalMessageEdits(): Boolean = messageEdits.hasChanges(messageSession())

    internal fun restoreLocalMessages() {
        val session = messageSession() ?: return
        AlertDialog.Builder(this)
            .setTitle(R.string.chat_message_restore)
            .setMessage(R.string.chat_message_restore_confirm)
            .setPositiveButton(R.string.chat_message_restore) { _, _ ->
                messageEdits.restore(session)
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    internal fun dp(value: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    /** Fundo com o efeito de toque do tema, para linhas clicáveis da conversa. */
    internal val selectableBackground by lazy {
        TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId
    }

    /** Texto do botão. "Sempre permitir" diz o que libera; só o Claude Code (com ferramenta) muda. */
    internal fun optionLabel(item: ChatItem.Permission, option: PermissionOption): String = when {
        item.toolName == ChatEngine.PLAN_TOOL && option.kind == PermissionOption.Kind.ALLOW_ONCE -> getString(R.string.chat_plan_approve)
        item.toolName == ChatEngine.PLAN_TOOL && option.kind == PermissionOption.Kind.REJECT_ONCE -> getString(R.string.chat_plan_keep)
        item.questions.isNotEmpty() && option.kind == PermissionOption.Kind.ALLOW_ONCE -> getString(R.string.chat_question_answer)
        item.questions.isNotEmpty() && option.kind == PermissionOption.Kind.REJECT_ONCE -> getString(R.string.chat_question_skip)
        else -> optionLabelDefault(item, option)
    }

    private fun optionLabelDefault(item: ChatItem.Permission, option: PermissionOption): String = when (option.kind) {
        PermissionOption.Kind.ALLOW_ONCE -> getString(R.string.chat_allow)
        PermissionOption.Kind.ALLOW_ALWAYS -> when {
            ChatEngine.isShellTool(item.toolName) -> getString(R.string.chat_allow_always_command)
            item.toolName.isNotEmpty() -> getString(R.string.chat_allow_always_tool, item.title)
            else -> getString(R.string.chat_allow_always)
        }
        PermissionOption.Kind.REJECT_ONCE -> getString(R.string.chat_deny)
        PermissionOption.Kind.REJECT_ALWAYS -> getString(R.string.chat_deny_always)
        // Tipo desconhecido: o nome que o agente deu (o app não sabe o que a opção faz).
        PermissionOption.Kind.OTHER -> option.label.ifEmpty { option.id }
    }

    /** Motivo de risco do pedido, traduzido (linha "⚠ Alto risco: …"). */
    internal fun riskReason(reason: PermissionRisk.Reason): String = getString(
        when (reason) {
            PermissionRisk.Reason.PUSH -> R.string.chat_risk_push
            PermissionRisk.Reason.MERGE -> R.string.chat_risk_merge
            PermissionRisk.Reason.TAG -> R.string.chat_risk_tag
            PermissionRisk.Reason.RELEASE -> R.string.chat_risk_release
            PermissionRisk.Reason.API -> R.string.chat_risk_api
            PermissionRisk.Reason.WORKFLOW -> R.string.chat_risk_workflow
            PermissionRisk.Reason.DELETE -> R.string.chat_risk_delete
            PermissionRisk.Reason.OUTSIDE -> R.string.chat_risk_outside
            PermissionRisk.Reason.SHELL_PIPE -> R.string.chat_risk_shell_pipe
        },
    )

    /** Pedidos de permissão ainda sem resposta (cópia da lista: ela muda na thread principal). */
    internal fun pendingPermissions(): List<ChatItem.Permission> =
        engine?.items?.filterIsInstance<ChatItem.Permission>()?.filter { it.chosen == null }.orEmpty()

    /** Só o primeiro pedido pendente responde; os outros só mostram o pedido e esperam a vez. */
    internal fun isFirstPending(item: ChatItem.Permission): Boolean = pendingPermissions().firstOrNull() === item

    /**
     * Permitir do cartão. Em alto risco o primeiro toque só arma a confirmação (por [CONFIRM_PERMISSION_MS]);
     * o segundo, dentro do prazo, responde. Fora do prazo, o toque recomeça a confirmação.
     * Recusar não passa por aqui (responde em um toque).
     */
    internal fun askPermission(
        item: ChatItem.Permission,
        option: PermissionOption,
        analysis: PermissionRisk.Analysis,
    ) {
        if (!analysis.high) {
            engine?.answer(item, option)
            return
        }
        val now = SystemClock.elapsedRealtime()
        val targetId = item.requestId.toString()
        val lastAt = if (item.confirmUntilMs > 0L) item.confirmUntilMs - CONFIRM_PERMISSION_MS else -1L
        val lastId = if (item.confirmUntilMs > 0L) targetId else null
        if (shouldConfirmHighRisk(lastId, lastAt, targetId, now, CONFIRM_PERMISSION_MS)) {
            item.confirmUntilMs = 0L
            engine?.answer(item, option)
            return
        }
        item.confirmUntilMs = now + CONFIRM_PERMISSION_MS
        adapter.notifyDataSetChanged()
    }

    companion object {
        /** Agentes com o adaptador sendo instalado agora, em qualquer tela do chat (evita instalar em paralelo). */
        private val installing = HashSet<String>()
        /** Quantas sugestões de comando "/" aparecem de uma vez. */
        const val COMMAND_SUGGESTIONS = 6
        /** Altura de cada linha do popup de comandos. */
        const val COMMAND_ROW_DP = 48
        /** Tamanho padrão da caixa de texto do chat (sp), antes da escala. */
        const val INPUT_TEXT_SP = 16f
        /** Folga, em pixels, para dar a lista como no fim mesmo com arredondamento da rolagem. */
        const val END_SLACK_PX = 4
        /** Duração, em ms, da rolagem suave até o fim do último item. */
        const val JUMP_SCROLL_MS = 250
        /** Intervalo do relógio da faixa de status (só reescreve o texto dela; ver [statusClock]). */
        const val STATUS_CLOCK_MS = 1000L
        /** Janela do segundo toque do Permitir em alto risco. */
        const val CONFIRM_PERMISSION_MS = 10_000L
        /** Sem mensagem do agente há este tempo, a ação em andamento também mostra "sem eventos há…". */
        const val SILENT_HINT_MS = 30_000L
        /** Passos no máximo para chegar ao fim do último item (cada um anda quase uma tela). */
        const val END_MAX_STEPS = 100
        /** Tamanho dos atalhos acima da caixa (sp), antes da escala. */
        const val CHIP_TEXT_SP = 14f
        /** Abaixo desta altura da janela (teclado aberto, paisagem) os atalhos somem e a faixa de permissão encolhe. */
        const val COMPACT_HEIGHT_DP = 420
        /** Modo Detalhado: linhas do começo da saída de cada ação, embaixo da linha dela. */
        const val TOOL_EXCERPT_LINES = 6
        /** A partir deste percentual do contexto usado, o chip de contexto fica em destaque (e o painel oferece compactar). */
        const val COMPACT_PERCENT = 80
        const val EXTRA_AGENT_ID = "agent_id"
        const val EXTRA_RESUME = "resume"
        const val EXTRA_SHOW_HISTORY = "show_history"
        const val EXTRA_NEW = "new"
        /** Conversa nova só se este par agente+pasta ainda não tiver chat aberto (reaproveita se tiver). */
        const val EXTRA_NEW_IF_NONE = "new_if_none"
        /** Pasta do trabalho (agente + pasta) que a tela abre; sem ela, a última pasta usada. */
        const val EXTRA_FOLDER = "folder"
        /** Arquivos recebidos pelo "Compartilhar" (ArrayList<Uri>). */
        const val EXTRA_SHARED_URIS = "shared_uris"
        /** Texto recebido pelo "Compartilhar" (vai para o campo de mensagem, sem enviar). */
        const val EXTRA_SHARED_TEXT = "shared_text"
        /** Texto que a tela envia ao agente assim que o chat deste trabalho estiver ligado (ex.: pedir o commit). */
        const val EXTRA_SEND = "send_text"
        private const val STATE_PENDING_SEND = "pending_send"
        /** Tamanho máximo do pedido lido no anúncio do leitor de tela. */
        private const val ANNOUNCE_MAX = 120

        internal val MODELS = arrayOf("", "opus", "sonnet", "haiku")
        internal val EFFORTS = arrayOf("", "low", "medium", "high", "xhigh", "max")
    }
}
