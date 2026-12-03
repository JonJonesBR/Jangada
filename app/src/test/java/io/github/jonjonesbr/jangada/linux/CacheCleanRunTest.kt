package io.github.jonjonesbr.jangada.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Roda o CACHE_CLEAN_SCRIPT de verdade com bash, numa pasta temporária no lugar de /root, /tmp e
 * /var/cache, e confere o que sobra. O script do app não muda: o teste troca os caminhos no texto e se
 * recusa a rodar se sobrar algum caminho absoluto de verdade (para nunca apagar nada fora da pasta).
 */
class CacheCleanRunTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var base: File

    private fun bash(script: String, path: String? = null): Pair<Int, String> {
        val builder = ProcessBuilder("/bin/bash", "-c", script).redirectErrorStream(true)
        builder.environment()["HOME"] = File(base, "home").absolutePath
        if (path != null) builder.environment()["PATH"] = path + ":" + System.getenv("PATH")
        val process = builder.start()
        val out = process.inputStream.bufferedReader().readText()
        assertTrue("bash não terminou", process.waitFor(60, TimeUnit.SECONDS))
        return process.exitValue() to out
    }

    /** O script com os caminhos trocados para dentro de [base]. */
    private fun sandboxed(): String {
        // Marcadores primeiro: a pasta temporária pode estar ela mesma em /tmp.
        val marked = CACHE_CLEAN_SCRIPT
            .replace("/etc/profile", "/dev/null")
            .replace("~/.profile", "/dev/null")
            .replace("~/.bashrc", "/dev/null")
            .replace("apt-get clean", "true")
            .replace("/root/", "\u0001R/")
            .replace("/tmp", "\u0001T")
            .replace("/var/cache", "\u0001V")
        // Nenhum caminho de verdade pode sobrar (o /proc só é lido, e /dev/null é inofensivo).
        for (real in listOf("/root", "/tmp", "/var/", "/etc/", "~/")) {
            assertFalse("o script ainda usa $real fora da pasta do teste", marked.contains(real))
        }
        // O cwd é a pasta do teste: um caminho relativo que sobra (ex.: nome com quebra de linha) cai aqui.
        return "cd '${base.absolutePath}' || exit 1\n" + marked
            .replace("\u0001R/", "${base.absolutePath}/root/")
            .replace("\u0001T", "${base.absolutePath}/tmp")
            .replace("\u0001V", "${base.absolutePath}/var/cache")
    }

    @Test
    fun limpezaApagaSoOQueDeve() {
        assumeTrue(File("/bin/bash").canExecute())
        base = tmp.newFolder("rootfs")
        // Monta o Debian de mentira com o próprio bash (touch -h muda a data de links sem seguir).
        val (setupCode, setupOut) = bash(
            """
            set -e
            cd '${base.absolutePath}'
            mkdir -p home root/.npm/_cacache root/.npm/_npx root/.cache/pip root/.cache/ms-playwright \
              root/projetos/app root/.cache/chromium-headless/scoped_dir1 root/.cache/chromium-headless/scoped_dir2 \
              tmp/velho tmp/novo tmp/misto 'tmp/com espaço' tmp/.X11-unix tmp/claude-0/proj/sessao-velha \
              tmp/claude-0/proj/sessao-nova var/cache/apt/archives fora bin root/.local/share/claude/versions \
              root/.local/bin tmp/opencode/velho-x tmp/opencode/novo-x tmp/commandcode-0/proj/sessao-velha \
              tmp/commandcode-0/proj/sessao-nova \
              root/.codex/packages/standalone/releases/0.171.0-aarch64-unknown-linux-musl \
              root/.codex/packages/standalone/releases/0.172.0-aarch64-unknown-linux-musl \
              root/.codex/packages/standalone/releases/0.173.0-aarch64-unknown-linux-musl
            head -c 20000 /dev/zero > root/.npm/_cacache/blob
            echo x > root/.npm/_npx/pacote
            echo x > root/.cache/pip/whl
            echo x > root/.cache/ms-playwright/chromium
            echo x > root/projetos/app/codigo.kt
            echo x > root/.cache/chromium-headless/scoped_dir1/perfil
            echo x > root/.cache/chromium-headless/scoped_dir2/perfil
            echo x > tmp/velho/a
            echo x > tmp/novo/a
            echo x > tmp/misto/velho
            echo x > tmp/misto/novo
            echo x > 'tmp/com espaço/a'
            echo x > tmp/.X11-unix/X0
            echo x > tmp/claude-0/proj/sessao-velha/saida
            echo x > tmp/claude-0/proj/sessao-nova/saida
            echo x > fora/importante
            ln -s '${base.absolutePath}/fora' tmp/link-para-fora
            echo x > tmp/opencode/velho-x/a
            echo x > tmp/opencode/novo-x/a
            echo x > tmp/opencode/solto-velho
            echo x > tmp/commandcode-0/proj/sessao-velha/saida
            echo x > tmp/commandcode-0/proj/sessao-nova/saida
            # Nome com quebra de linha: o segundo pedaço ("protegido") é relativo e não pode virar alvo.
            mkdir -p "$(printf 'tmp/opencode/x\nprotegido')" protegido
            echo x > "$(printf 'tmp/opencode/x\nprotegido')/a"
            echo x > protegido/keep
            echo x > tmp/.velho-00000000.so
            echo x > tmp/.novo-00000000.so
            echo x > tmp/naovisivel.so
            ln -s '${base.absolutePath}/fora/importante' tmp/.link.so
            for v in 1.0.0 2.0.1 3.0.0; do echo x > root/.local/share/claude/versions/${'$'}v; chmod +x root/.local/share/claude/versions/${'$'}v; done
            ln -s '${base.absolutePath}/root/.local/share/claude/versions/2.0.1' root/.local/bin/claude
            for v in 0.171.0 0.172.0 0.173.0; do echo x > root/.codex/packages/standalone/releases/${'$'}v-aarch64-unknown-linux-musl/codex; done
            ln -s '${base.absolutePath}/root/.codex/packages/standalone/releases/0.172.0-aarch64-unknown-linux-musl' root/.codex/packages/standalone/current
            antigo='10 days ago'
            touch -d '2 hours ago' root/.cache/chromium-headless/scoped_dir1/perfil root/.cache/chromium-headless/scoped_dir1
            touch -d '2 hours ago' tmp/.velho-00000000.so tmp/naovisivel.so
            for p in tmp/velho/a tmp/velho tmp/misto/velho 'tmp/com espaço/a' 'tmp/com espaço' tmp/.X11-unix/X0 tmp/.X11-unix \
              tmp/claude-0/proj/sessao-velha/saida tmp/claude-0/proj/sessao-velha root/projetos/app/codigo.kt fora/importante \
              tmp/opencode/velho-x/a tmp/opencode/velho-x tmp/opencode/solto-velho \
              tmp/commandcode-0/proj/sessao-velha/saida tmp/commandcode-0/proj/sessao-velha; do
              touch -d "${'$'}antigo" "${'$'}p"
            done
            touch -h -d "${'$'}antigo" tmp/link-para-fora tmp/.link.so
            touch -d "${'$'}antigo" "$(printf 'tmp/opencode/x\nprotegido')/a" "$(printf 'tmp/opencode/x\nprotegido')" protegido/keep protegido
            """.trimIndent(),
        )
        assertEquals(setupOut, 0, setupCode)

        val (code, out) = bash(sandboxed(), path = File(base, "bin").absolutePath)
        assertEquals(out, 0, code)

        fun exists(path: String) = File(base, path).let { it.exists() || java.nio.file.Files.isSymbolicLink(it.toPath()) }
        // Caches de download e o que está parado: saem.
        for (gone in listOf(
            "root/.npm/_cacache", "root/.cache/pip", "root/.cache/chromium-headless/scoped_dir1",
            "tmp/velho", "tmp/com espaço", "tmp/claude-0/proj/sessao-velha", "tmp/link-para-fora",
            "root/.local/share/claude/versions/1.0.0",
            // Pastas de agente: a unidade velha sai; o item solto de opencode (1 nível) também.
            "tmp/opencode/velho-x", "tmp/opencode/solto-velho", "tmp/commandcode-0/proj/sessao-velha",
            "tmp/opencode/x\nprotegido",
            // .so oculto de mais de 60 min sem processo mapeando; Codex: versão antiga.
            "tmp/.velho-00000000.so",
            "root/.codex/packages/standalone/releases/0.171.0-aarch64-unknown-linux-musl",
        )) assertFalse("devia apagar $gone", exists(gone))
        // O que alguém usa, ou não volta sozinho: fica (projeto antigo, alvo do link, versão atual e a mais nova).
        for (kept in listOf(
            "root/.npm/_npx/pacote", "root/.cache/ms-playwright/chromium", "root/projetos/app/codigo.kt",
            "root/.cache/chromium-headless/scoped_dir2/perfil", "tmp/novo/a", "tmp/misto/velho", "tmp/misto/novo",
            "tmp/.X11-unix/X0", "tmp/claude-0", "tmp/claude-0/proj/sessao-nova/saida", "fora/importante",
            "root/.local/share/claude/versions/2.0.1", "root/.local/share/claude/versions/3.0.0",
            "root/.local/bin/claude",
            // Pastas de agente: a própria pasta e a unidade recente ficam.
            "tmp/opencode", "tmp/opencode/novo-x/a", "tmp/commandcode-0", "tmp/commandcode-0/proj", "protegido/keep",
            "tmp/commandcode-0/proj/sessao-nova/saida",
            // .so recente, .so não oculto (regra do 7 dias) e link .so: ficam.
            "tmp/.novo-00000000.so", "tmp/naovisivel.so", "tmp/.link.so",
            // Codex: a em uso (link current), a mais nova, e o próprio link.
            "root/.codex/packages/standalone/releases/0.172.0-aarch64-unknown-linux-musl",
            "root/.codex/packages/standalone/releases/0.173.0-aarch64-unknown-linux-musl",
            "root/.codex/packages/standalone/current",
        )) assertTrue("não devia apagar $kept", exists(kept))
        // Quanto liberou: o cache de 20 kB entra na conta.
        val freed = out.lineSequence().firstOrNull { it.startsWith(CACHE_FREED_PREFIX) }
            ?.removePrefix(CACHE_FREED_PREFIX)?.trim()?.toLongOrNull()
        assertTrue("sem $CACHE_FREED_PREFIX na saída: $out", freed != null && freed >= 20)
    }

    @Test
    fun semLinkAtualNaoApagaVersoesDoCodex() {
        assumeTrue(File("/bin/bash").canExecute())
        base = tmp.newFolder("rootfs-codex")
        val (setupCode, setupOut) = bash(
            """
            set -e
            cd '${base.absolutePath}'
            mkdir -p home root/.codex/packages/standalone/releases/0.1.0-aarch64-unknown-linux-musl \
              root/.codex/packages/standalone/releases/0.2.0-aarch64-unknown-linux-musl
            echo x > root/.codex/packages/standalone/releases/0.1.0-aarch64-unknown-linux-musl/codex
            echo x > root/.codex/packages/standalone/releases/0.2.0-aarch64-unknown-linux-musl/codex
            """.trimIndent(),
        )
        assertEquals(setupOut, 0, setupCode)

        val (code, out) = bash(sandboxed())
        assertEquals(out, 0, code)

        // Sem link current válido, nenhuma versão do Codex sai (nem a antiga).
        assertTrue(File(base, "root/.codex/packages/standalone/releases/0.1.0-aarch64-unknown-linux-musl").exists())
        assertTrue(File(base, "root/.codex/packages/standalone/releases/0.2.0-aarch64-unknown-linux-musl").exists())
    }

    @Test
    fun limpezaPodaContextDbAntigoEPreservaConfig() {
        assumeTrue(File("/bin/bash").canExecute())
        val hasSqlite = runCatching {
            val p = ProcessBuilder("sqlite3", "--version").start()
            p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
        }.getOrDefault(false)
        assumeTrue("sqlite3 precisa estar instalado", hasSqlite)

        base = tmp.newFolder("rootfs-ctx")
        val (setupCode, setupOut) = bash(
            """
            set -e
            cd '${base.absolutePath}'
            mkdir -p home root/.context-mode tmp var/cache/apt/archives
            sqlite3 root/.context-mode/context.db \
              "CREATE TABLE sources (path TEXT PRIMARY KEY, created_ts INTEGER NOT NULL);" \
              "CREATE TABLE chunks (path TEXT, body TEXT);" \
              "CREATE TABLE chunks_tri (path TEXT, body TEXT);" \
              "CREATE TABLE events (seq INTEGER PRIMARY KEY, created_at TEXT, body TEXT);" \
              "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT);" \
              "INSERT INTO sources VALUES ('velho.log', 1000), ('novo.log', (strftime('%s','now') * 1000));" \
              "INSERT INTO chunks VALUES ('velho.log', 'x'), ('novo.log', 'y');" \
              "INSERT INTO chunks_tri VALUES ('velho.log', 'x'), ('novo.log', 'y');" \
              "INSERT INTO events VALUES (1, datetime('now', '-10 days'), 'e1'), (2, datetime('now'), 'e2');" \
              "INSERT INTO meta VALUES ('cutoff:global', '4096'), ('informed_config:session:abc', '4096');"
            """.trimIndent(),
        )
        assertEquals(setupOut, 0, setupCode)

        val (code, out) = bash(sandboxed())
        assertEquals(out, 0, code)

        val db = File(base, "root/.context-mode/context.db").absolutePath
        val p = ProcessBuilder(
            "sqlite3",
            db,
            "SELECT path FROM sources; SELECT path FROM chunks; SELECT path FROM chunks_tri; SELECT seq FROM events; SELECT key || '=' || value FROM meta ORDER BY key;",
        ).redirectErrorStream(true).start()
        val queryOut = p.inputStream.bufferedReader().readText().trim().lines()
        assertTrue(p.waitFor(5, TimeUnit.SECONDS))
        assertEquals(0, p.exitValue())
        assertEquals(listOf("novo.log", "novo.log", "novo.log", "2", "cutoff:global=4096"), queryOut)
    }
}
