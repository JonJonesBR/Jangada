package io.github.jonjonesbr.jangada.agents

import io.github.jonjonesbr.jangada.linux.CACHE_CLEAN_SCRIPT
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Confere as receitas do catálogo (assets/agents) e os scripts gerados a
 * partir delas. O app ignora em silêncio uma receita com erro; aqui ela
 * derruba o build.
 */
class AgentRecipeTest {

    private val files = File("src/main/assets/agents").listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
    private val recipes = files.map { AgentRecipe.parse(JSONObject(it.readText())) }

    @Test
    fun todasAsReceitasAbrem() {
        assertTrue("nenhuma receita encontrada", files.isNotEmpty())
        for ((file, recipe) in files.zip(recipes)) {
            assertEquals("id diferente do nome do arquivo", file.name.removeSuffix(".json"), recipe.id)
            assertTrue("${recipe.id}: sem nome", recipe.name.isNotBlank())
            assertTrue("${recipe.id}: sem comando", recipe.command.isNotBlank())
            for (field in listOf("description", "account")) {
                val texts = JSONObject(file.readText()).getJSONObject(field)
                for (lang in listOf("en", "pt")) {
                    assertTrue("${recipe.id}: sem $field em $lang", texts.optString(lang).isNotBlank())
                }
            }
            assertTrue("${recipe.id}: a receita não leu a conta pedida", recipe.account() != null)
        }
        assertEquals("ids repetidos", recipes.size, recipes.map { it.id }.toSet().size)
    }

    @Test
    fun antigravityTemChatPeloAcpDoProprioCli() {
        val agy = recipes.single { it.id == "antigravity" }
        assertTrue(agy.hasChat)
        // O servidor ACP vem embutido no CLI (agy acp, desde a 1.5.0): sem instalação extra.
        assertEquals("agy acp", agy.acp?.command)
        assertNull(agy.acp?.loginCommand)
        assertNull(agy.acp?.install)
        assertTrue(agy.install.contains("/usr/local/lib/jangada/agy-plugins.sh"))
        assertTrue(agy.install.contains("ensure-chop.sh"))
        assertTrue(agy.install.contains("agy-chop-hook.mjs --register"))
        val ensureChop = File("src/main/assets/linux/ensure-chop.sh").readText()
        assertTrue(ensureChop.contains("chop-linux-"))
        assertTrue(ensureChop.contains("a36beb2c1965fdec189fd0d740c789922d2ef0dff5295102390bbf612d0f7454"))
        assertTrue(ensureChop.contains("db9fbd51faa4b5ba614e0fb43b2243ba682421319a55b46f4089f1201b29fab7"))
    }

