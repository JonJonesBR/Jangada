package io.github.jonjonesbr.jangada.chat

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.linux.LinuxFixture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Instalação ACP do Codex atrasada: recriar a tela não pode perder nem duplicar o pedido de abertura. */
@RunWith(AndroidJUnit4::class)
class CodexAdapterPreparationTest {
    companion object {
        private const val FAKE = "opencode"
        private const val FAKE_DIR = "var/log/jangada-fake"
        private const val ADAPTER = "codex-acp"
        private val pathsToHide = listOf(
            "/usr/local/bin/npm",
            "/usr/local/bin/dpkg-query",
            "/usr/local/bin/codex-acp",
            "/usr/bin/codex-acp",
            "/root/.npm-global/bin/codex-acp",
            "/root/.local/bin/codex-acp",
        )

        @JvmStatic
        @BeforeClass
        fun preparar() = LinuxFixture.withFakes
    }

    private val rootfs get() = LinuxFixture.rootfs
    private val started get() = File(rootfs, "$FAKE_DIR/codex-npm-started")
    private val release get() = File(rootfs, "$FAKE_DIR/codex-npm-release")
    private val installCalls get() = File(rootfs, "$FAKE_DIR/codex-npm-calls")
    private val installDone get() = File(rootfs, "$FAKE_DIR/codex-npm-done")
    private val backupDir get() = File(rootfs, "tmp/codex-adapter-test-backup")
    private val context get() = ChatUi.context

    @Before
    fun clean() {
        ChatUi.closeAllChats()
        LinuxFixture.clearFakeLogs()
        File(rootfs, FAKE_DIR).apply {
            resolve("codex-npm-started").delete()
            resolve("codex-npm-release").delete()
            resolve("codex-npm-calls").delete()
            resolve("codex-npm-done").delete()
        }
    }

    @Test
    fun pedidoRetomarSobreviveRecriacaoDuranteInstalacaoEAbreUmaVez() {
        val hidden = hideExecutables()
        var scenario: ActivityScenario<ChatActivity>? = null
        try {
            installFakes()
            val intent = Intent(context, ChatActivity::class.java)
                .putExtra(ChatActivity.EXTRA_AGENT_ID, "codex")
                .putExtra(ChatActivity.EXTRA_FOLDER, "")
                .putExtra(ChatActivity.EXTRA_RESUME, "resume-delayed-codex")
            val launched = ActivityScenario.launch<ChatActivity>(intent)
            scenario = launched
            waitUntil("npm falso não iniciou") { started.exists() }

            // Enquanto o npm está bloqueado, a tela sai e volta como numa recriação de configuração.
            launched.recreate()
            assertTrue("a tela não ficou em preparação", ChatUi.device.wait(
                androidx.test.uiautomator.Until.hasObject(
                    androidx.test.uiautomator.By.textContains(context.getString(R.string.chat_preparing, "Codex")),
                ),
                15_000,
            ))
            release.parentFile?.mkdirs()
            release.writeText("ok")

            ChatUi.openAnywayIfAsked(10_000)
            ChatUi.waitLog(FAKE, "session/load", timeoutMs = 60_000)
            Thread.sleep(500)
            val normalized = LinuxFixture.fakeLog(FAKE).replace("\\/", "/")
            assertEquals("o pedido de retomada não foi consumido uma vez. Log:\n$normalized", 1, methodCount(normalized, "session/load"))
            assertEquals("o pedido de retomada virou conversa nova. Log:\n$normalized", 0, methodCount(normalized, "session/new"))
            assertEquals("a instalação falsa executou mais de uma vez", 1, installCalls.readLines().size)
        } finally {
            // Solta qualquer instalador que tenha falhado antes da asserção e fecha o chat antes do restore.
            release.parentFile?.mkdirs()
            release.writeText("ok")
            if (started.exists()) waitUntil("o npm falso não terminou após o release") { installDone.exists() }
            if (installDone.exists()) Thread.sleep(500)
            scenario?.close()
            ChatUi.closeAllChats()
            restoreExecutables(hidden)
        }
    }

    private fun installFakes() {
        val bin = File(rootfs, "usr/local/bin").apply { mkdirs() }
        File(bin, "dpkg-query").apply {
            writeText("#!/bin/sh\necho 'install ok installed'\n")
            setExecutable(true, false)
        }
        File(bin, "npm").apply {
            writeText("#!/bin/bash\n" +
                "set -e\n" +
                "echo call >> '/$FAKE_DIR/codex-npm-calls'\n" +
                "touch '/$FAKE_DIR/codex-npm-started'\n" +
                "n=0; while [ ! -e '/$FAKE_DIR/codex-npm-release' ] && [ \"\$n\" -lt 900 ]; do sleep 0.1; n=\$((n + 1)); done\n" +
                "[ -e '/$FAKE_DIR/codex-npm-release' ] || exit 124\n" +
                "cat > '/usr/local/bin/$ADAPTER' <<'JANGADA_FAKE_ACP'\n" +
                "#!/bin/sh\nexec /usr/local/bin/opencode acp\n" +
                "JANGADA_FAKE_ACP\n" +
                "chmod +x '/usr/local/bin/$ADAPTER'\n" +
                "touch '/$FAKE_DIR/codex-npm-done'\n")
            setExecutable(true, false)
        }
    }

    private fun hideExecutables(): List<Pair<File, File?>> {
        backupDir.deleteRecursively()
        backupDir.mkdirs()
        return pathsToHide.mapIndexed { index, path ->
            val target = File(rootfs, path.removePrefix("/"))
            val backup = File(backupDir, index.toString())
            val saved = if (Files.exists(target.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                Files.move(target.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
                backup
            } else null
            target to saved
        }
    }

    private fun restoreExecutables(hidden: List<Pair<File, File?>>) {
        hidden.asReversed().forEach { (target, backup) ->
            target.delete()
            if (backup != null && Files.exists(backup.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                target.parentFile?.mkdirs()
                Files.move(backup.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
        backupDir.deleteRecursively()
    }

    private fun waitUntil(message: String, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 30_000
        while (!predicate() && System.currentTimeMillis() < deadline) Thread.sleep(100)
        assertTrue(message, predicate())
    }

    private fun methodCount(log: String, method: String): Int = log.lineSequence()
        .count { it.startsWith("RECV ") && it.contains("\"method\":\"$method\"") }
}
