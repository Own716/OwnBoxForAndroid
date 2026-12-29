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

    @Test fun smoothReturnOnlyPostsAtTheTailAndNavigatesOnce() {
        for (hz in listOf(60, 90, 120, 144)) {
            val before = navigations
            target.request(refreshRateHz = hz.toFloat()) { animated ->
                assertTrue(animated)
                closed++
            }
            fun slide(offset: Float, frame: Int) = target.onSlide(offset, 1000L + frame * 1000L / hz)
            repeat(8) { assertFalse(slide(0.92f - it * 0.10f, it)) }
            assertFalse(slide(0.16f, 8))
            target.run()
            assertEquals(before, navigations)
            assertTrue(slide(0.15f, 9))
            assertFalse(slide(0.12f, 10))
            assertFalse(slide(0.09f, 11))
            assertEquals(before, navigations)
            repeat(2) { target.run() }
            assertEquals(before + 1, navigations)
            assertEquals(navigations, closed)
        }
    }

    @Test fun lateOrMissingFrameKeepsTheOriginalThresholdForTheWholeClose() {
        for (times in listOf(
            listOf(100L, 108L, 125L), // missed a 120 Hz frame
            listOf(100L, 108L, 108L),
            listOf(0L, 108L, 116L),
            listOf(100L, 108L, 104L),
        )) {
            target.request(refreshRateHz = 120f) { closed++ }
            times.forEachIndexed { i, t -> assertFalse(target.onSlide(0.95f - i * 0.1f, t)) }
            repeat(6) { assertFalse(target.onSlide(0.70f - it * 0.10f, times.last() + 8L * (it + 1))) }
            assertFalse(target.onSlide(0.13f, times.last() + 56L))
            target.run()
            assertTrue(target.pending)
            assertTrue(target.onSlide(0.10f, times.last() + 64L))
            target.run()
            assertEquals(closed, navigations)
        }
    }

    @Test fun shortOrUnmeasuredCloseCannotAdvanceNavigation() {
        for (hz in listOf(0f, 30f, Float.NaN, Float.POSITIVE_INFINITY, 120f)) {
            target.request(refreshRateHz = hz) { closed++ }
            assertFalse(target.onSlide(0.20f, 100L))
            assertFalse(target.onSlide(0.15f, 108L))
            if (hz != 120f) {
                repeat(5) { assertFalse(target.onSlide(0.14f - it * 0.005f, 116L + 8L * it)) }
            }
            assertTrue(target.onSlide(0.1f, 160L))
            target.run()
            assertEquals(closed, navigations)
        }
    }

    @Test fun reversingOrCancellingAnEarlyPostClearsItsSamples() {
        target.request(refreshRateHz = 120f) { closed++ }
        repeat(5) { assertFalse(target.onSlide(0.8f - it * 0.12f, 100L + 8L * it)) }
        assertTrue(target.onSlide(0.14f, 140L))
        assertFalse(target.onSlide(0.17f, 148L))
        target.run()
        assertEquals(0, navigations)
        target.cancel()
        target.request(refreshRateHz = 120f) { closed++ }
        assertFalse(target.onSlide(0.14f, 156L))
        target.run()
        assertEquals(0, navigations)
        assertTrue(target.onSlide(0.09f, 164L))
        target.run()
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
