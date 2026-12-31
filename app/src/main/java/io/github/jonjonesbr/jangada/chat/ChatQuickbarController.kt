package io.github.jonjonesbr.jangada.chat

import android.text.format.DateUtils
import android.view.View
import android.widget.TextView
import android.widget.Toast
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.linux.Git
import io.github.jonjonesbr.jangada.linux.OpenCodeAuth
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.ui.Sheet
import java.io.File
import java.util.Locale
import io.github.jonjonesbr.jangada.AppExecutors

/**
 * Controla a barra de atalhos acima da caixa (pasta, modelo, modo, Code Mode, visualização,
 * contexto, limites e mudanças git), a leitura em segundo plano de `git status` e os painéis
 * de contexto e limites.
 */
internal class ChatQuickbarController(private val activity: ChatActivity) {
    class Views(
        val quickbar: View,
        val chipFolder: TextView,
        val chipModel: TextView,
        val chipMode: TextView,
        val chipCodeMode: TextView,
        val chipView: TextView,
        val chipContext: TextView,
        val chipLimits: TextView,
        val chipChanges: TextView,
    )

    private data class ChangesCache(val folder: String, val stamp: String, val count: Int?)

    private lateinit var views: Views
    private val limitsStore by lazy { PlanLimitsStore(activity) }

    /** Arquivos alterados da pasta (git status); null = não lido ou sem git. */
    private var changedFiles: Int? = null
    /** Contagem pronta para os atalhos da conversa vazia (0 = nada alterado ou ainda sem leitura). */
    val changedCount: Int get() = changedFiles ?: 0
    /** Número da leitura de mudanças mais nova: resultado de uma leitura anterior é descartado. */
    private var changesGeneration = 0
    /** Última contagem e a "impressão" do índice do git: voltar ao chat não sobe o proot sem mudança. */
    @Volatile
    private var changesCache: ChangesCache? = null

    fun bind(views: Views) {
        this.views = views
    }

    fun applyTextScale(scale: Float) {
        val size = ChatActivity.CHIP_TEXT_SP * scale
        for (chip in listOf(
            views.chipFolder, views.chipModel, views.chipMode, views.chipCodeMode,
            views.chipView, views.chipContext, views.chipLimits, views.chipChanges,
        )) {
            chip.textSize = size
        }
    }

