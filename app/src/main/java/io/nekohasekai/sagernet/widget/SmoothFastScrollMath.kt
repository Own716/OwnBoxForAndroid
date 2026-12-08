package io.nekohasekai.sagernet.widget

import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Pure math helpers for [SmoothFastScrollRecyclerView], kept free of Android View
 * dependencies so they can be verified directly in JVM unit tests.
 */
object SmoothFastScrollMath {

    data class TrackBounds(
        val top: Float,
        val bottom: Float,
        val thumbHeight: Float,
        val availableTrack: Float,
    )

    data class ScrollTarget(
        val adapterPosition: Int,
        val offsetPx: Int,
        val pinToBottom: Boolean,
        val previewPosition: Int,
    )

    fun computeTrackBounds(
        viewHeight: Int,
        paddingTop: Int,
        paddingBottom: Int,
        topMarginPx: Float,
        bottomMarginPx: Float,
        preferredThumbHeightPx: Float,
        minThumbHeightPx: Float,
    ): TrackBounds {
        val top = paddingTop.toFloat() + topMarginPx
        val bottom = (viewHeight.toFloat() - paddingBottom.toFloat() - bottomMarginPx).coerceAtLeast(top)
        val trackHeight = (bottom - top).coerceAtLeast(0f)
        val thumbHeight = if (trackHeight <= 0f) {
            0f
        } else {
            preferredThumbHeightPx
                .coerceAtMost(trackHeight * 0.5f)
                .coerceAtLeast(minThumbHeightPx.coerceAtMost(trackHeight))
        }
        val availableTrack = (trackHeight - thumbHeight).coerceAtLeast(0f)
        return TrackBounds(
            top = top,
            bottom = bottom,
            thumbHeight = thumbHeight,
            availableTrack = availableTrack,
        )
    }

    fun computeTouchFraction(
        fingerY: Float,
        touchOffset: Float,
        bounds: TrackBounds,
    ): Float {
        if (bounds.availableTrack <= 0f) return 0f
        return ((fingerY - touchOffset - bounds.top) / bounds.availableTrack).coerceIn(0f, 1f)
    }

    fun computeThumbTop(fraction: Float, bounds: TrackBounds): Float {
        return bounds.top + fraction.coerceIn(0f, 1f) * bounds.availableTrack
    }

    fun computeScrollTarget(
        fraction: Float,
        itemCount: Int,
        spanCount: Int,
        visibleRowsEstimate: Float,
        avgRowHeightPx: Float,
    ): ScrollTarget {
        if (itemCount <= 0) return ScrollTarget(0, 0, pinToBottom = false, previewPosition = 0)
        val safeSpan = spanCount.coerceAtLeast(1)
        val totalRows = (itemCount + safeSpan - 1) / safeSpan
        val f = fraction.coerceIn(0f, 1f)
        val previewPosition = (f * (itemCount - 1)).roundToInt().coerceIn(0, itemCount - 1)

        if (f <= 0.002f) {
            return ScrollTarget(0, 0, pinToBottom = false, previewPosition = 0)
        }
        if (f >= 0.996f) {
            val lastRowStart = ((totalRows - 1) * safeSpan).coerceIn(0, itemCount - 1)
            return ScrollTarget(
                adapterPosition = lastRowStart,
                offsetPx = 0,
                pinToBottom = true,
                previewPosition = itemCount - 1,
            )
        }

        val clampedVisibleRows = visibleRowsEstimate.coerceIn(1f, totalRows.toFloat())
        val scrollableRows = (totalRows - clampedVisibleRows).coerceAtLeast(0f)
        if (scrollableRows <= 0.001f) {
            return ScrollTarget(0, 0, pinToBottom = false, previewPosition = previewPosition)
        }

        val exactRow = (f * scrollableRows).coerceIn(0f, (totalRows - 1).toFloat())
        val targetRow = floor(exactRow).toInt().coerceIn(0, totalRows - 1)
        val subRowFraction = (exactRow - targetRow).coerceIn(0f, 0.999f)
        val offsetPx = -(subRowFraction * avgRowHeightPx.coerceAtLeast(0f)).roundToInt()
        val adapterPos = (targetRow * safeSpan).coerceIn(0, itemCount - 1)

        return ScrollTarget(
            adapterPosition = adapterPos,
            offsetPx = offsetPx,
            pinToBottom = false,
            previewPosition = previewPosition,
        )
    }

    fun computeThumbFractionFromScroll(
        canScrollUp: Boolean,
        canScrollDown: Boolean,
        scrollOffset: Int,
        scrollExtent: Int,
        scrollRange: Int,
    ): Float? {
        if (!canScrollUp && !canScrollDown) return null
        if (!canScrollUp) return 0f
        if (!canScrollDown) return 1f
        val maxOffset = (scrollRange - scrollExtent).coerceAtLeast(1)
        return (scrollOffset.toFloat() / maxOffset.toFloat()).coerceIn(0f, 1f)
    }

    fun extractLeadingLabelChar(name: String): String {
        var i = 0
        while (i < name.length) {
            val cp = Character.codePointAt(name, i)
            val charCount = Character.charCount(cp)
            when {
                cp in 'A'.code..'Z'.code -> return String(Character.toChars(cp))
                cp in 'a'.code..'z'.code -> return String(Character.toChars(cp)).uppercase()
                cp in '0'.code..'9'.code -> return String(Character.toChars(cp))
                Character.isIdeographic(cp) -> return String(Character.toChars(cp))
            }
            i += charCount
        }
        return ""
    }

    fun formatProfilePopupText(
        position: Int,
        itemCount: Int,
        sortByName: Boolean,
        displayName: String?,
    ): String {
        if (itemCount <= 0) return ""
        val indexLabel = "${(position + 1).coerceIn(1, itemCount)} / $itemCount"
        if (sortByName && !displayName.isNullOrBlank()) {
            val lead = extractLeadingLabelChar(displayName)
            if (lead.isNotEmpty()) {
                return "$lead · $indexLabel"
            }
        }
        return indexLabel
    }
}
