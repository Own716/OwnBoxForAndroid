package io.nekohasekai.sagernet.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.graphics.ColorUtils
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import kotlin.math.cos
import kotlin.math.sin

class SpeedGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val scaleStops = doubleArrayOf(0.0, 5.0, 10.0, 50.0, 100.0, 250.0, 500.0, 750.0, 1000.0)
    private val scaleLabels = arrayOf("0", "5", "10", "50", "100", "250", "500", "750", "1G+")

    private val primaryColor = context.getColorAttr(com.google.android.material.R.attr.colorPrimary)
    private val textPrimary = context.getColorAttr(android.R.attr.textColorPrimary)
    private val textSecondary = context.getColorAttr(android.R.attr.textColorSecondary)

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp2px(12).toFloat()
        color = ColorUtils.setAlphaComponent(textPrimary, 20)
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp2px(12).toFloat()
        color = primaryColor
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = dp2px(10).toFloat()
        color = textSecondary
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = primaryColor
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ColorUtils.setAlphaComponent(primaryColor, 56)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = dp2px(36).toFloat()
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        color = textPrimary
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = dp2px(13).toFloat()
        color = textSecondary
    }
    private val statusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = dp2px(12.5f.toInt()).toFloat()
        typeface = Typeface.DEFAULT_BOLD
        color = primaryColor
    }

    private val arcRect = RectF()
    private var animatedFraction = 0f
    private var animator: ValueAnimator? = null
    private var displayedMbps: Double? = null
    private var unitLabel: String = "Mbps"
    private var statusLabel: String = "测速就绪"
    private var activeSweepColor: Int = primaryColor

    fun setState(
        mbps: Double?,
        status: String,
        unit: String = "Mbps",
        accentColor: Int = primaryColor,
    ) {
        displayedMbps = mbps
        statusLabel = status
        unitLabel = unit
        activeSweepColor = accentColor
        progressPaint.color = accentColor
        dotPaint.color = accentColor
        glowPaint.color = ColorUtils.setAlphaComponent(accentColor, 56)
        statusPaint.color = accentColor

        val targetFrac = if (mbps == null || mbps <= 0.0) 0f else mapMbpsToFraction(mbps)
        animator?.cancel()
        if (kotlin.math.abs(targetFrac - animatedFraction) < 0.01f) {
            animatedFraction = targetFrac
            invalidate()
        } else {
            animator = ValueAnimator.ofFloat(animatedFraction, targetFrac).apply {
                duration = 220L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    this@SpeedGaugeView.animatedFraction = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
        invalidate()
    }

    private fun mapMbpsToFraction(mbps: Double): Float {
        if (mbps <= 0.0) return 0f
        if (mbps >= scaleStops.last()) return 1f
        val segments = scaleStops.size - 1
        for (i in 0 until segments) {
            val lo = scaleStops[i]
            val hi = scaleStops[i + 1]
            if (mbps <= hi) {
                val local = ((mbps - lo) / (hi - lo)).coerceIn(0.0, 1.0)
                return ((i + local) / segments.toDouble()).toFloat().coerceIn(0f, 1f)
            }
        }
        return 1f
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val stroke = trackPaint.strokeWidth
        val labelMargin = dp2px(26).toFloat()
        val radius = ((minOf(w, h) - labelMargin * 2f - stroke) / 2f).coerceAtLeast(dp2px(48).toFloat())
        val cx = w / 2f
        val cy = h * 0.54f
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        val startAngle = 150f
        val totalSweep = 240f

        canvas.drawArc(arcRect, startAngle, totalSweep, false, trackPaint)

        if (animatedFraction > 0.005f) {
            val sweep = totalSweep * animatedFraction
            canvas.drawArc(arcRect, startAngle, sweep, false, progressPaint)
            val rad = Math.toRadians((startAngle + sweep).toDouble())
            val dx = (cx + radius * cos(rad)).toFloat()
            val dy = (cy + radius * sin(rad)).toFloat()
            canvas.drawCircle(dx, dy, dp2px(10).toFloat(), glowPaint)
            canvas.drawCircle(dx, dy, dp2px(5).toFloat(), dotPaint)
        }

        val labelRadius = radius + stroke * 0.5f + dp2px(13).toFloat()
        val segments = scaleLabels.size - 1
        for (i in scaleLabels.indices) {
            val deg = startAngle + totalSweep * (i.toFloat() / segments.toFloat())
            val rad = Math.toRadians(deg.toDouble())
            val lx = (cx + labelRadius * cos(rad)).toFloat()
            val ly = (cy + labelRadius * sin(rad) + tickPaint.textSize * 0.35f).toFloat()
            canvas.drawText(scaleLabels[i], lx, ly, tickPaint)
        }

        val valueText = when {
            displayedMbps == null -> "--"
            displayedMbps!! >= 100.0 -> "%.0f".format(displayedMbps!!)
            displayedMbps!! >= 10.0 -> "%.1f".format(displayedMbps!!)
            else -> "%.2f".format(displayedMbps!!)
        }
        canvas.drawText(valueText, cx, cy - dp2px(2).toFloat(), valuePaint)
        canvas.drawText(unitLabel, cx, cy + dp2px(18).toFloat(), unitPaint)
        canvas.drawText(statusLabel, cx, cy + radius * 0.52f, statusPaint)
    }
}
