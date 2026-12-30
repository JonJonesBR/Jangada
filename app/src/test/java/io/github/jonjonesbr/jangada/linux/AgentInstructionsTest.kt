package io.github.jonjonesbr.jangada.linux

import io.github.jonjonesbr.jangada.agents.Instructions
import io.github.jonjonesbr.jangada.chat.Conciseness
import io.github.jonjonesbr.jangada.linux.AgentInstructions.Found
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

class AgentInstructionsTest {

    private val begin = AgentInstructions.BEGIN
    private val end = AgentInstructions.END
    private val block = AgentInstructions.block()
    private val codexBlock = AgentInstructions.block("codex")
    private val oldBlock = "$begin\ntexto antigo\n$end"

    @Test
    fun blocoTemMarcasETexto() {
        assertTrue(block.startsWith(begin + "\n"))
        assertTrue(block.endsWith("\n" + end))
        assertTrue(block.contains(AgentInstructions.text()))
    }

    @Test
    fun criaQuandoNaoHaArquivoOuEleEstaVazio() {
        assertEquals(block + "\n", AgentInstructions.merge(null, block))
        assertEquals(block + "\n", AgentInstructions.merge("  \n", block))
    }

    @Test
    fun trocaOBlocoExistente() {
        assertEquals("Minhas regras\n\n$block\n", AgentInstructions.merge("Minhas regras\n\n$oldBlock\n", block))
    }

    @Test
    fun acrescentaAoTextoDoUsuario() {
        assertEquals("Minhas regras\n\n$block\n", AgentInstructions.merge("Minhas regras\n", block))
        assertEquals("Minhas regras\n\n$block\n", AgentInstructions.merge("Minhas regras", block))
    }

    @Test
    fun tiraOBlocoDeixandoOTextoDoUsuario() {
        assertEquals("Minhas regras\n", AgentInstructions.merge("Minhas regras\n\n$block\n", null))
        assertEquals("Antes\n\nDepois\n", AgentInstructions.merge("Antes\n\n$block\nDepois\n", null))
    }

    @Test
    fun tiraTudoQuandoSobraSoEspaco() {
        assertNull(AgentInstructions.merge("$block\n", null))
        assertNull(AgentInstructions.merge(block, null))
        assertNull(AgentInstructions.merge("\n  \n$block\n", null))
        assertNull(AgentInstructions.merge(null, null))
    }

    @Test
    fun desligadoSemBlocoNaoMexeNoArquivo() {
        assertEquals("Minhas regras\n", AgentInstructions.merge("Minhas regras\n", null))
    }

    @Test
    fun blocoSemFimNaoApagaTextoDoUsuario() {
        val broken = "Minhas regras\n$begin\nmais texto\n"
        // Desligado: nada muda.
        assertEquals(broken, AgentInstructions.merge(broken, null))
        // Ligado: acrescenta um bloco novo no fim, sem tocar no resto.
        val once = AgentInstructions.merge(broken, block)
        assertEquals("$broken\n$block\n", once)
        // Depois disso o bloco novo é trocado no lugar, sem duplicar.
        assertEquals(once, AgentInstructions.merge(once, block))
        assertEquals(broken, AgentInstructions.merge(once, null))
    }

    @Test
    fun trocarEIdempotente() {
        val once = AgentInstructions.merge("Regras\n", block)
        assertEquals(once, AgentInstructions.merge(once, block))
    }

    private val codex = Instructions(
        files = listOf("~/.codex/AGENTS.override.md", "~/.codex/AGENTS.md"),
        create = "~/.codex/AGENTS.md",
        blockedBy = emptyList(),
    )
    private val opencode = Instructions(
        files = listOf("~/.config/opencode/AGENTS.md"),
        create = "~/.config/opencode/AGENTS.md",
        blockedBy = listOf("~/.claude/CLAUDE.md"),
    )
    private val openclaw = Instructions(
        files = listOf("~/.openclaw/workspace/AGENTS.md"),
        create = null,
        blockedBy = emptyList(),
    )

