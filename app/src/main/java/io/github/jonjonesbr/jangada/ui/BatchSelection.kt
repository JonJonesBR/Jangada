package io.github.jonjonesbr.jangada.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import io.github.jonjonesbr.jangada.R

/** Mostra uma lista com caixas de seleção e passa os itens marcados para a confirmação da ação. */
internal fun <T> showBatchSelection(
    activity: Activity,
    title: Int,
    action: Int,
    items: List<T>,
    label: (T) -> CharSequence,
    onSelected: (List<T>) -> Unit,
) {
    if (items.isEmpty() || activity.isFinishing || activity.isDestroyed) return
    val dialog = AlertDialog.Builder(activity)
        .setTitle(title)
        .setMultiChoiceItems(items.map(label).toTypedArray(), null, null)
        .setNeutralButton(R.string.batch_select_all, null)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(activity.getString(action, 0), null)
        .show()
    val list = dialog.listView
    val apply = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
    val toggleAll = dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
    fun updateButtons() {
        val count = list.checkedItemCount
        apply.text = activity.getString(action, count)
        apply.isEnabled = count > 0
        toggleAll.setText(if (count == items.size) R.string.batch_clear_selection else R.string.batch_select_all)
    }
    list.setOnItemClickListener { _, _, _, _ -> updateButtons() }
    toggleAll.setOnClickListener {
        val select = list.checkedItemCount < items.size
        for (index in items.indices) list.setItemChecked(index, select)
        updateButtons()
    }
    apply.setOnClickListener {
        val selected = items.filterIndexed { index, _ -> list.isItemChecked(index) }
        dialog.dismiss()
        onSelected(selected)
    }
    updateButtons()
}
