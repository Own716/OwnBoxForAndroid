package io.nekohasekai.sagernet.widget

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** Equal actions, or a weighted label followed by a compact status/action. */
class AdaptiveActionRow @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private val gap = (8 * resources.displayMetrics.density).roundToInt()
    private val equalActions by lazy {
        childCount > 2 || (getChildAt(1).layoutParams as LayoutParams).weight > 0f
    }

    init {
        isBaselineAligned = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (childCount >= 2 && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val children = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != View.GONE }
            if (children.isEmpty()) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight -
                gap * (children.size - 1)
            val weighted = equalActions || children.size == 1
            val share = if (weighted) {
                available / children.size
            } else {
                val natural = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                children.last().measure(natural, natural)
                available - children.last().measuredWidth
            }
            // Measure again after changes to language, font scale or visible actions.
            val stack = share <= 0 || if (weighted) children.any { !it.fits(share) }
                else !children.first().fits(share)
            orientation = if (stack) VERTICAL else HORIZONTAL
            for ((i, child) in children.withIndex()) {
                val stretch = i == 0 || weighted
                (child.layoutParams as LayoutParams).apply {
                    width = when {
                        !stretch -> ViewGroup.LayoutParams.WRAP_CONTENT
                        stack -> ViewGroup.LayoutParams.MATCH_PARENT
                        else -> 0
                    }
                    weight = if (stretch && !stack) 1f else 0f
                    height = if (equalActions && !stack) ViewGroup.LayoutParams.MATCH_PARENT
                        else ViewGroup.LayoutParams.WRAP_CONTENT
                    marginStart = if (i > 0 && !stack) gap else 0
                    // onMeasure runs after Android has resolved relative margins.
                    resolveLayoutDirection(this@AdaptiveActionRow.layoutDirection)
                    topMargin = if (i > 0 && stack) gap / 2 else 0
                }
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun View.fits(space: Int): Boolean {
        measure(MeasureSpec.makeMeasureSpec(space, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        return when (this) {
            is TextView -> fitsLabel()
            is ViewGroup -> (0 until childCount).all { (getChildAt(it) as? TextView)?.fitsLabel() != false }
            else -> true
        }
    }

    private fun TextView.fitsLabel(): Boolean =
        (lineCount <= 1 || (lineCount == 2 && text.any { it.isWhitespace() })) &&
            layout?.let { lines ->
                lines.lineCount > 0 && lines.getLineEnd(lines.lineCount - 1) == lines.text.length &&
                    (0 until lines.lineCount).none {
                        lines.getEllipsisCount(it) > 0 || lines.getLineMax(it) > lines.width + 1
                    }
            } != false
}