    private val pi = Instructions(
        files = listOf("~/.pi/agent/AGENTS.override.md", "~/.pi/agent/AGENTS.md", "~/.pi/agent/CLAUDE.md"),
        create = "~/.pi/agent/AGENTS.md",
        blockedBy = emptyList(),
    )

    private fun only(vararg pairs: Pair<String, Found>): (String) -> Found =
        { path -> pairs.toMap()[path] ?: Found.MISSING }

    @Test
    fun escolheOPrimeiroComTextoDoUsuario() {
        assertEquals("~/.codex/AGENTS.md", AgentInstructions.target(codex, only("~/.codex/AGENTS.md" to Found.USER)))
        assertEquals("~/.codex/AGENTS.override.md", AgentInstructions.target(codex) { Found.USER })
        // Um arquivo só com o bloco do app não esconde o do usuário que vem depois.
        assertEquals(
            "~/.pi/agent/CLAUDE.md",
            AgentInstructions.target(pi, only("~/.pi/agent/AGENTS.md" to Found.NO_TEXT, "~/.pi/agent/CLAUDE.md" to Found.USER)),
        )
        // Sem texto do usuário, fica no que já existe (vazio ou só com o bloco), sem criar outro.
        assertEquals("~/.pi/agent/AGENTS.override.md", AgentInstructions.target(pi, only("~/.pi/agent/AGENTS.override.md" to Found.NO_TEXT)))
    }

    @Test
    fun criaQuandoNenhumExiste() {
        assertEquals("~/.codex/AGENTS.md", AgentInstructions.target(codex) { Found.MISSING })
    }

    @Test
    fun blockedByImpedeCriar() {
        assertNull(AgentInstructions.target(opencode, only("~/.claude/CLAUDE.md" to Found.USER)))
        // O arquivo que o app criou antes também sai: senão esconderia o do Claude.
        assertNull(AgentInstructions.target(opencode, only("~/.config/opencode/AGENTS.md" to Found.NO_TEXT, "~/.claude/CLAUDE.md" to Found.USER)))
        // Com texto do usuário no arquivo próprio, ele vale (blockedBy só impede a criação).
        assertEquals(
            "~/.config/opencode/AGENTS.md",
            AgentInstructions.target(opencode, only("~/.config/opencode/AGENTS.md" to Found.USER, "~/.claude/CLAUDE.md" to Found.USER)),
        )
    }

    @Test
    fun semCreateNaoCria() {
        assertNull(AgentInstructions.target(openclaw) { Found.MISSING })
        assertEquals("~/.openclaw/workspace/AGENTS.md", AgentInstructions.target(openclaw) { Found.USER })
    }

    @Test
    fun crlfSemFimDeLinhaEUtf8VoltamComoEram() {
        for (user in listOf("Regras\r\n", "Regras\n\n", "ação ✓\n", "\uFEFFRegras\n")) {
            val added = AgentInstructions.merge(user, block)!!
            assertEquals(added, AgentInstructions.merge(added, block))
            assertEquals(user, AgentInstructions.merge(added, null))
        }
        assertEquals("Regras\n", AgentInstructions.merge(AgentInstructions.merge("Regras", block), null))
    }

    @Test
    fun blocosRepetidosViramUm() {
        val two = "A\n\n$oldBlock\nB\n\n$oldBlock\n"
        assertEquals("A\n\n$block\nB\n\n", AgentInstructions.merge(two, block))
        assertEquals("A\n\nB\n", AgentInstructions.merge(two, null))
    }

    @Test
    fun fimSemComecoNaoEBloco() {
        val text = "A $end B\n"
        assertEquals(text, AgentInstructions.merge(text, null))
        assertEquals(text, AgentInstructions.merge(AgentInstructions.merge(text, block), null))
    }

    // ---- No disco (rootfs de mentira numa pasta temporária) ----

