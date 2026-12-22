package io.github.jonjonesbr.jangada

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Telas abertas a outros apps: só as que existem para isso. */
class ManifestTest {

    private val activities: List<Element> = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(File("src/main/AndroidManifest.xml"))
        .getElementsByTagName("activity")
        .let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

    @Test
    fun soEntradasPrevistasFicamAbertasAOutrosApps() {
        val exported = activities.filter { it.getAttribute("android:exported") == "true" }
            .map { it.getAttribute("android:name") }.toSet()
        assertEquals(setOf(".HomeActivity", ".JobLinkActivity", ".ShareActivity"), exported)
    }

    @Test
    fun linkDeTrabalhoTemUmaSoTela() {
        val withLink = activities.filter { activity ->
            val data = activity.getElementsByTagName("data")
            (0 until data.length).any { (data.item(it) as Element).getAttribute("android:scheme") == JobDeepLink.SCHEME }
        }.map { it.getAttribute("android:name") }
        assertEquals(listOf(".JobLinkActivity"), withLink)
    }
}
