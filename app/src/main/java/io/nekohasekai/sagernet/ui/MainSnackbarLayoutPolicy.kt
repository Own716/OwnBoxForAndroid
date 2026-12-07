package io.nekohasekai.sagernet.ui

object MainSnackbarLayoutPolicy {

    /**
     * Computes the bottom margin (in px) for the invisible Snackbar anchor view inside
     * [MainActivity]'s root CoordinatorLayout so Snackbars always sit cleanly above both
     * the bottom StatsBar and the floating action button container in all styles and states.
     */
    fun anchorBottomMarginPx(
        coordinatorHeightPx: Int,
        statsVisible: Boolean,
        statsVisualTopPx: Int?,
        statsFallbackBottomMarginPx: Int,
        statsFallbackHeightPx: Int,
        fabVisible: Boolean,
        fabVisualTopPx: Int?,
        fabFallbackBottomMarginPx: Int,
        fabFallbackHeightPx: Int,
        navBottomInsetPx: Int,
        gapAboveOverlayPx: Int,
        baseBottomGapPx: Int,
    ): Int {
        val statsOccupied = if (statsVisible) {
            occupiedHeightFromBottom(
                coordinatorHeightPx = coordinatorHeightPx,
                visualTopPx = statsVisualTopPx,
                fallbackBottomMarginPx = statsFallbackBottomMarginPx,
                fallbackHeightPx = statsFallbackHeightPx,
            )
        } else {
            0
        }

        val fabOccupied = if (fabVisible) {
            occupiedHeightFromBottom(
                coordinatorHeightPx = coordinatorHeightPx,
                visualTopPx = fabVisualTopPx,
                fallbackBottomMarginPx = fabFallbackBottomMarginPx,
                fallbackHeightPx = fabFallbackHeightPx,
            )
        } else {
            0
        }

        val highestOverlay = maxOf(statsOccupied, fabOccupied)
        val rawMargin = if (highestOverlay > 0) {
            highestOverlay + gapAboveOverlayPx.coerceAtLeast(0)
        } else {
            navBottomInsetPx.coerceAtLeast(0) + baseBottomGapPx.coerceAtLeast(0)
        }
        return rawMargin.coerceAtLeast(0)
    }

    private fun occupiedHeightFromBottom(
        coordinatorHeightPx: Int,
        visualTopPx: Int?,
        fallbackBottomMarginPx: Int,
        fallbackHeightPx: Int,
    ): Int {
        if (coordinatorHeightPx > 0 && visualTopPx != null && visualTopPx in 0 until coordinatorHeightPx) {
            return (coordinatorHeightPx - visualTopPx).coerceAtLeast(0)
        }
        return (fallbackBottomMarginPx.coerceAtLeast(0) + fallbackHeightPx.coerceAtLeast(0))
    }
}
