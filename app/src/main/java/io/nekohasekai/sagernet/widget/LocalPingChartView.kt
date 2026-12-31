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
import io.nekohasekai.sagernet.utils.LocalPingReplyModel
import kotlin.math.max

class LocalPingChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var samples: List<LocalPingReplyModel> = emptyList()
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

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val failPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#E53935")
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp2px(10).toFloat()
    }

    fun setReplies(replies: List<LocalPingReplyModel>, accent: Int = accentColor) {
        samples = if (replies.size > 40) replies.takeLast(40) else replies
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
        val bottomPad = dp2px(12).toFloat()
        val leftPad = dp2px(4).toFloat()
        val rightPad = dp2px(4).toFloat()
        val chartW = max(1f, w - leftPad - rightPad)
        val chartH = max(1f, h - topPad - bottomPad)

        // Draw subtle dashed guide lines
        canvas.drawLine(leftPad, topPad, w - rightPad, topPad, gridPaint)
        canvas.drawLine(leftPad, topPad + chartH / 2f, w - rightPad, topPad + chartH / 2f, gridPaint)
        canvas.drawLine(leftPad, h - bottomPad, w - rightPad, h - bottomPad, gridPaint)

        if (samples.isEmpty()) return

        var peak: Double? = null
        for (sample in samples) {
            if (sample.status == "ok" || sample.status == "closed") peak = max(peak ?: sample.rtt, sample.rtt)
        }
        val maxVal = max(1.0, (peak ?: 10.0) * 1.15)
        val minVal = 0.0
        val range = max(1.0, maxVal - minVal)

        canvas.drawText("${"%.0f".format(maxVal)} ms", leftPad + 4f, topPad - 3f, labelPaint)

        linePaint.color = accentColor
        dotPaint.color = accentColor

        val count = samples.size
        val stepX = if (count <= 1) 0f else chartW / (count - 1).toFloat()

        linePath.rewind()
        fillPath.rewind()
        var segmentOpen = false
        var segStartX = leftPad
        var lastX = leftPad

        fun closeFillIfOpen() {
            if (!segmentOpen) return
            fillPath.lineTo(lastX, h - bottomPad)
            fillPath.lineTo(segStartX, h - bottomPad)
            fillPath.close()
            segmentOpen = false
        }

        samples.forEachIndexed { idx, reply ->
            val x = if (count == 1) leftPad + chartW / 2f else leftPad + idx * stepX
            if (reply.status == "ok" || reply.status == "closed") {
                val ratio = ((reply.rtt - minVal) / range).toFloat().coerceIn(0f, 1f)
                val y = topPad + chartH * (1f - ratio)
                if (!segmentOpen) {
                    linePath.moveTo(x, y)
                    fillPath.moveTo(x, y)
                    segStartX = x
                    segmentOpen = true
                } else {
                    linePath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
                lastX = x
            } else {
                closeFillIfOpen()
                canvas.drawCircle(x, h - bottomPad, dp2px(3).toFloat(), failPaint)
            }
        }
        closeFillIfOpen()

        fillPaint.shader = LinearGradient(
            0f,
            topPad,
            0f,
            h - bottomPad,
            ColorUtils.setAlphaComponent(accentColor, 68),
            ColorUtils.setAlphaComponent(accentColor, 4),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(linePath, linePaint)

        samples.forEachIndexed { idx, reply ->
            if (reply.status == "ok" || reply.status == "closed") {
                val x = if (count == 1) leftPad + chartW / 2f else leftPad + idx * stepX
                val ratio = ((reply.rtt - minVal) / range).toFloat().coerceIn(0f, 1f)
                val y = topPad + chartH * (1f - ratio)
                canvas.drawCircle(x, y, dp2px(3).toFloat(), dotPaint)
            }
        }
    }
}
