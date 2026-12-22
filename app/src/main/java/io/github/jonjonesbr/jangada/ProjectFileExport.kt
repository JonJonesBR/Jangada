package io.github.jonjonesbr.jangada

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import io.github.jonjonesbr.jangada.linux.Fs
import io.github.jonjonesbr.jangada.linux.ProjectFiles
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Leva um arquivo do projeto para fora do Debian: abrir em outro app, compartilhar ou salvar numa
 * pasta do celular. Abrir e compartilhar entregam uma cópia no cache, só de leitura: o outro app
 * nunca enxerga a pasta do projeto. Crie junto com a tela (registra o seletor de pastas).
 */
internal class ProjectFileExport(private val activity: ProjectsActivity, private val rootfs: () -> File) {
    /** Arquivo esperando o seletor de pastas: projeto, pastas e nome. */
    private var pending: ArrayList<String>? = null
    private var busy = false

    private val picker = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val target = pending
        pending = null
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null && target != null) write(target, uri)
    }

    fun saveState(state: Bundle) = state.putStringArrayList(STATE_PENDING, pending)

    fun restoreState(state: Bundle?) {
        pending = state?.getStringArrayList(STATE_PENDING)
    }

    fun open(project: String, folder: List<String>, name: String) = copy(project, folder, name) { uri ->
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeType(name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            activity.startActivity(view)
        } catch (_: ActivityNotFoundException) {
            toast(R.string.project_files_no_app)
        }
    }

    fun share(project: String, folder: List<String>, name: String) = copy(project, folder, name) { uri ->
        val send = Intent(Intent.ACTION_SEND)
            .setType(mimeType(name))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // O seletor só repassa a permissão de leitura pelo ClipData.
        send.clipData = ClipData.newRawUri("", uri)
        activity.startActivity(Intent.createChooser(send, name))
    }

    fun save(project: String, folder: List<String>, name: String) {
        pending = ArrayList(listOf(project) + folder + name)
        val create = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mimeType(name))
            .putExtra(Intent.EXTRA_TITLE, name)
        try {
            picker.launch(create)
        } catch (_: ActivityNotFoundException) {
            pending = null
            toast(R.string.project_files_no_app)
        }
    }

    private fun write(target: List<String>, uri: Uri) = work({
        val content = ProjectFiles(rootfs(), target.first()).open(target.subList(1, target.lastIndex), target.last())
        content.input.use { input ->
            // "wt": um arquivo já existente e maior não fica com o fim antigo.
            val output = activity.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No output")
            output.use { input.copyTo(it) }
        }
    }) { toast(R.string.project_files_saved) }

    private fun copy(project: String, folder: List<String>, name: String, done: (Uri) -> Unit) = work({
        val base = File(activity.cacheDir, SHARED_DIR)
        // Cópias antigas: o outro app já teve tempo de ler.
        base.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > KEEP_MS }
            ?.forEach { Fs.deleteTree(it.toPath()) }
        val content = ProjectFiles(rootfs(), project).open(folder, name)
        content.input.use { input ->
            if (content.size + SPACE_MARGIN > activity.cacheDir.usableSpace) throw NoSpace()
            val dir = File(base, UUID.randomUUID().toString())
            if (!dir.mkdirs()) throw IOException("No cache folder")
            val file = File(dir, name)
            try {
                file.outputStream().use { input.copyTo(it) }
            } catch (e: IOException) {
                Fs.deleteTree(dir.toPath())
                throw e
            }
            FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        }
    }, done)

    /** Um arquivo por vez, fora da thread principal. */
    private fun <T> work(action: () -> T, done: (T) -> Unit) {
        if (busy) return
        busy = true
        thread(name = "jangada-project-export") {
            val result = runCatching(action)
            activity.runOnUiThread {
                busy = false
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                result.fold(done) { error ->
                    toast(if (error is NoSpace) R.string.project_files_no_space else R.string.project_files_failed)
                }
            }
        }
    }

    private fun toast(message: Int) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()

    private class NoSpace : IOException()

    companion object {
        private const val STATE_PENDING = "project_file_export"
        /** A mesma pasta de res/xml/file_paths.xml. */
        private const val SHARED_DIR = "shared"
        private const val KEEP_MS = 24 * 60 * 60 * 1000L
        private const val SPACE_MARGIN = 50L * 1024 * 1024

        private fun mimeType(name: String): String {
            val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        }
    }
}
