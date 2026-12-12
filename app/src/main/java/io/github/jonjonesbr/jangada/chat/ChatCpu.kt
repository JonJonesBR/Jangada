package io.github.jonjonesbr.jangada.chat

/**
 * O chat precisa do processador acordado mesmo com a tela apagada: turno em andamento, tarefa em
 * segundo plano, subagente rodando, vigia do agy ou despertar agendado. Um chat só aberto,
 * esperando o usuário, não precisa.
 */
internal fun chatNeedsCpu(
    running: Boolean,
    busy: Boolean,
    backgroundCount: Int,
    runningChildren: Int,
    watching: Boolean,
    awakeScheduled: Boolean,
): Boolean = running &&
    (busy || backgroundCount > 0 || runningChildren > 0 || watching || awakeScheduled)
