package io.github.jonjonesbr.jangada

import android.app.Application
import android.app.LocaleManager
import android.content.res.Resources
import android.os.Build
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.Locale

/**
 * Guarda o motivo quando o app fecha sozinho. Na próxima abertura, a tela
 * inicial mostra os detalhes para copiar e mandar (facilita achar o erro).
 */
class JangadaApp : Application() {

    override fun onCreate() {
        super.onCreate()
        val startedAt = SystemClock.elapsedRealtime()
        // Antes de tudo: uma queda já nas linhas seguintes também conta.
        watchCrashes(startedAt)
        if (!StartupGuard.isRecovering(this)) {
            applySavedLanguage()
            // Aberto por tempo suficiente: a próxima queda não é "ao abrir".
            Handler(Looper.getMainLooper()).postDelayed({ StartupGuard.clear(this) }, StartupGuard.STARTUP_MS)
        }
        // Processo novo: se o anterior morreu com trabalho aberto, o aviso fica para a Home.
        WorkMarker.capturePrevious(this)
    }

    private fun watchCrashes(startedAt: Long) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { StartupGuard.onCrash(this, SystemClock.elapsedRealtime() - startedAt) }
            runCatching {
                val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }
                val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
                crashFile(this).writeText(
                    "Jangada $version · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
                        "${Build.MANUFACTURER} ${Build.MODEL}\nThread: ${thread.name}\n\n$trace",
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun applySavedLanguage() {
        val tag = AppSettings(this).appLanguage
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val list = if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
            runCatching { getSystemService(LocaleManager::class.java)?.applicationLocales = list }
        }
        applyDefaultLocale(tag)
    }

    companion object {
        /**
         * Antes do Android 13 a língua escolhida no app só vale para os recursos das telas. O que não vem
         * dos recursos (descrição dos agentes, andamento das instalações, datas) usa o padrão do processo.
         */
        fun applyDefaultLocale(tag: String) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            val locale = if (tag.isEmpty()) Resources.getSystem().configuration.locales[0] else Locale.forLanguageTag(tag)
            if (locale != null && locale != Locale.getDefault()) Locale.setDefault(locale)
        }

        // A Home apaga o arquivo após ler. Só a prévia fica disponível durante esta execução.
        internal var lastCrashPreview: String? = null

        fun crashFile(app: android.content.Context) = File(app.filesDir, "last_crash.txt")
    }
}
