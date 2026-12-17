package io.github.jonjonesbr.jangada.ui

import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.format.Formatter
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import io.github.jonjonesbr.jangada.MemoryReport
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.agents.AgentRecipe
import io.github.jonjonesbr.jangada.chat.ChatState
import io.github.jonjonesbr.jangada.chat.chatState
import io.github.jonjonesbr.jangada.linux.JobMemory

/** Renderiza barra de memória, legenda e previsão "cabe mais um?" da tela inicial. */
internal class HomeMemoryRenderer(
    private val context: Context,
    private val memoryBlock: View,
    private val memoryAgents: View,
    private val memoryOther: View,
    private val memoryFree: View,
    private val memoryLegend: View,
    private val legendAgents: TextView,
    private val legendOther: TextView,
    private val legendFree: TextView,
    private val memoryText: TextView,
    private val memoryFit: TextView,
    private val onHide: () -> Unit,
    private val onShortChanged: (Boolean) -> Unit,
) {

    fun apply(
        svc: TerminalService,
        usage: Map<String, JobMemory.Usage?>,
        recipes: List<AgentRecipe>,
    ) {
        val info = svc.memoryWatch.memoryInfo()
        val ov = MemoryReport.overview(info.totalMem, info.availMem, info.threshold, usage.values)
        if (ov.agentsBytes + ov.otherBytes + ov.availBytes <= 0L) {
            onHide()
            return
        }
        setBarWeight(memoryAgents, ov.agentsBytes)
        setBarWeight(memoryOther, ov.otherBytes)
        setBarWeight(memoryFree, ov.availBytes)
        val size = { bytes: Long -> Formatter.formatShortFileSize(context, bytes) }
        val agents = "≈ " + size(ov.agentsBytes)
        val other = size(ov.otherBytes)
        val free = size(ov.availBytes)
        val total = size(ov.totalBytes)
        renderLegend(agents, other, free)
        val legendDescription = context.getString(R.string.home_memory_legend_description, agents, other, free, total)
        if (memoryLegend.contentDescription?.toString() != legendDescription) memoryLegend.contentDescription = legendDescription
        val usableText = context.getString(R.string.home_memory_usable, size(ov.usableBytes))
        if (memoryText.text.toString() != usableText) memoryText.text = usableText
        renderFit(fitMessage(svc, ov.usableBytes, usage, recipes))
        memoryBlock.visibility = View.VISIBLE
    }

    private fun renderLegend(agents: String, other: String, free: String) {
        setLegend(legendAgents, context.getString(R.string.home_memory_legend_agents), agents, R.color.accent_text)
        setLegend(legendOther, context.getString(R.string.home_memory_legend_other), other, R.color.setup_muted)
        setLegend(legendFree, context.getString(R.string.home_memory_legend_free), free, R.color.setup_done)
    }

    private fun setLegend(view: TextView, label: String, value: String, dotColor: Int) {
        val plain = "● $label\n$value"
        if (view.text.toString() == plain) return
        val text = SpannableString(plain)
        text.setSpan(ForegroundColorSpan(context.getColor(dotColor)), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        view.text = text
    }

    private fun renderFit(fit: Pair<String, Boolean>?) {
        onShortChanged(fit?.second == true)
        if (fit == null) {
            if (memoryFit.visibility != View.GONE) memoryFit.visibility = View.GONE
            return
        }
        if (memoryFit.visibility != View.VISIBLE) memoryFit.visibility = View.VISIBLE
        if (memoryFit.text.toString() != fit.first) memoryFit.text = fit.first
        val color = context.getColor(if (fit.second) R.color.setup_error_text else R.color.setup_muted_text)
        if (memoryFit.currentTextColor != color) memoryFit.setTextColor(color)
    }

    private fun fitMessage(
        svc: TerminalService,
        usableBytes: Long,
        usage: Map<String, JobMemory.Usage?>,
        recipes: List<AgentRecipe>,
    ): Pair<String, Boolean>? {
        val agentId = svc.chats.values.lastOrNull()?.agentId ?: return null
        val name = recipes.firstOrNull { it.id == agentId }?.name ?: return null
        val peak = svc.memoryWatch.peaks.typicalBytes(agentId) ?: return null
        val running = svc.chats.values.count { it.chat.running && chatState(it.chat) != ChatState.ASLEEP }
        val fit = MemoryReport.fit(
            usableBytes,
            peak,
            svc.memoryWatch.idleUsageBytes(null, usage),
            running,
            svc.maxChats(),
        )
        val size = { bytes: Long -> Formatter.formatShortFileSize(context, bytes) }
        return when (fit) {
            is MemoryReport.Fit.Fits -> context.getString(R.string.home_fit_yes, name, size(fit.peakBytes)) to false
            is MemoryReport.Fit.AfterSleep -> context.resources.getQuantityString(
                R.plurals.home_fit_after_sleep,
                fit.count,
                name,
                size(peak),
                fit.count,
                size(fit.freedBytes),
            ) to false
            is MemoryReport.Fit.NoRoom -> context.getString(R.string.home_fit_no, name, size(peak)) to true
            is MemoryReport.Fit.SlotsFull -> context.resources.getQuantityString(R.plurals.home_fit_slots, fit.max, fit.max) to false
        }
    }

    /** Peso de uma parte da barra, em MiB; só troca (e pede layout) quando muda. */
    private fun setBarWeight(part: View, bytes: Long) {
        val params = part.layoutParams as LinearLayout.LayoutParams
        val weight = (bytes / (1024L * 1024L)).toFloat()
        if (params.weight != weight) {
            params.weight = weight
            part.layoutParams = params
        }
    }
}
