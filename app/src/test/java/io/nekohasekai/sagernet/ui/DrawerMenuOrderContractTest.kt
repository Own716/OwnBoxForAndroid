package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class DrawerMenuOrderContractTest {

    private fun sourceFile(relative: String): File {
        return sequenceOf(File(relative), File("app", relative), File("../app", relative))
            .firstOrNull { it.exists() } ?: File(relative)
    }

    @Test
    fun drawerMenu_ordersMiscAndAboutItemsAsExpected() {
        val xml = sourceFile("src/main/res/menu/main_drawer_menu.xml").readText()
        val expectedOrder = listOf(
            "@+id/nav_dashboard",
            "@+id/nav_diagnostics",
            "@+id/nav_connections",
            "@+id/nav_live_graphs",
            "@+id/nav_tools",
            "@+id/nav_logcat",
            "@+id/nav_faq",
            "@+id/nav_docs",
        )

        val positions = expectedOrder.map { token ->
            val idx = xml.indexOf(token)
            assertTrue("main_drawer_menu.xml must declare $token", idx >= 0)
            token to idx
        }

        for (i in 0 until positions.size - 1) {
            val (firstToken, firstPos) = positions[i]
            val (secondToken, secondPos) = positions[i + 1]
            assertTrue(
                "$firstToken must appear before $secondToken in main_drawer_menu.xml",
                firstPos < secondPos
            )
        }

        val dashboardItemBlock = xml
            .substringAfter("@+id/nav_dashboard")
            .substringBefore("/>")
        assertTrue(
            "nav_dashboard must default to android:visible=\"false\" to avoid startup flash",
            dashboardItemBlock.contains("android:visible=\"false\"")
        )
    }

    @Test
    fun drawerProxyMode_doesNotUseMatchParentRawViewSpacerInWrapContentRow() {
        val layoutFile = sourceFile("src/main/res/layout/layout_drawer_proxy_mode.xml")
        val doc = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }.newDocumentBuilder().parse(layoutFile)

        val androidNs = "http://schemas.android.com/apk/res/android"
        val views = doc.getElementsByTagName("View")
        for (i in 0 until views.length) {
            val node = views.item(i) as? org.w3c.dom.Element ?: continue
            val parent = node.parentNode as? org.w3c.dom.Element ?: continue
            val parentHeight = parent.getAttributeNS(androidNs, "layout_height")
            val viewHeight = node.getAttributeNS(androidNs, "layout_height")
            assertFalse(
                "Raw <View> inside wrap_content container must not use layout_height=\"match_parent\"",
                parentHeight == "wrap_content" && viewHeight == "match_parent",
            )
        }

        val rawXml = layoutFile.readText()
        assertTrue(rawXml.contains("android:id=\"@+id/btn_mode_smart\""))
        assertTrue(rawXml.contains("android:id=\"@+id/btn_mode_global\""))
        assertTrue(rawXml.contains("android:minHeight=\"42dp\""))
    }
}
