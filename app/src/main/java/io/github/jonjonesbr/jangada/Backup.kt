package io.github.jonjonesbr.jangada

import android.content.Context
import android.net.Uri
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.concurrent.thread

/**
 * Backup e restauração do que é seu dentro do Linux: os projetos e, se
 * quiser, as configurações e logins dos agentes. Os programas dos agentes
 * ficam de fora (são reinstalados pelo catálogo), o que deixa o arquivo
 * pequeno. O arquivo é um .tar.gz comum, que abre em qualquer computador.
 */
object Backup {

    private const val PROJECTS = "cd /root && tar -czf - ${LinuxEnv.WORKSPACE}"

    /** Tudo da pasta pessoal, menos programas, caches e o token efêmero da ponte (call.conf). */
    private val EVERYTHING = "cd /root && tar -czf - " + listOf(
        "./.cache", "./.npm", "./.bun", "./.local/share/claude", "./.local/bin", "./.opencode/bin",
        "./.local/share/uv", "./celular", "./.config/jangada/call.conf", "*/node_modules",
    ).joinToString(" ") { "--exclude='$it'" } + " ."

    /** Grava o backup em [uri] (escolhido pelo usuário). Devolve o tamanho em bytes. */
    fun export(context: Context, uri: Uri, everything: Boolean): Long {
        // O destino é aberto antes do processo: se não abrir, nada foi iniciado.
        val target = context.contentResolver.openOutputStream(uri)
            ?: throw IOException(context.getString(R.string.backup_error_target))
        return target.use { writeArchive(context, it, everything) }
    }