    @Test
    fun pluginsDoAntigravityTemCommitFixoEFalhaNaoDerrubaAInstalacao() {
        val file = File("src/main/assets/linux/agy-plugins.sh")
        val script = file.readText()
        checkSyntax("agy-plugins.sh", script)
        val pinned = Regex("^\\S+ (\\S+/\\S+) [0-9a-f]{40}$", RegexOption.MULTILINE).findAll(script).map { it.groupValues[1] }.toList()
        assertEquals(
            listOf("Domush/antigravity-plugin-context-mode"),
            pinned,
        )

        // Sem rede e sem agy: cada plugin vira um aviso, plugins legados são limpos e o script termina bem.
        val home = Files.createTempDirectory("agy-plugins").toFile()
        try {
            val bin = File(home, ".local/bin").apply { mkdirs() }
            for (tool in listOf("git", "agy")) {
                File(bin, tool).apply { writeText("#!/bin/sh\nexit 1\n"); setExecutable(true) }
            }
            // "usage" foi instalado pelo app (tem a cópia dele); "context" é um plugin da própria pessoa.
            val ownContext = File(home, ".gemini/config/plugins/context").apply { mkdirs() }
            val legacyUsage = File(home, ".gemini/config/plugins/usage").apply { mkdirs() }
            val legacyClone = File(home, ".local/share/jangada/agy-plugins/usage").apply { mkdirs() }
            // O aviso sai na língua do app.
            for ((language, warning) in listOf("pt" to "Plugin extra não instalado", "en" to "Extra plugin not installed")) {
                val (code, output) = runProcess(listOf("env", "HOME=${home.path}", "JANGADA_IDIOMA=$language", "bash", file.path))
                assertEquals(output, 0, code)
                assertEquals(output, 1, output.lines().count { it.startsWith(warning) })
            }
            assertTrue("plugin da pessoa com o mesmo nome fica", ownContext.exists())
            assertFalse(legacyUsage.exists())
            assertFalse(legacyClone.exists())
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun codexBaixaOPacoteComRetomada() {
        // O pacote do Codex tem ~200 MB: o instalador do app usa o curl com retomada.
        val codex = recipes.single { it.id == "codex" }
        assertTrue(codex.install.contains("/usr/local/lib/jangada/codex-install.sh"))
        val script = File("src/main/assets/linux/codex-install.sh").readText()
        // Retoma de onde parou (-C -) e guarda o parcial para a próxima tentativa.
        assertTrue(script.contains("-C -"))
        assertTrue(script.contains("codex-package-"))
        assertTrue(script.contains(".parcial"))
        assertTrue(script.contains("--speed-time"))
        checkSyntax("codex-install.sh", script)
    }

    @Test
    fun scriptsGeradosSaoBashValido() {
        for (recipe in recipes) {
            for (updating in listOf(false, true)) {
                checkSyntax("${recipe.id} install", recipe.installScript(updating, "Instalando", "✓ pronto", "✕ código %s"))
                checkSyntax("${recipe.id} background", recipe.backgroundScript(updating))
            }
            checkSyntax("${recipe.id} uninstall", recipe.uninstallScript())
            checkSyntax("${recipe.id} launch", recipe.launchScript())
            checkSyntax("${recipe.id} launch pasta", recipe.launchScript("/root/projetos/it's"))
            recipe.acp?.installScript()?.let { checkSyntax("${recipe.id} acp", it) }
        }
        checkSyntax("detect", AgentCatalog.detectScript(recipes))
        checkSyntax("detect rápido", AgentCatalog.detectScript(recipes, slow = false))
        checkSyntax("cleanup", CACHE_CLEAN_SCRIPT)
    }

    @Test
    fun freebuffContaOBinarioBaixadoNoTamanho() {
        val freebuff = recipes.single { it.id == "freebuff" }
        assertEquals(listOf(".config/manicode"), freebuff.size)
        // Sem chat e sem ACP: o Freebuff só abre no terminal.
        assertNull(freebuff.acp)
        assertFalse(freebuff.hasChat)
        // O campo `size` soma a pasta da receita ao tamanho do comando.
        val script = AgentCatalog.detectScript(recipes)
        assertTrue(script.contains("size_of_dir"))
        assertTrue(script.contains("extra_size"))
        assertTrue(script.contains("\"\$HOME/.config/manicode\""))
    }

    @Test
    fun tamanhoSomaAsPastasExtras() {
        val fake = AgentRecipe(
            id = "extra", order = 0, name = "Extra", vendor = "teste", command = "bash",
            install = "true", update = null, requires = emptyList(), homepage = null,
            description = emptyMap(), note = emptyMap(), size = listOf(".config/manicode"),
        )
        val home = File.createTempFile("jangada-size", "").parentFile.resolve("jangada-size-home")
        val dir = home.resolve(".config/manicode")
        dir.mkdirs()
        try {
            File(dir, "freebuff").writeBytes(ByteArray(64 * 1024))
            // Só a função extra_size gerada, rodada com o HOME da pasta de teste.
            val extras = AgentCatalog.extraSizeFunction(listOf(fake))
            val out = runBash("export HOME=${AgentRecipe.q(home.path)}; $extras extra_size bash")
            // 64 kB escritos; o du arredonda por bloco, então conta ao menos isso.
            assertTrue("tamanho extra não contou a pasta: $out", (out.lastOrNull()?.toInt() ?: 0) >= 64)
            // Comando sem pastas extras não soma nada.
            assertEquals(listOf("0"), runBash("$extras extra_size claude"))
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun deteccaoRapidaSoListaOsInstalados() {
        val rapida = AgentCatalog.detectScript(recipes, slow = false)
        val completa = AgentCatalog.detectScript(recipes)
        // A lista de instalados fecha antes; só a completa consulta versão e tamanho.
        assertTrue(rapida.contains("JANGADA_FOUND_END"))
        assertTrue(completa.indexOf("JANGADA_FOUND_END") < completa.indexOf("JANGADA_VERSION"))
        assertFalse(rapida.contains("JANGADA_VERSION"))
        assertFalse(rapida.contains("JANGADA_SIZE"))
        assertTrue(completa.contains("JANGADA_VERSION"))
    }

    @Test
    fun versaoDePacoteNpmVemDoPackageJsonSemRodarOComando() {
        assumeTrue("sem /bin/bash neste ambiente", File("/bin/bash").exists())
        val base = File.createTempFile("jangada-npm", "")
        base.delete()
        base.mkdirs()
        try {
            // Pacote falso: o --version dorme 30 s; a versão tem de vir do package.json.
            val pacote = base.resolve("node_modules/pacote-x")
            val real = pacote.resolve("bin/x")
            real.parentFile.mkdirs()
            real.writeText("#!/bin/sh\nsleep 30\n")
            real.setExecutable(true)
            pacote.resolve("package.json").writeText("{\n  \"name\": \"pacote-x\",\n  \"version\": \"9.8.7\"\n}\n")
            // Link "x" no PATH, como o npm faz com o comando global.
            val bin = base.resolve("bin").apply { mkdirs() }
            Files.createSymbolicLink(bin.resolve("x").toPath(), real.toPath())
            val home = base.resolve("home").apply { mkdirs() }
            val recipe = AgentRecipe(
                id = "x", order = 0, name = "X", vendor = "teste", command = "x",
                install = "true", update = null, requires = emptyList(), homepage = null,
                description = emptyMap(), note = emptyMap(),
            )
            val script = AgentCatalog.detectScript(listOf(recipe))
            val pb = ProcessBuilder("/bin/bash", "-c", script)
            pb.environment()["PATH"] = bin.path + ":" + (System.getenv("PATH") ?: "/usr/bin:/bin")
            pb.environment()["HOME"] = home.path
            val inicio = System.nanoTime()
            val proc = pb.start()
            val saida = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor(60, TimeUnit.SECONDS)
            val segundos = (System.nanoTime() - inicio) / 1e9
            assertTrue("a versão demorou ${segundos}s: o --version foi rodado", segundos < 15.0)
            val linha = saida.lines().singleOrNull { it.startsWith("JANGADA_VERSION x") }
            assertTrue("sem linha de versão: $saida", linha != null)
            assertTrue("versão do package.json não lida: $linha", linha!!.contains("9.8.7"))
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun aspasSeguras() {
        assertEquals("'simples'", AgentRecipe.q("simples"))
        assertEquals("'it'\\''s'", AgentRecipe.q("it's"))
        assertEquals(listOf("a b", "it's", "\$HOME", "`x`"), runBash("printf '%s\\n' ${listOf("a b", "it's", "\$HOME", "`x`").joinToString(" ") { AgentRecipe.q(it) }}"))
    }

    @Test
    fun avisoDeFalhaMostraOCodigo() {
        val recipe = recipes.first()
        val script = recipe.installScript(false, "H", "R", "falhou 100% (código %s)")
        // Só a linha do aviso de falha, com um status qualquer.
        val line = script.lines().first { it.contains("falhou") }.trim()
        assertEquals(listOf("", "falhou 100% (código 7)"), runBash("status=7; $line"))
    }

    @Test
    fun pipefailFazDownloadQuebradoFalhar() {
        // Os scripts de instalação e de segundo plano precisam de pipefail (o "curl | bash" depende disso).
        for (recipe in recipes) {
            for (updating in listOf(false, true)) {
                assertTrue("${recipe.id}: installScript sem pipefail", recipe.installScript(updating, "H", "R", "F %s").contains("pipefail"))
                assertTrue("${recipe.id}: backgroundScript sem pipefail", recipe.backgroundScript(updating).contains("pipefail"))
            }
            recipe.acp?.installScript()?.let { assertTrue("${recipe.id}: acp sem pipefail", it.contains("pipefail")) }
        }
        // Com pipefail, um pipeline com falha não passa; sem ele, passa (é o que o teste impede de voltar).
        assertFalse(runBash("set -eo pipefail; false | cat; echo JANGADA_OK").contains("JANGADA_OK"))
        assertTrue(runBash("set -e; false | cat; echo JANGADA_OK").contains("JANGADA_OK"))
        // Receita com instalação "false | bash" (download quebrado) e um comando que existe: não pode dar JANGADA_OK.
        val broken = AgentRecipe(
            id = "quebrada", order = 0, name = "Quebrada", vendor = "teste", command = "bash",
            install = "false | bash", update = null, requires = emptyList(), homepage = null,
            description = emptyMap(), note = emptyMap(),
        )
        val output = runBash(broken.backgroundScript(false))
        assertFalse("instalação com download quebrado não pode dar certo", output.contains("JANGADA_OK"))
        assertTrue(output.contains("JANGADA_FAIL 1"))
    }

    @Test
    fun claudeNaRaizENaSubpasta() {
        assertEquals("mkdir -p '/root/projetos' && cd '/root/projetos' && exec jangada-agent claude", AgentRecipe.claudeIn("/root/projetos", exec = true))
        // Numa subpasta, o --add-dir vem logo depois de "claude": o que vier depois não é engolido por ele.
        val sub = AgentRecipe.claudeIn("/root/projetos/meu app", exec = false)
        assertEquals("mkdir -p '/root/projetos/anexos' 2>/dev/null; cd '/root/projetos/meu app' && jangada-agent claude --add-dir '/root/projetos/anexos'", sub)
        checkSyntax("claude subpasta", "$sub --resume 'id' 'continue'")
        checkSyntax("claude subpasta continue", "$sub --continue")
    }

    @Test
    fun claudeComTrabalho() {
        assertEquals(
            "mkdir -p '/root/projetos' && cd '/root/projetos' && exec jangada-agent --job 'j-1' claude",
            AgentRecipe.claudeIn("/root/projetos", exec = true, job = "j-1"),
        )
        assertEquals(
            "mkdir -p '/root/projetos/anexos' 2>/dev/null; cd '/root/projetos/x' && jangada-agent --job 'j-1' claude --add-dir '/root/projetos/anexos'",
            AgentRecipe.claudeIn("/root/projetos/x", exec = false, job = "j-1"),
        )
    }

    @Test
    fun wrapComESemTrabalho() {
        assertEquals("jangada-agent claude", AgentRecipe.wrap("claude"))
        assertEquals("jangada-agent --job 'abc-1' claude", AgentRecipe.wrap("claude", "abc-1"))
        // A aspa do trabalho passa pelo q: o wrapper recebe o valor inteiro, como um argumento só.
        assertEquals(
            listOf("jangada-agent", "--job", "a'b", "x"),
            runBash("set -- ${AgentRecipe.wrap("x", "a'b")}; printf '%s\\n' \"\$@\""),
        )
    }

    @Test
    fun launchScriptUsaOWrapper() {
        for (recipe in recipes) {
            assertEquals(
                "mkdir -p '/root/projetos' && cd '/root/projetos' && jangada-agent ${recipe.command}",
                recipe.launchScript(),
            )
        }
    }

    @Test
    fun instrucoesDasReceitas() {
        val byId = recipes.associateBy { it.id }
        val codex = byId.getValue("codex").instructions
        assertEquals(listOf("~/.codex/AGENTS.override.md", "~/.codex/AGENTS.md"), codex?.files)
        assertEquals("~/.codex/AGENTS.md", codex?.create)
        assertEquals(listOf("~/.claude/CLAUDE.md"), byId.getValue("opencode").instructions?.blockedBy)
    }

    @Test
    fun caminhoInvalidoTiraAsInstrucoes() {
        val base = "{\"id\":\"x\",\"name\":\"X\",\"command\":\"x\",\"install\":\"true\""
        assertNull(AgentRecipe.parse(JSONObject("""$base,"instructions":{"files":["../fora"]}}""")).instructions)
        assertNull(AgentRecipe.parse(JSONObject("""$base,"instructions":{"files":["relativo/a"]}}""")).instructions)
        assertNull(AgentRecipe.parse(JSONObject("""$base,"instructions":{"files":["~/a"],"create":"b/c"}}""")).instructions)
        assertEquals(listOf("~/a"), AgentRecipe.parse(JSONObject("""$base,"instructions":{"files":["~/a"]}}""")).instructions?.files)
    }

    @Test
    fun versoes() {
        assertEquals("2.1.312", Versions.parse("2.1.312 (Claude Code)"))
        assertEquals(null, Versions.parse("sem versão"))
        assertTrue(Versions.isNewer("1.10.0", "1.9.9"))
        assertTrue(Versions.isNewer("v2.0.0", "1.99.99"))
        assertFalse(Versions.isNewer("1.0.0", "1.0.0"))
        assertFalse(Versions.isNewer("1.0.0", "1.0.1"))
        assertFalse(Versions.isNewer("x", "1.0.0"))
    }

    @Test
    fun readBoundedUtf8RespeitaLimite() {
        val pequeno = """{"version":"1.2.3"}"""
        assertEquals(pequeno, Versions.readBoundedUtf8(ByteArrayInputStream(pequeno.toByteArray())))

        // Abaixo do limite em múltiplos blocos de 4 KB.
        val abaixo = "a".repeat(8192 + 50)
        assertEquals(abaixo, Versions.readBoundedUtf8(ByteArrayInputStream(abaixo.toByteArray()), maxBytes = 10_000))

        // Exatamente no limite padrão (128 KB) e em limite menor.
        val noLimitePadrao = "b".repeat(Versions.MAX_NPM_BYTES)
        assertEquals(noLimitePadrao, Versions.readBoundedUtf8(ByteArrayInputStream(noLimitePadrao.toByteArray())))
        val noLimiteMenor = "c".repeat(4096 + 17)
        assertEquals(noLimiteMenor, Versions.readBoundedUtf8(ByteArrayInputStream(noLimiteMenor.toByteArray()), maxBytes = 4096 + 17))

        // Acima do limite: devolve null.
        val acimaPadrao = ByteArray(Versions.MAX_NPM_BYTES + 1) { 'd'.code.toByte() }
        assertNull(Versions.readBoundedUtf8(ByteArrayInputStream(acimaPadrao)))
        val acimaMenor = ByteArray(11) { 'e'.code.toByte() }
        assertNull(Versions.readBoundedUtf8(ByteArrayInputStream(acimaMenor), maxBytes = 10))
    }

    @Test
    fun desinstalarNaoApagaArquivoDeProjeto() {
        // Um link numa pasta de instalação que aponta para um projeto: o link sai, o projeto fica.
        // O script roda em /root de verdade, então aqui se confere o texto: a guarda vem antes do rm do alvo.
        for (recipe in recipes) {
            val script = recipe.uninstallScript()
            val guard = script.indexOf("/root/projetos/*|/root/celular/*) ;;")
            val remove = script.indexOf("rm -f \"\$t\"")
            assertTrue("${recipe.id}: sem guarda para projetos e celular", guard >= 0)
            assertTrue("${recipe.id}: a guarda vem depois do rm do alvo", guard < remove)
            assertFalse("${recipe.id}: apaga a pasta /root inteira", script.contains("/root/*"))
        }
        // Os padrões de `case` do script, na prática: o alvo só some dentro das pastas de instalação.
        val pick = "t=\"\$1\"; case \"\$t\" in /root/projetos/*|/root/celular/*) echo guarda;; ${AgentRecipe.INSTALL_DIRS}) echo apaga;; *) echo fica;; esac"
        assertEquals(listOf("guarda"), runBash("set -- /root/projetos/app/x.kt; $pick"))
        assertEquals(listOf("guarda"), runBash("set -- /root/celular/Download/a.apk; $pick"))
        assertEquals(listOf("apaga"), runBash("set -- /root/.local/share/claude/versions/2.1.0; $pick"))
        assertEquals(listOf("apaga"), runBash("set -- /usr/local/lib/node_modules/x/bin.js; $pick"))
        assertEquals(listOf("fica"), runBash("set -- /root/outra/coisa; $pick"))
    }

    @Test
    fun commandCodeAtualizaNodeAntesDeInstalar() {
        val recipe = recipes.first { it.id == "command-code" }
        assertTrue("command-code: não atualiza o Node", recipe.install.contains("setup_22.x"))
        assertTrue("command-code: não confere a versão do Node", recipe.install.contains("node -v"))
        assertTrue("command-code: atualização não atualiza o Node", recipe.update.orEmpty().contains("setup_22.x"))
        assertTrue("command-code: nodejs do apt conflita com o NodeSource", "nodejs" !in recipe.requires)
        assertEquals("cmd", recipe.acp?.loginCommand)
    }

    @Test
    fun commandCodeNaoReinstalaQuandoJaEstaNaUltimaVersao() {
        val update = recipes.first { it.id == "command-code" }.update.orEmpty()
        val base = "JANGADA_IDIOMA=pt; node() { echo v22.0.0; }; npm() { echo \"NPM:\$*\"; }; "
        val mesmo = base + "cmd() { echo 1.93.6; }; curl() { echo '{\"version\":\"1.93.6\"}'; }; "
        val parado = runBash("$mesmo$update")
        assertFalse("reinstalou sem precisar", parado.any { it.startsWith("NPM:") })
        assertTrue(parado.any { it.contains("já está na versão 1.93.6") })
        val emIngles = runBash("$mesmo JANGADA_IDIOMA=en; $update")
        assertTrue(emIngles.any { it.contains("is already at version 1.93.6") })

        val antigo = base + "cmd() { echo 1.93.5; }; curl() { echo '{\"version\":\"1.93.6\"}'; }; "
        val atualizado = runBash("$antigo$update")
        assertTrue(atualizado.contains("NPM:i -g command-code@1.93.6 --no-audit --no-fund"))
    }

    @Test
    fun pulaNpmNoAptQuandoJaExiste() {
        val recipe = AgentRecipe(
            id = "teste-npm", order = 0, name = "Teste", vendor = "teste", command = "true",
            install = "echo INSTALOU", update = null, requires = listOf("nodejs", "npm"),
            homepage = null, description = emptyMap(), note = emptyMap(),
        )
        val mockApt = "apt-get() { if [ \"\$1\" = \"install\" ]; then echo \"APT:\$*\"; fi; }; "
        val falta = "dpkg-query() { return 1; }; "
        val withNpm = runBash("${mockApt}${falta}npm() { :; }; ${recipe.backgroundScript(false)}")
        assertTrue(withNpm.contains("APT:install -y --no-install-recommends nodejs"))
        assertTrue(withNpm.contains("INSTALOU"))
        assertTrue(withNpm.contains("JANGADA_OK"))

        val withoutNpm = runBash("${mockApt}${falta}PATH=/nonexistent; ${recipe.backgroundScript(false)}")
        assertTrue(withoutNpm.contains("APT:install -y --no-install-recommends nodejs npm"))
        assertTrue(withoutNpm.contains("INSTALOU"))
        assertTrue(withoutNpm.contains("JANGADA_OK"))
    }

    @Test
    fun naoRodaAptComTudoInstalado() {
        val recipe = AgentRecipe(
            id = "teste-apt", order = 0, name = "Teste", vendor = "teste", command = "true",
            install = "echo INSTALOU", update = null, requires = listOf("ca-certificates", "curl"),
            homepage = null, description = emptyMap(), note = emptyMap(),
        )
        val mockApt = "apt-get() { echo \"APT:\$*\"; }; "
        val instalado = "dpkg-query() { echo 'install ok installed'; }; "
        val ok = runBash("${mockApt}${instalado}${recipe.backgroundScript(false)}")
        assertFalse("apt rodou com os pacotes já instalados", ok.any { it.startsWith("APT:") })
        assertTrue(ok.contains("INSTALOU"))

        val falta = "dpkg-query() { return 1; }; "
        val instala = runBash("${mockApt}${falta}${recipe.backgroundScript(false)}")
        assertTrue(instala.contains("APT:update"))
        assertTrue(instala.contains("APT:install -y --no-install-recommends ca-certificates curl"))
    }

    private fun checkSyntax(label: String, script: String) {
        val (code, output) = runProcess(listOf("bash", "-n", "-c", script))
        assertEquals("$label: erro de sintaxe\n$output\n--- script ---\n$script", 0, code)
    }

    private fun runBash(script: String): List<String> {
        val (_, output) = runProcess(listOf("bash", "-c", script))
        return output.removeSuffix("\n").split("\n")
    }

    /**
     * Roda o comando com stdout e stderr num arquivo temporário: a saída não fica presa num pipe
     * (que travaria a leitura se o script não terminasse). Script que passa de 10 s é morto e falha.
     */
    private fun runProcess(command: List<String>): Pair<Int, String> {
        val out = File.createTempFile("jangada-teste", ".txt")
        try {
            val process = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(out).start()
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                fail("script não terminou em 10 s")
            }
            return process.exitValue() to out.readText()
        } finally {
            out.delete()
        }
    }
}
