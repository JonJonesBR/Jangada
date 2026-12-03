package io.github.jonjonesbr.jangada

import android.content.Context
import android.content.SharedPreferences

/**
 * Preferências dos agentes (arquivo "agents"). A tela inicial grava os comandos
 * instalados e a ShareActivity lê; o nome do arquivo e das chaves não podem mudar.
 */
object AgentPrefs {
    /** Nome do arquivo de preferências. */
    private const val FILE = "agents"
    /** Chave dos comandos instalados. */
    private const val KEY_INSTALLED = "installed_commands"
    /** Versão e tamanho de cada agente da última consulta ao Debian ("comando=valor"). */
    private const val KEY_VERSIONS = "installed_versions"
    private const val KEY_SIZES = "installed_sizes"
    /** Quando (epoch ms) versões e tamanhos foram consultados por último. */
    private const val KEY_PROBED_AT = "installed_probed_at"

    /** Arquivo com as demais preferências dos agentes (ex.: quando cada um foi atualizado). */
    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Comandos instalados, ou null se a lista nunca foi gravada. */
    fun installedCommands(context: Context): Set<String>? =
        prefs(context).getStringSet(KEY_INSTALLED, null)?.toSet()

    /** Guarda os comandos instalados, para o compartilhar filtrar sem precisar do Debian. */
    fun saveInstalledCommands(context: Context, commands: Set<String>) {
        prefs(context).edit().putStringSet(KEY_INSTALLED, HashSet(commands)).apply()
    }

    /** Versões guardadas na última consulta (comando -> versão). */
    fun installedVersions(context: Context): Map<String, String> =
        pairs(prefs(context).getStringSet(KEY_VERSIONS, null)).toMap()

    internal fun invalidateInstalledVersion(context: Context, command: String) {
        val prefs = prefs(context)
        val versions = prefs.getStringSet(KEY_VERSIONS, null).orEmpty()
        prefs.edit()
            .putStringSet(KEY_VERSIONS, versions.filterNot { it.substringBefore('=') == command }.toSet())
            .remove(KEY_PROBED_AT)
            .apply()
    }

    /** Tamanhos guardados na última consulta (comando -> KB). */
    fun installedSizes(context: Context): Map<String, Long> =
        pairs(prefs(context).getStringSet(KEY_SIZES, null))
            .mapNotNull { (command, kb) -> kb.toLongOrNull()?.let { command to it } }
            .toMap()

    /** Quando versões e tamanhos foram consultados por último (0 = nunca). */
    fun probedAt(context: Context): Long = prefs(context).getLong(KEY_PROBED_AT, 0)

    /** Guarda versões e tamanhos da rodada e anota o horário da consulta. */
    fun saveProbe(context: Context, versions: Map<String, String>, sizes: Map<String, Long>, at: Long) {
        prefs(context).edit()
            .putStringSet(KEY_VERSIONS, versions.map { (command, value) -> "$command=$value" }.toHashSet())
            .putStringSet(KEY_SIZES, sizes.map { (command, kb) -> "$command=$kb" }.toHashSet())
            .putLong(KEY_PROBED_AT, at)
            .apply()
    }

    /** "comando=valor" -> pares; valor com "=" continua inteiro depois do primeiro. */
    private fun pairs(values: Set<String>?): List<Pair<String, String>> =
        values.orEmpty()
            .filter { it.contains('=') }
            .map { it.substringBefore('=') to it.substringAfter('=') }
}
