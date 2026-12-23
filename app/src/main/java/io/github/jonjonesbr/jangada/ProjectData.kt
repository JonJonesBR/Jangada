package io.github.jonjonesbr.jangada

import android.content.Context
import io.github.jonjonesbr.jangada.chat.ChatDrafts
import io.github.jonjonesbr.jangada.service.ScheduleHost

/** O que o app guarda de um projeto fora da pasta dele: rascunhos, ajustes e tarefas agendadas. */
object ProjectData {

    /** Projeto renomeado, no celular ou no painel do computador. */
    fun moved(context: Context, old: String, new: String) {
        ChatDrafts(context).moveFolder(old, new)
        AppSettings(context).moveFolder(old, new)
    }

    /** Projeto excluído, no celular ou no painel do computador. */
    fun removed(context: Context, folder: String) {
        ChatDrafts(context).removeFolder(folder)
        AppSettings(context).forgetFolder(folder)
        // As tarefas da pasta foram desligadas: o alarme passa para a próxima que sobrou.
        ScheduleHost.arm(context)
    }
}
