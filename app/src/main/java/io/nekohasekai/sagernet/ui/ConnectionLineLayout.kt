package io.nekohasekai.sagernet.ui

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout

/** Stack the two groups when their labels would otherwise compete for the same line. */
class ConnectionLineLayout(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec) - paddingStart - paddingEnd
        var required = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            measureChildWithMargins(child, widthMeasureSpec, 0, heightMeasureSpec, 0)
            val params = child.layoutParams as LayoutParams
            required += child.measuredWidth + params.marginStart + params.marginEnd
        }
        val wrap = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && required > available
        orientation = if (wrap) VERTICAL else HORIZONTAL
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
