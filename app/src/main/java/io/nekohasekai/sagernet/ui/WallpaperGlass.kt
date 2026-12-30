package io.nekohasekai.sagernet.ui

import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewTreeObserver
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import kotlin.math.min

// Wallpaper changes the surface, never the user's choice of selection indicator.
internal enum class ProfileCardMark {
    NONE, SIDE_BAR, OUTLINE;

    fun glassStroke(accent: Int): Int? = if (this == OUTLINE) accent else null

    companion object {
        fun resolve(selected: Boolean, style: Int) = when {
            !selected -> NONE
            style == 1 -> OUTLINE
            else -> SIDE_BAR
        }
    }
}

// Scroll the masks over the same photograph, not a different texture in every row.
// The background and shader use the same center-crop transform, including in split screen.
internal class WallpaperFrost(
    private val root: View,
    private val list: RecyclerView,
    val render: HomeWallpaper.Render,
) : RecyclerView.ItemDecoration(), View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
    private val baseAlpha = render.frostCompositeAlpha
    private val shader = BitmapShader(requireNotNull(render.frost), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        shader = this@WallpaperFrost.shader
    }
    private val rootPos = IntArray(2)
    private val listPos = IntArray(2)
    private val transform = Matrix()
    private var previousX = Int.MIN_VALUE
    private var previousY = Int.MIN_VALUE
    private var previousWidth = 0
    private var previousHeight = 0

    private var previousScaleX = 1f
    private var previousScaleY = 1f
    private var lastScaledSignature = 0

    fun attach() {
        list.addItemDecoration(this)
        list.addOnAttachStateChangeListener(this)
        if (list.isAttachedToWindow) onViewAttachedToWindow(list)
    }

    fun detach() {
        if (list.isAttachedToWindow) onViewDetachedFromWindow(list)
        list.removeOnAttachStateChangeListener(this)
        list.removeItemDecoration(this)
    }

    override fun onViewAttachedToWindow(v: View) {
        v.viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onViewDetachedFromWindow(v: View) {
        v.viewTreeObserver.removeOnPreDrawListener(this)
    }

    private fun updateChildScaleSignature(): Boolean {
        var sig = 0
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i) as? MaterialCardView ?: continue
            val rsx = row.scaleX
            val rsy = row.scaleY
            if (rsx != 1f || rsy != 1f) {
                sig = 31 * sig + i
                sig = 31 * sig + java.lang.Float.floatToRawIntBits(rsx)
                sig = 31 * sig + java.lang.Float.floatToRawIntBits(rsy)
            }
        }
        if (sig == lastScaledSignature) return false
        lastScaledSignature = sig
        return true
    }

    // ViewPager2 can move a whole page by replaying its display list. In that case the
    // decoration does not get onDraw, so refresh the list only when its mapping changed.
    override fun onPreDraw(): Boolean {
        if (list.isShown) {
            val mappingChanged = updateMapping()
            val scaleChanged = updateChildScaleSignature()
            if (mappingChanged || scaleChanged) list.invalidate()
        }
        return true
    }

    private fun updateMapping(): Boolean {
        if (root.width == 0 || root.height == 0) return false
        root.getLocationInWindow(rootPos)
        list.getLocationInWindow(listPos)
        val x = rootPos[0] - listPos[0]
        val y = rootPos[1] - listPos[1]
        // Neighboring pages can stay attached outside the viewport.
        if (x <= -root.width || y <= -root.height) return false
        var sx = 1f
        var sy = 1f
        var view: View? = list
        while (view != null && view !== root) {
            sx *= view.scaleX
            sy *= view.scaleY
            view = view.parent as? View
        }
        if (sx <= 0f || sy <= 0f || x >= list.width * sx || y >= list.height * sy) return false
        val resized = root.width != previousWidth || root.height != previousHeight
        if (!resized && x == previousX && y == previousY &&
            sx == previousScaleX && sy == previousScaleY) return false
        previousX = x
        previousY = y
        previousScaleX = sx
        previousScaleY = sy
        previousWidth = root.width
        previousHeight = root.height
        // Keep a single shader in wallpaper coordinates. Moving the canvas avoids
        // replacing the native shader for every frame of a page transition.
        if (resized) {
            val image = render.bitmap
            val frost = requireNotNull(render.frost)
            val style = render.style
            val crop = style.crop(root.width, root.height, image.width, image.height)
            transform.setScale(image.width * crop.scale / frost.width, image.height * crop.scale / frost.height)
            transform.postTranslate(-crop.overflowX * style.x, -crop.overflowY * style.y)
            shader.setLocalMatrix(transform)
        }
        return true
    }

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        if (previousWidth == 0 && !updateMapping()) return
        val sx = previousScaleX
        val sy = previousScaleY
        val px = previousX.toFloat()
        val py = previousY.toFloat()
        val unscaled = sx == 1f && sy == 1f
        val save = c.save()
        if (!unscaled) c.scale(1f / sx, 1f / sy)
        c.translate(px, py)
        var currentAlpha = baseAlpha
        paint.alpha = currentAlpha
        for (i in 0 until parent.childCount) {
            val row = parent.getChildAt(i) as? MaterialCardView ?: continue
            val rsx = row.scaleX
            val rsy = row.scaleY
            if (row.visibility != View.VISIBLE || row.alpha == 0f || rsx <= 0f || rsy <= 0f) continue
            val rowAlpha = if (row.alpha == 1f) baseAlpha else (row.alpha * baseAlpha).toInt().coerceIn(0, 255)
            if (rowAlpha != currentAlpha) {
                currentAlpha = rowAlpha
                paint.alpha = currentAlpha
            }
            val rowScaled = rsx != 1f || rsy != 1f
            val rowLeft = if (rowScaled) row.x + row.pivotX * (1f - rsx) else row.x
            val rowTop = if (rowScaled) row.y + row.pivotY * (1f - rsy) else row.y
            val rowWidth = if (rowScaled) row.width * rsx else row.width.toFloat()
            val rowHeight = if (rowScaled) row.height * rsy else row.height.toFloat()
            val rowRx = if (rowScaled) row.radius * rsx else row.radius
            val rowRy = if (rowScaled) row.radius * rsy else row.radius
            if (unscaled) {
                val left = rowLeft - px
                val top = rowTop - py
                c.drawRoundRect(left, top, left + rowWidth, top + rowHeight, rowRx, rowRy, paint)
            } else {
                val left = rowLeft * sx - px
                val top = rowTop * sy - py
                c.drawRoundRect(left, top, left + rowWidth * sx, top + rowHeight * sy,
                    rowRx * sx, rowRy * sy, paint)
            }
        }
        c.restoreToCount(save)
    }
}

