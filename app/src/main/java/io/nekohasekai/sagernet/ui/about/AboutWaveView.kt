package io.nekohasekai.sagernet.ui.about

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils

/** The curves and halo only change when the header is resized. */
class AboutWaveView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val waves = List(15) { Path() }
    private val tint = Color.rgb(86, 151, 228)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = tint
        strokeWidth = resources.displayMetrics.density * 1f
    }
    private val halo = Paint()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w == 0 || h == 0) return
        val x = w / 396f
        val y = h / 110f
        halo.shader = RadialGradient(w / 2f, h / 2f, h * 0.74f,
            ColorUtils.setAlphaComponent(tint, 46), ColorUtils.setAlphaComponent(tint, 0), Shader.TileMode.CLAMP)
        waves.forEachIndexed { i, path ->
            path.rewind()
            path.moveTo(-12 * x, (74 + i * 1.7f) * y)
            path.cubicTo(54 * x, (84 - i * 5.1f) * y, 94 * x, (9 + i * 6) * y, 194 * x, 70 * y)
            path.cubicTo(294 * x, (131 - i * 6) * y, 319 * x, (110 - i * 7.5f) * y, 410 * x, (47 + i * 3.4f) * y)
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawPaint(halo)
        canvas.translate(0f, -height * (15f / 110f))
        waves.forEachIndexed { i, path ->
            line.alpha = 35 + 4 * i
            canvas.drawPath(path, line)
        }
    }
}
