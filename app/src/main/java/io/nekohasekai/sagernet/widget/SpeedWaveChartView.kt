package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import kotlin.math.max

class SpeedWaveChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var samples: List<Double> = emptyList()
    private var accentColor: Int = context.getColorAttr(com.google.android.material.R.attr.colorPrimary)

    private val linePath = Path()
    private val fillPath = Path()
    private val textSec = context.getColorAttr(android.R.attr.textColorSecondary)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp2px(1).toFloat()
        pathEffect = DashPathEffect(floatArrayOf(8f, 8f), 0f)
    }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp2px(2).toFloat()
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp2px(10).toFloat()
    }

    fun setSamples(values: List<Double>, accent: Int = accentColor) {
        samples = if (values.size > 40) values.takeLast(40) else values
        accentColor = accent
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        gridPaint.color = ColorUtils.setAlphaComponent(textSec, 38)
        labelPaint.color = ColorUtils.setAlphaComponent(textSec, 175)

        val topPad = dp2px(12).toFloat()
        val bottomPad = dp2px(8).toFloat()
        val leftPad = dp2px(4).toFloat()
        val rightPad = dp2px(4).toFloat()
        val chartW = max(1f, w - leftPad - rightPad)
        val chartH = max(1f, h - topPad - bottomPad)

        canvas.drawLine(leftPad, topPad, w - rightPad, topPad, gridPaint)
        canvas.drawLine(leftPad, topPad + chartH / 2f, w - rightPad, topPad + chartH / 2f, gridPaint)
        canvas.drawLine(leftPad, h - bottomPad, w - rightPad, h - bottomPad, gridPaint)

        if (samples.size < 2) return

        val peak = max(1.0, (samples.maxOrNull() ?: 1.0) * 1.15)
        canvas.drawText("${"%.1f".format(peak)} Mbps", leftPad + 4f, topPad - 3f, labelPaint)

        linePaint.color = accentColor
        val stepX = chartW / (samples.size - 1).toFloat()
        linePath.rewind()
        fillPath.rewind()

        samples.forEachIndexed { idx, value ->
            val x = leftPad + idx * stepX
            val ratio = (value / peak).toFloat().coerceIn(0f, 1f)
            val y = topPad + chartH * (1f - ratio)
            if (idx == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(leftPad + (samples.size - 1) * stepX, h - bottomPad)
        fillPath.lineTo(leftPad, h - bottomPad)
        fillPath.close()

        fillPaint.shader = LinearGradient(
            0f,
            topPad,
            0f,
            h - bottomPad,
            ColorUtils.setAlphaComponent(accentColor, 72),
            ColorUtils.setAlphaComponent(accentColor, 4),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(linePath, linePaint)
    }
}
