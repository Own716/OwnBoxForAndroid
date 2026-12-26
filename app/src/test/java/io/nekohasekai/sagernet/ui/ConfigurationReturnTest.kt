package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

class ConfigurationReturnTest {
    private var visible = true
    private var ready = true
    private var closed = 0
    private var navigations = 0
    private val target = ConfigurationReturn({ visible }, { ready }, { navigations++ })

    @Test fun disabledMotionReturnsImmediatelyAndIgnoresPostedCloseCallbacks() {
        target.request(animate = false) { animated ->
            assertFalse(animated)
            closed++
            visible = false
        }
        assertEquals(1, closed)
        assertEquals(1, navigations)
        assertFalse(target.pending)
        repeat(2) { target.run() }
        assertEquals(1, navigations)
    }

    @Test fun instantCloseStillRespectsSavedStateAndCancellation() {
        ready = false
        target.request(animate = false) { visible = false }
        assertTrue(target.pending)
        assertEquals(0, navigations)
        target.cancel()
        ready = true
        target.run()
        assertEquals(0, navigations)
    }

    @Test fun missingSlideCallbacksStillNavigateOnceOnClose() {
        repeat(2) { target.request { closed++ } }
        assertEquals(1, closed)
        target.run()
        assertEquals(0, navigations)
        visible = false
        repeat(2) { target.run() }
        assertEquals(1, navigations)
        assertFalse(target.pending)
    }

    @Test fun returnStartsNearTheEndWithoutRestartingTheDrawer() {
        assertFalse(target.onSlide(0.05f))
        repeat(3) { target.request { closed++ } }
        assertFalse(target.onSlide(0.8f))
        assertFalse(target.onSlide(0.11f))
        target.run()
        assertEquals(0, navigations)
        assertTrue(target.onSlide(0.1f))
        assertFalse(target.onSlide(0.03f))
        assertEquals(0, navigations) // Never navigate inside a layout callback.
        target.run()
        assertEquals(1, navigations)
        assertEquals(1, closed)
        visible = false
        repeat(2) { target.run() }
        assertEquals(1, navigations)
    }

    @Test fun reversingOrCancellingTheSlideInvalidatesThePostedReturn() {
        target.request { closed++ }
        assertTrue(target.onSlide(0.09f))
        assertFalse(target.onSlide(0.55f))
        target.run()
        assertEquals(0, navigations)
        assertTrue(target.onSlide(0.04f))
        target.cancel()
        target.run()
        assertFalse(target.pending)
        target.request { closed++ }
        target.run()
        assertEquals(0, navigations)
        assertEquals(2, closed)
    }

    @Test fun stateSavedBeforeTailCallbackDefersTheReturn() {
        target.request { closed++ }
        assertTrue(target.onSlide(0.07f))
        ready = false
        target.run()
        assertTrue(target.pending)
        assertEquals(0, navigations)
        visible = false
        ready = true
        repeat(2) { target.run() }
        assertEquals(1, navigations)
    }

    @Test fun backWithoutDrawerDoesNotWaitForClose() {
        visible = false
        target.request { closed++ }
        assertEquals(0, closed)
        assertEquals(1, navigations)
    }

    @Test fun interruptedReturnCannotOverrideNewNavigation() {
        target.request { closed++ }
        target.cancel()
        visible = false
        target.run()
        assertEquals(0, navigations)
    }

    @Test fun stateSavedDuringCloseRetriesOnceOnResume() {
        target.request { closed++ }
        visible = false
        ready = false
        target.run()
        assertTrue(target.pending)
        assertEquals(0, navigations)
        ready = true
        repeat(2) { target.run() }
        assertEquals(1, navigations)
    }

    @Test fun bothBaseThemesSupplyMaterialButtonColors() {
        val xml = File("src/main/res/values/themes.xml")
        val styles = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(if (xml.exists()) xml else File("app", xml.path)).getElementsByTagName("style")
        for (name in listOf("Theme.SagerNet", "Theme.SagerNet.Dialog")) {
            val style = (0 until styles.length).map { styles.item(it) as Element }
                .single { it.getAttribute("name") == name }
            val items = style.getElementsByTagName("item")
            val values = (0 until items.length).map { items.item(it) as Element }
                .associate { it.getAttribute("name") to it.textContent.trim() }
            for (attr in listOf("colorSecondaryContainer", "colorOnSecondaryContainer", "colorOutline")) {
                val value = values[attr].orEmpty()
                assertTrue("$name must resolve $attr", value.isNotBlank() && value != "@null")
                if (value.startsWith("?attr/")) {
                    assertTrue("$name must supply $value", value.substringAfter('/') in values)
                }
            }
        }
    }
}
