package io.github.jonjonesbr.jangada.linux

import android.content.Context
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.R

/**
 * O projeto da primeira conversa. Quem abre um agente sem nunca ter escolhido pasta começaria na pasta
 * geral, onde não há "Voltar a um ponto"; em vez disso, começa num projeto com nome pronto.
 */
internal object FirstProject {
    /** Só quando a pessoa ainda não conversou em pasta nenhuma e não tem projetos. */
    fun isNeeded(folderChosen: Boolean, folders: List<Workspace.Folder>?): Boolean = !folderChosen && folders?.isEmpty() == true

    /** A pasta da primeira conversa, criada se preciso; null = a de sempre. Fora da thread principal. */
    fun folderIfNeeded(context: Context, linux: LinuxEnv): String? =
        if (isNeeded(AppSettings(context).chatFolderChosen, Workspace.listOrNull(linux))) open(context, linux) else null

    /** Cria o projeto (com git) ou volta ao que já existe com esse nome. Fora da thread principal. */
    fun open(context: Context, linux: LinuxEnv): String? {
        val name = context.getString(R.string.first_project_name)
        return when (val made = Projects.create(linux, name, gitInit = true)) {
            is Projects.Result.Created -> made.folder
            Projects.Result.Exists -> Workspace.existing(linux.rootfs, name).ifEmpty { null }
            Projects.Result.Failed -> null
        }
    }
}
