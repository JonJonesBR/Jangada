package io.github.jonjonesbr.jangada

import android.content.Context
import android.net.Uri
import io.github.jonjonesbr.jangada.linux.Fs
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.TarWriter
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread

/**
 * Backup e restauração do que é seu dentro do Linux: os projetos e, se
 * quiser, as configurações e logins dos agentes. Os programas dos agentes
 * ficam de fora (são reinstalados pelo catálogo), o que deixa o arquivo
 * pequeno. O arquivo é um .tar.gz comum, que abre em qualquer computador.
 */
object Backup {

    private const val MAX_PAYLOAD = 16 * 1024 * 1024

    /** Pastas que ficam fora do backup completo: programas, caches, o celular e o token efêmero da ponte. */
    private val EXCLUDED = setOf(
        ".cache", ".npm", ".bun", ".local/share/claude", ".local/bin", ".opencode/bin",
        ".local/share/uv", "celular", ".config/jangada/call.conf",
        ".local/share/jangada/pontos",
    )

    /** Pastas de dependências, que o próprio projeto refaz: fora de todo backup, em qualquer lugar. */
    private val REBUILT = setOf("node_modules", ".venv")

    /** [bytes]: tamanho gravado. [unreadable]: arquivos que não deu para ler e ficaram de fora. */
    data class Result(val bytes: Long, val unreadable: List<String>)

    /** Com arquivos de fora, o backup não está completo: o lembrete continua valendo. */
    private fun remember(context: Context, result: Result) {
        if (result.unreadable.isEmpty()) BackupReminder.done(context)
    }

    /** Grava só os projetos em [uri] (escolhido pelo usuário). Com logins, o arquivo é sempre cifrado: [exportSealed]. */
    fun export(context: Context, uri: Uri): Result {
        val target = context.contentResolver.openOutputStream(uri)
            ?: throw IOException(context.getString(R.string.backup_error_target))
        return target.use { writeProjects(context, it) }
    }

    /** Só os projetos, sem senha. Não fecha [out]. */
    fun writeProjects(context: Context, out: OutputStream): Result =
        writeArchive(context, out, everything = false).also { remember(context, it) }

    /** Backup completo num arquivo só, cifrado com [password]: projetos, logins, ajustes e chaves de API. */
    fun exportSealed(context: Context, uri: Uri, password: String): Result {
        val store = SecretStore(context)
        val payload = EncryptedBackup.Payload(
            AppSettings(context).exportPreferences(),
            store.names().mapNotNull { name -> store.get(name)?.let { name to it } }.toMap(),
        )
        val target = context.contentResolver.openOutputStream(uri)
            ?: throw IOException(context.getString(R.string.backup_error_target))
        return target.use { writeSealed(it.buffered(), payload, password) { sealed -> writeArchive(context, sealed, everything = true) } }
            .also { remember(context, it) }
    }

    /** Projetos e logins cifrados com [password], sem os ajustes nem as chaves de API do app. Não fecha [out]. */
    fun writeSealed(context: Context, out: OutputStream, password: String): Result =
        writeSealed(out, EncryptedBackup.Payload(emptyMap(), emptyMap()), password) { writeArchive(context, it, everything = true) }
            .also { remember(context, it) }

    private fun writeSealed(
        out: OutputStream,
        payload: EncryptedBackup.Payload,
        password: String,
        archive: (OutputStream) -> Result,
    ): Result {
        require(password.length >= EncryptedBackup.MIN_PASSWORD_LENGTH) { "Senha muito curta" }
        // Sem "use": se algo falhar no meio, o fluxo não pode receber o selo de arquivo completo.
        val sealed = SealedStream.seal(out, password)
        val json = EncryptedBackup.toJson(payload)
        DataOutputStream(sealed).run {
            writeInt(json.size)
            write(json)
        }
        val result = archive(sealed)
        sealed.close()
        return result
    }