// The tint stays uniform. Only the corners catch light, leaving the photo visible through the row.
internal class WallpaperGlass(
    private var surface: Int,
    private var radius: Float,
    private var density: Float,
    private var accent: Int? = null,
    private var bakedFrost: Boolean = false,
) : Drawable() {
    private var fillAlpha = Color.alpha(surface)
    private var effectiveFillAlpha = 0
    private var dark = ColorUtils.calculateLuminance(surface) < .45
    private var drawableAlpha = 255
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val area = RectF()
    private val rim = RectF()
    private var corner = 0f
    private var lastShaderW = -1
    private var lastShaderH = -1
    private var lastShaderAccent: Int? = null
    private var lastShaderDark: Boolean? = null

    init {
        refreshFillState()
    }

    fun matches(color: Int, selected: Int?, baked: Boolean = false) =
        surface == color && accent == selected && bakedFrost == baked

    private fun refreshFillState() {
        fillAlpha = Color.alpha(surface)
        if (!bakedFrost) {
            effectiveFillAlpha = fillAlpha
            val tint = if (accent == null) surface else ColorUtils.blendARGB(surface, accent!!, if (dark) .16f else .10f)
            fill.color = ColorUtils.setAlphaComponent(tint, effectiveFillAlpha)
        } else if (accent == null) {
            effectiveFillAlpha = 0
            fill.color = Color.TRANSPARENT
        } else {
            // Card tint is already baked into the frost layer; draw only the subtle selection tint.
            val tintRatio = if (dark) .16f else .10f
            effectiveFillAlpha = (fillAlpha * tintRatio + 0.5f).toInt().coerceIn(0, 255)
            fill.color = ColorUtils.setAlphaComponent(accent!!, effectiveFillAlpha)
        }
        fill.alpha = effectiveFillAlpha * drawableAlpha / 255
    }

    private fun rebuildEdgeAndRim(bounds: Rect) {
        if (bounds.isEmpty) return
        area.set(bounds)
        edge.strokeWidth = (density * if (accent == null) .55f else 1.1f).coerceAtLeast(1f)
        val w = bounds.width()
        val h = bounds.height()
        if (edge.shader == null || w != lastShaderW || h != lastShaderH ||
            lastShaderAccent != accent || lastShaderDark != dark
        ) {
            val highlights = when {
                accent != null -> intArrayOf(accent!!, ColorUtils.setAlphaComponent(accent!!, 156), accent!!)
                dark -> intArrayOf(0x62FFFFFF, 0x0AFFFFFF, 0x03FFFFFF, 0x28FFFFFF)
                else -> intArrayOf(0x9CFFFFFF.toInt(), 0x18FFFFFF, 0x05FFFFFF, 0x40FFFFFF)
            }
            edge.shader = LinearGradient(area.left, area.top, area.right, area.bottom,
                highlights, null, Shader.TileMode.CLAMP)
            lastShaderW = w
            lastShaderH = h
            lastShaderAccent = accent
            lastShaderDark = dark
        }
        rim.set(area)
        rim.inset(edge.strokeWidth * .5f, edge.strokeWidth * .5f)
        corner = min(radius, area.height() * .5f)
    }

    fun update(surface: Int, radius: Float, density: Float, accent: Int?, bakedFrost: Boolean): Boolean {
        val surfaceChanged = this.surface != surface
        val accentChanged = this.accent != accent
        val bakedChanged = this.bakedFrost != bakedFrost
        val geomChanged = this.radius != radius || this.density != density
        if (!surfaceChanged && !accentChanged && !bakedChanged && !geomChanged) return false
        if (surfaceChanged) {
            this.surface = surface
            dark = ColorUtils.calculateLuminance(surface) < .45
        }
        this.radius = radius
        this.density = density
        this.accent = accent
        this.bakedFrost = bakedFrost
        refreshFillState()
        rebuildEdgeAndRim(bounds)
        invalidateSelf()
        return true
    }

    override fun onBoundsChange(bounds: Rect) {
        if (bounds.isEmpty) return
        rebuildEdgeAndRim(bounds)
    }

    override fun draw(canvas: Canvas) {
        if (effectiveFillAlpha > 0 && fill.alpha > 0) {
            canvas.drawRoundRect(area, corner, corner, fill)
        }
        val r = (corner - edge.strokeWidth * .5f).coerceAtLeast(0f)
        canvas.drawRoundRect(rim, r, r, edge)
    }

    override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha
        fill.alpha = effectiveFillAlpha * alpha / 255
        edge.alpha = alpha
        invalidateSelf()
    }
    override fun setColorFilter(filter: ColorFilter?) {
        fill.colorFilter = filter
        edge.colorFilter = filter
        invalidateSelf()
    }
}

internal fun MaterialCardView.applyWallpaperGlass(
    surface: Int,
    enabled: Boolean,
    accent: Int? = null,
    bakedFrost: Boolean = false,
) {
    val host = getChildAt(0) ?: return
    val glass = host.background as? WallpaperGlass
    if (enabled) {
        val density = resources.displayMetrics.density
        if (glass != null) {
            glass.update(surface, radius, density, accent, bakedFrost)
            return
        }
        setCardBackgroundColor(Color.TRANSPARENT)
        strokeWidth = 0
        cardElevation = 0f
        host.background = WallpaperGlass(surface, radius, density, accent, bakedFrost)
    } else {
        if (glass != null) host.background = null
        setCardBackgroundColor(surface)
    }
}
