package io.github.jonjonesbr.jangada.linux

import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SkillsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var home: File
    private lateinit var skills: Skills

    @Before
    fun montar() {
        home = File(tmp.root, "root").apply { mkdirs() }
        skills = Skills(tmp.root)
    }

    private fun write(place: String, name: String, text: String) =
        File(home, "$place/$name").apply { mkdirs() }.resolve("SKILL.md").writeText(text)

    @Test
    fun criaUmaVezSoParaTodosOsAgentes() {
        assertNull(skills.create("revisar", "Usa \"aspas\"\ne: dois pontos", "Leia tudo."))
        val skill = skills.list().single()
        assertEquals("revisar", skill.name)
        assertEquals("Usa \"aspas\" e: dois pontos", skill.description)
        // O Codex chega ao mesmo arquivo pelo link.
        assertTrue(File(home, ".agents/skills/revisar/SKILL.md").readText().contains("Leia tudo."))
        assertEquals(Skills.Problem.EXISTS, skills.create("revisar", "x", "y"))
        assertEquals(Skills.Problem.NAME, skills.create("../fora", "x", "y"))
        assertEquals(Skills.Problem.DESCRIPTION, skills.create("outra", "  ", "y"))

        skills.delete(skill)
        assertEquals(emptyList<Skills.Skill>(), skills.list())
        assertFalse(Files.isSymbolicLink(File(home, ".agents/skills/revisar").toPath()))
    }

    @Test
    fun achaAsDoProjetoEAsQueSaoLinks() {
        write("projetos/app/.claude/skills", "do-projeto", "---\nname: x\ndescription: >-\n  primeira\n  segunda\n---\noi")
        write("repo", "minha", "---\ndescription: 'da minha pasta'\n---\noi")
        File(home, ".claude/skills").mkdirs()
        Files.createSymbolicLink(File(home, ".claude/skills/minha").toPath(), Paths.get("/root/repo/minha"))
        File(home, ".claude/skills/sem-arquivo").mkdirs()

        assertEquals(listOf("minha"), skills.list().map { it.name })
        val all = skills.list("app")
        assertEquals(listOf("da minha pasta", "primeira segunda"), all.map { it.description })
        assertEquals(listOf(null, "app"), all.map { it.project })

        // Apagar o que é link não apaga a pasta de verdade.
        skills.delete(all.first())
        assertTrue(File(home, "repo/minha/SKILL.md").exists())
        assertEquals(emptyList<Skills.Skill>(), skills.list())
    }

    @Test
    fun linkQueSaiDoDebianNaoELido() {
        val outside = tmp.newFolder("fora-do-debian")
        val inner = Skills(File(tmp.root, "root"))
        File(outside, "SKILL.md").writeText("segredo")
        File(home, "root/.claude/skills").mkdirs()
        Files.createSymbolicLink(File(home, "root/.claude/skills/x").toPath(), Paths.get("../../../../../fora-do-debian"))
        assertEquals(emptyList<Skills.Skill>(), inner.list())
    }
}
