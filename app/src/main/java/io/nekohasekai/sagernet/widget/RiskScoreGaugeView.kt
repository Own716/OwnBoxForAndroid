package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

class RiskScoreGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var score: Int = 0
    private var thumbStrokeColor: Int = Color.parseColor("#16A34A")
    private var thumbFillColor: Int = Color.WHITE

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = thumbFillColor
    }
    private val thumbStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = thumbStrokeColor
    }
    private val barRect = RectF()
    private var lastGradientWidth: Int = -1

    fun setScore(score: Int, thumbStrokeColor: Int, thumbFillColor: Int) {
        this.score = score.coerceIn(0, 100)
        this.thumbStrokeColor = thumbStrokeColor
        this.thumbFillColor = thumbFillColor
        thumbFillPaint.color = thumbFillColor
        thumbStrokePaint.color = thumbStrokeColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val density = resources.displayMetrics.density
        val barHeight = 6f * density
        val thumbRadius = 7.5f * density
        val strokeWidth = 3f * density
        thumbStrokePaint.strokeWidth = strokeWidth

        val sidePad = thumbRadius + strokeWidth * 0.5f
        if (w <= sidePad * 2f) return

        if (lastGradientWidth != width) {
            lastGradientWidth = width
            barPaint.shader = LinearGradient(
                sidePad,
                0f,
                w - sidePad,
                0f,
                intArrayOf(
                    Color.parseColor("#22C55E"),
                    Color.parseColor("#84CC16"),
                    Color.parseColor("#FACC15"),
                    Color.parseColor("#FB923C"),
                    Color.parseColor("#EF4444"),
                ),
                floatArrayOf(0f, 0.28f, 0.52f, 0.76f, 1f),
                Shader.TileMode.CLAMP,
            )
        }

        val centerY = h * 0.5f
        val barRadius = barHeight * 0.5f
        barRect.set(sidePad, centerY - barRadius, w - sidePad, centerY + barRadius)
        canvas.drawRoundRect(barRect, barRadius, barRadius, barPaint)

        val ratio = score / 100f
        val cx = sidePad + (w - 2f * sidePad) * ratio
        canvas.drawCircle(cx, centerY, thumbRadius, thumbFillPaint)
        canvas.drawCircle(cx, centerY, thumbRadius, thumbStrokePaint)
    }
}
