package io.github.jonjonesbr.jangada.chat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class McpServersTest {

    private val local = McpServers.parse("banco", "npx -y 'pacote com espaço' --db /root/a.db", "TOKEN=\${MINHA_CHAVE}\nMODO=x=y")
    private val remote = McpServers.parse("docs", "https://exemplo.com/mcp", "Authorization: Bearer \${MINHA_CHAVE}")
    private val old = McpServers.parse("velho", "https://exemplo.com/sse", "")
    private val secret = { name: String -> if (name == "MINHA_CHAVE") "abc$1" else null }

    private fun reason(block: () -> Unit): McpServers.Reason? = try {
        block()
        null
    } catch (e: McpServers.Invalid) {
        e.reason
    }

    @Test
    fun leOQueFoiDigitado() {
        assertEquals(listOf("npx", "-y", "pacote com espaço", "--db", "/root/a.db"), local.command)
        assertEquals(mapOf("TOKEN" to "\${MINHA_CHAVE}", "MODO" to "x=y"), local.values)
        assertEquals(local, McpServers.parse(local.name, local.target, McpServers.formatValues(local)))
        assertEquals(remote, McpServers.parse(remote.name, remote.target, McpServers.formatValues(remote)))
    }

    @Test
    fun recusaOQueNaoServe() {
        assertEquals(McpServers.Reason.NAME, reason { McpServers.parse("com espaço", "npx x", "") })
        assertEquals(McpServers.Reason.TARGET, reason { McpServers.parse("a", "  ", "") })
        assertEquals(McpServers.Reason.TARGET, reason { McpServers.parse("a", "npx 'aberto", "") })
        assertEquals(McpServers.Reason.INSECURE_URL, reason { McpServers.parse("a", "http://exemplo.com/mcp", "") })
        assertEquals(McpServers.Reason.INSECURE_URL, reason { McpServers.parse("a", "http://localhost.exemplo.com/", "") })
        assertNull(reason { McpServers.parse("a", "http://localhost:3000/mcp", "") })
        assertEquals(McpServers.Reason.VALUES, reason { McpServers.parse("a", "npx x", "sem valor") })
        assertEquals(McpServers.Reason.JSON, reason { McpServers.parseSnippet("isto não é json") })
    }

    @Test
    fun guardaELeDeVolta() {
        val servers = listOf(local, remote.copy(enabled = false))
        assertEquals(servers, McpServers.fromJson(McpServers.toJson(servers)))
        assertEquals(emptyList<McpServer>(), McpServers.fromJson("estragado"))
        assertEquals(emptyList<McpServer>(), McpServers.fromJson(""))
    }

    @Test
    fun leOTrechoDosProjetos() {
        val snippet = """{"mcpServers":{"arquivos":{"command":"npx","args":["-y","srv","/root"],"env":{"A":"1"}},
            "remoto":{"type":"http","url":"https://exemplo.com/mcp","headers":{"X":"2"}}}}"""
        val servers = McpServers.parseSnippet(snippet).associateBy { it.name }
        assertEquals(McpServer("arquivos", listOf("npx", "-y", "srv", "/root"), values = mapOf("A" to "1")), servers["arquivos"])
        assertEquals(McpServer("remoto", url = "https://exemplo.com/mcp", values = mapOf("X" to "2")), servers["remoto"])
    }

    @Test
    fun configuracaoDoClaudeTrocaAsChaves() {
        val servers = JSONObject(McpServers.claudeConfig(listOf(local, remote, old.copy(enabled = false)), secret)!!).getJSONObject("mcpServers")
        assertEquals(2, servers.length())
        val stdio = servers.getJSONObject("banco")
        assertEquals("npx", stdio.getString("command"))
        assertEquals("pacote com espaço", stdio.getJSONArray("args").getString(1))
        assertEquals("abc$1", stdio.getJSONObject("env").getString("TOKEN"))
        assertEquals("Bearer abc$1", servers.getJSONObject("docs").getJSONObject("headers").getString("Authorization"))
        assertNull(McpServers.claudeConfig(listOf(local.copy(enabled = false)), secret))
    }

    @Test
    fun acpSoRecebeORemotoQueOAgenteAceita() {
        val all = listOf(local, remote, old)
        val basic = McpServers.acpServers(all, http = false, sse = false, secret = secret)
        assertEquals(1, basic.length())
        val stdio = basic.getJSONObject(0)
        assertEquals("/usr/bin/env", stdio.getString("command"))
        assertEquals("npx", stdio.getJSONArray("args").getString(0))
        assertEquals("abc$1", stdio.getJSONArray("env").getJSONObject(0).getString("value"))

        val full = McpServers.acpServers(all, http = true, sse = true, secret = secret)
        assertEquals(listOf("http", "sse"), (1..2).map { full.getJSONObject(it).getString("type") })
        assertEquals("Authorization", full.getJSONObject(1).getJSONArray("headers").getJSONObject(0).getString("name"))
    }

    @Test
    fun avisaDasChavesQueFaltam() {
        assertEquals(listOf("MINHA_CHAVE"), McpServers.missingKeys(local) { false })
        assertEquals(emptyList<String>(), McpServers.missingKeys(local) { true })
        if (McpServers.missingKeys(old) { false }.isNotEmpty()) fail("sem referência")
    }

    @Test
    fun overridesPorPastaValemSobreOPadraoELimpamQuandoIgualAoGeral() {
        val global = listOf(local, remote.copy(enabled = false))
        var overrides = emptyMap<String, Map<String, Boolean>>()
        // Desligar "banco" só no projeto "app" e ligar "docs" nele.
        overrides = McpServers.withOverride(overrides, "app", "banco", enabled = false, globalEnabled = true)
        overrides = McpServers.withOverride(overrides, "app", "docs", enabled = true, globalEnabled = false)

        val effective = McpServers.effectiveForFolder(global, overrides["app"].orEmpty())
        assertEquals(listOf(false, true), effective.map { it.enabled })
        // Outro projeto continua no padrão geral.
        assertEquals(listOf(true, false), McpServers.effectiveForFolder(global, overrides["outro"].orEmpty()).map { it.enabled })

        // Serialização e leitura preservam tudo e ignoram lixo.
        assertEquals(overrides, McpServers.parseOverrides(McpServers.overridesToJson(overrides)))
        assertEquals(emptyMap<String, Map<String, Boolean>>(), McpServers.parseOverrides("lixo"))

        // Voltar um servidor ao padrão global remove o override dele.
        overrides = McpServers.withOverride(overrides, "app", "banco", enabled = true, globalEnabled = true)
        assertEquals(mapOf("app" to mapOf("docs" to true)), overrides)

        // Renomear pasta e servidor acompanha; apagar servidor ou limpar pasta remove.
        overrides = McpServers.renameFolder(overrides, "app", "app2")
        assertEquals(mapOf("app2" to mapOf("docs" to true)), overrides)
        overrides = McpServers.renameServer(overrides, "docs", "doc2")
        assertEquals(mapOf("app2" to mapOf("doc2" to true)), overrides)
        assertEquals(emptyMap<String, Map<String, Boolean>>(), McpServers.renameServer(overrides, "doc2", null))
        assertEquals(emptyMap<String, Map<String, Boolean>>(), McpServers.clearFolder(overrides, "app2"))
    }
}
