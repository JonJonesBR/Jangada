package io.github.jonjonesbr.jangada

import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Workspace
import io.github.jonjonesbr.jangada.service.ServiceNotifications
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Backup dos projetos feito pelo próprio app, toda semana, numa pasta que a pessoa escolheu: com o celular
 * carregando e no Wi-Fi, e só com os últimos [KEEP] guardados. A pasta é deste aparelho: não vai no backup dos ajustes.
 */
internal object AutoBackup {
    const val KEEP = 3
    const val JOB_ID = 7101
    private const val PERIOD_MS = 7L * 24 * 60 * 60 * 1000
    private const val PREFS = "auto_backup"
    private const val FOLDER = "folder"
    private const val LAST = "last"

    /** O arquivo que está sendo escrito: se o app morrer no meio, a próxima vez apaga essa metade. */
    private const val WRITING = "writing"
    private const val PREFIX = "jangada-auto-"
    private val OURS = Regex("""jangada-auto-\d{8}-\d{4}.*""")
    private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private var ensured = false

    /** Um arquivo da pasta escolhida; [id] só tem sentido para a [Target] que o devolveu. */
    data class Entry(val name: String, val id: String)

    /** Um arquivo dos projetos que não deu para ler: o backup sairia sem ele, e por isso não vale. */
    private class Unreadable(val file: String) : IOException("não deu para ler $file")

    /** A pasta de destino. */
    interface Target {
        fun list(): List<Entry>
        fun create(name: String): Entry
        fun open(entry: Entry): OutputStream
        fun read(entry: Entry): InputStream
        fun delete(entry: Entry)
    }

    fun folder(context: Context): Uri? = prefs(context).getString(FOLDER, null)?.let(Uri::parse)

    /** Quando foi o último backup automático completo; 0 = nenhum ainda. */
    fun lastMs(context: Context): Long = prefs(context).getLong(LAST, 0L)

    /** Nome da pasta para mostrar na tela. */
    fun folderName(folder: Uri): String {
        val id = DocumentsContract.getTreeDocumentId(folder)
        return id.substringAfterLast(':').substringAfterLast('/').ifEmpty { id }
    }

    /** Passa a usar [folder], que acabou de ser escolhida no Android, e marca o trabalho semanal. */
    fun turnOn(context: Context, folder: Uri) {
        context.contentResolver.takePersistableUriPermission(folder, ACCESS)
        folder(context)?.takeIf { it != folder }?.let { release(context, it) }
        prefs(context).edit().putString(FOLDER, folder.toString()).apply()
        schedule(context)
    }

    /** Para de fazer. Os arquivos que já estão na pasta ficam. */
    fun turnOff(context: Context) {
        context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
        folder(context)?.let { release(context, it) }
        prefs(context).edit().clear().apply()
    }

    private fun release(context: Context, folder: Uri) {
        runCatching { context.contentResolver.releasePersistableUriPermission(folder, ACCESS) }
    }

    /** Uma tela abriu: uma parada forçada do app apaga o trabalho marcado, e ele é refeito aqui. Thread principal. */
    fun ensure(context: Context) {
        if (ensured) return
        ensured = true
        val jobs = context.getSystemService(JobScheduler::class.java) ?: return
        if (folder(context) != null && jobs.getPendingJob(JOB_ID) == null) schedule(context)
    }

