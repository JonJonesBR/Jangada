package io.github.jonjonesbr.jangada

import android.content.Context

/**
 * O que estava aberto quando o serviço foi ao primeiro plano. O Android pode matar o processo sem
 * chamar `onDestroy`; o marcador que fica no disco é o que a próxima abertura da Home usa para
 * avisar (ver [HomeActivity.showKillNotice]).
 */
internal object WorkMarker {
    private const val PREFS = "work_marker"
    private const val KEY = "summary"
    private const val NOTICE = "notice"

    // Gravações com commit(): o valor existe para sobreviver a um kill, então precisa estar no disco
    // antes de a chamada voltar (são raras e pequenas).
    fun save(context: Context, summary: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, summary).commit()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).commit()
    }

    /**
     * Chamado na largada do processo ([JangadaApp]): um marcador que sobrou do processo anterior só
     * existe se ele não saiu limpo. Vira aviso e sai do disco, para a Home não o tratar como vivo.
     */
    fun capturePrevious(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val summary = prefs.getString(KEY, null) ?: return
        // O mais novo vence: uma morte com trabalho aberto é mais relevante que um aviso antigo.
        prefs.edit().remove(KEY).putString(NOTICE, summary).commit()
    }

    /** Lê e apaga o aviso da execução anterior: aparece uma vez só. */
    fun takeNotice(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val summary = prefs.getString(NOTICE, null) ?: return null
        prefs.edit().remove(NOTICE).commit()
        return summary
    }

    /** Indica se há trabalho interrompido registrado (usado no BootReceiver sem consumir o aviso). */
    fun hasInterruptedWork(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return !prefs.getString(KEY, null).isNullOrBlank() || !prefs.getString(NOTICE, null).isNullOrBlank()
    }
}
