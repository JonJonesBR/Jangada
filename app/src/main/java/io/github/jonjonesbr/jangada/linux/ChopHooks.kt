package io.github.jonjonesbr.jangada.linux

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Registra o compressor `chop` nos agentes que o suportam nativamente (Claude Code e Codex)
 * quando `/root/.local/bin/chop` e a pasta do agente existem. Nunca sobrescreve configurações do
 * usuário, atualiza só comandos padrão antigos, ignora JSON inválido e nunca segue symlinks.
 */
object ChopHooks {
    const val CHOP_FILE = ".local/bin/chop"
    const val CLAUDE_DIR = ".claude"
    const val CLAUDE_SETTINGS = ".claude/settings.json"
    private const val OLD_CLAUDE = "\"/root/.local/bin/chop\" hook"
    const val CODEX_DIR = ".codex"
    const val CODEX_HOOKS = ".codex/hooks.json"
    private const val OLD_CODEX = "$OLD_CLAUDE --codex"
    private const val SCRIPT = "/usr/local/lib/jangada/agy-chop-hook.mjs"
    const val CLAUDE_COMMAND =
        "if command -v node >/dev/null && test -r $SCRIPT; then node $SCRIPT --native; else $OLD_CLAUDE; fi"
    const val CODEX_COMMAND =
        "if command -v node >/dev/null && test -r $SCRIPT; then node $SCRIPT --native --codex; else $OLD_CODEX; fi"

    private val NOFOLLOW = LinkOption.NOFOLLOW_LINKS

    /** Registra o `chop` em todos os agentes instalados que têm suporte nativo. */
    internal fun ensureAll(root: Path) {
        ensureClaude(root)
        ensureCodex(root)
    }

    /** Registra o hook PreToolUse do `chop` em `~/.claude/settings.json`. */
    internal fun ensureClaude(root: Path): Path? =
        ensureSettingsHook(root, CLAUDE_DIR, CLAUDE_SETTINGS, matcher = "Bash", command = CLAUDE_COMMAND)

    /**
     * Registra o hook PreToolUse do `chop` em `~/.codex/hooks.json`. O Codex só o roda depois que a
     * pessoa o aprova em `/hooks`, e pede de novo se a definição mudar: por isso o comando é fixo.
     */
    internal fun ensureCodex(root: Path): Path? =
        ensureSettingsHook(root, CODEX_DIR, CODEX_HOOKS, matcher = "^Bash$", command = CODEX_COMMAND)

    internal fun ensureRealSubdir(home: Path, relative: String): Path? {
        var dir = home
        for (part in relative.split('/')) {
            dir = dir.resolve(part)
            if (Files.isSymbolicLink(dir)) return null
            if (!Files.exists(dir, NOFOLLOW)) {
                try {
                    Files.createDirectory(dir)
                } catch (_: IOException) {
                    if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir, NOFOLLOW)) return null
                }
            } else if (!Files.isDirectory(dir, NOFOLLOW)) {
                return null
            }
        }
        return dir
    }

    private fun ensureSettingsHook(
        root: Path,
        dirRel: String,
        fileRel: String,
        matcher: String,
        command: String,
    ): Path? {
        val home = validHomeWithChop(root) ?: return null
        val configDir = home.resolve(dirRel)
        if (!isRealDir(home, configDir)) return null
        val settingsFile = home.resolve(fileRel)
        val json = readJson(settingsFile) ?: return null

        val hooks = json.optJSONObject("hooks") ?: JSONObject().also { json.put("hooks", it) }
        val pre = hooks.optJSONArray("PreToolUse") ?: JSONArray().also { hooks.put("PreToolUse", it) }
        val existing = findChopHook(pre)
        if (existing != null) {
            val old = if (command == CODEX_COMMAND) OLD_CODEX else OLD_CLAUDE
            if (existing.optString("command") != old) return settingsFile
            existing.put("command", command)
        } else {
            pre.put(
                JSONObject()
                    .put("matcher", matcher)
                    .put(
                        "hooks",
                        JSONArray().put(
                            JSONObject()
                                .put("type", "command")
                                .put("command", command),
                        ),
                    ),
            )
        }
        val bytes = (json.toString(2) + "\n").toByteArray(StandardCharsets.UTF_8)
        writeAtomic(configDir, settingsFile, bytes)
        return settingsFile
    }

    private fun findChopHook(pre: JSONArray): JSONObject? {
        for (i in 0 until pre.length()) {
            val group = pre.optJSONObject(i) ?: continue
            val handlers = group.optJSONArray("hooks") ?: continue
            for (j in 0 until handlers.length()) {
                val cmd = handlers.optJSONObject(j)?.optString("command", "").orEmpty()
                if (cmd.contains("chop")) return handlers.optJSONObject(j)
            }
        }
        return null
    }

    internal fun validHomeWithChop(root: Path): Path? {
        if (!Files.isDirectory(root, NOFOLLOW)) return null
        val home = root.resolve("root")
        if (!Files.isDirectory(home, NOFOLLOW)) return null
        if (!isRealFile(home, home.resolve(CHOP_FILE))) return null
        return home
    }

    internal fun readJson(file: Path): JSONObject? {
        if (!Files.exists(file, NOFOLLOW)) return JSONObject()
        if (!Files.isRegularFile(file, NOFOLLOW)) return null
        val raw = try {
            String(Files.readAllBytes(file), StandardCharsets.UTF_8)
        } catch (_: IOException) {
            return null
        }
        if (raw.isBlank()) return JSONObject()
        return try {
            JSONObject(raw)
        } catch (_: JSONException) {
            null
        }
    }

    internal fun isRealFile(home: Path, target: Path): Boolean {
        if (Files.isSymbolicLink(target) || !Files.isRegularFile(target, NOFOLLOW)) return false
        return ancestorsAreRealDirs(home, target.parent)
    }

    internal fun isRealDir(home: Path, target: Path): Boolean {
        if (Files.isSymbolicLink(target) || !Files.isDirectory(target, NOFOLLOW)) return false
        return ancestorsAreRealDirs(home, target.parent)
    }

    internal fun ancestorsAreRealDirs(home: Path, start: Path?): Boolean {
        var dir: Path? = start
        while (dir != null && dir != home) {
            if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir, NOFOLLOW)) return false
            dir = dir.parent
        }
        return dir == home
    }

    internal fun writeAtomic(dir: Path, target: Path, bytes: ByteArray) {
        val tmp = Files.createTempFile(dir, ".jangada-", ".tmp")
        try {
            Files.write(tmp, bytes)
            Fs.setMode(tmp, "600".toInt(8))
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(tmp)
        }
    }
}