    private fun schedule(context: Context) {
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, AutoBackupJob::class.java))
            .setPeriodic(PERIOD_MS)
            .setPersisted(true)
            .setRequiresCharging(true)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .build()
        context.getSystemService(JobScheduler::class.java)?.schedule(job)
    }

    /** Faz um backup agora. Falha com [IOException] se não deu para gravar; [stopped] interrompe no meio. */
    fun run(context: Context, stopped: () -> Boolean) {
        val folder = folder(context) ?: return
        val linux = LinuxEnv(context)
        // Sem projetos (Linux apagado, por exemplo), backups vazios tirariam da pasta os que valem.
        if (!linux.isReady || Workspace.list(linux).isEmpty()) return
        val prefs = prefs(context)
        val target = TreeTarget(context, folder)
        prefs.getString(WRITING, null)?.let { half -> runCatching { target.delete(Entry("", half)) } }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        save(target, stamp, stopped, writing = { prefs.edit().putString(WRITING, it).commit() }) { out ->
            val result = Backup.writeArchive(context, Stoppable(out, stopped), everything = false)
            result.unreadable.firstOrNull()?.let { throw Unreadable(it) }
        }
        BackupReminder.done(context)
        prefs.edit().putLong(LAST, System.currentTimeMillis()).apply()
    }

    /** O que o aviso diz de uma falha de [run]: trocar de pasta não resolve um arquivo que não dá para ler. */
    fun failureText(context: Context, error: Throwable): String =
        if (error is Unreadable) {
            context.getString(R.string.auto_backup_unreadable, error.file)
        } else {
            context.getString(R.string.auto_backup_failed)
        }

    /** Grava um backup novo em [target] e, só depois de ele estar inteiro, apaga os mais velhos além de [KEEP]. */
    internal fun save(
        target: Target,
        stamp: String,
        stopped: () -> Boolean = { false },
        writing: (String?) -> Unit = {},
        write: (OutputStream) -> Unit,
    ) {
        val entry = target.create("$PREFIX$stamp.tar.gz")
        writing(entry.id)
        var whole = false
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            DigestOutputStream(target.open(entry), digest).use(write)
            verify(target, entry, digest.digest(), stopped)
            whole = true
        } finally {
            if (whole || runCatching { target.delete(entry) }.isSuccess) writing(null)
        }
        target.list().filter { OURS.matches(it.name) }.sortedByDescending { it.name }.drop(KEEP)
            .forEach { runCatching { target.delete(it) } }
    }

    // O provedor pode aceitar a escrita e persistir só parte dela. Releia antes de apagar qualquer cópia.
    private fun verify(target: Target, entry: Entry, expected: ByteArray, stopped: () -> Boolean) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        target.read(entry).use { input ->
            while (true) {
                if (stopped()) throw InterruptedIOException("parado pelo Android")
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        if (!expected.contentEquals(digest.digest())) throw IOException("backup divergente na releitura")
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Para de aceitar dados quando o Android manda parar: o que foi escrito até ali é apagado por [save]. */
    private class Stoppable(out: OutputStream, private val stopped: () -> Boolean) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (stopped()) throw InterruptedIOException("parado pelo Android")
            out.write(b, off, len)
        }
    }

    /** A pasta escolhida no seletor do Android. */
    private class TreeTarget(context: Context, private val tree: Uri) : Target {
        private val resolver = context.contentResolver
        private val root = DocumentsContract.getTreeDocumentId(tree)
        private val noAnswer = context.getString(R.string.backup_error_target)

        private fun uri(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

        override fun list(): List<Entry> {
            val columns = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root)
            return resolver.query(children, columns, null, null, null)?.use { rows ->
                buildList { while (rows.moveToNext()) add(Entry(rows.getString(0).orEmpty(), rows.getString(1))) }
            }.orEmpty()
        }

        override fun create(name: String): Entry {
            val made = DocumentsContract.createDocument(resolver, uri(root), "application/gzip", name) ?: throw IOException(noAnswer)
            return Entry(name, DocumentsContract.getDocumentId(made))
        }

        override fun open(entry: Entry): OutputStream = resolver.openOutputStream(uri(entry.id)) ?: throw IOException(noAnswer)

        override fun read(entry: Entry): InputStream = resolver.openInputStream(uri(entry.id)) ?: throw IOException(noAnswer)

        override fun delete(entry: Entry) {
            DocumentsContract.deleteDocument(resolver, uri(entry.id))
        }
    }
}

/** O trabalho semanal do [AutoBackup]: o Android o chama quando o celular está carregando e no Wi-Fi. */
class AutoBackupJob : JobService() {
    private var stop: AtomicBoolean? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val stopped = AtomicBoolean(false)
        stop = stopped
        thread(name = "auto-backup") {
            val error = runCatching { AutoBackup.run(this, stopped::get) }.exceptionOrNull()
            if (stopped.get()) return@thread
            val notices = getSystemService(NotificationManager::class.java)
            if (error == null) notices?.cancel(NOTIFICATION) else warn(error, notices)
            jobFinished(params, false)
        }
        return true
    }

    /** Saiu da tomada ou do Wi-Fi: o Android tenta de novo quando os dois voltarem. */
    override fun onStopJob(params: JobParameters): Boolean {
        stop?.set(true)
        return true
    }

    private fun warn(error: Throwable, notices: NotificationManager?) {
        Log.w("JangadaBackup", "backup automático falhou", error)
        ServiceNotifications.createChannels(this)
        val open = Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val text = AutoBackup.failureText(this, error)
        val notice = ServiceNotifications.attention(this, NOTIFICATION, getString(R.string.auto_backup_failed_title), text, open)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
        notices?.notify(NOTIFICATION, notice.build())
    }

    private companion object {
        const val NOTIFICATION = 9003
    }
}