    /**
     * Grava o .tar.gz em [out]. Não fecha [out]: quem chamou decide quando fechar (o arquivo pelo
     * seletor do Android, o socket pela web). Lê os arquivos direto pelo Android, então funciona
     * mesmo com o Debian quebrado.
     */
    fun writeArchive(context: Context, out: OutputStream, everything: Boolean): Result {
        val rootfs = LinuxEnv(context).rootfs
        if (!Fs.isDir(File(rootfs, if (everything) "root" else "root/${LinuxEnv.WORKSPACE}").toPath())) {
            throw IOException(context.getString(R.string.backup_error_nothing))
        }
        return writeArchive(rootfs, out, everything)
    }

    internal fun writeArchive(rootfs: File, out: OutputStream, everything: Boolean): Result {
        val counting = CountingOutputStream(out)
        val gzip = GZIPOutputStream(counting, 64 * 1024)
        val tar = TarWriter(gzip, rootfs)
        val home = File(rootfs, "root").toPath()
        if (everything) {
            tar.add(home, "") { relative, name -> relative in EXCLUDED || name in REBUILT }
        } else {
            tar.add(home, LinuxEnv.WORKSPACE) { _, name -> name in REBUILT }
        }
        tar.finish()
        gzip.finish()
        counting.flush()
        return Result(counting.count, tar.unreadable)
    }

    private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        var count = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            count += len
        }
    }

    /** O tipo do backup em [uri]. */
    fun kindOf(context: Context, uri: Uri): EncryptedBackup.Kind {
        val source = context.contentResolver.openInputStream(uri)
            ?: throw IOException(context.getString(R.string.backup_error_open_backup))
        val header = ByteArray(8)
        val size = source.use { input ->
            var read = 0
            while (read < header.size) {
                val n = input.read(header, read, header.size - read)
                if (n < 0) break
                read += n
            }
            read
        }
        return EncryptedBackup.kindOf(header.copyOf(size))
    }

    /** Confere o backup completo inteiro (senha, integridade e caminhos) sem extrair nada. */
    fun validateSealed(context: Context, uri: Uri, password: String) =
        withSealed(context, uri, password) { _, archive -> validate(context, archive) }

    /** Restaura os arquivos e, só depois que tudo voltou, os ajustes e as chaves. */
    fun restoreSealed(context: Context, uri: Uri, password: String) {
        val payload = withSealed(context, uri, password) { payload, archive ->
            readArchive(context, archive)
            payload
        }
        AppSettings(context).importPreferences(payload.settings)
        val store = SecretStore(context)
        for ((name, value) in payload.secrets) store.put(name, value)
    }

    private fun <T> withSealed(
        context: Context,
        uri: Uri,
        password: String,
        block: (EncryptedBackup.Payload, InputStream) -> T,
    ): T {
        val source = context.contentResolver.openInputStream(uri)
            ?: throw IOException(context.getString(R.string.backup_error_open_backup))
        return source.buffered().use { file ->
            val sealed = try {
                SealedStream.open(file, password)
            } catch (e: SealedStream.Damaged) {
                throw IOException(context.getString(R.string.backup_error_damaged), e)
            }
            try {
                val data = DataInputStream(sealed)
                val size = data.readInt()
                if (size !in 0..MAX_PAYLOAD) throw IOException(context.getString(R.string.backup_error_invalid))
                val payload = EncryptedBackup.fromJson(ByteArray(size).also { data.readFully(it) })
                val result = block(payload, sealed)
                // O tar para no fim dele: lê o resto para o último pedaço ser conferido também.
                val rest = ByteArray(8 * 1024)
                while (sealed.read(rest) >= 0) Unit
                result
            } catch (e: IOException) {
                // O tar só vê um arquivo cortado; a causa de verdade está no fluxo.
                val cause = sealed.failure ?: e
                throw when (cause) {
                    is SealedStream.WrongPassword -> IOException(context.getString(R.string.backup_wrong_password))
                    is SealedStream.Damaged -> IOException(context.getString(R.string.backup_error_damaged), cause)
                    else -> cause
                }
            }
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
