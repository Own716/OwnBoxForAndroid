package io.nekohasekai.sagernet.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.core.graphics.ColorUtils
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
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
        strokeCap = Paint.Cap.BUTT
        color = ColorUtils.setAlphaComponent(textPrimary, 20)
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val spinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = dp2px(11).toFloat()
        color = textSecondary
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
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
        textSize = dp2px(12).toFloat()
        typeface = Typeface.DEFAULT_BOLD
        color = primaryColor
    }

    private val arcRect = RectF()
    private val sweepMatrix = Matrix()
    private val needlePath = Path()

    private var animatedFraction = 0f
    private var spinFraction = 0f
    private var spinning = false
    private var showNeedle = false
    private var displayedMbps: Double? = null
    private var unitLabel: String = "Mbps"
    private var statusLabel: String = ""
    private var activeSweepColor: Int = primaryColor

    private var valueAnimator: ValueAnimator? = null
    private var spinAnimator: ValueAnimator? = null

    fun setState(
        mbps: Double?,
        status: String,
        unit: String = "Mbps",
        accentColor: Int = primaryColor,
        isSpinning: Boolean = false,
        showNeedlePointer: Boolean = (mbps != null && mbps > 0.0),
    ) {
        displayedMbps = mbps
        statusLabel = status
        unitLabel = unit
        activeSweepColor = accentColor
        showNeedle = showNeedlePointer
        statusPaint.color = accentColor

        if (spinning != isSpinning) {
            spinning = isSpinning
            if (isSpinning) {
                spinAnimator?.cancel()
                spinAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 1400L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener { anim ->
                        this@SpeedGaugeView.spinFraction = anim.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            } else {
                spinAnimator?.cancel()
                spinAnimator = null
            }
        }

        val targetFrac = if (mbps == null || mbps <= 0.0) 0f else mapMbpsToFraction(mbps)
        valueAnimator?.cancel()
        if (abs(targetFrac - animatedFraction) < 0.01f) {
            animatedFraction = targetFrac
            invalidate()
        } else {
            valueAnimator = ValueAnimator.ofFloat(animatedFraction, targetFrac).apply {
                duration = 250L
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    this@SpeedGaugeView.animatedFraction = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
        invalidate()
    }

    override fun onDetachedFromWindow() {
        valueAnimator?.cancel()
        spinAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    private fun mapMbpsToFraction(mbps: Double): Float {
        if (mbps <= 0.0) return 0f
        if (mbps >= scaleStops.last()) return 1f
        val segments = scaleStops.size - 1
        for (i in 0 until segments) {
            val low = scaleStops[i]
            val high = scaleStops[i + 1]
            if (mbps <= high) {
                val segFrac = ((mbps - low) / (high - low)).toFloat().coerceIn(0f, 1f)
                return (i + segFrac) / segments.toFloat()
            }
        }
        return 1f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val availW = (width - paddingLeft - paddingRight).toFloat()
        val availH = (height - paddingTop - paddingBottom).toFloat()
        if (availW <= 0f || availH <= 0f) return

        val diameter = min(availW, availH * 1.06f)
        val stroke = (diameter / 13f).coerceIn(dp2px(12).toFloat(), dp2px(22).toFloat())
        val cx = width / 2f
        val radius = diameter / 2f - stroke / 2f - dp2px(6)
        val cy = paddingTop + radius + stroke / 2f + dp2px(6)

        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)
        trackPaint.strokeWidth = stroke
        progressPaint.strokeWidth = stroke
        spinPaint.strokeWidth = stroke

        val startAngle = 135f
        val sweepRange = 270f
        canvas.drawArc(arcRect, startAngle, sweepRange, false, trackPaint)

        val sweep = sweepRange * animatedFraction
        if (animatedFraction > 0.002f) {
            val startTint = ColorUtils.setAlphaComponent(activeSweepColor, 165)
            val shader = SweepGradient(
                cx,
                cy,
                intArrayOf(startTint, activeSweepColor, activeSweepColor),
                floatArrayOf(0f, 0.72f, 1f),
            )
            sweepMatrix.reset()
            sweepMatrix.postRotate(startAngle, cx, cy)
            shader.setLocalMatrix(sweepMatrix)
            progressPaint.shader = shader
            canvas.drawArc(arcRect, startAngle, sweep, false, progressPaint)
            progressPaint.shader = null
        }

        if (spinning) {
            val segLen = 54f
            spinPaint.color = ColorUtils.setAlphaComponent(activeSweepColor, 180)
            canvas.drawArc(
                arcRect,
                startAngle + (sweepRange - segLen) * spinFraction,
                segLen,
                false,
                spinPaint,
            )
        }

        // Inner scale ticks
        val tickRadius = radius - stroke / 2f - diameter * 0.09f
        val segments = scaleLabels.size - 1
        for (i in scaleLabels.indices) {
            val pos = i.toFloat() / segments.toFloat()
            val angleDeg = startAngle + sweepRange * pos
            val rad = Math.toRadians(angleDeg.toDouble())
            val tx = cx + (tickRadius * cos(rad)).toFloat()
            val ty = cy + (tickRadius * sin(rad)).toFloat() + tickPaint.textSize * 0.35f
            tickPaint.color = if (pos <= animatedFraction + 0.005f) activeSweepColor else textSecondary
            tickPaint.typeface = if (pos <= animatedFraction + 0.005f) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            canvas.drawText(scaleLabels[i], tx, ty, tickPaint)
        }

        // Sleek tapered needle pointer
        if (showNeedle && animatedFraction > 0.002f) {
            val angleDeg = startAngle + sweep
            val rad = Math.toRadians(angleDeg.toDouble())
            val dx = cos(rad).toFloat()
            val dy = sin(rad).toFloat()
            val nx = -dy
            val ny = dx
            val outer = radius + stroke * 0.3f
            val baseX = cx - dx * outer * 0.1f
            val baseY = cy - dy * outer * 0.1f
            val tipX = cx + dx * outer * 0.56f
            val tipY = cy + dy * outer * 0.56f
            val baseHalf = outer * 0.055f
            val tipHalf = outer * 0.032f

            needlePath.reset()
            needlePath.moveTo(baseX + nx * baseHalf, baseY + ny * baseHalf)
            needlePath.lineTo(tipX + nx * tipHalf, tipY + ny * tipHalf)
            needlePath.lineTo(tipX - nx * tipHalf, tipY - ny * tipHalf)
            needlePath.lineTo(baseX - nx * baseHalf, baseY - ny * baseHalf)
            needlePath.close()

            needlePaint.shader = LinearGradient(
                baseX,
                baseY,
                tipX,
                tipY,
                intArrayOf(
                    Color.TRANSPARENT,
                    ColorUtils.setAlphaComponent(textPrimary, 90),
                    ColorUtils.setAlphaComponent(textPrimary, 225),
                ),
                floatArrayOf(0f, 0.4f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawPath(needlePath, needlePaint)
            needlePaint.shader = null
        }

        // Center value & labels
        val mbps = displayedMbps
        val (valueText, finalUnit) = when {
            mbps == null -> "—" to unitLabel
            mbps >= 1000.0 -> String.format("%.2f", mbps / 1000.0) to unitLabel.replace("Mbps", "Gbps")
            else -> String.format("%.1f", mbps) to unitLabel
        }
        canvas.drawText(valueText, cx, cy + dp2px(26), valuePaint)
        canvas.drawText(finalUnit, cx, cy + dp2px(48), unitPaint)
        if (statusLabel.isNotBlank()) {
            canvas.drawText(statusLabel, cx, cy + dp2px(66), statusPaint)
        }
    }
}