    /**
     * Atalhos acima da caixa: pasta, modelo, modo, limites, mudanças, Code Mode, visualização e contexto.
     * No compacto (teclado aberto) só o modo de permissão e os limites ficam na barra.
     */
    fun update(chat: AgentChat? = null, summary: ChatSummary? = null) {
        val currentChat = chat ?: activity.engine ?: return
        val resolvedSummary = summary ?: ChatSummary.of(currentChat.items.toList())
        val branch = activity.folderBranch
        val folder = activity.folder

        // Pasta (e branch): a raiz mostra ~/projetos.
        val name = if (folder.isEmpty()) activity.displayPath(Workspace.ROOT) else folder
        val label = if (branch == null) name else "$name · $branch"
        views.chipFolder.text = "📁 $label"
        views.chipFolder.contentDescription = when {
            folder.isEmpty() -> activity.getString(R.string.chat_chip_folder_plain, activity.getString(R.string.chat_folder_root))
            branch != null -> activity.getString(R.string.chat_chip_folder_description, folder, branch)
            else -> activity.getString(R.string.chat_chip_folder_plain, folder)
        }
        views.chipFolder.visibility = View.VISIBLE

        // Modelo e esforço: no Claude sempre; no ACP, só quando o agente oferece opções.
        val acp = currentChat as? AcpChat
        val options = acp?.configOptions.orEmpty()
        val modelChip = resolveModelChip(
            isClaude = activity.isClaude,
            claudeModel = if (activity.isClaude) currentChat.model else null,
            claudeEffortLabel = if (activity.isClaude) {
                val effort = (currentChat as? ChatEngine)?.effectiveEffort ?: activity.settings.chatEffort
                effort.takeIf { it.isNotEmpty() }?.let { activity.chatSettings.effortLabel(it) }
            } else {
                null
            },
            acpModel = acp?.model,
            acpConfigOptions = options,
            defaultModelLabel = activity.getString(R.string.chat_chip_model_default),
        )
        views.chipModel.visibility = if (modelChip.visible) View.VISIBLE else View.GONE
        if (modelChip.visible) {
            views.chipModel.text = modelChip.text
            views.chipModel.setTextColor(activity.getColor(if (modelChip.fastMode) R.color.setup_error_text else R.color.setup_text))
            val baseDesc = if (activity.isClaude) {
                activity.getString(
                    R.string.chat_chip_model_description,
                    modelChip.modelLabel,
                    modelChip.effortLabel ?: activity.getString(R.string.chat_effort_default),
                )
            } else if (modelChip.effortLabel == null) {
                activity.getString(R.string.chat_chip_model_plain, modelChip.modelLabel)
            } else {
                activity.getString(R.string.chat_chip_model_description, modelChip.modelLabel, modelChip.effortLabel)
            }
            views.chipModel.contentDescription = if (modelChip.fastMode) {
                activity.getString(R.string.chat_chip_model_fast_suffix, baseDesc)
            } else {
                baseDesc
            }
        }

        // Modo de permissão: o do agente, ou "Aprovar tudo" (vermelho) quando ligado.
        val modeId = currentChat.currentMode
        val modeName = modeId?.let { id ->
            ModeText.label(activity, id, currentChat.modeChoices.firstOrNull { it.first == id }?.second.orEmpty())
        }
        val approveAll = currentChat.autoApprove
        val askedPermission = resolvedSummary.hasPermission
        val showMode = modeName != null || approveAll || askedPermission
        views.chipMode.visibility = if (showMode) View.VISIBLE else View.GONE
        if (showMode) {
            val modeLabel = when {
                approveAll -> activity.getString(R.string.chat_auto_approve)
                modeName != null -> modeName
                else -> activity.getString(R.string.chat_mode_ask)
            }
            views.chipMode.text = "🛡 $modeLabel"
            val risky = approveAll || (modeId != null && ModeText.isRisky(modeId))
            views.chipMode.setTextColor(activity.getColor(if (risky) R.color.setup_error_text else R.color.setup_text))
            views.chipMode.contentDescription = activity.getString(R.string.chat_chip_mode_description, modeLabel)
        }

        // Code Mode (só no Claude): aparece quando a conversa usa o modo.
        val codeModeChat = if (activity.isClaude) activity.engine as? ChatEngine else null
        val codeModeOn = codeModeChat?.codeModeActive == true
        val codeModeUsed = codeModeOn && codeModeChat?.codeModeConfirmed == true
        views.chipCodeMode.visibility = if (codeModeOn) View.VISIBLE else View.GONE
        if (codeModeOn) {
            views.chipCodeMode.text = activity.getString(if (codeModeUsed) R.string.code_mode_chip_confirmed else R.string.code_mode_chip)
            views.chipCodeMode.contentDescription = activity.getString(
                if (codeModeUsed) R.string.code_mode_chip_confirmed_description else R.string.code_mode_chip_description,
            )
        }

        // Visualização: o modo atual, como nos ajustes.
        val viewLabel = activity.getString(activity.chatSettings.viewLabelRes(activity.settings.chatView))
        views.chipView.text = "👁 $viewLabel"
        views.chipView.contentDescription = activity.getString(R.string.chat_chip_view_description, viewLabel)
        // No Modo Simples, a visualização fica só no menu ⋮: menos atalhos disputando a barra.
        views.chipView.visibility = if (activity.settings.simpleMode) View.GONE else View.VISIBLE

        // Contexto: só quando o agente informa. Com 80% ou mais (ou >=180K tokens), o chip fica em destaque.
        val usage = currentChat.contextUsage
        // No Modo Simples, ele só aparece quando pede uma atitude (compactar a conversa).
        val quietContext = activity.settings.simpleMode && usage?.isHigh(ChatActivity.COMPACT_PERCENT, ContextUsage.HIGH_TOKENS) == false
        views.chipContext.visibility = if (usage == null || quietContext) View.GONE else View.VISIBLE
        if (usage != null) {
            val percent = usage.percent
            val high = usage.isHigh(ChatActivity.COMPACT_PERCENT, ContextUsage.HIGH_TOKENS)
            views.chipContext.text = activity.getString(if (high) R.string.chat_chip_context_high else R.string.chat_chip_context, percent)
            views.chipContext.setTextColor(activity.getColor(if (high) R.color.setup_error_text else R.color.setup_text))
            views.chipContext.contentDescription = activity.getString(R.string.chat_chip_context_description, percent)
        }

        // Limites do plano: o último valor conhecido do agente (vale para a conta), só para os que informam.
        val limits = limitsStore.load(activity.agentId)?.let { PlanLimitsParser.current(it, System.currentTimeMillis()) }
        updateLimitsChip(limits)

        // Mudanças: só numa pasta git com arquivos alterados (a contagem vem de readChanges).
        val changes = changedFiles ?: 0
        val showChanges = branch != null && changes > 0
        views.chipChanges.visibility = if (showChanges) View.VISIBLE else View.GONE
        if (showChanges) {
            views.chipChanges.text = activity.resources.getQuantityString(R.plurals.chat_quick_changes, changes, changes)
            views.chipChanges.contentDescription = activity.resources.getQuantityString(R.plurals.chat_quick_changes_description, changes, changes)
        }

        // Compacto (teclado aberto): a barra fica só com o modo de permissão e os limites do plano.
        if (activity.compactLayout) {
            views.chipFolder.visibility = View.GONE
            views.chipModel.visibility = View.GONE
            views.chipCodeMode.visibility = View.GONE
            views.chipView.visibility = View.GONE
            views.chipContext.visibility = View.GONE
            views.chipChanges.visibility = View.GONE
            val any = views.chipMode.visibility == View.VISIBLE || views.chipLimits.visibility == View.VISIBLE
            views.quickbar.visibility = if (any) View.VISIBLE else View.GONE
        } else {
            views.quickbar.visibility = View.VISIBLE
        }
        activity.updateStarters()
    }

