package io.nekohasekai.sagernet.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.dp2px
import kotlin.math.min
import kotlin.math.roundToInt

internal class WallpaperDraft(val image: Bitmap, var style: WallpaperStyle)

// The rectangle is fixed by the home viewport. All gestures operate on the photo.
internal class WallpaperCropView(context: Context, private val changed: (Float) -> Unit) : View(context) {
    private val frame = Rect()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()
    private var draft: WallpaperDraft? = null
    private var viewportRatio = 1f
    private val border = resources.displayMetrics.density

    init {
        contentDescription = context.getString(R.string.wallpaper_crop)
        setBackgroundColor(Color.rgb(13, 15, 19))
    }

    fun display(value: WallpaperDraft?, ratio: Float) {
        draft = value
        viewportRatio = ratio
        updateBounds()
        changed(value?.style?.zoom ?: 1f)
    }

    private fun updateBounds() {
        if (width == 0 || height == 0) return
        val maxWidth = (width - dp2px(32)).coerceAtLeast(1)
        val maxHeight = (height - dp2px(24)).coerceAtLeast(1)
        val w = min(maxWidth.toFloat(), maxHeight * viewportRatio).roundToInt().coerceAtLeast(1)
        val h = min(maxHeight.toFloat(), maxWidth / viewportRatio).roundToInt().coerceAtLeast(1)
        val left = (width - w) / 2
        val top = (height - h) / 2
        frame.set(left, top, left + w, top + h)
        draft?.let { it.style = it.style.copy(aspect = viewportRatio) }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = updateBounds()

    private fun WallpaperDraft.transform() = style.crop(frame.width(), frame.height(), image.width, image.height)

    override fun onDraw(canvas: Canvas) {
        val item = draft ?: return
        if (frame.isEmpty) return
        val crop = item.transform()
        matrix.setScale(crop.scale, crop.scale)
        matrix.postTranslate(frame.left - crop.overflowX * item.style.x, frame.top - crop.overflowY * item.style.y)
        paint.color = Color.WHITE
        canvas.drawBitmap(item.image, matrix, paint)
        val l = frame.left.toFloat()
        val t = frame.top.toFloat()
        val r = frame.right.toFloat()
        val b = frame.bottom.toFloat()
        paint.style = Paint.Style.FILL
        paint.color = 0xAA000000.toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), t, paint)
        canvas.drawRect(0f, b, width.toFloat(), height.toFloat(), paint)
        canvas.drawRect(0f, t, l, b, paint)
        canvas.drawRect(r, t, width.toFloat(), b, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = border * .6f
        paint.color = 0x88FFFFFF.toInt()
        for (part in 1..2) {
            val x = l + part * (r - l) / 3f
            val y = t + part * (b - t) / 3f
            canvas.drawLine(x, t, x, b, paint)
            canvas.drawLine(l, y, r, y, paint)
        }
        paint.color = Color.WHITE
        paint.strokeWidth = border * 1.4f
        canvas.drawRect(frame, paint)
    }

    fun reset() {
        val item = draft ?: return
        item.style = item.style.centered().copy(aspect = viewportRatio)
        changed(1f)
        invalidate()
    }

    fun zoom(value: Float, fx: Float = frame.exactCenterX(), fy: Float = frame.exactCenterY()) {
        val item = draft ?: return
        if (frame.isEmpty) return
        item.style = item.transform().zoomTo(item.style, value, fx - frame.left, fy - frame.top,
            frame.width(), frame.height())
        changed(item.style.zoom)
        invalidate()
    }

    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val item = draft ?: return false
            zoom(item.style.zoom * detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if ((draft?.style?.zoom ?: 1f) > 1f) reset() else zoom(2f, e.x, e.y)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            val item = draft ?: return false
            if (scale.isInProgress || e2.pointerCount > 1 || frame.isEmpty) return false
            item.style = item.transform().move(item.style, distanceX, distanceY)
            invalidate()
            return true
        }
    })

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || draft == null) return false
        scale.onTouchEvent(event)
        gestures.onTouchEvent(event)
        return true
    }
}
