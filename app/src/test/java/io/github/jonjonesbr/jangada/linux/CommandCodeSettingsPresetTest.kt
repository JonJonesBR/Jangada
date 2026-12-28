package io.github.jonjonesbr.jangada.linux

import io.github.jonjonesbr.jangada.chat.CommandCodeEconomy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

class CommandCodeSettingsPresetTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun rootfs() = tmp.newFolder("rootfs").toPath().also {
        Files.createDirectories(it.resolve("root"))
    }

    private fun Path.readText(): String = String(Files.readAllBytes(this), StandardCharsets.UTF_8)

    private fun Path.writeText(text: String) {
        Files.write(this, text.toByteArray(StandardCharsets.UTF_8))
    }

    @Test
    fun criaArquivoComPresetQuandoNaoExiste() {
        val root = rootfs()
        val status = CommandCodeSettingsPreset.apply(root, "deepseek/deepseek-v4.1-flash")
        assertEquals(CommandCodeSettingsPreset.Status.APPLIED, status)

        val file = root.resolve("root/.commandcode/settings.json")
        assertTrue(Files.isRegularFile(file))
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))

        val json = JSONObject(file.readText())
        assertEquals(CommandCodeEconomy.COMPACT_TOKENS, json.getJSONObject("autoCompact").getLong("default"))
        assertEquals(CommandCodeEconomy.SUBAGENT_MAX_TURNS, json.getInt("subagentMaxTurns"))
        val fm = json.getJSONObject("featureModels")
        for (key in CommandCodeSettingsPreset.HELPER_FEATURE_KEYS) {
            assertEquals("deepseek/deepseek-v4.1-flash", fm.getString(key))
        }
        // Não define planning/implementation para não sobrescrever escolha principal.
        assertFalse(fm.has("planning"))
        assertFalse(fm.has("implementation"))
        // Nenhum arquivo temporário restante.
        assertEquals(listOf("settings.json"), file.parent.toFile().list()?.toList().orEmpty())
    }

    @Test
    fun mesclaSoChavesAusentesEPreservaEscolhasDoUsuario() {
        val root = rootfs()
        val file = root.resolve("root/.commandcode/settings.json")
        Files.createDirectories(file.parent)
        file.writeText(
            """
            {
              "theme": "dark",
              "autoCompact": { "default": 180000, "mode": "fast" },
              "featureModels": {
                "planning": "stealth/crux-alpha:free",
                "subagents": "meu-modelo"
              }
            }
            """.trimIndent(),
        )

        val status = CommandCodeSettingsPreset.apply(root, "recursive/flint-v1.1:free")
        assertEquals(CommandCodeSettingsPreset.Status.APPLIED, status)

        val json = JSONObject(file.readText())
        assertEquals("dark", json.getString("theme"))
        assertEquals(180_000L, json.getJSONObject("autoCompact").getLong("default"))
        assertEquals("fast", json.getJSONObject("autoCompact").getString("mode"))
        assertEquals(CommandCodeEconomy.SUBAGENT_MAX_TURNS, json.getInt("subagentMaxTurns"))
        val fm = json.getJSONObject("featureModels")
        assertEquals("stealth/crux-alpha:free", fm.getString("planning"))
        assertEquals("meu-modelo", fm.getString("subagents"))
        assertEquals("recursive/flint-v1.1:free", fm.getString("compaction"))
        assertEquals("recursive/flint-v1.1:free", fm.getString("titleGeneration"))
        assertEquals("recursive/flint-v1.1:free", fm.getString("tasteLearning"))
    }

    @Test
    fun segundaAplicacaoDevolveAlreadyConfiguredSemReescrever() {
        val root = rootfs()
        assertEquals(CommandCodeSettingsPreset.Status.APPLIED, CommandCodeSettingsPreset.apply(root))
        assertEquals(CommandCodeSettingsPreset.Status.ALREADY_CONFIGURED, CommandCodeSettingsPreset.apply(root))
    }

    @Test
    fun jsonInvalidoNaoESobrescrito() {
        val root = rootfs()
        val file = root.resolve("root/.commandcode/settings.json")
        Files.createDirectories(file.parent)
        file.writeText("{ quebrado")

        assertEquals(CommandCodeSettingsPreset.Status.INVALID_JSON, CommandCodeSettingsPreset.apply(root))
        assertEquals("{ quebrado", file.readText())
    }

    @Test
    fun recusaSymlinkNoDiretorioOuNoArquivo() {
        val root = rootfs()
        val outside = tmp.newFolder("fora").toPath()
        Files.createSymbolicLink(root.resolve("root/.commandcode"), outside)
        assertEquals(CommandCodeSettingsPreset.Status.FAILED, CommandCodeSettingsPreset.apply(root))
        assertFalse(Files.exists(outside.resolve("settings.json")))

        val root2 = rootfs()
        val dir2 = root2.resolve("root/.commandcode").also { Files.createDirectories(it) }
        val outsideFile = outside.resolve("alvo.json").also { it.writeText("{}") }
        Files.createSymbolicLink(dir2.resolve("settings.json"), outsideFile)
        assertEquals(CommandCodeSettingsPreset.Status.FAILED, CommandCodeSettingsPreset.apply(root2))
        assertEquals("{}", outsideFile.readText())
    }

    @Test
    fun recusaSemHomeOuQuandoSettingsEDiretorio() {
        val emptyRoot = tmp.newFolder("sem-home").toPath()
        assertEquals(CommandCodeSettingsPreset.Status.FAILED, CommandCodeSettingsPreset.apply(emptyRoot))

        val root = rootfs()
        Files.createDirectories(root.resolve("root/.commandcode/settings.json"))
        assertEquals(CommandCodeSettingsPreset.Status.FAILED, CommandCodeSettingsPreset.apply(root))
    }
}
