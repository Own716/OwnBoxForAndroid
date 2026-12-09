package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr

class TrafficBarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    data class BarSlice(
        val label: String,
        val proxyBytes: Long,
        val directBytes: Long,
    ) {
        val total: Long get() = proxyBytes + directBytes
    }

    private val primaryColor = context.getColorAttr(com.google.android.material.R.attr.colorPrimary)
    private val proxyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = primaryColor
    }
    private val directPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ColorUtils.setAlphaComponent(primaryColor, 90)
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ColorUtils.setAlphaComponent(primaryColor, 20)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = dp2px(10).toFloat()
        color = context.getColorAttr(android.R.attr.textColorSecondary)
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dp2px(1).toFloat()
        color = ColorUtils.setAlphaComponent(primaryColor, 28)
    }

    private var slices: List<BarSlice> = emptyList()
    private var selectedIdx: Int = -1
    var onBarSelected: ((BarSlice?) -> Unit)? = null
    private val rect = RectF()
    private val radius = dp2px(4).toFloat()
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ColorUtils.setAlphaComponent(primaryColor, 46)
    }

    fun setBars(items: List<BarSlice>) {
        slices = items
        if (selectedIdx !in items.indices) {
            selectedIdx = -1
        }
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val items = slices
        if (items.isEmpty()) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val padLeft = dp2px(6).toFloat()
                val padRight = dp2px(6).toFloat()
                val chartW = (width - padLeft - padRight).coerceAtLeast(1f)
                val rel = ((event.x - padLeft) / chartW).coerceIn(0f, 0.9999f)
                val idx = (rel * items.size).toInt().coerceIn(0, items.lastIndex)
                if (idx != selectedIdx) {
                    selectedIdx = idx
                    onBarSelected?.invoke(items[idx])
                    invalidate()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val items = slices
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val padLeft = dp2px(6).toFloat()
        val padRight = dp2px(6).toFloat()
        val padTop = dp2px(8).toFloat()
        val padBottom = dp2px(22).toFloat()
        val chartW = (w - padLeft - padRight).coerceAtLeast(1f)
        val chartH = (h - padTop - padBottom).coerceAtLeast(1f)

        canvas.drawLine(padLeft, padTop + chartH, padLeft + chartW, padTop + chartH, gridPaint)
        canvas.drawLine(padLeft, padTop + chartH * 0.5f, padLeft + chartW, padTop + chartH * 0.5f, gridPaint)

        if (items.isEmpty()) return

        val maxVal = items.maxOf { it.total }.coerceAtLeast(1L).toFloat()
        val stepX = chartW / items.size.coerceAtLeast(1)
        val barW = (stepX * 0.56f).coerceIn(dp2px(4).toFloat(), dp2px(18).toFloat())
        val labelStep = when {
            items.size > 16 -> 4
            items.size > 8 -> 2
            else -> 1
        }

        items.forEachIndexed { idx, item ->
            val cx = padLeft + stepX * (idx + 0.5f)
            val left = cx - barW / 2f
            val right = cx + barW / 2f
            val bottom = padTop + chartH

            rect.set(left, padTop, right, bottom)
            canvas.drawRoundRect(rect, radius, radius, if (idx == selectedIdx) highlightPaint else trackPaint)

            val total = item.total
            if (total > 0L) {
                val totalH = ((total / maxVal) * chartH).coerceAtLeast(dp2px(3).toFloat())
                val proxyH = ((item.proxyBytes.toFloat() / total) * totalH).coerceIn(0f, totalH)
                val directH = (totalH - proxyH).coerceAtLeast(0f)

                if (proxyH > 0f) {
                    rect.set(left, bottom - proxyH, right, bottom)
                    canvas.drawRoundRect(rect, radius, radius, proxyPaint)
                }
                if (directH > 0f) {
                    val topY = (bottom - totalH).coerceAtLeast(padTop)
                    val endY = (bottom - proxyH).coerceAtLeast(topY + dp2px(2).toFloat())
                    rect.set(left, topY, right, endY)
                    canvas.drawRoundRect(rect, radius, radius, directPaint)
                }
            }

            if (idx % labelStep == 0 || idx == items.lastIndex) {
                canvas.drawText(item.label, cx, h - dp2px(5), labelPaint)
            }
        }
    }
}
