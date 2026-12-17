package io.github.jonjonesbr.jangada.chat

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import io.github.jonjonesbr.jangada.R

/**
 * Renderização com diff da barra de anexos pendentes da conversa, evitando recriar views quando
 * a lista de anexos não mudou.
 */
internal class ConversationAttachmentsFlow(
    private val context: Context,
    private val container: LinearLayout,
    private val dp: (Int) -> Int,
    private val onRemove: (Attachment) -> Unit,
) {
    private var lastSignature: List<String>? = null

    fun render(attachments: List<Attachment>) {
        val signature = attachments.map { "${it.guestPath}|${it.name}|${it.imageBase64 != null}" }
        (container.parent as? View)?.visibility = if (attachments.isEmpty()) View.GONE else View.VISIBLE
        if (signature == lastSignature && container.childCount == attachments.size) return
        lastSignature = signature
        container.removeAllViews()
        for (attachment in attachments) {
            container.addView(TextView(context).apply {
                text = (if (attachment.imageBase64 != null) "🖼 " else "📎 ") + attachment.name + "  ✕"
                contentDescription = context.getString(R.string.chat_remove_attachment, attachment.name)
                setTextColor(context.getColor(R.color.setup_text))
                textSize = 13f
                maxLines = 1
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(48)
                setBackgroundResource(R.drawable.card_bg)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(6) }
                setOnClickListener { onRemove(attachment) }
            })
        }
    }
}
