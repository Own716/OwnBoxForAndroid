package io.nekohasekai.sagernet.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.recyclerview.widget.RecyclerView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.dp2px

/** Put short actions next to the title, letting longer translations use the next line. */
internal fun placePanelActions(root: View, bar: Toolbar) {
    val actions = root.findViewById<View>(R.id.panel_actions)
    val column = actions.parent as LinearLayout
    val slot = column.indexOfChild(actions)
    fun position() {
        if (bar.width == 0 || !root.isAttachedToWindow) return
        actions.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val scale = root.resources.displayMetrics.scaledDensity
        val titleWidth = (bar.title?.length ?: 0) * 20 * scale
        val fits = actions.measuredWidth + dp2px(84) + titleWidth < bar.width &&
            actions.measuredHeight <= bar.height
        if (fits && actions.parent === column) {
            column.removeView(actions)
            bar.addView(actions, Toolbar.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.CENTER_VERTICAL
            ))
        } else if (!fits && actions.parent === bar) {
            bar.removeView(actions)
            column.addView(actions, slot, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.END })
        }
    }
    (actions.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.END
    bar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> bar.post { position() } }
    actions.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> bar.post { position() } }
}

/** Only move the horizontal strip, never the containing vertical scroll view. */
internal fun View.revealInStrip() {
    val strip = parent?.parent as? HorizontalScrollView ?: return
    strip.doOnLayout {
        if (parent?.parent !== strip) return@doOnLayout
        val bounds = Rect(0, 0, width, height)
        strip.offsetDescendantRectToMyCoords(this, bounds)
        when {
            bounds.left < strip.scrollX -> strip.scrollTo(bounds.left, 0)
            bounds.right > strip.scrollX + strip.width -> strip.scrollTo(bounds.right - strip.width, 0)
        }
    }
}

internal fun RecyclerView.decoratePanelRows() {
    setBackgroundResource(R.drawable.bg_panel_surface)
    clipToOutline = true
    val paint = Paint().apply { color = ContextCompat.getColor(context, R.color.panel_line) }
    val start = dp2px(56).toFloat()
    addItemDecoration(object : RecyclerView.ItemDecoration() {
        override fun onDrawOver(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
            for (i in 0 until parent.childCount) {
                val child = parent.getChildAt(i)
                if (parent.getChildAdapterPosition(child) < state.itemCount - 1) {
                    val y = child.bottom.toFloat()
                    canvas.drawLine(start, y, parent.width - dp2px(12).toFloat(), y, paint)
                }
            }
        }
    })
}
