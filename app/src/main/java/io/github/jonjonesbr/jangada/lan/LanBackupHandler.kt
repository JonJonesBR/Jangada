package io.github.jonjonesbr.jangada.lan

import android.content.Intent
import android.os.Handler
import io.github.jonjonesbr.jangada.Backup
import io.github.jonjonesbr.jangada.BackupReminder
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.SetupActivity
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.Setup
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Operações de backup, restauração e manutenção do Linux pelo painel LAN. */
internal class LanBackupHandler(
    private val service: TerminalService,
    private val main: Handler,
    private val mainDispatcher: MainThreadDispatcher,
    private val backupRunning: AtomicBoolean,
) {

    fun backupReady(): Boolean =
        LinuxEnv(service).isReady && !backupRunning.get()

    /** Toma a posse do slot de backup (CAS). Quem consegue deve chamar [endBackup] no fim. */
    fun beginBackup(): Boolean = TerminalLanBridge.tryBeginBackup(backupRunning)

    fun endBackup() {
        backupRunning.set(false)
    }

    fun exportBackup(out: OutputStream, password: String?) {
        // A posse do slot já foi tomada por beginBackup (LanServer).
        val result = if (password == null) Backup.writeArchive(service, out, everything = false).also { BackupReminder.done(service) }
        else Backup.writeSealed(service, out, password)
        val unreadable = result.unreadable
        // O navegador não tem como avisar depois: um download interrompido é melhor que um backup incompleto calado.
        if (unreadable.isNotEmpty()) throw IOException("${unreadable.size}: ${unreadable.first()}")
    }

    fun restoreBackup(input: InputStream, length: Int): JSONObject {
        var cleanupFinished = false
        var resetToken = 0L
        var staged: File? = null
        try {
            // Copia e confere o .tar.gz antes de fechar qualquer coisa: upload truncado ou arquivo
            // trocado falha aqui, sem encerrar chats, terminais e instalações do usuário.
            val archive = stageRestore(input, length)
            staged = archive
            archive.inputStream().use { Backup.validate(service, it) }
            // Como na tela do Android: fecha chats, terminais e instalações antes de extrair.
            // O servidor LAN segue no ar para a resposta chegar ao navegador.
            val closed = CountDownLatch(1)
            main.post {
                service.closeEverything(keepLanServer = true) { token ->
                    resetToken = token
                    closed.countDown()
                }
            }
            // Pior caso interno: ~5 s por chat/worker + 60 s do cacheCleaner e 60 s do legacyCleanup.
            if (!closed.await(150, TimeUnit.SECONDS)) {
                return JSONObject().put("ok", false).put("error", service.getString(R.string.lan_error_close_timeout))
            }
            cleanupFinished = true
            archive.inputStream().use { Backup.readArchive(service, it) }
            return JSONObject().put("ok", true)
        } catch (e: Exception) {
            return JSONObject().put("ok", false).put("error", e.message ?: e.javaClass.simpleName)
        } finally {
            staged?.delete()
            if (cleanupFinished) service.resumeCallServerAfterReset(resetToken)
        }
    }

    /**
     * Guarda o upload em `/tmp` do Debian e confere que é um .tar.gz completo com `tar -tzf`.
     * Devolve o arquivo no disco do Android (visível como `/tmp/<nome>` dentro do proot); quem
     * chamou apaga no fim.
     */
    private fun stageRestore(input: InputStream, length: Int): File {
        if (length <= 0) throw IOException(service.getString(R.string.backup_error_invalid))
        val linux = LinuxEnv(service)
        val tmp = File(linux.rootfs, "tmp").apply { mkdirs() }
        if (length.toLong() + RESTORE_HEADROOM_BYTES > tmp.usableSpace) {
            throw IOException(service.getString(R.string.backup_error_space))
        }
        val host = File(tmp, "jangada-restore-${UUID.randomUUID().toString().take(8)}.tar.gz")
        try {
            host.outputStream().use { input.copyTo(it, 64 * 1024) }
            val errors = StringBuilder()
            val code = linux.run("tar -tzf '/tmp/${host.name}' >/dev/null") { line ->
                if (errors.isEmpty()) errors.append(line)
            }
            if (code != 0) {
                val why = errors.lines().firstOrNull { it.isNotBlank() }
                throw IOException(why ?: service.getString(R.string.backup_error_invalid))
            }
            return host
        } catch (e: Exception) {
            host.delete()
            throw e
        }
    }

    fun repairLinux(): JSONObject = runCatching {
        if (backupRunning.get()) {
            return@runCatching JSONObject().put("ok", false).put("error", "backup_busy")
        }
        mainDispatcher.run {
            LinuxEnv(service).clearBaseMarker()
            Setup.reset()
            // targetSdk 28 de propósito: o serviço pode abrir a tela de preparação.
            service.startActivity(Intent(service, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            JSONObject().put("ok", true)
        }
    }.getOrElse { JSONObject().put("ok", false).put("error", it.message ?: it.javaClass.simpleName) }

    fun reinstallLinux(): JSONObject {
        if (!backupReady() || !beginBackup()) {
            return JSONObject().put("ok", false).put("error", "backup_busy")
        }
        // A resposta HTTP sai antes; 800 ms dão tempo de ela chegar ao navegador antes do teardown.
        main.postDelayed({
            // O apagar é longo: segura o serviço em primeiro plano até a preparação abrir.
            service.holdForeground()
            service.closeEverything { resetToken ->
                thread(name = "linux-erase") {
                    var erased = false
                    try {
                        // Pelo navegador os projetos sempre ficam; apagar tudo só na tela do celular.
                        erased = runCatching { LinuxEnv(service).erase(keepProjects = true) }.isSuccess
                    } finally {
                        main.post {
                            if (erased) Setup.reset()
                            service.resumeCallServerAfterReset(resetToken)
                            // Sem apagar, o Linux continua inteiro e não há o que preparar.
                            if (erased) runCatching {
                                service.startActivity(
                                    Intent(service, SetupActivity::class.java)
                                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                            runCatching { service.releaseForeground() }
                            endBackup()
                        }
                    }
                }
            }
        }, 800)
        return JSONObject().put("ok", true)
    }

    companion object {
        /** Folga de disco para a cópia de conferência do backup em /tmp. */
        private const val RESTORE_HEADROOM_BYTES = 8L * 1024 * 1024
    }
}
