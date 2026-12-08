package io.nekohasekai.sagernet.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SmoothFastScrollMathTest {

    private fun repoFile(relative: String): File {
        return sequenceOf(File(relative), File("app", relative), File("../app", relative), File("..", relative))
            .firstOrNull { it.exists() } ?: File(relative)
    }

    @Test
    fun trackBounds_respectPaddingAndMargins() {
        val bounds = SmoothFastScrollMath.computeTrackBounds(
            viewHeight = 2000,
            paddingTop = 12,
            paddingBottom = 288,
            topMarginPx = 12f,
            bottomMarginPx = 12f,
            preferredThumbHeightPx = 144f,
            minThumbHeightPx = 96f,
        )
        assertEquals(24f, bounds.top, 0.01f)
        assertEquals(1700f, bounds.bottom, 0.01f)
        assertEquals(144f, bounds.thumbHeight, 0.01f)
        assertEquals(1532f, bounds.availableTrack, 0.01f)
    }

    @Test
    fun touchFraction_andThumbTop_areInverseAndClamped() {
        val bounds = SmoothFastScrollMath.computeTrackBounds(
            viewHeight = 1600,
            paddingTop = 10,
            paddingBottom = 240,
            topMarginPx = 10f,
            bottomMarginPx = 10f,
            preferredThumbHeightPx = 120f,
            minThumbHeightPx = 80f,
        )
        val topY = SmoothFastScrollMath.computeThumbTop(0f, bounds)
        val midY = SmoothFastScrollMath.computeThumbTop(0.5f, bounds)
        val botY = SmoothFastScrollMath.computeThumbTop(1f, bounds)

        assertEquals(bounds.top, topY, 0.01f)
        assertEquals(bounds.bottom - bounds.thumbHeight, botY, 0.01f)
        assertEquals(0f, SmoothFastScrollMath.computeTouchFraction(topY + 30f, 30f, bounds), 1e-4f)
        assertEquals(0.5f, SmoothFastScrollMath.computeTouchFraction(midY + 30f, 30f, bounds), 1e-4f)
        assertEquals(1f, SmoothFastScrollMath.computeTouchFraction(botY + 30f, 30f, bounds), 1e-4f)
        assertEquals(0f, SmoothFastScrollMath.computeTouchFraction(-500f, 30f, bounds), 1e-4f)
        assertEquals(1f, SmoothFastScrollMath.computeTouchFraction(5000f, 30f, bounds), 1e-4f)
    }

    @Test
    fun scrollTarget_singleAndDoubleColumn_reachTopAndBottomAndAreMonotonic() {
        val itemCount = 743
        val top = SmoothFastScrollMath.computeScrollTarget(0f, itemCount, 1, 9.5f, 180f)
        assertEquals(0, top.adapterPosition)
        assertEquals(0, top.offsetPx)
        assertFalse(top.pinToBottom)
        assertEquals(0, top.previewPosition)

        val bottom = SmoothFastScrollMath.computeScrollTarget(1f, itemCount, 1, 9.5f, 180f)
        assertEquals(742, bottom.adapterPosition)
        assertEquals(0, bottom.offsetPx)
        assertTrue(bottom.pinToBottom)
        assertEquals(742, bottom.previewPosition)

        var prevPos = -1
        for (step in 0..20) {
            val f = step / 20f
            val t = SmoothFastScrollMath.computeScrollTarget(f, 2000, 1, 10f, 160f)
            assertTrue("adapterPosition must be monotonic at step $step", t.adapterPosition >= prevPos)
            prevPos = t.adapterPosition
        }

        val gridBottom = SmoothFastScrollMath.computeScrollTarget(1f, 743, 2, 9f, 180f)
        assertEquals(742, gridBottom.adapterPosition)
        assertTrue(gridBottom.pinToBottom)
        assertEquals(742, gridBottom.previewPosition)

        val gridEvenBottom = SmoothFastScrollMath.computeScrollTarget(1f, 744, 2, 9f, 180f)
        assertEquals(742, gridEvenBottom.adapterPosition)
        assertTrue(gridEvenBottom.pinToBottom)
        assertEquals(743, gridEvenBottom.previewPosition)
    }

    @Test
    fun thumbFractionFromScroll_hidesWhenUnscrollableAndPinsEdges() {
        assertNull(SmoothFastScrollMath.computeThumbFractionFromScroll(canScrollUp = false, canScrollDown = false, 0, 100, 100))
        assertEquals(0f, SmoothFastScrollMath.computeThumbFractionFromScroll(canScrollUp = false, canScrollDown = true, 5, 100, 1000)!!, 1e-4f)
        assertEquals(1f, SmoothFastScrollMath.computeThumbFractionFromScroll(canScrollUp = true, canScrollDown = false, 895, 100, 1000)!!, 1e-4f)
        assertEquals(0.5f, SmoothFastScrollMath.computeThumbFractionFromScroll(canScrollUp = true, canScrollDown = true, 450, 100, 1000)!!, 1e-4f)
    }

    @Test
    fun formatProfilePopupText_handlesDefaultAndSortByName() {
        assertEquals("1 / 743", SmoothFastScrollMath.formatProfilePopupText(0, 743, sortByName = false, displayName = "🇭🇰 Hong Kong 01"))
        assertEquals("743 / 743", SmoothFastScrollMath.formatProfilePopupText(742, 743, sortByName = false, displayName = "US 01"))
        assertEquals("H · 10 / 743", SmoothFastScrollMath.formatProfilePopupText(9, 743, sortByName = true, displayName = "🇭🇰 hong kong 01"))
        assertEquals("香 · 2 / 10", SmoothFastScrollMath.formatProfilePopupText(1, 10, sortByName = true, displayName = "🇭🇰 香港节点"))
    }

    @Test
    fun contract_allLayoutsAndGradleMigratedAwayFromLegacyFastScroll() {
        val gradle = repoFile("build.gradle.kts").readText()
        assertFalse(
            "app/build.gradle.kts must not depend on simplecityapps recyclerview-fastscroll",
            gradle.contains("simplecityapps")
        )

        val layouts = listOf(
            "src/main/res/layout/layout_profile_list.xml",
            "src/main/res/layout/layout_group.xml",
            "src/main/res/layout/layout_route.xml",
            "src/main/res/layout/layout_rule_set_picker.xml",
            "src/main/res/layout/layout_app_list.xml",
            "src/main/res/layout/layout_apps.xml",
            "src/main/res/layout/layout_chain_settings.xml",
        )
        for (path in layouts) {
            val content = repoFile(path).readText()
            assertTrue(
                "$path must use SmoothFastScrollRecyclerView",
                content.contains("io.nekohasekai.sagernet.widget.SmoothFastScrollRecyclerView")
            )
            assertFalse(
                "$path must not reference com.simplecityapps",
                content.contains("com.simplecityapps")
            )
        }
    }

    @Test
    fun contract_smoothFastScrollAndConfigurationOptimizationsAreWired() {
        val scrollerSrc = repoFile("src/main/java/io/nekohasekai/sagernet/widget/SmoothFastScrollRecyclerView.kt").readText()
        assertTrue(scrollerSrc.contains("if (!isDragging)"))
        assertTrue(scrollerSrc.contains("setSystemGestureExclusionRects"))
        assertTrue(scrollerSrc.contains("requestDisallowInterceptTouchEvent(true)"))
        assertFalse(scrollerSrc.contains("scaledTouchSlop"))

        val configSrc = repoFile("src/main/java/io/nekohasekai/sagernet/ui/ConfigurationFragment.kt").readText()
        assertTrue(configSrc.contains("SmoothFastScrollRecyclerView.PopupTextProvider"))
        assertTrue(configSrc.contains("ProfileRenderSnapshot"))
        assertTrue(configSrc.contains("configurationListView.setHasFixedSize(true)"))
        assertTrue(configSrc.contains("isFastScrolling"))

        val dataStoreSrc = repoFile("src/main/java/io/nekohasekai/sagernet/database/DataStore.kt").readText()
        assertTrue(dataStoreSrc.contains("profileTestTsCache"))
        assertTrue(dataStoreSrc.contains("profileSpeedTestTsCache"))
    }
}
