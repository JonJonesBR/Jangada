package io.github.jonjonesbr.jangada

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/**
 * Widget 2×2 da tela inicial do Android: resume os trabalhos abertos e abre o app ao toque.
 */
class JobsWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val summary = currentSummary(context)
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(id, buildViews(context, summary))
        }
    }

    companion object {
        private const val PREFS = "jobs_widget"
        private const val KEY_SUMMARY = "summary"

        fun updateSummary(context: Context, summary: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SUMMARY, summary)
                .apply()
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, JobsWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val views = buildViews(context, summary)
            for (id in ids) manager.updateAppWidget(id, views)
        }

        private fun currentSummary(context: Context): String =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_SUMMARY, null)
                ?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.widget_jobs_idle)

        private fun buildViews(context: Context, summary: String): RemoteViews {
            val open = Intent(context, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pending = PendingIntent.getActivity(
                context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return RemoteViews(context.packageName, R.layout.widget_jobs).apply {
                setTextViewText(R.id.widget_summary, summary)
                setOnClickPendingIntent(R.id.widget_root, pending)
            }
        }
    }
}