    @get:Rule
    val tmp = TemporaryFolder()

    private fun rootfs(): Path = tmp.newFolder("rootfs").toPath().also {
        Files.createDirectories(it.resolve("root"))
        Files.createDirectories(it.resolve("etc"))
    }

    private fun Path.write(text: String) {
        Files.createDirectories(parent)
        Files.write(this, text.toByteArray(Charsets.UTF_8))
    }

    private fun Path.text() = String(Files.readAllBytes(this), Charsets.UTF_8)

    private fun Path.tempLeft() = Files.list(parent).use { s -> s.anyMatch { it.fileName.toString().startsWith(".jangada-") } }

    @Test
    fun discoCriaTrocaETira() {
        val root = rootfs()
        val file = root.resolve("root/.codex/AGENTS.md")
        AgentInstructions.apply(root, listOf("codex" to codex), enabled = true)
        assertEquals(codexBlock + "\n", file.text())
        assertFalse(file.tempLeft())
        AgentInstructions.apply(root, listOf("codex" to codex), enabled = false)
        assertFalse(Files.exists(file))
    }

    @Test
    fun discoMantemTextoEPermissoes() {
        val root = rootfs()
        val file = root.resolve("root/.codex/AGENTS.md")
        file.write("Minhas regras\r\n")
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
        AgentInstructions.apply(root, listOf("codex" to codex), enabled = true)
        assertTrue(file.text().startsWith("Minhas regras\r\n"))
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        AgentInstructions.apply(root, listOf("codex" to codex), enabled = false)
        assertEquals("Minhas regras\r\n", file.text())
    }

    @Test
    fun discoNaoMexeEmOutraCodificacao() {
        val root = rootfs()
        val file = root.resolve("root/.codex/AGENTS.md")
        Files.createDirectories(file.parent)
        val latin1 = "a\u00e7\u00e3o\n".toByteArray(Charsets.ISO_8859_1)
        Files.write(file, latin1)
        AgentInstructions.apply(root, listOf("codex" to codex), enabled = true)
        assertTrue(latin1.contentEquals(Files.readAllBytes(file)))
        assertFalse(Files.exists(root.resolve("root/.codex/AGENTS.override.md")))
    }

    @Test
    fun discoNaoSegueLinks() {
        val root = rootfs()
        val outside = tmp.newFolder("fora").toPath()
        // Link no arquivo: o alvo fora do rootfs não muda e nada é criado no lugar.
        val target = outside.resolve("AGENTS.md").also { it.write("de fora\n") }
        Files.createDirectories(root.resolve("root/.codex"))
        Files.createSymbolicLink(root.resolve("root/.codex/AGENTS.md"), target)
        AgentInstructions.apply(root, listOf("codex" to codex), enabled = true)
        assertEquals("de fora\n", target.text())
        assertTrue(Files.isSymbolicLink(root.resolve("root/.codex/AGENTS.md")))
        // Link numa pasta do caminho: nada é gravado através dele.
        Files.createSymbolicLink(root.resolve("root/.config"), outside)
        AgentInstructions.apply(root, listOf("opencode" to opencode), enabled = true)
        assertFalse(Files.exists(outside.resolve("opencode")))
    }

    @Test
    fun discoTiraDosOutrosCandidatos() {
        val root = rootfs()
        val agents = root.resolve("root/.pi/agent/AGENTS.md")
        val claude = root.resolve("root/.pi/agent/CLAUDE.md")
        AgentInstructions.apply(root, listOf("pi" to pi), enabled = true)
        assertEquals(block + "\n", agents.text())
        // O usuário cria o CLAUDE.md dele: o bloco passa para ele e o AGENTS.md do app sai.
        claude.write("Minhas regras\n")
        AgentInstructions.apply(root, listOf("pi" to pi), enabled = true)
        assertFalse(Files.exists(agents))
        assertEquals("Minhas regras\n\n$block\n", claude.text())
        AgentInstructions.apply(root, listOf("pi" to pi), enabled = false)
        assertEquals("Minhas regras\n", claude.text())
    }

