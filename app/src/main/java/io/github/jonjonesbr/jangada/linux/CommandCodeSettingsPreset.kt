package io.github.jonjonesbr.jangada.linux

import android.util.Log
import io.github.jonjonesbr.jangada.chat.CommandCodeEconomy
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Aplica, só quando a pessoa pedir explicitamente nas Configurações, os ajustes recomendados que
 * faltarem em `/root/.commandcode/settings.json`:
 * - `autoCompact.default = 256000`
 * - `subagentMaxTurns = 25`
 * - `featureModels.{subagents,compaction,titleGeneration,tasteLearning}`
 *
 * Nunca sobrescreve chaves já definidas pelo usuário, nunca roda em silêncio e nunca segue links
 * simbólicos em nenhum componente do caminho.
 */
object CommandCodeSettingsPreset {
    /** Caminho relativo à home do root. */
    const val FILE = ".commandcode/settings.json"

    /** Caminho como o Command Code o vê dentro do Debian. */
    const val GUEST = "/root/$FILE"

    private const val TAG = "CommandCodePreset"
    private const val MAX_BYTES = 1024L * 1024L
    private val NOFOLLOW = LinkOption.NOFOLLOW_LINKS

    /** Chaves auxiliares de `featureModels` preenchidas apenas quando ausentes. */
    val HELPER_FEATURE_KEYS = listOf("subagents", "compaction", "titleGeneration", "tasteLearning")

    enum class Status {
        APPLIED,
        ALREADY_CONFIGURED,
        INVALID_JSON,
        FAILED,
    }

    sealed class MergeOutcome {
        data class Updated(val json: String, val addedKeys: List<String>) : MergeOutcome()
        data object AlreadyConfigured : MergeOutcome()
        data object InvalidJson : MergeOutcome()
    }

    /**
     * Mescla apenas as chaves ausentes no JSON [existingJson]. Qualquer valor já definido pelo
     * usuário (inclusive em `autoCompact`, `subagentMaxTurns` ou `featureModels`) permanece intacto.
     */
    fun mergeMissing(existingJson: String?, helperModel: String): MergeOutcome {
        val root = if (existingJson.isNullOrBlank()) {
            JSONObject()
        } else {
            try {
                JSONObject(existingJson)
            } catch (_: JSONException) {
                return MergeOutcome.InvalidJson
            }
        }
        val added = ArrayList<String>()

        if (!root.has("autoCompact")) {
            root.put("autoCompact", JSONObject().put("default", CommandCodeEconomy.COMPACT_TOKENS))
            added += "autoCompact.default"
        } else {
            val autoCompact = root.optJSONObject("autoCompact")
            if (autoCompact != null && !autoCompact.has("default")) {
                autoCompact.put("default", CommandCodeEconomy.COMPACT_TOKENS)
                added += "autoCompact.default"
            }
        }

        if (!root.has("subagentMaxTurns")) {
            root.put("subagentMaxTurns", CommandCodeEconomy.SUBAGENT_MAX_TURNS)
            added += "subagentMaxTurns"
        }

        if (!root.has("featureModels")) {
            val fm = JSONObject()
            for (key in HELPER_FEATURE_KEYS) {
                fm.put(key, helperModel)
                added += "featureModels.$key"
            }
            root.put("featureModels", fm)
        } else {
            val fm = root.optJSONObject("featureModels")
            if (fm != null) {
                for (key in HELPER_FEATURE_KEYS) {
                    if (!fm.has(key)) {
                        fm.put(key, helperModel)
                        added += "featureModels.$key"
                    }
                }
            }
        }

        if (added.isEmpty()) return MergeOutcome.AlreadyConfigured
        return MergeOutcome.Updated(root.toString(2) + "\n", added)
    }

    /** Aplica o preset no Debian de [linux], retornando o resultado da operação. */
    fun apply(linux: LinuxEnv, helperModel: String = CommandCodeEconomy.DEFAULT_HELPER_MODEL): Status {
        if (!runCatching { linux.isReady }.getOrDefault(false)) return Status.FAILED
        return runCatching { apply(linux.rootfs.toPath(), helperModel) }
            .onFailure { Log.w(TAG, "preset do Command Code não foi aplicado: ${it.message}") }
            .getOrDefault(Status.FAILED)
    }

    /**
     * Versão testável sobre um rootfs qualquer: cria `.commandcode` se faltar (nunca `/root`),
     * recusa links simbólicos e arquivos maiores que 1 MB, e grava de forma atômica em modo 600.
     */
    internal fun apply(root: Path, helperModel: String = CommandCodeEconomy.DEFAULT_HELPER_MODEL): Status {
        if (!Files.isDirectory(root, NOFOLLOW)) return Status.FAILED
        val home = root.resolve("root")
        if (!Files.isDirectory(home, NOFOLLOW)) return Status.FAILED
        val file = home.resolve(FILE)
        if (!parentsAreReal(root, file)) return Status.FAILED
        if (Files.exists(file, NOFOLLOW) && !Files.isRegularFile(file, NOFOLLOW)) return Status.FAILED

        val existing: String? = if (Files.isRegularFile(file, NOFOLLOW)) {
            try {
                if (Files.size(file) > MAX_BYTES) return Status.FAILED
                String(Files.readAllBytes(file), StandardCharsets.UTF_8)
            } catch (_: IOException) {
                return Status.FAILED
            }
        } else {
            null
        }

        val updated = when (val outcome = mergeMissing(existing, helperModel)) {
            is MergeOutcome.Updated -> outcome.json
            MergeOutcome.AlreadyConfigured -> return Status.ALREADY_CONFIGURED
            MergeOutcome.InvalidJson -> return Status.INVALID_JSON
        }

        return try {
            if (!makeParents(root, file)) return Status.FAILED
            writeAtomic(file, updated.toByteArray(StandardCharsets.UTF_8))
            Status.APPLIED
        } catch (_: IOException) {
            Status.FAILED
        }
    }

    private fun makeParents(root: Path, file: Path): Boolean {
        val home = root.resolve("root")
        val missing = ArrayList<Path>()
        var dir: Path? = file.parent
        while (dir != null && dir != home) {
            if (Files.isSymbolicLink(dir)) return false
            if (!Files.isDirectory(dir, NOFOLLOW)) {
                if (Files.exists(dir, NOFOLLOW)) return false
                missing.add(dir)
            }
            dir = dir.parent
        }
        if (dir != home) return false
        for (d in missing.asReversed()) {
            Files.createDirectory(d)
            Fs.setMode(d, "700".toInt(8))
        }
        return true
    }

    private fun writeAtomic(file: Path, content: ByteArray) {
        val temp = Files.createTempFile(file.parent, ".jangada-", ".tmp")
        try {
            Files.write(temp, content)
            Fs.setMode(temp, "600".toInt(8))
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun parentsAreReal(root: Path, file: Path): Boolean {
        var dir: Path? = file.parent
        while (dir != null && dir != root) {
            if (Files.isSymbolicLink(dir)) return false
            dir = dir.parent
        }
        return true
    }
}
