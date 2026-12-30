package io.github.jonjonesbr.jangada

import io.github.jonjonesbr.jangada.chat.ChatAttachmentPickerFlow
import io.github.jonjonesbr.jangada.chat.ChatCommandBar
import io.github.jonjonesbr.jangada.chat.ChatMessageActionsFlow
import io.github.jonjonesbr.jangada.chat.ChatPointsFlow
import io.github.jonjonesbr.jangada.chat.ChatPreviewFlow
import io.github.jonjonesbr.jangada.chat.ChatVoiceFlow
import io.github.jonjonesbr.jangada.chat.ChatQuickbarController
import io.github.jonjonesbr.jangada.chat.ChatSearchFlow
import io.github.jonjonesbr.jangada.chat.ChatStatusController
import io.github.jonjonesbr.jangada.chat.ChatTerminalFlow
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.AbsListView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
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
import io.github.jonjonesbr.jangada.chat.Attachment
import io.github.jonjonesbr.jangada.chat.AttachmentTooLargeException
import io.github.jonjonesbr.jangada.chat.AppCommand
import io.github.jonjonesbr.jangada.chat.ChatScreenPresenter
import io.github.jonjonesbr.jangada.chat.ChatSettingsFlow
import io.github.jonjonesbr.jangada.chat.CommandSuggestion
import io.github.jonjonesbr.jangada.chat.ConversationAttachmentsFlow
import io.github.jonjonesbr.jangada.chat.ConversationCostFlow
import io.github.jonjonesbr.jangada.chat.FileMentionSuggestions
import io.github.jonjonesbr.jangada.chat.JobSwitcherFlow
import io.github.jonjonesbr.jangada.chat.SlashSendAction
import io.github.jonjonesbr.jangada.chat.classifySlashSend
import io.github.jonjonesbr.jangada.chat.planAnnouncements
import io.github.jonjonesbr.jangada.chat.shouldConfirmHighRisk
import io.github.jonjonesbr.jangada.chat.toolMark
import io.github.jonjonesbr.jangada.chat.AuthOption
import io.github.jonjonesbr.jangada.chat.Attachments
import io.github.jonjonesbr.jangada.chat.ChatAdapter
import io.github.jonjonesbr.jangada.chat.ChatDrafts
import io.github.jonjonesbr.jangada.chat.ChatEngine
import io.github.jonjonesbr.jangada.chat.ChatHandoff
import io.github.jonjonesbr.jangada.chat.ChatItem
import io.github.jonjonesbr.jangada.chat.ChatSummary
import io.github.jonjonesbr.jangada.chat.LocalMessageEdits
import io.github.jonjonesbr.jangada.chat.HandoffFlow
import io.github.jonjonesbr.jangada.chat.HistoryFlow
import io.github.jonjonesbr.jangada.chat.OpenCodeDialogs
import io.github.jonjonesbr.jangada.chat.WorktreeFlow
import io.github.jonjonesbr.jangada.chat.ChatView
import io.github.jonjonesbr.jangada.chat.Markdown
import io.github.jonjonesbr.jangada.chat.PermissionOption
import io.github.jonjonesbr.jangada.chat.PermissionCard
import io.github.jonjonesbr.jangada.chat.PermissionRisk
import io.github.jonjonesbr.jangada.chat.SlashCommand
import io.github.jonjonesbr.jangada.chat.ToolText
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.ui.ServiceBind
import io.github.jonjonesbr.jangada.ui.EnterSends
import io.github.jonjonesbr.jangada.ui.Sheet
import java.util.Collections
import java.util.IdentityHashMap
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
    private lateinit var stopButton: View
    internal lateinit var input: EditText
    /** Nome do agente acima do subtítulo; some no modo compacto (ver [applyCompact]). */
    private lateinit var titleView: TextView
    private lateinit var subtitle: TextView
    private lateinit var titleBlock: View
    private lateinit var continueChip: TextView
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
    private val searchFlow by lazy { ChatSearchFlow(this, { list }, adapter) }
    private val messageActions by lazy {
        ChatMessageActionsFlow(this, { messageEdits }, messageSources, voice) { filename, text ->
            pendingExport = text
            runCatching { exportPicker.launch(filename) }.onFailure {
                pendingExport = null
                Toast.makeText(this, R.string.chat_export_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }
    private val statusController by lazy { ChatStatusController(this, adapter, ::startStatusClock, ::stopStatusClock) }
    private val quickbarController by lazy { ChatQuickbarController(this) }
    private val terminalFlow by lazy { ChatTerminalFlow(this) }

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
    internal var resumed = false
        private set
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
    /** Avisos de gasto do Claude: volta depois de uma hora e troca de modelo na conversa longa. */
    internal val costWarnings = ConversationCostFlow(this)
    /** Prévia do site do projeto no navegador; ver [ChatPreviewFlow]. */
    internal val preview = ChatPreviewFlow(this)
    /** Volta os arquivos do projeto a antes de uma mensagem; ver [ChatPointsFlow]. */
    internal val points = ChatPointsFlow(this)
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
    private var folderInfoGeneration = 0
    private var readingFolderInfo = false
    private var menuPending = false
    /** busy do último redesenho (a contagem de mudanças é relida quando o turno acaba). */
    private var changesBusy = false
    /** Tela baixa (teclado aberto ou paisagem): os atalhos saem e a faixa de permissão encolhe. */
    internal var compactLayout = false
        private set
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
    /** "Aprovar tudo" pedido junto de uma conversa nova (ver [EXTRA_APPROVE_ALL]); null = o ajuste normal vale. */
    private var pendingApproval: Boolean? = null
    /** Painel da conversa vazia e os atalhos de primeira mensagem (ver [updateStarters]). */
    private lateinit var emptyPanel: View
    private lateinit var starters: View
    private lateinit var starterChanges: View
    private var pendingHistory = false
    private var historyWakeAttempted = false
    private var pendingFork = false
    private var forkWakeAttempted = false
    /** Menu de anexos ("Escolher arquivos" / "Tirar foto") e retorno da câmera. */
    private val attachmentPicker = ChatAttachmentPickerFlow(this, { linux }, ::trackAttachments, ::prepareAttachments) {
        pendingAttachments += it
        renderAttachments()
    }
    /** Texto da conversa à espera de o usuário escolher onde salvar (ver [exportConversation]). */
    private var pendingExport: String? = null
    /** Ditar a mensagem e ouvir as respostas. */
    private val voice = ChatVoiceFlow(this) { input }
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

    /** Cache curto da lista de arquivos do projeto para autocomplete de `@arquivo`. */
    private var projectFilesCache: List<String> = emptyList()
    private var projectFilesAtMs = 0L
    private var projectFilesLoading = false
    private var projectFilesFolder = ""

    /** Sugestões de comandos "/" (do app e do agente) e `@arquivo`, acima da caixa de texto. */
    private val commandBar by lazy {
        ChatCommandBar(
            this,
            input,
            dp(COMMAND_ROW_DP),
            COMMAND_SUGGESTIONS,
            ::pickSuggestion,
            ::projectFilePaths,
            ::pickFileMention,
        )
    }

    internal val isClaude get() = agentId == TerminalService.CLAUDE
    internal val agentName get() = recipe?.name ?: getString(R.string.chat_title)
    /** Pasta de trabalho do chat (caminho dentro do Debian). */
    internal val chatCwd: String get() = engine?.cwd ?: Workspace.path(folder)
    /** Chave do trabalho desta tela (agente + pasta), como no serviço. */
    internal val chatKey: String get() = TerminalService.chatKey(agentId, folder)
    /** Rascunhos da caixa de texto, um por trabalho (o texto não enviado sobrevive a sair da tela). */
    private val drafts by lazy { ChatDrafts(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        attachmentPicker.restoreState(savedInstanceState)
        setContentView(R.layout.activity_chat)
        settings = AppSettings(this)
        linux = LinuxEnv(this)
        agentId = intent.getStringExtra(EXTRA_AGENT_ID) ?: TerminalService.CLAUDE
        recipe = AgentCatalog.load(this).firstOrNull { it.id == agentId }

        list = findViewById(R.id.chat_list)
        listFrame = findViewById(R.id.chat_list_frame)
        jumpEnd = findViewById(R.id.chat_jump_end)
        empty = findViewById(R.id.chat_empty)
        emptyPanel = findViewById(R.id.chat_empty_panel)
        starters = findViewById(R.id.chat_starters)
        starterChanges = findViewById(R.id.chat_starter_changes)
        findViewById<View>(R.id.chat_starter_explain).setOnClickListener {
            fillStarter(R.string.chat_starter_explain_prompt)
        }
        starterChanges.setOnClickListener { fillStarter(R.string.chat_starter_changes_prompt) }
        findViewById<View>(R.id.chat_starter_plan).setOnClickListener {
            fillStarter(R.string.chat_starter_plan_prompt)
        }
        status = findViewById(R.id.chat_status)
        val statusText: TextView = findViewById(R.id.chat_status_text)
        val statusSpinner: View = findViewById(R.id.chat_status_spinner)
        stopButton = findViewById(R.id.chat_stop)
        input = findViewById(R.id.chat_input)
        titleView = findViewById(R.id.chat_title)
        subtitle = findViewById(R.id.chat_subtitle)
        titleBlock = findViewById(R.id.chat_title_block)
        continueChip = findViewById(R.id.chat_continue)
        val quickbar: View = findViewById(R.id.chat_quickbar)
        val chipFolder: TextView = findViewById(R.id.chat_chip_folder)
        val chipModel: TextView = findViewById(R.id.chat_chip_model)
        val chipMode: TextView = findViewById(R.id.chat_chip_mode)
        val chipCodeMode: TextView = findViewById(R.id.chat_chip_code_mode)
        val chipView: TextView = findViewById(R.id.chat_chip_view)
        val chipContext: TextView = findViewById(R.id.chat_chip_context)
        val chipLimits: TextView = findViewById(R.id.chat_chip_limits)
        val chipChanges: TextView = findViewById(R.id.chat_chip_changes)
        val permissionBar: View = findViewById(R.id.chat_permission_bar)
        val permissionTitle: TextView = findViewById(R.id.chat_permission_title)
        val permissionText: TextView = findViewById(R.id.chat_permission_text)
        val permissionDetails: Button = findViewById(R.id.chat_permission_details)
        statusController.bind(
            ChatStatusController.Views(
                list = list,
                status = status,
                statusText = statusText,
                statusSpinner = statusSpinner,
                stopButton = stopButton,
                permissionBar = permissionBar,
                permissionTitle = permissionTitle,
                permissionText = permissionText,
            ),
        )
        quickbarController.bind(
            ChatQuickbarController.Views(
                quickbar = quickbar,
                chipFolder = chipFolder,
                chipModel = chipModel,
                chipMode = chipMode,
                chipCodeMode = chipCodeMode,
                chipView = chipView,
                chipContext = chipContext,
                chipLimits = chipLimits,
                chipChanges = chipChanges,
            ),
        )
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
        pendingApproval = if (savedInstanceState != null) {
            if (savedInstanceState.getBoolean(STATE_PENDING_APPROVAL_SET, false)) {
                savedInstanceState.getBoolean(STATE_PENDING_APPROVAL, false)
            } else null
        } else {
            approvalRequested(intent)
        }
        intent.removeExtra(EXTRA_APPROVE_ALL)
        if (attachmentDraft.key != chatKey) {
            pendingAttachments.clear()
            attachmentDraft.key = chatKey
        }
        // Após morte do processo, só os caminhos do rascunho sobrevivem.
        if (pendingAttachments.isNotEmpty()) renderAttachments()
        restoreDraftAttachments()
        findViewById<View>(R.id.chat_home).setOnClickListener { goHome() }
        sendButton.setOnClickListener { send() }
        findViewById<View>(R.id.chat_attach).setOnClickListener { attachmentPicker.showMenu() }
        voice.bind(findViewById(R.id.chat_voice))
        stopButton.setOnClickListener { engine?.interrupt() }
        jumpEnd.setOnClickListener { scrollToEnd() }
        // O botão de ir ao fim acompanha a rolagem.
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, scrollState: Int) = Unit
            override fun onScroll(view: AbsListView, firstVisibleItem: Int, visibleItemCount: Int, totalItemCount: Int) {
                updateJumpButton()
                statusController.onListScroll()
            }
        })
        // Tocar na faixa com tarefas em segundo plano abre o painel para pará-las (isClickable em updateStatus).
        status.setOnClickListener { engine?.let { statusController.showBackgroundSheet(it) } }
        findViewById<View>(R.id.chat_lan_access).setOnClickListener {
            val svc = service ?: return@setOnClickListener
            io.github.jonjonesbr.jangada.ui.LanAccessSheet.show(this, svc, chatKey = chatKey) { updateLanButton() }
        }
        findViewById<View>(R.id.chat_terminal).setOnClickListener { terminalFlow.switchToTerminal() }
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
        chipContext.setOnClickListener { engine?.let { quickbarController.showContextSheet(it) } }
        chipLimits.setOnClickListener { quickbarController.showLimitsSheet() }
        chipChanges.setOnClickListener { openChanges() }
        permissionDetails.setOnClickListener { statusController.showBarPermission() }
        // A faixa inteira também leva ao cartão (o botão Detalhes é só o convite).
        permissionBar.setOnClickListener { statusController.showBarPermission() }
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
        if (intent.getBooleanExtra(EXTRA_NEW, false)) pendingApproval = approvalRequested(intent)
        intent.removeExtra(EXTRA_APPROVE_ALL)
        takeShared(intent)
        if (intent.getBooleanExtra(EXTRA_NEW, false)) {
            val svc = service
            if (svc != null) {
                intent.removeExtra(EXTRA_NEW)
                val readOnly = intent.getBooleanExtra(EXTRA_READ_ONLY, false)
                intent.removeExtra(EXTRA_READ_ONLY)
                val approval = pendingApproval
                pendingApproval = null
                val active = svc.chat(agentId, folder)
                if (active != null && busyBlocks(R.string.chat_new_wait, active)) {
                    keepPendingInBox()
                    return
                }
                reopenChat(svc) {
                    svc.openChat(
                        agentId,
                        folder = folder,
                        restart = true,
                        scheduledApproval = approval,
                        modeOverride = readOnlyMode(readOnly),
                    )
                }
                return
            }
            // Serviço ainda desligado: deixa EXTRA_NEW na intent para onConnected abrir a conversa nova.
            return
        }
        flushPendingSend()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PENDING_SEND, pendingSend)
        pendingApproval?.let {
            outState.putBoolean(STATE_PENDING_APPROVAL_SET, true)
            outState.putBoolean(STATE_PENDING_APPROVAL, it)
        }
        attachmentPicker.saveState(outState)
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
        runPendingFork()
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
        voice.onStart()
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
        voice.onStop()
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
        voice.release()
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
                        val readOnly = intent.getBooleanExtra(EXTRA_READ_ONLY, false)
                        if (!consumeRequest()) return@withRoom
                        intent.removeExtra(EXTRA_READ_ONLY)
                        val approval = pendingApproval
                        pendingApproval = null
                        val active = svc.chat(agentId, folder)
                        if (active != null && busyBlocks(R.string.chat_new_wait, active)) {
                            attach(active)
                            keepPendingInBox()
                        } else {
                            attach(
                                svc.openChat(
                                    agentId,
                                    folder = folder,
                                    restart = true,
                                    scheduledApproval = approval,
                                    modeOverride = readOnlyMode(readOnly),
                                ),
                            )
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
        emptyPanel.visibility = View.VISIBLE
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
        emptyPanel.visibility = View.VISIBLE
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
        updateStarters()
    }

    /** Sugestões de primeira mensagem: só na conversa vazia e com o agente pronto (sem preparo nem falha). */
    internal fun updateStarters() {
        val chat = engine
        val ready = !preparing && emptyPanel.visibility == View.VISIBLE && chat != null && chat.items.isEmpty()
        starters.visibility = if (ready) View.VISIBLE else View.GONE
        if (ready) starterChanges.visibility = if (quickbarController.changedCount > 0) View.VISIBLE else View.GONE
    }

    /** Põe a sugestão na caixa, para editar antes de enviar; não manda nada sozinho. */
    private fun fillStarter(text: Int) {
        val prompt = getString(text)
        val typed = input.text.toString().trimEnd()
        input.setText(if (typed.isEmpty()) prompt else typed + "\n" + prompt)
        input.setSelection(input.text.length)
        input.requestFocus()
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
     * "Aprovar tudo" pedido junto de uma conversa nova (ver [EXTRA_APPROVE_ALL]); null quando a intent
     * não pede conversa nova ou não traz o extra, para valer o ajuste normal do agente.
     */
    private fun approvalRequested(intent: Intent): Boolean? =
        if (intent.getBooleanExtra(EXTRA_NEW, false) && intent.hasExtra(EXTRA_APPROVE_ALL)) {
            intent.getBooleanExtra(EXTRA_APPROVE_ALL, false)
        } else null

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
     * O chat está ocupado e não pôde abrir a conversa nova: o pedido fica na caixa, sem enviar,
     * para a pessoa mandar quando o turno acabar (antes, ele se perdia com a tela de origem já fechada).
     */
    private fun keepPendingInBox() {
        val text = pendingSend ?: return
        pendingSend = null
        val typed = input.text.toString().trimEnd()
        input.setText(if (typed.isBlank()) text else typed + "\n" + text)
        input.setSelection(input.text.length)
    }

    /** Modo só de leitura da conversa nova: o Planejar do Claude; os agentes ACP seguem o modo deles. */
    private fun readOnlyMode(readOnly: Boolean): String? = if (readOnly && agentId == TerminalService.CLAUDE) "plan" else null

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
        quickbarController.applyTextScale(scale)
        if (adapter.chatScale != scale) {
            adapter.chatScale = scale
            adapter.notifyDataSetChanged()
        }
    }

    /** Caminho para mostrar ao usuário: "~/projetos/jangada" em vez de "/root/projetos/jangada". */
    internal fun displayPath(cwd: String) = cwd.replaceFirst("/root/", "~/")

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
        val viewState = ChatScreenPresenter.derive(
            visibleSnapshotCount = adapter.snapshot.size,
            chatBusy = chat.busy,
            chatInterrupted = chat.interrupted,
            previousBusy = changesBusy,
            pendingPermissions = summary.pendingPermissions.size,
        )
        // O turno que acabou pode ter editado arquivos: a contagem do atalho de mudanças é lida de novo.
        if (viewState.shouldRefreshChanges) readChanges(force = true)
        changesBusy = chat.busy
        // Vazia é o que a tela mostra (só raciocínio, no Normal, não deve deixar a lista em branco).
        emptyPanel.visibility = if (viewState.showEmpty) View.VISIBLE else View.GONE
        listFrame.visibility = if (viewState.showEmpty) View.GONE else View.VISIBLE
        list.post { updateJumpButton() }
        updateStatus(chat, summary)
        continueChip.visibility = if (viewState.showContinueChip) View.VISIBLE else View.GONE
        updatePermissionBar(chat, summary)
        updateQuickbar(chat, summary)
        updateStarters()
        // Comandos que o agente acabou de anunciar também podem entrar na sugestão.
        updateCommandSuggestions()
        showRequestedHistory()
        runPendingFork()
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

    /** Bifurca a conversa atual via `session/fork` (acorda o agente se estiver dormindo). */
    internal fun forkConversation() {
        if (busyBlocks(R.string.chat_fork_wait)) return
        val chat = engine as? AcpChat ?: return
        if (!chat.supportsFork || chat.forking) return
        if (chat.sessionId == null || !ChatHandoff.hasConversation(chat.items.toList())) {
            Toast.makeText(this, R.string.chat_fork_empty, Toast.LENGTH_SHORT).show()
            return
        }
        pendingFork = true
        forkWakeAttempted = false
        runPendingFork()
    }

    private fun runPendingFork() {
        val svc = service ?: return
        val chat = engine as? AcpChat ?: run {
            pendingFork = false
            return
        }
        if (!pendingFork || !resumed || !started || isFinishing) return
        if (chat.running && (!chat.sessionReady || chat.restoringConfig)) return
        if (!chat.running && chat.supportsFork && !forkWakeAttempted) {
            pendingFork = false
            forkWakeAttempted = true
            withRoom(svc) {
                pendingFork = true
                wake(svc)
            }
            return
        }
        pendingFork = false
        forkWakeAttempted = false
        if (busyBlocks(R.string.chat_fork_wait, chat) || chat.forking) return
        if (!chat.running || !chat.supportsFork || chat.sessionId == null || !ChatHandoff.hasConversation(chat.items.toList())) {
            Toast.makeText(this, getString(R.string.chat_fork_failed, getString(R.string.chat_acp_error)), Toast.LENGTH_LONG).show()
            return
        }
        performFork(chat)
    }

    private fun performFork(chat: AcpChat) {
        Toast.makeText(this, R.string.chat_forking, Toast.LENGTH_SHORT).show()
        chat.forkSession { error ->
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (error != null) {
                    Toast.makeText(this, getString(R.string.chat_fork_failed, error), Toast.LENGTH_LONG).show()
                } else {
                    list.post { scrollToEnd() }
                }
            }
        }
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
    private fun updateStatus(chat: AgentChat, summary: ChatSummary? = null) =
        statusController.updateStatus(chat, summary)

    private fun updatePermissionBar(chat: AgentChat, summary: ChatSummary? = null) =
        statusController.updatePermissionBar(chat, summary)

    private fun updateQuickbar(chat: AgentChat? = null, summary: ChatSummary? = null) =
        quickbarController.update(chat, summary)

    private fun readChanges(force: Boolean = false) =
        quickbarController.readChanges(force)

    /** Link "Continuar" do aviso de ação esperando aprovação (agy fora de turno). */
    internal fun continueAgent() {
        engine?.continueStuck()
    }

    /** Link "Parar" do cartão de falhas seguidas: interrompe o turno em andamento. */
    internal fun stopTurn() {
        engine?.interrupt()
    }

    /** Verdadeiro quando há uma chamada entre agentes em execução no momento. */
    internal fun hasActiveAgentCall(): Boolean = service?.hasActiveAgentCall() == true

    /** Botão "Cancelar chamada" do cartão de delegação entre agentes. */
    internal fun cancelAgentCall() {
        service?.cancelActiveAgentCall()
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
        val typed = input.text.toString().trim()
        reopenChat(svc, after = {
            // O que já estava escrito na caixa vai depois do resumo, em vez de sumir.
            val trimmed = listOf(text.trim(), typed).filter { it.isNotEmpty() }.joinToString("\n\n")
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
    // ---- Sugestões de comandos "/" (do app e do agente) ----

    /**
     * Mostra até 6 sugestões (comandos do app, depois os do agente) que começam como o texto
     * digitado, enquanto o texto começa com "/" e não tem espaço. Fecha quando não há o que sugerir.
     */
    private fun updateCommandSuggestions() = commandBar.update(resumed, engine)

    /** Toque numa sugestão: comando do app o executa aqui; comando do agente preenche a caixa. */
    private fun pickSuggestion(suggestion: CommandSuggestion) {
        dismissCommandSuggestions()
        when (suggestion) {
            is CommandSuggestion.Agent -> applyCommand(suggestion.command)
            is CommandSuggestion.App -> when (suggestion.command) {
                AppCommand.NEW, AppCommand.CLEAR, AppCommand.RESET -> startNewConversationFromBox()
                AppCommand.RESUME -> openHistoryFromBox()
                AppCommand.FORK -> forkConversationFromBox()
                AppCommand.COMPACT -> applyCommand(SlashCommand("compact", ""))
            }
        }
    }

    /** Toque numa sugestão: preenche "/nome " na caixa (o espaço fecha o popup). */
    private fun applyCommand(command: SlashCommand) {
        dismissCommandSuggestions()
        input.setText("/${command.name} ")
        input.setSelection(input.text.length)
    }

    private fun dismissCommandSuggestions() = commandBar.dismiss()

    /** Lista em cache dos arquivos da pasta atual para autocomplete de `@arquivo`; recarrega fora da thread principal. */
    private fun projectFilePaths(): List<String> {
        val currentFolder = folder
        if (projectFilesFolder != currentFolder) {
            projectFilesFolder = currentFolder
            projectFilesCache = emptyList()
            projectFilesAtMs = 0L
        }
        val now = SystemClock.elapsedRealtime()
        val stale = projectFilesAtMs == 0L || now - projectFilesAtMs > PROJECT_FILES_TTL_MS
        if (stale && !projectFilesLoading) {
            projectFilesLoading = true
            val hostDir = Workspace.hostPath(linux.rootfs, Workspace.path(currentFolder)).toPath()
            thread(name = "chat-file-mentions") {
                val files = FileMentionSuggestions.listProjectFiles(hostDir)
                val loadedAt = SystemClock.elapsedRealtime()
                runOnUiThread {
                    projectFilesLoading = false
                    if (isDestroyed || folder != currentFolder) return@runOnUiThread
                    projectFilesFolder = currentFolder
                    projectFilesCache = files
                    projectFilesAtMs = loadedAt
                    updateCommandSuggestions()
                }
            }
        }
        return projectFilesCache
    }

    /** Substitui a menção `@...` pelo caminho escolhido, preservando o restante do texto e o cursor. */
    private fun pickFileMention(token: FileMentionSuggestions.MentionToken, path: String) {
        dismissCommandSuggestions()
        val (newText, newCursor) = FileMentionSuggestions.applyMention(input.text.toString(), token, path)
        input.setText(newText)
        input.setSelection(newCursor.coerceIn(0, input.text.length))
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

    /** /fork no campo (ou na sugestão): bifurca a conversa atual numa nova sessão. */
    private fun forkConversationFromBox() {
        if (busyBlocks(R.string.chat_fork_wait)) return
        if (service == null) return
        val chat = engine as? AcpChat ?: return
        if (!chat.supportsFork || chat.forking) return
        if (chat.sessionId == null || !ChatHandoff.hasConversation(chat.items.toList())) {
            Toast.makeText(this, R.string.chat_fork_empty, Toast.LENGTH_SHORT).show()
            return
        }
        input.setText("")
        drafts.put(chatKey, "")
        drafts.putAttachments(chatKey, emptyList())
        forkConversation()
    }

    private fun send() {
        dismissCommandSuggestions()
        if (preparing || attachmentJobs > 0) return
        val text = input.text.toString().trim()
        if (text.isEmpty() && pendingAttachments.isEmpty()) return
        // /new, /clear, /reset, /resume e /fork sem anexos viram ações do próprio app (ver [classifySlashSend]).
        when (classifySlashSend(text, pendingAttachments.isNotEmpty(), supportsFork = engine?.supportsFork == true)) {
            SlashSendAction.NEW_CONVERSATION -> {
                startNewConversationFromBox()
                return
            }
            SlashSendAction.OPEN_HISTORY -> {
                openHistoryFromBox()
                return
            }
            SlashSendAction.FORK_CONVERSATION -> {
                forkConversationFromBox()
                return
            }
            SlashSendAction.SEND_NORMAL -> Unit
        }
        if (service == null) return
        // Compactar já é a saída barata: não pergunta antes.
        if (text.startsWith("/compact")) sendNow() else costWarnings.beforeSend(::sendNow)
    }

    /** Envia o que está na caixa, acordando o agente se preciso. */
    private fun sendNow() {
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
    internal fun sendAwake(text: String) {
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

    private val attachmentsFlow by lazy {
        ConversationAttachmentsFlow(this, attachmentsRow, ::dp) { attachment ->
            pendingAttachments.remove(attachment)
            renderAttachments()
        }
    }

    private fun renderAttachments() {
        attachmentsFlow.render(pendingAttachments.toList())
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
        pendingFork = false
        forkWakeAttempted = false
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
    internal fun searchConversation() = searchFlow.open()

    internal fun exportConversation() = messageActions.exportConversation()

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

    /** Preenche "/compact " no início da caixa para enviar direto ou acrescentar foco. */
    internal fun prepareFocusedCompact() {
        val typed = input.text.toString().trimStart()
        val next = when {
            typed.isEmpty() || typed == "/compact" -> "/compact "
            typed.startsWith("/compact ") -> typed
            else -> "/compact $typed"
        }
        input.setText(next)
        input.setSelection(input.text.length)
        input.requestFocus()
    }

    /** Põe um pedido pronto na caixa, depois do que já foi digitado, sem enviar: o usuário confere antes. */
    internal fun suggestText(text: String) {
        val typed = input.text.toString().trimEnd()
        input.setText(if (typed.isEmpty()) text else typed + "\n" + text)
        input.setSelection(input.text.length)
        input.requestFocus()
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
    internal fun openTerminal(svc: TerminalService, script: String, conversation: String? = null, login: Boolean = false) =
        terminalFlow.openTerminal(svc, script, conversation, login)

    internal fun startLogin(card: ChatItem.Login, option: AuthOption) =
        terminalFlow.startLogin(card, option)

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

    private fun messageSession(): String? = messageActions.messageSession()

    internal fun canManageMessage(item: ChatItem): Boolean = messageActions.canManageMessage(item)

    internal fun canShowMessageActions(item: ChatItem): Boolean = messageActions.canShowMessageActions(item)

    internal fun showMessageActions(item: ChatItem) = messageActions.showMessageActions(item)

    internal fun hasDeletableMessages(): Boolean = messageActions.hasDeletableMessages()

    internal fun showDeleteMessages() = messageActions.showDeleteMessages()

    internal fun hasLocalMessageEdits(): Boolean = messageActions.hasLocalMessageEdits()

    internal fun restoreLocalMessages() = messageActions.restoreLocalMessages()

    internal fun dp(value: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    /** Fundo com o efeito de toque do tema, para linhas clicáveis da conversa. */
    internal val selectableBackground by lazy {
        TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId
    }

    /** Texto do botão (a mesma regra vale no painel do computador). */
    internal fun optionLabel(item: ChatItem.Permission, option: PermissionOption): String =
        PermissionCard.label(item, option).resolve(this)

    /** Motivo de risco do pedido, traduzido (linha "⚠ Alto risco: …"). */
    internal fun riskReason(reason: PermissionRisk.Reason): String = getString(PermissionCard.riskLabel(reason))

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
        /** Validade do cache de arquivos da pasta para sugestões `@arquivo`. */
        const val PROJECT_FILES_TTL_MS = 15_000L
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
        /** "Aprovar tudo" da tarefa executada na hora (ver ScheduledTasksActivity.runNow); só com [EXTRA_NEW]. */
        const val EXTRA_APPROVE_ALL = "approve_all"
        /** Com [EXTRA_NEW]: a conversa nova do Claude abre no modo Planejar (só lê), sem mudar o modo salvo. */
        const val EXTRA_READ_ONLY = "read_only"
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
        private const val STATE_PENDING_APPROVAL_SET = "pending_approval_set"
        private const val STATE_PENDING_APPROVAL = "pending_approval"
        /** Tamanho máximo do pedido lido no anúncio do leitor de tela. */
        private const val ANNOUNCE_MAX = 120
    }
}
