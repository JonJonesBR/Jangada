package io.github.jonjonesbr.jangada

import android.content.Context
import java.io.File

/**
 * Conta as quedas seguidas logo depois de abrir o app. Com [LIMIT], a tela inicial dá lugar à [RecoveryActivity].
 * Fica num arquivo próprio: os ajustes podem ser justamente o que derruba o app.
 */
internal object StartupGuard {
    const val LIMIT = 2
    /** Queda antes disto conta como "ao abrir"; passar disto aberto zera a conta. */
    const val STARTUP_MS = 15_000L

    fun after(crashes: Int, upTimeMs: Long): Int = if (upTimeMs < STARTUP_MS) crashes + 1 else 0

    fun isRecovering(context: Context): Boolean = read(context) >= LIMIT

    fun onCrash(context: Context, upTimeMs: Long) = write(context, after(read(context), upTimeMs))

    fun clear(context: Context) {
        file(context).delete()
    }

    private fun read(context: Context): Int =
        runCatching { file(context).takeIf { it.isFile }?.readText()?.trim()?.toInt() }.getOrNull() ?: 0

    private fun write(context: Context, crashes: Int) {
        if (crashes == 0) clear(context) else runCatching { file(context).writeText(crashes.toString()) }
    }

    internal fun file(context: Context) = File(context.filesDir, "startup_crashes.txt")
}
