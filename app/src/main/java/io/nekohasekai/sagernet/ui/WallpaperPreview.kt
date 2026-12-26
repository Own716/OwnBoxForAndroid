package io.nekohasekai.sagernet.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import androidx.core.graphics.ColorUtils
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr

internal class WallpaperPreview(context: Context) : View(context) {
    private val base = context.getColorAttr(android.R.attr.colorBackground)
    private val card = context.getColorAttr(R.attr.colorSurface)
    private val text = context.getColorAttr(android.R.attr.textColorPrimary)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val samples = listOf("Tokyo" to "AnyTLS", "Hong Kong" to "VLESS", "Singapore" to "VMess")
    private val placeholder = context.getDrawable(R.drawable.ic_image_photo)?.mutate()?.apply { setTint(text) }
    private var bitmap: Bitmap? = null
    private var wallpaper: WallpaperDrawable? = null
    private var glass: WallpaperGlass? = null

    init {
        contentDescription = context.getString(R.string.wallpaper_preview)
        background = GradientDrawable().apply {
            setColor(ColorUtils.blendARGB(base, text, .08f))
            cornerRadius = dp2px(18).toFloat()
        }
        clipToOutline = true
    }

    fun render(image: Bitmap?, value: WallpaperStyle) {
        if (image !== bitmap) {
            bitmap = image
            wallpaper = image?.let { WallpaperDrawable(it, base, value) }
        }
        val surface = value.cardColor(card)
        if (glass?.matches(surface, null) != true) {
            glass = WallpaperGlass(surface, 20f, 1.3f).apply { setBounds(9, 0, 391, 59) }
        }
        wallpaper?.style = value
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val bg = wallpaper
        if (bg == null) {
            val half = dp2px(16)
            placeholder?.setBounds(width / 2 - half, height / 2 - half, width / 2 + half, height / 2 + half)
            placeholder?.draw(canvas)
            return
        }
        bg.setBounds(0, 0, width, height)
        bg.draw(canvas)
        val unit = width / 400f
        canvas.save()
        canvas.scale(unit, unit)
        paint.color = text
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = 20f
        canvas.drawText("OwnBox", 22f, 65f, paint)
        repeat(3) { canvas.drawCircle(323f + 25f * it, 57f, 5f, paint) }
        repeat(3) { index ->
            val y = 93f + index * 65f
            canvas.save()
            canvas.translate(0f, y)
            glass?.draw(canvas)
            canvas.restore()
            paint.color = text
            paint.textSize = 16f
            canvas.drawText(samples[index].first, 24f, y + 26f, paint)
            paint.color = ColorUtils.setAlphaComponent(text, 150)
            paint.textSize = 12f
            canvas.drawText(samples[index].second, 24f, y + 43f, paint)
            canvas.drawText((28 + index * 16).toString() + " ms", 320f, y + 35f, paint)
        }
        paint.color = text
        canvas.drawCircle(350f, height / unit - 58f, 24f, paint)
        canvas.restore()
    }

}
