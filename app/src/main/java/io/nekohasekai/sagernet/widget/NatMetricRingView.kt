package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import kotlin.math.min

class NatMetricRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var valueText: String = "—"
    private var labelText: String = ""
    private var fraction: Float = 0f
    private var ringColor: Int = context.getColorAttr(com.google.android.material.R.attr.colorPrimary)

    private val textPrimary = context.getColorAttr(android.R.attr.textColorPrimary)
    private val textSecondary = context.getColorAttr(android.R.attr.textColorSecondary)

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp2px(6).toFloat()
        color = ColorUtils.setAlphaComponent(textPrimary, 22)
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp2px(6).toFloat()
    }
    private val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = dp2px(14).toFloat()
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        color = textPrimary
    }
    private val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = dp2px(12).toFloat()
        color = textSecondary
    }
    private val ringRect = RectF()

    fun setMetric(value: String, label: String, progressFraction: Float, color: Int) {
        valueText = value
        labelText = label
        fraction = progressFraction.coerceIn(0f, 1f)
        ringColor = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val availW = (width - paddingLeft - paddingRight).toFloat()
        val labelSpace = dp2px(22).toFloat()
        val availH = (height - paddingTop - paddingBottom - labelSpace).toFloat()
        val size = min(availW, availH)
        if (size <= dp2px(16)) return

        val stroke = dp2px(5).toFloat()
        trackPaint.strokeWidth = stroke
        progressPaint.strokeWidth = stroke

        val cx = width / 2f
        val cy = paddingTop + size / 2f
        val r = size / 2f - stroke / 2f - dp2px(2)
        ringRect.set(cx - r, cy - r, cx + r, cy + r)

        canvas.drawOval(ringRect, trackPaint)
        if (fraction > 0.005f) {
            progressPaint.color = ringColor
            canvas.drawArc(ringRect, -90f, 360f * fraction, false, progressPaint)
        }

        val valY = cy + valPaint.textSize * 0.35f
        canvas.drawText(valueText, cx, valY, valPaint)
        if (labelText.isNotEmpty()) {
            canvas.drawText(labelText, cx, paddingTop + size + dp2px(16), lblPaint)
        }
    }
}
