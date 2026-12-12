package io.nekohasekai.sagernet.ui.about

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

class ContributorCloudView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var onContributorClick: ((ContributorItem, Bitmap?) -> Unit)? = null

    private data class Node(
        val item: ContributorItem,
        var baseX: Float = 0f,
        var baseY: Float = 0f,
        var screenX: Float = 0f,
        var screenY: Float = 0f,
        var screenR: Float = 0f,
        var scale: Float = 1f,
        var alpha: Float = 1f,
    )

    private val nodes = ArrayList<Node>()
    private val avatarBitmaps = HashMap<String, Bitmap>()
    private val fallbackShaders = HashMap<String, LinearGradient>()

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var velocityTracker: VelocityTracker? = null

    private var panX = 0f
    private var panY = 0f
    private var velX = 0f
    private var velY = 0f
    private var maxPanX = 0f
    private var maxPanY = 0f

    private var isDragging = false
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var totalDragDist = 0f
    private var lastFrameNs = 0L

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        val baseColor = context.getColorAttr(android.R.attr.textColorPrimary)
        color = Color.argb(
            36,
            Color.red(baseColor),
            Color.green(baseColor),
            Color.blue(baseColor),
        )
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val clipPath = Path()
    private val drawMatrix = Matrix()

    private val fallbackPalettes = arrayOf(
        intArrayOf(0xFF2563EB.toInt(), 0xFF60A5FA.toInt()),
        intArrayOf(0xFFEC4899.toInt(), 0xFFF472B6.toInt()),
        intArrayOf(0xFF10B981.toInt(), 0xFF34D399.toInt()),
        intArrayOf(0xFFF59E0B.toInt(), 0xFFFBBF24.toInt()),
        intArrayOf(0xFF8B5CF6.toInt(), 0xFFA78BFA.toInt()),
        intArrayOf(0xFF06B6D4.toInt(), 0xFF22D3EE.toInt()),
        intArrayOf(0xFFEF4444.toInt(), 0xFFF87171.toInt()),
        intArrayOf(0xFF6366F1.toInt(), 0xFF818CF8.toInt()),
    )

    private val physicsStep = object : Runnable {
        override fun run() {
            if (!io.nekohasekai.sagernet.ui.motion.SmoothMotion.isEnabled()) {
                velX = 0f
                velY = 0f
                panX = panX.coerceIn(-maxPanX, maxPanX)
                panY = panY.coerceIn(-maxPanY, maxPanY)
                invalidate()
                return
            }
            val nowNs = System.nanoTime()
            val dt = if (lastFrameNs == 0L) {
                0.016f
            } else {
                ((nowNs - lastFrameNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
            }
            lastFrameNs = nowNs

            var keepAnimating = false
            if (!isDragging) {
                if (abs(velX) > 4f || abs(velY) > 4f) {
                    panX += velX * dt
                    panY += velY * dt
                    val decay = 0.06f.pow(dt)
                    velX *= decay
                    velY *= decay
                    keepAnimating = true
                } else {
                    velX = 0f
                    velY = 0f
                }

                val targetX = panX.coerceIn(-maxPanX, maxPanX)
                val targetY = panY.coerceIn(-maxPanY, maxPanY)
                if (abs(targetX - panX) > 0.4f || abs(targetY - panY) > 0.4f) {
                    val lerp = (dt * 11f).coerceAtMost(1f)
                    panX += (targetX - panX) * lerp
                    panY += (targetY - panY) * lerp
                    keepAnimating = true
                } else {
                    panX = targetX
                    panY = targetY
                }
            }

            invalidate()
            if (keepAnimating) {
                postOnAnimation(this)
            } else {
                lastFrameNs = 0L
            }
        }
    }

    fun setContributors(items: List<ContributorItem>) {
        nodes.clear()
        for (item in items) {
            nodes.add(Node(item))
        }
        rebuildSlotCoordinates()
        requestLayout()
        invalidate()
    }

    fun updateAvatar(name: String, bitmap: Bitmap) {
        avatarBitmaps[name] = bitmap
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredWidth = MeasureSpec.getSize(widthMeasureSpec)
        val desiredHeight = when {
            nodes.isEmpty() -> dp2px(1)
            nodes.size <= 7 -> dp2px(164)
            else -> dp2px(222)
        }
        setMeasuredDimension(
            resolveSize(desiredWidth, widthMeasureSpec),
            resolveSize(desiredHeight, heightMeasureSpec),
        )
    }

    private fun rebuildSlotCoordinates() {
        val count = nodes.size
        if (count == 0) {
            panX = 0f
            panY = 0f
            maxPanX = 0f
            maxPanY = 0f
            return
        }

        val coords = if (count <= 7) {
            balancedCompactSlots(count)
        } else {
            hexSpiralSlots(count)
        }

        val spacingDp = when {
            count <= 4 -> 72f
            count <= 7 -> 62f
            else -> 54f
        }
        val spacing = spacingDp * resources.displayMetrics.density
        val sqrt3 = sqrt(3f)

        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE

        for (i in nodes.indices) {
            val (q, r) = coords[i]
            val x = spacing * (q + r * 0.5f)
            val y = spacing * (sqrt3 * 0.5f * r)
            nodes[i].baseX = x
            nodes[i].baseY = y
            minX = min(minX, x)
            maxX = max(maxX, x)
            minY = min(minY, y)
            maxY = max(maxY, y)
        }

        // Center the bounding box of small clusters
        val offsetX = (minX + maxX) * 0.5f
        val offsetY = (minY + maxY) * 0.5f
        var boundX = 0f
        var boundY = 0f
        for (n in nodes) {
            n.baseX -= offsetX
            n.baseY -= offsetY
            boundX = max(boundX, abs(n.baseX))
            boundY = max(boundY, abs(n.baseY))
        }

        val d = resources.displayMetrics.density
        maxPanX = if (count <= 7) 26f * d else max(48f * d, boundX - 74f * d)
        maxPanY = if (count <= 7) 18f * d else max(34f * d, boundY - 50f * d)
        panX = 0f
        panY = 0f
        velX = 0f
        velY = 0f
    }

    private fun balancedCompactSlots(count: Int): List<Pair<Float, Float>> {
        return when (count) {
            1 -> listOf(0f to 0f)
            2 -> listOf(-0.55f to 0f, 0.55f to 0f)
            3 -> listOf(0f to -0.58f, -0.5f to 0.5f, 0.5f to 0.5f)
            4 -> listOf(-0.55f to -0.52f, 0.55f to -0.52f, -0.55f to 0.52f, 0.55f to 0.52f)
            else -> hexSpiralSlots(count).map { it.first.toFloat() to it.second.toFloat() }
        }
    }

    private fun hexSpiralSlots(count: Int): List<Pair<Float, Float>> {
        val slots = ArrayList<Pair<Float, Float>>(count)
        slots.add(0f to 0f)
        if (count <= 1) return slots
        val dirs = arrayOf(
            intArrayOf(1, 0),
            intArrayOf(0, 1),
            intArrayOf(-1, 1),
            intArrayOf(-1, 0),
            intArrayOf(0, -1),
            intArrayOf(1, -1),
        )
        var ring = 1
        while (slots.size < count) {
            var q = dirs[4][0] * ring
            var r = dirs[4][1] * ring
            for (side in 0 until 6) {
                if (slots.size >= count) break
                for (step in 0 until ring) {
                    if (slots.size >= count) break
                    slots.add(q.toFloat() to r.toFloat())
                    q += dirs[side][0]
                    r += dirs[side][1]
                }
            }
            ring++
        }
        return slots
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || nodes.isEmpty()) return

        val cx = w * 0.5f
        val cy = h * 0.5f
        val lensRadius = min(w * 0.56f, h * 0.74f).coerceAtLeast(1f)
        val density = resources.displayMetrics.density
        val baseRadius = when {
            nodes.size <= 4 -> 31f * density
            nodes.size <= 7 -> 28f * density
            else -> 25.5f * density
        }

        for (node in nodes) {
            val dx = node.baseX + panX
            val dy = node.baseY + panY
            val dist = hypot(dx, dy)
            val norm = min(dist / lensRadius, 1.35f)

            val scale = max(0.36f, 1.04f - 0.56f * norm.pow(1.35f))
            val pinch = if (dist > 0.001f) {
                1f - 0.10f * min(norm, 1f).pow(1.6f)
            } else {
                1f
            }
            node.screenX = cx + dx * pinch
            node.screenY = cy + dy * pinch
            node.screenR = baseRadius * scale
            node.scale = scale
            node.alpha = if (norm < 0.72f) {
                1f
            } else {
                max(0.28f, 1f - (norm - 0.72f) * 1.15f)
            }
        }

        val sorted = nodes.sortedBy { it.scale }
        for (node in sorted) {
            val sx = node.screenX
            val sy = node.screenY
            val sr = node.screenR
            if (sx + sr < -8f || sx - sr > w + 8f || sy + sr < -8f || sy - sr > h + 8f) continue

            val alphaInt = (node.alpha * 255f).toInt().coerceIn(0, 255)
            val bmp = avatarBitmaps[node.item.name]

            if (bmp != null) {
                bitmapPaint.alpha = alphaInt
                canvas.save()
                clipPath.reset()
                clipPath.addCircle(sx, sy, sr, Path.Direction.CW)
                canvas.clipPath(clipPath)

                val bw = bmp.width.toFloat().coerceAtLeast(1f)
                val bh = bmp.height.toFloat().coerceAtLeast(1f)
                // Slight 1.03x inset avoids pale corner halo on circular-cropped images
                val fillScale = max((sr * 2f) / bw, (sr * 2f) / bh) * 1.03f
                drawMatrix.reset()
                drawMatrix.setScale(fillScale, fillScale)
                drawMatrix.postTranslate(sx - bw * fillScale * 0.5f, sy - bh * fillScale * 0.5f)
                canvas.drawBitmap(bmp, drawMatrix, bitmapPaint)
                canvas.restore()
            } else {
                fallbackPaint.shader = getOrCreateFallbackShader(node.item.name)
                fallbackPaint.alpha = alphaInt
                canvas.save()
                canvas.translate(sx, sy)
                canvas.drawCircle(0f, 0f, sr, fallbackPaint)
                textPaint.alpha = alphaInt
                textPaint.textSize = sr * 0.88f
                val initial = node.item.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
                val baselineOffset = -(textPaint.descent() + textPaint.ascent()) * 0.5f
                canvas.drawText(initial, 0f, baselineOffset, textPaint)
                canvas.restore()
            }

            ringPaint.alpha = (alphaInt * 0.48f).toInt()
            ringPaint.strokeWidth = max(density * 0.7f, sr * 0.025f)
            canvas.drawCircle(sx, sy, sr, ringPaint)
        }
    }

    private fun getOrCreateFallbackShader(name: String): LinearGradient {
        return fallbackShaders.getOrPut(name) {
            val idx = (name.hashCode() and 0x7fffffff) % fallbackPalettes.size
            val pair = fallbackPalettes[idx]
            LinearGradient(
                -40f,
                -40f,
                40f,
                40f,
                pair[0],
                pair[1],
                Shader.TileMode.CLAMP,
            )
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (nodes.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(physicsStep)
                lastFrameNs = 0L
                velX = 0f
                velY = 0f
                isDragging = true
                totalDragDist = 0f
                lastTouchX = event.x
                lastTouchY = event.y
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isDragging) return false
                velocityTracker?.addMovement(event)
                val dx = event.x - lastTouchX
                val dy = event.y - lastTouchY
                totalDragDist += hypot(dx, dy)

                val overX = panX < -maxPanX || panX > maxPanX
                val overY = panY < -maxPanY || panY > maxPanY
                panX += if (overX) dx * 0.35f else dx
                panY += if (overY) dy * 0.35f else dy

                lastTouchX = event.x
                lastTouchY = event.y
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!isDragging) return false
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                velocityTracker?.apply {
                    addMovement(event)
                    computeCurrentVelocity(1000, 3200f * resources.displayMetrics.density)
                    velX = xVelocity
                    velY = yVelocity
                    recycle()
                }
                velocityTracker = null

                if (totalDragDist <= touchSlop) {
                    velX = 0f
                    velY = 0f
                    handleTap(event.x, event.y)
                }
                lastFrameNs = 0L
                postOnAnimation(physicsStep)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                velocityTracker?.recycle()
                velocityTracker = null
                velX = 0f
                velY = 0f
                lastFrameNs = 0L
                postOnAnimation(physicsStep)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handleTap(px: Float, py: Float) {
        val hitPad = dp2px(6).toFloat()
        var best: Node? = null
        var bestDist = Float.MAX_VALUE
        for (node in nodes) {
            val d = hypot(px - node.screenX, py - node.screenY)
            if (d <= node.screenR + hitPad && d < bestDist) {
                bestDist = d
                best = node
            }
        }
        best?.let { node ->
            onContributorClick?.invoke(node.item, avatarBitmaps[node.item.name])
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(physicsStep)
        velocityTracker?.recycle()
        velocityTracker = null
        super.onDetachedFromWindow()
    }
}
