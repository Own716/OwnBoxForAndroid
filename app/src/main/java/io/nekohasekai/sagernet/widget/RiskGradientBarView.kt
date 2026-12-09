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
import io.nekohasekai.sagernet.ktx.dp2px

class RiskGradientBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var score: Int = 0
    private var ringColor: Int = Color.parseColor("#16A34A")

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val thumbFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val thumbStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp2px(3).toFloat()
        color = ringColor
    }
    private val barRect = RectF()
    private val colors = intArrayOf(
        Color.parseColor("#22C55E"),
        Color.parseColor("#FACC15"),
        Color.parseColor("#F97316"),
        Color.parseColor("#EF4444"),
    )

    fun setScore(scoreValue: Int, accentColor: Int) {
        score = scoreValue.coerceIn(0, 100)
        ringColor = accentColor
        thumbStrokePaint.color = accentColor
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) {
            val pad = dp2px(8).toFloat()
            barPaint.shader = LinearGradient(
                pad, 0f, (w - pad).coerceAtLeast(pad + 1f), 0f,
                colors,
                floatArrayOf(0f, 0.35f, 0.7f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val pad = dp2px(8).toFloat()
        val barH = dp2px(6).toFloat()
        val cy = h / 2f
        barRect.set(pad, cy - barH / 2f, w - pad, cy + barH / 2f)
        canvas.drawRoundRect(barRect, barH / 2f, barH / 2f, barPaint)

        val frac = score / 100f
        val tx = pad + (w - pad * 2f) * frac
        val radius = dp2px(6).toFloat()
        canvas.drawCircle(tx, cy, radius, thumbFillPaint)
        canvas.drawCircle(tx, cy, radius, thumbStrokePaint)
    }
}
