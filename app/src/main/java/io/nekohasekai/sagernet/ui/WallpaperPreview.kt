package io.nekohasekai.sagernet.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import androidx.core.graphics.ColorUtils
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal class WallpaperPreview(context: Context, private val scope: CoroutineScope) : View(context) {
    private val base = context.getColorAttr(android.R.attr.colorBackground)
    private val card = context.getColorAttr(R.attr.colorSurface)
    private val dark = ColorUtils.calculateLuminance(card) < .45
    private val text = WallpaperInk.primary(dark)
    private val secondary = WallpaperInk.secondary(dark)
    private val frostPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var frostJob: Job? = null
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
        if (image === bitmap && wallpaper?.style == value) return
        if (image !== bitmap) {
            bitmap = image
            wallpaper = image?.let { WallpaperDrawable(it, base, value) }
        } else {
            wallpaper?.style = value
        }
        refreshFrost()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        refreshFrost()
    }

    private fun refreshFrost() {
        frostJob?.cancel()
        frostPaint.shader = null
        val image = bitmap ?: return invalidate()
        val style = wallpaper?.style ?: return
        val surface = style.cardColor(card)
        fun setGlass(baked: Boolean) {
            if (glass?.matches(surface, null, baked) != true) {
                glass = WallpaperGlass(surface, 20f, 1.3f, bakedFrost = baked).apply { setBounds(9, 0, 391, 59) }
            }
            invalidate()
        }
        // Give immediate feedback during a drag. Only compute the small, shaded
        // preview on a worker, and discard stale results on the next input.
        setGlass(false)
        if (width == 0 || height == 0 || style.frostAlpha() == 0) return
        val scale = 240f / maxOf(width, height)
        val w = (width * scale).roundToInt().coerceAtLeast(1)
        val h = (height * scale).roundToInt().coerceAtLeast(1)
        val unitsHigh = 400f * height / width
        frostJob = scope.launch {
            delay(60)
            val frost = withContext(Dispatchers.Default) {
                val shaded = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                WallpaperDrawable(image, base, style).apply {
                    setBounds(0, 0, w, h)
                    draw(Canvas(shaded))
                }
                HomeWallpaper.makeFrost(shaded, style, card)
            } ?: return@launch
            frostPaint.shader = BitmapShader(frost, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply { setScale(400f / frost.width, unitsHigh / frost.height) })
            }
            setGlass(true)
        }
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
            if (frostPaint.shader != null) canvas.drawRoundRect(9f, y, 391f, y + 59f, 20f, 20f, frostPaint)
            canvas.translate(0f, y)
            glass?.draw(canvas)
            canvas.restore()
            paint.color = text
            paint.textSize = 16f
            canvas.drawText(samples[index].first, 24f, y + 26f, paint)
            paint.color = secondary
            paint.textSize = 12f
            canvas.drawText(samples[index].second, 24f, y + 43f, paint)
            canvas.drawText((28 + index * 16).toString() + " ms", 320f, y + 35f, paint)
        }
        paint.color = text
        canvas.drawCircle(350f, height / unit - 58f, 24f, paint)
        canvas.restore()
    }

}
