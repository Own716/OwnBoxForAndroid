package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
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

class DualSpeedChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var downloadSamples: List<Double> = emptyList()
    private var uploadSamples: List<Double> = emptyList()
    private var dlColor: Int = context.getColorAttr(com.google.android.material.R.attr.colorPrimary)
    private var ulColor: Int = Color.parseColor("#7C4DFF")
    private val textSec = context.getColorAttr(android.R.attr.textColorSecondary)

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp2px(1).toFloat()
        color = ColorUtils.setAlphaComponent(textSec, 48)
        pathEffect = DashPathEffect(floatArrayOf(dp2px(4).toFloat(), dp2px(4).toFloat()), 0f)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        textSize = dp2px(10.5f.toInt()).toFloat()
        color = textSec
    }
    private val dlStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp2px(2.4f.toInt()).coerceAtLeast(5).toFloat()
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dlFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ulStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp2px(2.4f.toInt()).coerceAtLeast(5).toFloat()
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val ulFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val linePath = Path()
    private val fillPath = Path()

    fun setSeries(
        download: List<Double>,
        upload: List<Double>,
        downloadColor: Int,
        uploadColor: Int = Color.parseColor("#7C4DFF"),
    ) {
        downloadSamples = download
        uploadSamples = upload
        dlColor = downloadColor
        ulColor = uploadColor
        invalidate()
    }

    private fun drawCurve(
        canvas: Canvas,
        samples: List<Double>,
        maxVal: Double,
        left: Float,
        top: Float,
        chartW: Float,
        chartH: Float,
        color: Int,
        strokePaint: Paint,
        fillPaint: Paint,
    ) {
        if (samples.isEmpty()) return
        linePath.reset()
        fillPath.reset()

        val n = samples.size
        fun ptX(idx: Int): Float = if (n == 1) left + chartW else left + (idx.toFloat() / (n - 1).toFloat()) * chartW
        fun ptY(valMbps: Double): Float {
            val ratio = (valMbps / maxVal).toFloat().coerceIn(0f, 1f)
            return top + chartH - ratio * chartH
        }

        val x0 = ptX(0)
        val y0 = ptY(samples[0])
        linePath.moveTo(x0, y0)
        fillPath.moveTo(x0, top + chartH)
        fillPath.lineTo(x0, y0)

        for (i in 1 until n) {
            val prevX = ptX(i - 1)
            val prevY = ptY(samples[i - 1])
            val curX = ptX(i)
            val curY = ptY(samples[i])
            val midX = (prevX + curX) / 2f
            linePath.cubicTo(midX, prevY, midX, curY, curX, curY)
            fillPath.cubicTo(midX, prevY, midX, curY, curX, curY)
        }
        val lastX = ptX(n - 1)
        fillPath.lineTo(lastX, top + chartH)
        fillPath.close()

        fillPaint.shader = LinearGradient(
            0f,
            top,
            0f,
            top + chartH,
            ColorUtils.setAlphaComponent(color, 58),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(fillPath, fillPaint)
        fillPaint.shader = null

        strokePaint.color = color
        canvas.drawPath(linePath, strokePaint)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val padL = paddingLeft + dp2px(4).toFloat()
        val padR = paddingRight + dp2px(4).toFloat()
        val padT = paddingTop + dp2px(16).toFloat()
        val padB = paddingBottom + dp2px(6).toFloat()
        val chartW = w - padL - padR
        val chartH = h - padT - padB
        if (chartW <= 0f || chartH <= 0f) return

        canvas.drawLine(padL, padT, w - padR, padT, gridPaint)
        canvas.drawLine(padL, padT + chartH * 0.5f, w - padR, padT + chartH * 0.5f, gridPaint)
        canvas.drawLine(padL, padT + chartH, w - padR, padT + chartH, gridPaint)

        val maxDl = downloadSamples.maxOrNull() ?: 0.0
        val maxUl = uploadSamples.maxOrNull() ?: 0.0
        val peak = max(maxDl, maxUl)
        val scaleMax = max(10.0, peak * 1.15)

        val peakText = if (peak > 0.0) String.format("%.1f Mbps", peak) else "-- Mbps"
        canvas.drawText(peakText, w - padR, padT - dp2px(5), labelPaint)

        drawCurve(canvas, downloadSamples, scaleMax, padL, padT, chartW, chartH, dlColor, dlStroke, dlFill)
        drawCurve(canvas, uploadSamples, scaleMax, padL, padT, chartW, chartH, ulColor, ulStroke, ulFill)
    }
}
