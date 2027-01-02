// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.ui.about

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.drawable.toDrawable
import io.nekohasekai.sagernet.ui.motion.SmoothMotion
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.attachSmoothPress
import kotlin.math.roundToInt

/** Two staggered rows, with a shared horizontal scroll position and a clear vertical swipe path. */
class ContributorCloudView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : HorizontalScrollView(context, attrs) {

    var onContributorClick: ((ContributorItem, Int, View) -> Unit)? = null

    private val strips = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val step = dp(47)
    private val badge = dp(39)
    private var period = 0
    private var resetPosition = false
    private val portraits = mutableMapOf<ContributorItem, MutableList<TextView>>()
    private val images = mutableMapOf<ContributorItem, Bitmap>()
    var onAvatarReady: ((ContributorItem, Bitmap) -> Unit)? = null

    fun avatarFor(item: ContributorItem): Bitmap? = images[item]

    init {
        isHorizontalScrollBarEnabled = false
        isHorizontalFadingEdgeEnabled = true
        setFadingEdgeLength(dp(23))
        overScrollMode = OVER_SCROLL_NEVER
        isFillViewport = true
        isSaveEnabled = false
        addView(strips, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    fun setContributors(items: List<ContributorItem>) {
        images.keys.retainAll(items.toSet())
        portraits.clear()
        strips.removeAllViews()
        period = 0
        if (items.isEmpty()) return
        // Repeat only a long list. The middle copy is the accessible, canonical one.
        val columns = (items.size + 1) / 2
        val repeated = columns * step > resources.displayMetrics.widthPixels
        if (repeated) period = columns * step
        for (row in 0..1) {
            val rowItems = items.indices.filter { it % 2 == row }
            if (rowItems.isEmpty()) continue
            val strip = LinearLayout(context).apply {
                gravity = Gravity.CENTER
                layoutDirection = LAYOUT_DIRECTION_LTR
                if (repeated) setPadding(if (row == 0) dp(22) else 0, 0, if (row == 1) dp(22) else 0, 0)
            }
            repeat(if (repeated) 3 else 1) { copy ->
                for (column in 0 until columns) {
                    val index = rowItems.getOrNull(column)
                    val cell = if (index != null) {
                        val item = items[index]
                        contributorBadge(item, index, badge).apply {
                            portraits.getOrPut(item) { mutableListOf() }.add(this)
                            if (repeated && copy != 1) importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                            contentDescription = item.name
                            isFocusable = !repeated || copy == 1
                            setOnClickListener { onContributorClick?.invoke(item, index, it) }
                            attachSmoothPress(isCompactButton = true)
                        }
                    } else View(context)
                    strip.addView(cell, LinearLayout.LayoutParams(badge, badge).apply {
                        leftMargin = dp(4)
                        rightMargin = step - badge - leftMargin
                    })
                }
            }
            strips.addView(strip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                if (row == 1) topMargin = dp(8)
            })
        }
        images.forEach { (item, bitmap) -> renderPortrait(item, bitmap) }
        resetPosition = true
    }

    fun updateAvatar(item: ContributorItem, bitmap: Bitmap) {
        if (item !in portraits || images[item] === bitmap) return
        images[item] = bitmap
        renderPortrait(item, bitmap)
        onAvatarReady?.invoke(item, bitmap)
    }

    private fun renderPortrait(item: ContributorItem, bitmap: Bitmap) {
        val image = ContributorRepository.createCircularBitmap(bitmap, badge)
        portraits[item]?.forEach {
            it.text = ""
            it.background = image.toDrawable(resources)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (resetPosition) {
            resetPosition = false
            scrollTo(period, 0)
        }
    }

    override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) {
        super.onScrollChanged(x, y, oldX, oldY)
        if (period == 0 || width >= period) return
        if (x < period / 2) scrollTo(x + period, 0)
        else if (x >= period * 3 / 2) scrollTo(x - period, 0)
    }

    override fun fling(velocityX: Int) {
        if (!SmoothMotion.isEnabled()) return
        super.fling(if (period > 0) velocityX.coerceIn(-period, period) else velocityX)
    }
}

private val colors = listOf(
    0xFFDAE9FF.toInt() to 0xFF2755A7.toInt(), 0xFFD2F0ED.toInt() to 0xFF216964.toInt(),
    0xFFE6E1FA.toInt() to 0xFF6240AA.toInt(), 0xFFFCE7D6.toInt() to 0xFF954B20.toInt(),
    0xFFDCE9F2.toInt() to 0xFF39546C.toInt(), 0xFFD8EBDB.toInt() to 0xFF316C3C.toInt(),
    0xFFF7DFE7.toInt() to 0xFF8C3459.toInt()
)

internal fun View.contributorBadge(item: ContributorItem, index: Int, size: Int): TextView {
    val (light, dark) = colors[(index * 3 + (index / 3) * 2) % colors.size]
    val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    return TextView(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (night) dark else light)
            setStroke(1, 0x197892A2)
        }
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(if (night) light else dark)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size * 0.38f)
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        text = item.name.substring(0, item.name.offsetByCodePoints(0, 1)).uppercase()
    }
}
