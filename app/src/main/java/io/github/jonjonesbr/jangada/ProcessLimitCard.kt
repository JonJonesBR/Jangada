package io.github.jonjonesbr.jangada

import android.app.AlertDialog
import android.content.Intent
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.jonjonesbr.jangada.linux.ProcessLimit
import io.github.jonjonesbr.jangada.ui.LanAccessSheet
import kotlin.concurrent.thread

/** Cartão dos Ajustes sobre o limite de processos do Android 12+ (ver [ProcessLimit]). */
internal class ProcessLimitCard(private val activity: SettingsActivity) {
    private val fix = ProcessLimit.fix(Build.VERSION.SDK_INT)

    fun bind() {
        if (fix == ProcessLimit.Fix.NONE) {
            // Tirado da tela, e não só escondido: a busca dos Ajustes volta a mostrar o que estava escondido.
            val card = activity.findViewById<View>(R.id.settings_process_card)
            (card.parent as? ViewGroup)?.removeView(card)
            return
        }
        activity.findViewById<View>(R.id.settings_process_open).setOnClickListener { explain() }
    }

    /** Relê quantos processos o app tem abertos (ao voltar para a tela). */
    fun refresh() {
        if (fix == ProcessLimit.Fix.NONE) return
        thread(name = "settings-processos") {
            val count = ProcessLimit.count(Process.myPid()) ?: return@thread
            activity.runOnUiThread {
                if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                val text = if (ProcessLimit.near(count)) R.string.settings_process_state_near else R.string.settings_process_state
                activity.findViewById<TextView>(R.id.settings_process_state).text =
                    activity.getString(text, count, ProcessLimit.MAX)
            }
        }
    }

    private fun explain() {
        val command = ProcessLimit.adbCommand(fix)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.settings_process_title)
            .setNegativeButton(android.R.string.cancel, null)
        if (command == null) {
            dialog.setMessage(R.string.settings_process_steps_option)
                .setPositiveButton(R.string.settings_process_open_options) { _, _ -> openDeveloperOptions() }
        } else {
            dialog.setMessage(activity.getString(R.string.settings_process_steps_adb, command))
                .setPositiveButton(android.R.string.copy) { _, _ ->
                    LanAccessSheet.copyText(activity, "adb", command, R.string.setup_copied)
                }
        }
        dialog.show()
    }

    /** Com as opções do desenvolvedor desligadas, abre "Sobre o telefone", onde elas são ligadas. */
    private fun openDeveloperOptions() {
        val enabled = runCatching {
            Settings.Global.getInt(activity.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0
        }.getOrDefault(true)
        val first = if (enabled) Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS else Settings.ACTION_DEVICE_INFO_SETTINGS
        for (action in listOf(first, Settings.ACTION_SETTINGS)) {
            if (runCatching { activity.startActivity(Intent(action)) }.isSuccess) return
        }
    }
}
