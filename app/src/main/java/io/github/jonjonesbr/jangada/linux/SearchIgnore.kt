package io.github.jonjonesbr.jangada.linux

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Cria um ignore global do ripgrep (`rg`) em `/root/.config/jangada/` para evitar que agentes
 * leiam arquivos "esponja" de tokens (lockfiles, saídas de build, bundles minificados e logs)
 * mesmo em projetos sem `.ignore` próprio. Nunca sobrescreve arquivos editados pelo usuário nem
 * segue links simbólicos.
 */
object SearchIgnore {
    const val CONFIG_DIR = ".config/jangada"
    const val IGNORE_FILE = ".config/jangada/ignore"
    const val RIPGREPRC_FILE = ".config/jangada/ripgreprc"
    const val GUEST_IGNORE = "/root/$IGNORE_FILE"
    const val GUEST_RIPGREPRC = "/root/$RIPGREPRC_FILE"

    private val NOFOLLOW = LinkOption.NOFOLLOW_LINKS

    internal val DEFAULT_IGNORE: String = """
        # Gerado pelo Jangada (edite à vontade; o app não sobrescreve este arquivo).
        # Evita gastar contexto com lockfiles, build, logs e arquivos minificados nas buscas do rg.
        package-lock.json
        pnpm-lock.yaml
        yarn.lock
        bun.lock
        bun.lockb
        Cargo.lock
        composer.lock
        Gemfile.lock
        poetry.lock
        uv.lock
        *.min.js
        *.min.css
        *.map
        *.log
        node_modules/
        dist/
        build/
        .next/
        .nuxt/
        target/
    """.trimIndent() + "\n"

    internal val DEFAULT_RIPGREPRC: String =
        "# Gerado pelo Jangada (edite à vontade; o app não sobrescreve este arquivo).\n" +
            "--ignore-file=$GUEST_IGNORE\n"

    /**
     * Garante `/root/.config/jangada/ignore` e `/root/.config/jangada/ripgreprc` no [root].
     * Devolve true quando ambos existem como arquivos reais ao fim da chamada.
     */
    internal fun ensure(root: Path): Boolean {
        if (!Files.isDirectory(root, NOFOLLOW)) return false
        val home = root.resolve("root")
        if (!Files.isDirectory(home, NOFOLLOW)) return false
        val dir = ChopHooks.ensureRealSubdir(home, CONFIG_DIR) ?: return false
        val ignoreOk = ensureFile(dir, home.resolve(IGNORE_FILE), DEFAULT_IGNORE)
        val rcOk = ensureFile(dir, home.resolve(RIPGREPRC_FILE), DEFAULT_RIPGREPRC)
        return ignoreOk && rcOk
    }

    private fun ensureFile(dir: Path, file: Path, defaultContent: String): Boolean {
        if (Files.isSymbolicLink(file)) return false
        if (Files.exists(file, NOFOLLOW)) return Files.isRegularFile(file, NOFOLLOW)
        ChopHooks.writeAtomic(dir, file, defaultContent.toByteArray(StandardCharsets.UTF_8))
        return true
    }
}
