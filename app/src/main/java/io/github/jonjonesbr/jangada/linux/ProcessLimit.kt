package io.github.jonjonesbr.jangada.linux

import java.io.File

/**
 * Limite de processos filhos do Android: do 12 em diante, o sistema encerra (código 137) processos
 * abertos pelos apps quando eles passam de [MAX] no aparelho inteiro. Agentes, servidores e
 * navegadores rodando no Debian contam. Regras puras; a tela fica em ProcessLimitCard.
 */
object ProcessLimit {
    const val MAX = 32

    /** A partir daqui, o limite está perto (outros apps também gastam a conta). */
    private const val NEAR = 24

    /** Como o usuário tira o limite, conforme a versão do Android. */
    enum class Fix { NONE, ADB_12, ADB_13, DEVELOPER_OPTION }

    fun fix(sdk: Int): Fix = when {
        sdk < 31 -> Fix.NONE
        sdk == 31 -> Fix.ADB_12
        sdk < 34 -> Fix.ADB_13
        else -> Fix.DEVELOPER_OPTION
    }

    fun near(count: Int): Boolean = count >= NEAR

    /** Comando para o computador (null quando a opção existe na tela do Android ou não há limite). */
    fun adbCommand(fix: Fix): String? = when (fix) {
        Fix.ADB_12 -> "adb shell \"device_config set_sync_disabled_for_tests persistent; " +
            "device_config put activity_manager max_phantom_processes 2147483647\""
        Fix.ADB_13 -> "adb shell settings put global settings_enable_monitor_phantom_procs false"
        Fix.NONE, Fix.DEVELOPER_OPTION -> null
    }

    /**
     * Processos abertos pelo app agora, sem contar o próprio app ([selfPid]). O Android só deixa ver em
     * /proc os processos do próprio app. Null se não deu para ler. Fora da thread principal.
     */
    fun count(selfPid: Int, proc: File = File("/proc")): Int? {
        val pids = proc.list()?.mapNotNull { it.toIntOrNull() } ?: return null
        return pids.count { it != selfPid }
    }
}