    @Test
    fun discoSemHomeNaoCriaNada() {
        val root = tmp.newFolder("vazio").toPath()
        AgentInstructions.apply(root, listOf("codex" to codex), enabled = true)
        assertFalse(Files.exists(root.resolve("root")))
    }

    // ---- Concisão das respostas (ver Conciseness) ----

    @Test
    fun blocoComConcisaoSemMemoria() {
        val short = Conciseness.instruction(Conciseness.SHORT)
        val onlyConcision = AgentInstructions.block(memoryTips = false, concision = Conciseness.SHORT)!!
        assertTrue(onlyConcision.startsWith(begin + "\n"))
        assertTrue(onlyConcision.endsWith("\n" + end))
        assertTrue(onlyConcision.contains(short))
        assertFalse(onlyConcision.contains(AgentInstructions.text()))
        // Normal sem memória não tem nada a escrever.
        assertNull(AgentInstructions.block(memoryTips = false, concision = Conciseness.NORMAL))
    }

    @Test
    fun normalNaoAcrescentaSecao() {
        assertEquals(block, AgentInstructions.block(memoryTips = true, concision = Conciseness.NORMAL))
        // Um valor desconhecido também é o normal.
        assertEquals(block, AgentInstructions.block(memoryTips = true, concision = "breve"))
        // Com memória ligada, a concisão entra depois dela, separada por uma linha em branco.
        val short = Conciseness.instruction(Conciseness.SHORT)
        assertEquals("$begin\n${AgentInstructions.text()}\n\n$short\n$end", AgentInstructions.block(true, Conciseness.SHORT))
    }

    @Test
    fun discoSoComConcisaoQuandoAMemoriaEstaDesligada() {
        val root = rootfs()
        val file = root.resolve("root/.codex/AGENTS.md")
        AgentInstructions.apply(root, listOf("codex" to codex), enabled = false, concision = Conciseness.SHORT)
        assertEquals(AgentInstructions.block(false, Conciseness.SHORT)!! + "\n", file.text())
        // Desligar tudo (memória normal, nível normal) apaga o arquivo.
        AgentInstructions.apply(root, listOf("codex" to codex), enabled = false, concision = Conciseness.NORMAL)
        assertFalse(Files.exists(file))
    }

    @Test
    fun chamadasEntramSoQuandoLigadas() {
        val ligado = AgentInstructions.block(true, Conciseness.NORMAL, calls = true)!!
        assertTrue(ligado.contains(AgentInstructions.CALLS))
        assertTrue(ligado.contains("jangada-call"))
        assertTrue(ligado.contains("command-code"))
        assertFalse(block.contains("jangada-call"))
        val root = rootfs()
        val file = root.resolve("root/.codex/AGENTS.md")
        AgentInstructions.apply(root, listOf("codex" to codex), enabled = true, calls = true)
        assertTrue(file.text().contains("jangada-call"))
        AgentInstructions.apply(root, listOf("codex" to codex), enabled = true, calls = false)
        assertFalse(file.text().contains("jangada-call"))
    }

    @Test
    fun discoTemAsDuasSecoes() {
        val root = rootfs()
        val file = root.resolve("root/.codex/AGENTS.md")
        AgentInstructions.apply(root, listOf("codex" to codex), enabled = true, concision = Conciseness.SHORT)
        val text = file.text()
        assertTrue(text.contains(AgentInstructions.text("codex")))
        assertTrue(text.contains(Conciseness.instruction(Conciseness.SHORT)))
        // Voltar ao normal tira só a concisão; a memória continua.
        AgentInstructions.apply(root, listOf("codex" to codex), enabled = true, concision = Conciseness.NORMAL)
        assertEquals(codexBlock + "\n", file.text())
    }

    // ---- O texto de cada agente ----

