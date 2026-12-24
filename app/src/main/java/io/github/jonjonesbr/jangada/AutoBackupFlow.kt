package io.github.jonjonesbr.jangada

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.DateUtils
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import io.github.jonjonesbr.jangada.ui.Sheet

/** O [AutoBackup] nos Ajustes: escolher a pasta, ver como está e desligar. */
internal class AutoBackupFlow(private val activity: SettingsActivity) {

    private val folderLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val folder = result.data?.data ?: return@registerForActivityResult
        if (runCatching { AutoBackup.turnOn(activity, folder) }.isFailure) {
            Toast.makeText(activity, R.string.auto_backup_folder_refused, Toast.LENGTH_LONG).show()
        }
        render()
    }

    fun render() {
        val button = activity.findViewById<Button>(R.id.settings_auto_backup)
        val state = activity.findViewById<TextView>(R.id.settings_auto_backup_state)
        val folder = AutoBackup.folder(activity)
        if (folder == null) {
            button.setText(R.string.auto_backup_turn_on)
            state.setText(R.string.auto_backup_desc)
            button.setOnClickListener { pickFolder(null) }
            return
        }
        button.setText(R.string.auto_backup_on)
        val last = AutoBackup.lastMs(activity)
        val name = AutoBackup.folderName(folder)
        state.text = if (last == 0L) activity.getString(R.string.auto_backup_waiting, name)
        else activity.getString(R.string.auto_backup_last, name, DateUtils.formatDateTime(activity, last, DateUtils.FORMAT_SHOW_DATE))
        button.setOnClickListener { showOptions(folder) }
    }

    private fun showOptions(folder: Uri) {
        Sheet(activity)
            .title(activity.getString(R.string.auto_backup_on))
            .message(activity.getString(R.string.auto_backup_desc))
            .rows(
                listOf(
                    Sheet.Row(
                        title = activity.getString(R.string.auto_backup_change_folder),
                        value = AutoBackup.folderName(folder),
                    ) { pickFolder(folder) },
                    Sheet.Row(
                        title = activity.getString(R.string.auto_backup_turn_off),
                        description = activity.getString(R.string.auto_backup_turn_off_desc),
                    ) {
                        AutoBackup.turnOff(activity)
                        render()
                    },
                ),
            )
            .show()
    }

    private fun pickFolder(current: Uri?) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        if (current != null) {
            // O seletor abre na pasta de agora (Android 8 ou mais novo).
            val start = DocumentsContract.buildDocumentUriUsingTree(current, DocumentsContract.getTreeDocumentId(current))
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, start)
        }
        runCatching { folderLauncher.launch(intent) }
            .onFailure { Toast.makeText(activity, R.string.auto_backup_folder_refused, Toast.LENGTH_LONG).show() }
    }
}
