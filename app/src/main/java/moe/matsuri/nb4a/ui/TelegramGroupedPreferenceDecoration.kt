package moe.matsuri.nb4a.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroupAdapter
import androidx.recyclerview.widget.RecyclerView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.Theme

/** Draws rounded cards and inset dividers around contiguous preference rows. */
class TelegramGroupedPreferenceDecoration(
    private val context: Context,
    private val styleFormText: Boolean = false,
) : RecyclerView.ItemDecoration() {

    private val cardRadius = dp2px(21).toFloat()
    private val strokeWidth = (0.7f * context.resources.displayMetrics.density).coerceAtLeast(1f)
    private val marginHorizontal = dp2px(16)
    private val sectionTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        this.strokeWidth = this@TelegramGroupedPreferenceDecoration.strokeWidth
    }

    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.5f * context.resources.displayMetrics.density
    }

    private val cardRect = RectF()

    private class CachedGroupRippleDrawable(
        val isFirst: Boolean,
        val isLast: Boolean,
        val rippleColor: Int,
        mask: GradientDrawable,
    ) : RippleDrawable(ColorStateList.valueOf(rippleColor), null, mask)

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        val pos = parent.getChildAdapterPosition(view)
        if (pos == RecyclerView.NO_POSITION) return
        val adapter = parent.adapter as? PreferenceGroupAdapter ?: return
        val pref = adapter.getItem(pos) ?: return

        if (pref is PreferenceCategory) {
            outRect.left = dp2px(16)
            outRect.right = dp2px(16)
            outRect.top = if (pos == 0) dp2px(8) else dp2px(10)
            outRect.bottom = dp2px(2)
            view.background = null

            // 动态染色分类小标题（中性主题采用柔和灰，其余主题保持主题主色）
            val titleView = view.findViewById<TextView>(android.R.id.title)
            val isNeutralTheme = Theme.isWhiteTheme(context) || Theme.isLightGrayTheme(context) || Theme.isBlackTheme(context)
            val headerColor = if (isNeutralTheme) {
                if (Theme.isBlackTheme(context) || Theme.usingNightMode(context)) {
                    Color.parseColor("#9CA3AF")
                } else {
                    Color.parseColor("#6E6E77")
                }
            } else {
                Theme.getPrimaryColor(context)
            }
            titleView?.setTextColor(Theme.resolveReadableThemeColor(context, headerColor, resolvedBgColor(context)))
            titleView?.typeface = sectionTypeface
        } else {
            outRect.left = marginHorizontal
            outRect.right = marginHorizontal

            val isFirst = pos == 0 || adapter.getItem(pos - 1) is PreferenceCategory
            val isLast = pos == adapter.itemCount - 1 || adapter.getItem(pos + 1) is PreferenceCategory

            outRect.top = if (isFirst) (if (pos == 0) dp2px(6) else dp2px(2)) else 0
            outRect.bottom = if (isLast) dp2px(8) else 0

            applyGroupRipple(view, isFirst, isLast)

            val summary = view.findViewById<TextView>(android.R.id.summary)
            // AndroidX limits preference summaries to ten lines, even with large system fonts.
            if (summary?.maxLines == 10) summary.maxLines = Int.MAX_VALUE
            val minH = dp2px(if (summary?.visibility == View.VISIBLE && !summary.text.isNullOrBlank()) 66 else 54)
            if (view.minimumHeight != minH) view.minimumHeight = minH
            val targetPadV = dp2px(6)
            if (view.paddingTop != targetPadV || view.paddingBottom != targetPadV) {
                view.setPaddingRelative(view.paddingStart, targetPadV, view.paddingEnd, targetPadV)
            }

            val titleView = view.findViewById<TextView>(android.R.id.title)
            if (styleFormText) {
                titleView?.typeface = sectionTypeface
                view.findViewById<TextView>(android.R.id.summary)
                    ?.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            }
            val textContainer = titleView?.parent as? View
            if (textContainer != null && textContainer !== view) {
                val targetTextPadV = dp2px(4)
                if (textContainer.paddingTop > targetTextPadV || textContainer.paddingBottom > targetTextPadV) {
                    textContainer.setPaddingRelative(
                        textContainer.paddingStart,
                        targetTextPadV,
                        textContainer.paddingEnd,
                        targetTextPadV
                    )
                }
            }
        }
    }

    private fun applyGroupRipple(view: View, isFirst: Boolean, isLast: Boolean) {
        val rippleColor = context.getColorAttr(R.attr.colorControlHighlight)
        val existing = view.background as? CachedGroupRippleDrawable
        if (existing != null && existing.isFirst == isFirst && existing.isLast == isLast && existing.rippleColor == rippleColor) {
            return
        }
        val radii = FloatArray(8)
        if (isFirst && isLast) {
            radii.fill(cardRadius)
        } else if (isFirst) {
            radii[0] = cardRadius; radii[1] = cardRadius
            radii[2] = cardRadius; radii[3] = cardRadius
        } else if (isLast) {
            radii[4] = cardRadius; radii[5] = cardRadius
            radii[6] = cardRadius; radii[7] = cardRadius
        }

        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = radii
            setColor(Color.WHITE)
        }
        view.background = CachedGroupRippleDrawable(isFirst, isLast, rippleColor, mask)
    }

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val adapter = parent.adapter as? PreferenceGroupAdapter ?: return
        if (parent.childCount == 0) return

        val isBlack = Theme.isBlackTheme(context)
        val isNight = Theme.usingNightMode(context)
        val surfaceColor = when {
            isBlack -> Color.parseColor("#141416")
            isNight -> Color.parseColor("#1E1E22")
            else -> Color.WHITE
        }
        val strokeColor = when {
            isBlack -> Color.parseColor("#18FFFFFF")
            isNight -> Color.parseColor("#16FFFFFF")
            else -> Color.parseColor("#0F000000")
        }

        fillPaint.color = surfaceColor
        strokePaint.color = strokeColor

        var groupFirstChild: View? = null
        var groupLastChild: View? = null
        var isGroupFirstOnScreen = false
        var isGroupLastOnScreen = false

        fun flushGroup() {
            val first = groupFirstChild ?: return
            val last = groupLastChild ?: return

            val left = first.left.toFloat()
            val right = first.right.toFloat()

            // 滚动到屏幕边缘时的平滑边界延展处理（同步子视图越界回弹位移，保持整卡一致不错位）
            val top = (if (isGroupFirstOnScreen) first.top.toFloat() else (first.top.toFloat() - cardRadius * 2)) + first.translationY
            val bottom = (if (isGroupLastOnScreen) last.bottom.toFloat() else (last.bottom.toFloat() + cardRadius * 2)) + last.translationY

            cardRect.set(left, top, right, bottom)
            c.drawRoundRect(cardRect, cardRadius, cardRadius, fillPaint)
            c.drawRoundRect(cardRect, cardRadius, cardRadius, strokePaint)

            groupFirstChild = null
            groupLastChild = null
            isGroupFirstOnScreen = false
            isGroupLastOnScreen = false
        }

        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val pos = parent.getChildAdapterPosition(child)
            if (pos == RecyclerView.NO_POSITION) continue
            val pref = adapter.getItem(pos) ?: continue

            if (pref is PreferenceCategory) {
                flushGroup()
                continue
            }

            val isFirst = pos == 0 || adapter.getItem(pos - 1) is PreferenceCategory
            val isLast = pos == adapter.itemCount - 1 || adapter.getItem(pos + 1) is PreferenceCategory

            if (groupFirstChild == null) {
                groupFirstChild = child
                isGroupFirstOnScreen = isFirst
            }
            groupLastChild = child
            isGroupLastOnScreen = isLast

            if (isLast) {
                flushGroup()
            }
        }
        flushGroup()
    }

    override fun onDrawOver(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val adapter = parent.adapter as? PreferenceGroupAdapter ?: return
        val isBlack = Theme.isBlackTheme(context)
        val isNight = Theme.usingNightMode(context)
        dividerPaint.color = when {
            isBlack -> Color.parseColor("#16FFFFFF")
            isNight -> Color.parseColor("#14FFFFFF")
            else -> Color.parseColor("#0F000000")
        }

        val insetLeading = dp2px(58).toFloat()
        val insetTrailing = dp2px(16).toFloat()
        val isRtl = parent.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val insetLeft = if (isRtl) insetTrailing else insetLeading
        val insetRight = if (isRtl) insetLeading else insetTrailing

        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val pos = parent.getChildAdapterPosition(child)
            if (pos == RecyclerView.NO_POSITION) continue
            val pref = adapter.getItem(pos) ?: continue
            if (pref is PreferenceCategory) continue

            val isLast = pos == adapter.itemCount - 1 || adapter.getItem(pos + 1) is PreferenceCategory
            if (!isLast) {
                val y = child.bottom.toFloat() + child.translationY
                val startX = child.left.toFloat() + insetLeft
                val endX = child.right.toFloat() - insetRight
                c.drawLine(startX, y, endX, y, dividerPaint)
            }
        }
    }

    companion object {
        fun resolvedBgColor(ctx: Context): Int = when {
            Theme.isBlackTheme(ctx) -> Color.BLACK
            Theme.usingNightMode(ctx) -> Color.parseColor("#121212")
            else -> Color.parseColor("#F5F5F7")
        }

        fun applyTo(recyclerView: RecyclerView, styleFormText: Boolean = false) {
            val ctx = recyclerView.context
            val bgColor = resolvedBgColor(ctx)
            recyclerView.clipToPadding = false
            recyclerView.setBackgroundColor(bgColor)
            (recyclerView.parent as? View)?.setBackgroundColor(bgColor)
            (recyclerView.parent?.parent as? View)?.let { gp ->
                if (gp.id != R.id.fragment_holder && gp.id != R.id.settings) {
                    gp.setBackgroundColor(bgColor)
                }
            }
            io.nekohasekai.sagernet.ui.motion.SmoothMotion.run {
                recyclerView.attachSmoothOverscroll()
            }
            // 避免重复添加
            for (i in 0 until recyclerView.itemDecorationCount) {
                if (recyclerView.getItemDecorationAt(i) is TelegramGroupedPreferenceDecoration) {
                    recyclerView.post {
                        io.nekohasekai.sagernet.ui.SeamlessAppBarHelper.refreshScrollTarget(recyclerView.rootView)
                    }
                    return
                }
            }
            recyclerView.addItemDecoration(TelegramGroupedPreferenceDecoration(ctx, styleFormText = styleFormText))
            recyclerView.post {
                io.nekohasekai.sagernet.ui.SeamlessAppBarHelper.refreshScrollTarget(recyclerView.rootView)
            }
        }
    }
}
