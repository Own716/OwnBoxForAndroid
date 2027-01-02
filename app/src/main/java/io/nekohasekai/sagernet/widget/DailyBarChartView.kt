// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.widget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.format.Formatter
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import io.nekohasekai.sagernet.R
import kotlin.math.max
import kotlin.math.min

/**
 * Compact stacked bar chart for daily traffic trends (proxy bottom, direct top),
 * supporting tap-to-inspect a day bar and dynamic OwnBox theming.
 */
class DailyBarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    data class BarItem(
        val day: String,
        val shortLabel: String,
        val proxyBytes: Long,
        val directBytes: Long,
    ) {
        val totalBytes: Long get() = proxyBytes + directBytes
    }

    var onBarSelected: ((BarItem) -> Unit)? = null
    var highlightedDay: String? = null
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private var items: List<BarItem> = emptyList()
    private var proxyColor: Int = 0xFF2A78D6.toInt()
    private var directColor: Int = 0xFF7D8796.toInt()
    private var selectedIndex: Int = -1
    private val barTouchRects = ArrayList<RectF>()

    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density
    private fun sp(value: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    private val panelGround = ContextCompat.getColor(context, R.color.panel_ground)
    private val panelLine = ContextCompat.getColor(context, R.color.panel_line)
    private val panelInk = ContextCompat.getColor(context, R.color.panel_ink)
    private val panelMuted = ContextCompat.getColor(context, R.color.panel_muted)

    private val containerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = panelGround
    }
    private val containerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = panelLine
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val selectColumnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dashEffect = DashPathEffect(floatArrayOf(dp(3f), dp(3f)), 0f)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.9f)
        color = ColorUtils.setAlphaComponent(panelInk, 26)
        pathEffect = dashEffect
    }
    private val baseLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = ColorUtils.setAlphaComponent(panelInk, 56)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10f)
        color = panelMuted
    }
    private val boldTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10f)
        typeface = Typeface.DEFAULT_BOLD
        color = panelInk
    }
    private val rectTmp = RectF()
    private val barPath = Path()
    private val topRoundedRadii = FloatArray(8)

    fun setData(items: List<BarItem>, proxyColor: Int, directColor: Int) {
        this.items = items
        while (barTouchRects.size < items.size) barTouchRects.add(RectF())
        while (barTouchRects.size > items.size) barTouchRects.removeAt(barTouchRects.lastIndex)
        this.proxyColor = proxyColor
        this.directColor = directColor
        if (selectedIndex >= items.size) selectedIndex = -1
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val inset = dp(0.5f)
        val corner = dp(12f)
        rectTmp.set(inset, inset, w - inset, h - inset)
        canvas.drawRoundRect(rectTmp, corner, corner, containerFillPaint)
        canvas.drawRoundRect(rectTmp, corner, corner, containerStrokePaint)

        val padX = dp(10f)
        val padTop = dp(10f)
        val padBottom = dp(8f)
        val topLabelH = dp(15f)
        val bottomLabelH = dp(16f)
        val plotLeft = inset + padX
        val plotRight = w - inset - padX
        val plotTop = inset + padTop + topLabelH
        val plotBottom = h - inset - padBottom - bottomLabelH
        val plotH = (plotBottom - plotTop).coerceAtLeast(1f)
        val plotW = (plotRight - plotLeft).coerceAtLeast(1f)

        canvas.drawLine(plotLeft, plotTop, plotRight, plotTop, gridPaint)
        canvas.drawLine(plotLeft, plotTop + plotH * 0.5f, plotRight, plotTop + plotH * 0.5f, gridPaint)
        canvas.drawLine(plotLeft, plotBottom, plotRight, plotBottom, baseLinePaint)

        if (items.isEmpty()) return

        val peak = max(items.maxOf { it.totalBytes }, 1024L).toFloat()
        textPaint.color = panelMuted
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(
            Formatter.formatShortFileSize(context, peak.toLong()),
            plotLeft,
            inset + padTop + dp(10f),
            textPaint,
        )

        val count = items.size
        val slotW = plotW / count
        val barW = (slotW * 0.62f).coerceIn(dp(3f), dp(18f))
        val radius = min(dp(4f), barW / 2f)
        val gap = dp(1f)
        topRoundedRadii[0] = radius
        topRoundedRadii[1] = radius
        topRoundedRadii[2] = radius
        topRoundedRadii[3] = radius
        topRoundedRadii[4] = 0f
        topRoundedRadii[5] = 0f
        topRoundedRadii[6] = 0f
        topRoundedRadii[7] = 0f

        val labelStep = when {
            count <= 7 -> 1
            count <= 15 -> 3
            else -> 6
        }

        selectColumnPaint.color = ColorUtils.setAlphaComponent(proxyColor, 24)
        val labelBaseline = h - inset - padBottom - dp(2f)

        for (i in items.indices) {
            val item = items[i]
            val cx = plotLeft + slotW * (i + 0.5f)
            val left = cx - barW / 2f
            val right = cx + barW / 2f
            barTouchRects[i].set(plotLeft + slotW * i, 0f, plotLeft + slotW * (i + 1), h)

            val isHighlighted = if (selectedIndex >= 0) {
                i == selectedIndex
            } else {
                highlightedDay != null && item.day == highlightedDay
            }
            if (isHighlighted) {
                val hlPad = dp(3f)
                rectTmp.set(
                    max(plotLeft - dp(2f), left - hlPad),
                    plotTop - dp(2f),
                    min(plotRight + dp(2f), right + hlPad),
                    plotBottom,
                )
                canvas.drawRoundRect(rectTmp, dp(6f), dp(6f), selectColumnPaint)
            }

            val pH = (item.proxyBytes / peak) * plotH
            val dH = (item.directBytes / peak) * plotH
            val totalH = (pH + dH).let { if (item.totalBytes > 0L) it.coerceAtLeast(dp(2f)) else 0f }

            if (totalH > 0f) {
                val barTop = (plotBottom - totalH).coerceAtLeast(plotTop)
                val bothVisible = item.proxyBytes > 0L && item.directBytes > 0L
                val useGap = bothVisible && pH > dp(2f) && dH > dp(2f)
                val halfGap = if (useGap) gap / 2f else 0f

                if (item.proxyBytes > 0L) {
                    val rawProxyTop = if (bothVisible) (plotBottom - pH).coerceAtLeast(barTop) else barTop
                    val proxyTop = if (useGap) (rawProxyTop + halfGap).coerceAtMost(plotBottom - dp(1f)) else rawProxyTop
                    barPaint.color = proxyColor
                    rectTmp.set(left, proxyTop, right, plotBottom)
                    if (item.directBytes == 0L) {
                        barPath.reset()
                        barPath.addRoundRect(rectTmp, topRoundedRadii, Path.Direction.CW)
                        canvas.drawPath(barPath, barPaint)
                    } else {
                        canvas.drawRect(rectTmp, barPaint)
                    }
                }
                if (item.directBytes > 0L) {
                    val rawDirectBottom = if (bothVisible) (plotBottom - pH).coerceAtLeast(barTop) else plotBottom
                    val directBottom = if (useGap) (rawDirectBottom - halfGap).coerceAtLeast(barTop + dp(1f)) else rawDirectBottom
                    barPaint.color = directColor
                    rectTmp.set(left, barTop, right, directBottom)
                    barPath.reset()
                    barPath.addRoundRect(rectTmp, topRoundedRadii, Path.Direction.CW)
                    canvas.drawPath(barPath, barPaint)
                }
            }

            if (i % labelStep == 0 || i == count - 1) {
                if (i == count - 1 && count > 1 && i % labelStep != 0 && (i % labelStep) < labelStep / 2) {
                    continue
                }
                val activePaint = if (isHighlighted) boldTextPaint else textPaint
                activePaint.textAlign = when (i) {
                    0 -> Paint.Align.LEFT
                    count - 1 -> Paint.Align.RIGHT
                    else -> Paint.Align.CENTER
                }
                val lx = when (i) {
                    0 -> plotLeft
                    count - 1 -> plotRight
                    else -> cx
                }
                canvas.drawText(item.shortLabel, lx, labelBaseline, activePaint)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (items.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                val x = event.x
                val hit = barTouchRects.indexOfFirst { x in it.left..it.right }
                if (hit in items.indices) {
                    selectedIndex = hit
                    invalidate()
                    onBarSelected?.invoke(items[hit])
                    performClick()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()
}
