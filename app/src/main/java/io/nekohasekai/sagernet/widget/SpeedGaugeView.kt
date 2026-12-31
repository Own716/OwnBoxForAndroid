package io.nekohasekai.sagernet.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.core.graphics.ColorUtils
import io.nekohasekai.sagernet.R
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

    private val accent = context.getColor(R.color.speed_accent)
    private val textPrimary = context.getColorAttr(android.R.attr.textColorPrimary)
    private val textSecondary = context.getColorAttr(android.R.attr.textColorSecondary)
    private val scale = doubleArrayOf(0.0, 5.0, 10.0, 50.0, 100.0, 250.0, 500.0, 750.0, 1000.0)
    private val labels = arrayOf("0", "5", "10", "50", "100", "250", "500", "750", "1G+")
    private val track = RectF()
    private val tickText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        color = textPrimary
    }
    private val unit = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        color = textSecondary
    }
    private var value = "—"
    private var unitText = "Mbps"
    private var tint = accent
    private var fraction = 0f
    private var targetFraction = 0f
    private var sweepPhase = 0f
    private var fractionAnimator: ValueAnimator? = null
    private var sweepAnimator: ValueAnimator? = null
    private var isIndeterminate = false

    private fun startSweepAnimator() {
        if (sweepAnimator != null || !isAttachedToWindow || windowVisibility != VISIBLE || !isShown) return
        sweepAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1400L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = LinearInterpolator()
            addUpdateListener {
                sweepPhase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopAnimators() {
        fractionAnimator?.cancel()
        sweepAnimator?.cancel()
        fractionAnimator = null
        sweepAnimator = null
        fraction = targetFraction
    }

    fun setReading(mbps: Double?, label: String, color: Int, indeterminate: Boolean = false) {
        val reading = mbps?.takeIf { it.isFinite() && it >= 0 }
        value = when {
            reading == null -> "—"
            reading >= 1000.0 -> "%.2f".format(reading / 1000.0)
            else -> "%.1f".format(reading)
        }
        unitText = if (reading != null && reading >= 1000.0) label.replace("Mbps", "Gbps") else label
        tint = color
        isIndeterminate = indeterminate

        if (indeterminate) {
            startSweepAnimator()
        } else {
            sweepAnimator?.cancel()
            sweepAnimator = null
        }

        val target = scaleFraction(reading ?: 0.0)
        if (abs(target - targetFraction) > 0.001f) {
            targetFraction = target
            fractionAnimator?.cancel()
            if (isAttachedToWindow && windowVisibility == VISIBLE && isShown) {
                fractionAnimator = ValueAnimator.ofFloat(fraction, target).apply {
                    duration = 220L
                    interpolator = DecelerateInterpolator()
                    addUpdateListener {
                        fraction = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            } else {
                fraction = target
            }
        }
        invalidate()
    }

    private fun scaleFraction(reading: Double): Float {
        if (reading >= scale.last()) return 1f
        val upper = scale.indexOfFirst { reading < it }.coerceAtLeast(1)
        val lower = upper - 1
        return ((lower + (reading - scale[lower]) / (scale[upper] - scale[lower])) / scale.lastIndex).toFloat()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) {
            if (isIndeterminate) startSweepAnimator()
        } else {
            stopAnimators()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            if (isIndeterminate) startSweepAnimator()
        } else {
            stopAnimators()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isIndeterminate) startSweepAnimator()
    }

    override fun onDetachedFromWindow() {
        stopAnimators()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val cx = width / 2f
        val cy = height * 0.51f
        val radius = min(width * 0.455f, height * 0.455f)
        if (radius <= 0f) return
        val start = 140f
        val sweep = 260f
        track.set(cx - radius, cy - radius, cx + radius, cy + radius)
        arc.strokeWidth = min(22 * density, radius * 0.15f)
        arc.color = ColorUtils.setAlphaComponent(textSecondary, 42)
        canvas.drawArc(track, start, sweep, false, arc)
        arc.color = tint
        when {
            sweepAnimator != null -> canvas.drawArc(track, start + sweepPhase * (sweep - 50f), 50f, false, arc)
            fraction > 0.002f -> canvas.drawArc(track, start, sweep * fraction, false, arc)
        }

        fun sp(size: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, resources.displayMetrics)
        fun fit(paint: Paint, text: String, size: Float) {
            paint.textSize = sp(size)
            val textWidth = paint.measureText(text)
            val availableWidth = radius * 1.62f
            if (textWidth > availableWidth) paint.textSize *= availableWidth / textWidth
        }
        tickText.textSize = min(sp(12f), radius * 0.16f)
        val labelRadius = radius - arc.strokeWidth * 0.6f - tickText.textSize
        val labelOffset = (tickText.ascent() + tickText.descent()) / 2
        labels.forEachIndexed { index, label ->
            val theta = Math.toRadians((start + sweep * index / labels.lastIndex).toDouble())
            tickText.color = if (index == 0 || fraction >= index.toFloat() / labels.lastIndex) textPrimary else textSecondary
            canvas.drawText(
                label,
                cx + cos(theta).toFloat() * labelRadius,
                cy + sin(theta).toFloat() * labelRadius - labelOffset,
                tickText,
            )
        }

        fit(number, value, 40f)
        fit(unit, unitText, 13f)
        number.textSize = min(number.textSize, radius * 0.43f)
        unit.textSize = min(unit.textSize, radius * 0.17f)
        val valueBaseline = height * 0.738f
        canvas.drawText(value, cx, valueBaseline, number)
        canvas.drawText(unitText, cx, valueBaseline + unit.textSize + 4 * density, unit)
    }
}
