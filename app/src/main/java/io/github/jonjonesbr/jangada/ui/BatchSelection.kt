package io.github.jonjonesbr.jangada.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckedTextView
import android.widget.LinearLayout
import android.widget.ListView
import io.github.jonjonesbr.jangada.R
import kotlin.math.roundToInt

/**
 * Mostra uma lista com caixas de seleção e passa os itens marcados para a confirmação da ação.
 * [checked] diz quais já vêm marcados; com [allowEmpty], confirmar sem nenhum marcado também vale
 * (escolhas como "dias da semana", em que nenhum tem sentido próprio). [titleText] substitui [title].
 */
internal fun <T> showBatchSelection(
    activity: Activity,
    title: Int,
    action: Int,
    items: List<T>,
    label: (T) -> CharSequence,
    description: (T) -> CharSequence? = { null },
    checked: (T) -> Boolean = { false },
    allowEmpty: Boolean = false,
    titleText: CharSequence? = null,
    onCancel: (() -> Unit)? = null,
    onSelected: (List<T>) -> Unit,
) {
    if (items.isEmpty() || activity.isFinishing || activity.isDestroyed) return
    fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
    val muted = activity.getColor(R.color.setup_muted_text)
    val accent = activity.getColor(R.color.accent_text)
    val stroke = activity.getColor(R.color.card_stroke)
    val textColor = activity.getColor(R.color.setup_text)
    val rowLayout = android.R.layout.simple_list_item_multiple_choice
    val rows = items.map { item ->
        val titleText = label(item)
        val detail = description(item)
        if (detail.isNullOrBlank()) titleText else SpannableStringBuilder(titleText).apply {
            append('\n')
            val start = length
            append(detail)
            setSpan(RelativeSizeSpan(13f / 16f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(muted), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
    val list = ListView(activity).apply {
        choiceMode = ListView.CHOICE_MODE_MULTIPLE
        divider = ColorDrawable(stroke)
        dividerHeight = dp(1)
        adapter = object : ArrayAdapter<CharSequence>(activity, rowLayout, rows) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView as? CheckedTextView
                    ?: (activity.layoutInflater.inflate(rowLayout, parent, false) as CheckedTextView).apply {
                        layoutParams.height = WRAP_CONTENT
                        setSingleLine(false)
                        ellipsize = null
                        textSize = 16f
                        minimumHeight = dp(48)
                        setTextColor(textColor)
                        setPaddingRelative(dp(16), dp(8), dp(16), dp(8))
                    }
                row.text = getItem(position)
                return row
            }
        }
    }
    fun button(color: Int) = Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
        setAllCaps(false)
        textSize = 14f
        minHeight = dp(48)
        setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(muted, color),
        ))
    }
    val toggleAll = button(accent)
    val cancel = button(textColor).apply { setText(android.R.string.cancel) }
    val actionColor = if (action == R.string.batch_delete_selection) activity.getColor(R.color.setup_error_text) else accent
    val apply = button(actionColor)
    val footer = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(View(activity).apply {
            setBackgroundColor(stroke)
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)))
        addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(8), 0, dp(8), 0)
            addView(cancel, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(apply, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        })
    }
    fun updateButtons() {
        val count = list.checkedItemCount
        apply.text = activity.getString(action, count)
        apply.isEnabled = allowEmpty || count > 0
        toggleAll.setText(if (count == items.size) R.string.batch_clear_selection else R.string.batch_select_all)
    }
    items.forEachIndexed { index, item -> if (checked(item)) list.setItemChecked(index, true) }
    list.setOnItemClickListener { _, _, _, _ -> updateButtons() }
    toggleAll.setOnClickListener {
        val select = list.checkedItemCount < items.size
        for (index in items.indices) list.setItemChecked(index, select)
        updateButtons()
    }
    updateButtons()
    var submitted = false
    val dialog = Sheet(activity)
        .title(titleText ?: activity.getString(title))
        .content(toggleAll)
        .scrollingContent(list)
        .footer(footer)
        .onDismiss { if (!submitted) onCancel?.invoke() }
        .show() ?: return
    cancel.setOnClickListener { dialog.cancel() }
    apply.setOnClickListener {
        val selected = items.filterIndexed { index, _ -> list.isItemChecked(index) }
        if ((selected.isEmpty() && !allowEmpty) || submitted) return@setOnClickListener
        submitted = true
        dialog.dismiss()
        onSelected(selected)
    }
}
