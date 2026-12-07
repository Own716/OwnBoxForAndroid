package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class MainSnackbarLayoutPolicyTest {

    @Test
    fun `style 0 connected places snackbar above stats bar when stats bar is taller than fab`() {
        val margin = MainSnackbarLayoutPolicy.anchorBottomMarginPx(
            coordinatorHeightPx = 2400,
            statsVisible = true,
            statsVisualTopPx = 2120,
            statsFallbackBottomMarginPx = 60,
            statsFallbackHeightPx = 220,
            fabVisible = true,
            fabVisualTopPx = null,
            fabFallbackBottomMarginPx = 100,
            fabFallbackHeightPx = 138,
            navBottomInsetPx = 48,
            gapAboveOverlayPx = 24,
            baseBottomGapPx = 36,
        )
        assertEquals(304, margin)
    }

    @Test
    fun `style 1 connected places snackbar above protruding center fab`() {
        val margin = MainSnackbarLayoutPolicy.anchorBottomMarginPx(
            coordinatorHeightPx = 2400,
            statsVisible = true,
            statsVisualTopPx = 2160,
            statsFallbackBottomMarginPx = 60,
            statsFallbackHeightPx = 180,
            fabVisible = true,
            fabVisualTopPx = null,
            fabFallbackBottomMarginPx = 180,
            fabFallbackHeightPx = 160,
            navBottomInsetPx = 48,
            gapAboveOverlayPx = 24,
            baseBottomGapPx = 36,
        )
        assertEquals(364, margin)
    }

    @Test
    fun `style 2 connected places snackbar above anchored center fab visual top`() {
        val margin = MainSnackbarLayoutPolicy.anchorBottomMarginPx(
            coordinatorHeightPx = 2400,
            statsVisible = true,
            statsVisualTopPx = 2180,
            statsFallbackBottomMarginPx = 0,
            statsFallbackHeightPx = 220,
            fabVisible = true,
            fabVisualTopPx = 2096,
            fabFallbackBottomMarginPx = 136,
            fabFallbackHeightPx = 168,
            navBottomInsetPx = 48,
            gapAboveOverlayPx = 24,
            baseBottomGapPx = 36,
        )
        assertEquals(328, margin)
    }

    @Test
    fun `disconnected state with visible fab places snackbar above resting fab`() {
        val margin = MainSnackbarLayoutPolicy.anchorBottomMarginPx(
            coordinatorHeightPx = 2400,
            statsVisible = false,
            statsVisualTopPx = 2400,
            statsFallbackBottomMarginPx = 60,
            statsFallbackHeightPx = 180,
            fabVisible = true,
            fabVisualTopPx = null,
            fabFallbackBottomMarginPx = 102,
            fabFallbackHeightPx = 162,
            navBottomInsetPx = 48,
            gapAboveOverlayPx = 24,
            baseBottomGapPx = 36,
        )
        assertEquals(288, margin)
    }

    @Test
    fun `scroll hidden stats bar drops snackbar cleanly above lowered resting fab`() {
        val margin = MainSnackbarLayoutPolicy.anchorBottomMarginPx(
            coordinatorHeightPx = 2400,
            statsVisible = false,
            statsVisualTopPx = 2450,
            statsFallbackBottomMarginPx = 60,
            statsFallbackHeightPx = 180,
            fabVisible = true,
            fabVisualTopPx = null,
            fabFallbackBottomMarginPx = 102,
            fabFallbackHeightPx = 162,
            navBottomInsetPx = 48,
            gapAboveOverlayPx = 24,
            baseBottomGapPx = 36,
        )
        assertEquals(288, margin)
    }

    @Test
    fun `hidden bottom controls fall back to navigation inset plus base gap`() {
        val margin = MainSnackbarLayoutPolicy.anchorBottomMarginPx(
            coordinatorHeightPx = 2400,
            statsVisible = false,
            statsVisualTopPx = 2160,
            statsFallbackBottomMarginPx = 60,
            statsFallbackHeightPx = 180,
            fabVisible = false,
            fabVisualTopPx = 2100,
            fabFallbackBottomMarginPx = 102,
            fabFallbackHeightPx = 162,
            navBottomInsetPx = 54,
            gapAboveOverlayPx = 24,
            baseBottomGapPx = 36,
        )
        assertEquals(90, margin)
    }

    @Test
    fun `pre layout state without coordinator height uses fallback dimensions`() {
        val margin = MainSnackbarLayoutPolicy.anchorBottomMarginPx(
            coordinatorHeightPx = 0,
            statsVisible = true,
            statsVisualTopPx = null,
            statsFallbackBottomMarginPx = 60,
            statsFallbackHeightPx = 192,
            fabVisible = true,
            fabVisualTopPx = null,
            fabFallbackBottomMarginPx = 80,
            fabFallbackHeightPx = 140,
            navBottomInsetPx = 48,
            gapAboveOverlayPx = 24,
            baseBottomGapPx = 36,
        )
        assertEquals(276, margin)
    }

    @Test
    fun `negative or zero inputs always clamp safely to non negative margin`() {
        val margin = MainSnackbarLayoutPolicy.anchorBottomMarginPx(
            coordinatorHeightPx = -100,
            statsVisible = false,
            statsVisualTopPx = -50,
            statsFallbackBottomMarginPx = -20,
            statsFallbackHeightPx = -30,
            fabVisible = true,
            fabVisualTopPx = -10,
            fabFallbackBottomMarginPx = -15,
            fabFallbackHeightPx = -25,
            navBottomInsetPx = -40,
            gapAboveOverlayPx = -12,
            baseBottomGapPx = -8,
        )
        assertEquals(0, margin)
    }
}