    /**
     * Conta os arquivos alterados da pasta (git status) fora da thread principal. Só a leitura mais
     * nova vale: uma anterior que termina depois é descartada pelo contador de geração.
     */
    fun readChanges(force: Boolean = false) {
        val generation = ++changesGeneration
        // Sem branch conhecido a pasta não é repositório git: não há o que contar (e o git nem roda).
        if (activity.folderBranch == null) {
            changesCache = null
            if (changedFiles != null) {
                changedFiles = null
                update()
            }
            return
        }
        val folder = activity.folder
        AppExecutors.io.execute {
            val stamp = changesStamp(folder)
            val cached = changesCache
            if (!force && cached != null && cached.folder == folder && cached.stamp == stamp) {
                activity.runOnUiThread {
                    if (activity.isDestroyed || activity.isFinishing || generation != changesGeneration) return@runOnUiThread
                    changedFiles = cached.count
                    update()
                }
                return@execute
            }
            val result = Git.status(activity.linux, Workspace.path(folder))
            val count = if (result.code != 0) {
                null
            } else {
                val entries = Git.parseStatus(result.output)
                (if (result.cut) entries.size - 1 else entries.size).coerceAtLeast(0)
            }
            activity.runOnUiThread {
                if (activity.isDestroyed || activity.isFinishing || generation != changesGeneration) return@runOnUiThread
                changesCache = ChangesCache(folder, stamp, count)
                changedFiles = count
                update()
            }
        }
    }

    /** Índice, HEAD e a ponta do branch: se nada disso mudou, o `git status` seria o mesmo. */
    private fun changesStamp(folder: String): String {
        val stamp = runCatching {
            val dir = Workspace.hostPath(activity.linux.rootfs, Workspace.path(folder))
            val git = Workspace.gitDirOf(activity.linux.rootfs, dir) ?: return@runCatching null
            listOf("index", "HEAD", "packed-refs", "refs/heads/${activity.folderBranch.orEmpty()}")
                .joinToString("/") { File(git, it).lastModified().toString() }
        }.getOrNull()
        return stamp ?: System.nanoTime().toString()
    }