    /**
     * Grava o backup em [out] e devolve o tamanho em bytes. Não fecha [out]: quem chamou
     * decide quando fechar (o arquivo pelo seletor do Android, o socket pela web).
     */
    fun writeArchive(context: Context, out: OutputStream, everything: Boolean): Long {
        val linux = LinuxEnv(context)
        val process = linux.startProcess(if (everything) EVERYTHING else PROJECTS, login = false, secrets = false)
        try {
            val errors = StringBuilder()
            val stderr = thread { runCatching { errors.append(process.errorStream.bufferedReader().readText()) } }
            var total = 0L
            process.inputStream.use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    total += n
                }
            }
            val code = process.waitFor()
            stderr.join(2000)
            // tar sai com 1 quando um arquivo mudou durante a leitura: o backup ainda vale.
            if (code > 1) {
                throw IOException(
                    errors.lines().lastOrNull { it.isNotBlank() }
                        ?: context.getString(R.string.backup_error_tar_exit, code),
                )
            }
            return total
        } finally {
            // Se algo falhou no meio, não deixa o tar rodando; se já terminou, não faz nada.
            process.destroy()
        }
    }

    /**
     * Confere o backup de [uri] sem extrair nada (tar -t): recusa caminho absoluto, ".." e link
     * (simbólico ou físico) que aponte para fora, e arquivo que não seja tar.gz. Lança IOException.
     */
    fun validate(context: Context, uri: Uri) {
        val source = context.contentResolver.openInputStream(uri)
            ?: throw IOException(context.getString(R.string.backup_error_open_backup))
        source.use { validate(context, it) }
    }

    /** Como [validate] com [Uri], sobre um fluxo já aberto (não o fecha). */
    fun validate(context: Context, input: InputStream) {
        run {
            val linux = LinuxEnv(context)
            val process = linux.startProcess("cd /root && tar -tzvf -", login = false, secrets = false)
            try {
                val errors = StringBuilder()
                val stderr = thread { runCatching { errors.append(process.errorStream.bufferedReader().readText()) } }
                var bad: String? = null
                val reader = thread {
                    runCatching {
                        process.inputStream.bufferedReader().forEachLine { line -> if (bad == null) bad = unsafeEntry(line) }
                    }
                }
                try {
                    process.outputStream.use { input.copyTo(it, 64 * 1024) }
                } catch (_: IOException) {
                    // tar saiu cedo (não é tar.gz): a mensagem real vem do stderr abaixo.
                }
                val code = process.waitFor()
                stderr.join(2000)
                reader.join(2000)
                bad?.let { throw IOException(context.getString(R.string.backup_error_unsafe, it)) }
                if (code != 0) {
                    throw IOException(
                        errors.lines().firstOrNull { it.isNotBlank() }
                            ?: context.getString(R.string.backup_error_tar_exit, code),
                    )
                }
            } finally {
                process.destroy()
            }
        }
    }

    /** Linha do "tar -tv": devolve o nome se a entrada for insegura, ou null. */
    internal fun unsafeEntry(line: String): String? {
        // Formato: "lrwxrwxrwx user/group size data hora nome -> alvo" (hard link: "nome link to alvo").
        val parts = line.trim().split(Regex("\\s+"), limit = 6)
        if (parts.size < 6) return null
        val rest = parts[5]
        val isLink = parts[0].startsWith("l")
        val name = when {
            isLink -> rest.substringBefore(" -> ")
            " link to " in rest -> rest.substringBefore(" link to ")
            else -> rest
        }
        fun unsafePath(path: String): Boolean {
            if (path.startsWith("/")) return true
            val parts = path.split('/')
            if (parts.any { it == ".." }) return true
            val normalized = parts.filter { it.isNotEmpty() && it != "." }
            // ~/celular é o link para o armazenamento do celular: bloqueia celular, ./celular, ././celular, etc.
            return normalized.firstOrNull() == "celular"
        }
        // Link simbólico relativo ou absoluto é comum e o tar não escreve através dele; só o link físico é conferido.
        val target = when {
            " link to " in rest -> rest.substringAfter(" link to ")
            else -> ""
        }
        return if (unsafePath(name) || (target.isNotEmpty() && unsafePath(target))) name else null
    }

    /** Extrai o backup de [uri] dentro da pasta pessoal do Linux. */
    fun restore(context: Context, uri: Uri) {
        // Como no export: o arquivo é aberto antes do processo.
        val source = context.contentResolver.openInputStream(uri)
            ?: throw IOException(context.getString(R.string.backup_error_open_backup))
        source.use { readArchive(context, it) }
    }

    /**
     * Extrai o backup de [input] dentro da pasta pessoal do Linux. Não fecha [input]: quem
     * chamou decide quando fechar (o arquivo pelo seletor do Android, o socket pela web).
     */
    fun readArchive(context: Context, input: InputStream) {
        val linux = LinuxEnv(context)
        // ~/celular é o link para o armazenamento do celular (LinuxEnv.linkPhoneDir): um backup com
        // "celular" não o troca nem escreve através dele. Ancorado: pastas "celular" dos projetos voltam.
        val process = linux.startProcess("cd /root && tar -xzf - --anchored --exclude=./celular --exclude=celular", login = false, secrets = false)
        try {
            val errors = StringBuilder()
            val stderr = thread { runCatching { errors.append(process.errorStream.bufferedReader().readText()) } }
            try {
                process.outputStream.use { input.copyTo(it, 64 * 1024) }
            } catch (e: IOException) {
                // Arquivo que não é backup faz o tar sair cedo: o "Broken pipe" não é o erro real.
                // O use acima já fechou o stdin; espera o tar e mostra a mensagem dele, se houver.
                val code = process.waitFor()
                stderr.join(2000)
                // A primeira linha é a causa (ex.: "gzip: stdin: not in gzip format"); as seguintes são consequência.
                val message = errors.lines().firstOrNull { it.isNotBlank() }
                if (code != 0 && message != null) throw IOException(message)
                throw e
            }
            val code = process.waitFor()
            stderr.join(2000)
            if (code != 0) {
                throw IOException(
                    errors.lines().lastOrNull { it.isNotBlank() }
                        ?: context.getString(R.string.backup_error_tar_exit, code),
                )
            }
        } finally {
            process.destroy()
        }
        runCatching { linux.refreshIntegration() }
    }
}