    /** O que o app grava para um agente, com o arquivo próprio dele. */
    private fun textFor(id: String): String {
        val root = tmp.newFolder().toPath().also { Files.createDirectories(it.resolve("root")) }
        val spec = Instructions(files = listOf("~/$id.md"), create = "~/$id.md", blockedBy = emptyList())
        AgentInstructions.apply(root, listOf(id to spec), enabled = true)
        return root.resolve("root/$id.md").text()
    }

    @Test
    fun soFalaDeFerramentaQueOAgenteTem() {
        // ctx_search só existe no Antigravity; o chop só entra no Claude, no Codex e no Antigravity.
        assertTrue(textFor("antigravity").contains("ctx_search"))
        for (id in listOf("claude-code", "codex", "opencode", "command-code")) {
            assertFalse(id, textFor(id).contains("ctx_search"))
        }
        for (id in listOf("claude-code", "codex", "antigravity")) assertTrue(id, textFor(id).contains("chop"))
        for (id in listOf("opencode", "command-code")) assertFalse(id, textFor(id).contains("chop"))
    }

    @Test
    fun naoContaComORipgrepInstalado() {
        // O Debian do app não traz o rg: o agente perderia uma chamada com "command not found".
        assertTrue(textFor("codex").contains("if it is installed"))
        assertTrue(textFor("codex").contains("grep -rn"))
    }

    @Test
    fun subagenteSoEmTarefaLongaESeparada() {
        val text = textFor("claude-code")
        // Cada subagente começa do zero e gasta a mesma quota.
        assertFalse(text.contains("Prefer lightweight subagents"))
        assertTrue(text.contains("subagents only for"))
    }

    @Test
    fun antigravityRecomendaSubagenteMaisLeve() {
        val agy = textFor("antigravity")
        assertTrue(agy.contains("`flash`"))
        assertTrue(agy.contains("`flash_lite`"))
        for (id in listOf("claude-code", "codex", "opencode")) {
            assertFalse(id, textFor(id).contains("`flash_lite`"))
        }
    }

    @Test
    fun claudeRecomendaHaikuEmSubagenteRotineiro() {
        val claude = textFor("claude-code")
        assertTrue(claude.contains("`haiku`"))
        for (id in listOf("antigravity", "codex", "opencode")) {
            assertFalse(id, textFor(id).contains("`haiku`"))
        }
    }

    @Test
    fun codexRecomendaSubagenteBarato() {
        val codexText = textFor("codex")
        assertTrue(codexText.contains("`gpt-6-luna`"))
        assertTrue(codexText.contains("`gpt-6.2-sol`"))
        for (id in listOf("antigravity", "claude-code", "opencode")) {
            assertFalse(id, textFor(id).contains("`gpt-6-luna`"))
        }
    }

    @Test
    fun commandCodeAvisaSobreLimiteDeTurnosDeSubagente() {
        val cmdText = textFor("command-code")
        assertTrue(cmdText.contains("Keep subagents short and scoped"))
        for (id in listOf("antigravity", "claude-code", "codex", "opencode")) {
            assertFalse(id, textFor(id).contains("Keep subagents short and scoped"))
        }
    }

    @Test
    fun chamadasEntreAgentesDocumentamAutoStatusEAuxiliar() {
        val withCalls = AgentInstructions.block(memoryTips = true, concision = Conciseness.NORMAL, calls = true)!!
        assertTrue(withCalls.contains("--agent auto --role ROLE"))
        assertTrue(withCalls.contains("jangada-call --status"))
        assertTrue(withCalls.contains("auxiliar"))
    }

    @Test
    fun textoContinuaCurto() {
        // Vai em toda conversa: uns 400 tokens no máximo.
        for (id in listOf("claude-code", "codex", "antigravity", "opencode", "command-code")) {
            assertTrue("$id: ${textFor(id).length}", textFor(id).length < 1800)
        }
    }
}