    fun showContextSheet(chat: AgentChat) {
        val usage = chat.contextUsage ?: return
        val canCompact = activity.isClaude || (chat as? AcpChat)?.commands?.any { it.name == "compact" } == true
        val canFresh = !chat.busy && ChatHandoff.hasConversation(chat.items.toList())
        val rows = mutableListOf<Sheet.Row>()
        if (canCompact) {
            rows += Sheet.Row(title = activity.getString(R.string.chat_compact_now), enabled = !chat.busy) {
                activity.sendAwake("/compact")
            }
            rows += Sheet.Row(
                title = activity.getString(R.string.chat_compact_focus),
                description = activity.getString(R.string.chat_compact_focus_desc),
                enabled = !chat.busy,
            ) { activity.prepareFocusedCompact() }
        }
        rows += Sheet.Row(
            title = activity.getString(R.string.chat_handoff_fresh),
            description = activity.getString(R.string.chat_handoff_fresh_desc),
            enabled = canFresh,
        ) { activity.handoff.startFresh() }
        rows += activity.chatSettings.autoCompactRow()
        rows += activity.chatSettings.concisenessRow()
        if (activity.recipe?.id == OpenCodeAuth.AGENT_ID) rows += activity.chatSettings.openCodeEconomyRow()
        if (activity.recipe?.id == AcpChat.AGY_ID) rows += activity.chatSettings.agyEconomyRow()
        if (activity.recipe?.id == AcpChat.CODEX_ID) rows += activity.chatSettings.codexEconomyRow()
        if (activity.isClaude) rows += activity.chatSettings.codeModeRow()
        val baseMessage = activity.getString(R.string.chat_context_explain_tokens, usage.percent, usage.usedK)
        val cacheHit = usage.cacheHitPercent
        val message = if (cacheHit != null) {
            val warm = usage.isCacheWarm(System.currentTimeMillis())
            val state = activity.getString(if (warm) R.string.chat_cache_warm else R.string.chat_cache_cold)
            val cacheLine = activity.getString(R.string.chat_context_cache_line, cacheHit, state)
            val hint = if (warm && canCompact && usage.used >= ConversationCost.LONG_TOKENS) {
                "\n" + activity.getString(R.string.chat_context_cache_compact_hint)
            } else {
                ""
            }
            "$baseMessage\n\n$cacheLine$hint"
        } else {
            baseMessage
        }
        Sheet(activity)
            .title(activity.getString(R.string.chat_context_title))
            .message(message)
            .rows(rows)
            .show()
    }

    private fun updateLimitsChip(limits: PlanLimits?) {
        val summary = limitsSummary(activity, limits)
        if (summary == null) {
            views.chipLimits.visibility = View.GONE
            return
        }
        views.chipLimits.visibility = View.VISIBLE
        views.chipLimits.text = summary.text
        views.chipLimits.setTextColor(activity.getColor(if (summary.high) R.color.setup_error_text else R.color.setup_text))
        views.chipLimits.contentDescription = activity.getString(
            if (summary.usage) R.string.chat_chip_usage_description else R.string.chat_chip_limits_description,
            summary.names,
        )
    }

    fun showLimitsSheet() {
        val now = System.currentTimeMillis()
        val limits = limitsStore.load(activity.agentId)?.let { PlanLimitsParser.current(it, now) } ?: return
        val lines = limits.windows.joinToString("\n") { w ->
            listOfNotNull(limitName(activity, w), w.resetsAtMs?.let { activity.getString(R.string.chat_limit_resets, formatLimitReset(activity, it)) })
                .joinToString(" · ")
        }
        val locale = Locale.getDefault()
        val usage = limits.usage
        val usageLines = listOfNotNull(
            usage?.takeIf { it.zenCost > 0 }?.let { activity.getString(R.string.chat_usage_zen, OpenCodeStats.dollars(it.zenCost, locale), it.days) },
            usage?.takeIf { it.freeTokens > 0 }?.let { activity.getString(R.string.chat_usage_free, freeAmount(activity, it.freeTokens, locale), it.days) },
        ).joinToString("\n")
        val updated = DateUtils.getRelativeTimeSpanString(limits.updatedAtMs, now, DateUtils.SECOND_IN_MILLIS)
            .toString().let { it.take(1).lowercase(Locale.getDefault()) + it.drop(1) }
        val text = listOfNotNull(
            lines.takeIf { it.isNotEmpty() },
            usageLines.takeIf { it.isNotEmpty() },
            activity.getString(R.string.chat_limits_usage_note).takeIf { usageLines.isNotEmpty() },
            activity.getString(R.string.chat_limits_updated, updated),
            activity.getString(R.string.chat_limits_explain),
        ).joinToString("\n\n")
        val sheet = Sheet(activity).title(activity.getString(R.string.chat_limits_title)).message(text)
        val chat = activity.engine
        if (chat?.canRefreshLimits == true) {
            sheet.row(
                Sheet.Row(
                    title = activity.getString(R.string.chat_limits_refresh_now),
                    description = activity.getString(R.string.chat_limits_refresh_now_desc),
                ) {
                    if (chat.refreshLimitsNow()) {
                        Toast.makeText(activity, R.string.chat_limits_refreshing, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(activity, R.string.chat_limits_refresh_unsupported, Toast.LENGTH_LONG).show()
                    }
                },
            )
        }
        sheet.show()
    }
}
