package io.nekohasekai.sagernet.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.util.AttributeSet
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.nekohasekai.sagernet.R
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Smooth, finger-locked fast scroll RecyclerView that:
 * - Reacts to every single ACTION_MOVE pixel with zero touchSlop throttling during drag.
 * - Maps thumb bounds uniformly to paddingTop..height-paddingBottom so 100% drag always pins to the bottom.
 * - Uses row-index proportion with drag-locked average row height so mixed-height cards never bounce or fight the finger.
 * - Protects thumb fraction from RecyclerView draw/scroll feedback while dragging.
 * - Locks parent ViewPager2 interception, declares Android Q+ system gesture exclusion, and renders an optional capsule popup.
 */
class SmoothFastScrollRecyclerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : RecyclerView(context, attrs, defStyleAttr), RecyclerView.OnItemTouchListener {

    interface SectionedAdapter {
        fun getSectionName(position: Int): String
    }

    interface PopupTextProvider {
        fun getPopupText(position: Int, itemCount: Int): String
    }

    var hasActiveTouch = false
        private set

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> hasActiveTouch = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> hasActiveTouch = false
        }
        return super.dispatchTouchEvent(event).also { handled ->
            if (!handled) hasActiveTouch = false
        }
    }

    val isFastScrolling: Boolean
        get() = isDragging

    var onFastScrollStateChangeListener: ((Boolean) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    private val idleThumbWidthPx = 4.5f * density
    private val activeThumbWidthPx = 7f * density
    private val preferredThumbHeightPx = 48f * density
    private val minThumbHeightPx = 32f * density
    private val rightEdgeMarginPx = 3f * density
    private val trackVerticalMarginPx = 4f * density
    private val hitWidthPx = 34f * density
    private val hitVerticalPadPx = 16f * density

    private val bubbleHeightPx = 34f * density
    private val bubbleMinWidthPx = 36f * density
    private val bubbleHorizontalPadPx = 12f * density
    private val bubbleGapFromThumbPx = 14f * density
    private val bubbleEdgePadPx = 12f * density

    private val exclusionWidthPx = (36f * density).roundToInt()
    private val exclusionHalfHeightPx = (60f * density).roundToInt()
    private val exclusionShiftThresholdPx = (8f * density).roundToInt()

    private var thumbEnabled = true
    private var popupEnabled = true
    private var autoHideEnabled = true
    private var autoHideDelayMs = 1500L

    @ColorInt
    private var thumbActiveColor: Int

    @ColorInt
    private var thumbInactiveColor: Int

    @ColorInt
    private var trackColor: Int = Color.TRANSPARENT

    @ColorInt
    private var popupBgColor: Int

    @ColorInt
    private var popupTextColor: Int

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        setShadowLayer(4f * density, 0f, 1.5f * density, 0x33000000)
    }
    private val bubbleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.75f * density
    }
    private val bubbleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f * scaledDensity
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private val tempRectF = RectF()
    private val exclusionRect = Rect()
    private var lastExclusionCenterY = Int.MIN_VALUE
    private var lastExclusionVisible = false

    private var isScrollable = false
    private var isDragging = false
    private var pendingPinToBottom = false
    private var thumbFraction = 0f
    private var touchOffset = 0f

    private var dragVisibleRowsEstimate = 1f
    private var dragAvgRowHeightPx = 1f

    private var thumbAlpha = 0f
    private var dragExpandProgress = 0f
    private var bubbleProgress = 0f
    private var popupText = ""

    private var thumbAlphaAnimator: ValueAnimator? = null
    private var dragExpandAnimator: ValueAnimator? = null
    private var bubbleAnimator: ValueAnimator? = null
    private val decelerateInterpolator = DecelerateInterpolator()

    private val hideRunnable = Runnable {
        if (!isDragging && autoHideEnabled) {
            animateThumbAlpha(0f, durationMs = 220L)
        }
    }

    init {
        val defaultPrimary = resolveThemeColor(context, android.R.attr.colorPrimary, 0xFF2196F3.toInt())
        var parsedThumbActive = defaultPrimary
        var parsedThumbInactive = ColorUtils.setAlphaComponent(defaultPrimary, 166)
        var parsedTrack = Color.TRANSPARENT
        var parsedPopupBg = defaultPrimary
        var hasCustomPopupText = false
        var parsedPopupText = Color.WHITE

        if (attrs != null) {
            val ta = context.obtainStyledAttributes(attrs, R.styleable.SmoothFastScrollRecyclerView)
            try {
                thumbEnabled = ta.getBoolean(R.styleable.SmoothFastScrollRecyclerView_fastScrollThumbEnabled, true)
                popupEnabled = ta.getBoolean(R.styleable.SmoothFastScrollRecyclerView_fastScrollPopupEnabled, true)
                autoHideEnabled = ta.getBoolean(R.styleable.SmoothFastScrollRecyclerView_fastScrollAutoHide, true)
                autoHideDelayMs = ta.getInteger(R.styleable.SmoothFastScrollRecyclerView_fastScrollAutoHideDelay, 1500).toLong().coerceAtLeast(300L)
                parsedTrack = ta.getColor(R.styleable.SmoothFastScrollRecyclerView_fastScrollTrackColor, parsedTrack)
                if (ta.hasValue(R.styleable.SmoothFastScrollRecyclerView_fastScrollThumbColor)) {
                    parsedThumbActive = ta.getColor(R.styleable.SmoothFastScrollRecyclerView_fastScrollThumbColor, defaultPrimary)
                    parsedThumbInactive = ColorUtils.setAlphaComponent(parsedThumbActive, 166)
                }
                if (ta.hasValue(R.styleable.SmoothFastScrollRecyclerView_fastScrollThumbInactiveColor)) {
                    val rawInactive = ta.getColor(R.styleable.SmoothFastScrollRecyclerView_fastScrollThumbInactiveColor, parsedThumbInactive)
                    parsedThumbInactive = if (Color.alpha(rawInactive) == 255) {
                        ColorUtils.setAlphaComponent(rawInactive, 166)
                    } else {
                        rawInactive
                    }
                }
                if (ta.hasValue(R.styleable.SmoothFastScrollRecyclerView_fastScrollPopupBgColor)) {
                    parsedPopupBg = ta.getColor(R.styleable.SmoothFastScrollRecyclerView_fastScrollPopupBgColor, parsedPopupBg)
                } else {
                    parsedPopupBg = parsedThumbActive
                }
                if (ta.hasValue(R.styleable.SmoothFastScrollRecyclerView_fastScrollPopupTextColor)) {
                    parsedPopupText = ta.getColor(R.styleable.SmoothFastScrollRecyclerView_fastScrollPopupTextColor, parsedPopupText)
                    hasCustomPopupText = true
                }
            } finally {
                ta.recycle()
            }
        }

        thumbActiveColor = parsedThumbActive
        thumbInactiveColor = parsedThumbInactive
        trackColor = parsedTrack
        popupBgColor = parsedPopupBg
        popupTextColor = if (hasCustomPopupText && hasSufficientContrast(parsedPopupText, parsedPopupBg)) {
            parsedPopupText
        } else {
            autoContrastTextColor(parsedPopupBg)
        }

        trackPaint.color = trackColor
        bubbleBgPaint.color = popupBgColor
        bubbleStrokePaint.color = if (ColorUtils.calculateLuminance(popupBgColor) > 0.55) {
            0x26000000
        } else {
            0x2EFFFFFF
        }
        bubbleTextPaint.color = popupTextColor

        thumbAlpha = if (autoHideEnabled) 0f else 1f

        addOnItemTouchListener(this)
        addOnScrollListener(object : OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (!isDragging) {
                    syncThumbFromScroll(showIfScrollable = (dx != 0 || dy != 0))
                }
            }
        })
    }

    fun setThumbColor(@ColorInt color: Int) {
        thumbActiveColor = color
        thumbInactiveColor = ColorUtils.setAlphaComponent(color, 166)
        invalidate()
    }

    fun setPopupEnabled(enabled: Boolean) {
        popupEnabled = enabled
        if (!enabled) {
            bubbleProgress = 0f
            invalidate()
        }
    }

    fun setAutoHideEnabled(enabled: Boolean) {
        autoHideEnabled = enabled
        if (enabled) {
            scheduleAutoHide()
        } else {
            removeCallbacks(hideRunnable)
            if (isScrollable) {
                animateThumbAlpha(1f, durationMs = 150L)
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (pendingPinToBottom) {
            if (canScrollVertically(1)) {
                val lm = layoutManager as? LinearLayoutManager
                val count = adapter?.itemCount ?: 0
                if (lm != null && count > 0) {
                    lm.scrollToPositionWithOffset(count - 1, -height)
                }
            }
            if (!isDragging) {
                pendingPinToBottom = false
            }
        }
        if (!isDragging) {
            syncThumbFromScroll(showIfScrollable = false)
        } else {
            updateSystemGestureExclusion()
        }
    }

    override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
        return handleFastScrollTouch(e)
    }

    override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
        handleFastScrollTouch(e)
    }

    override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (disallowIntercept && isDragging) {
            endDrag()
        }
    }

    private fun handleFastScrollTouch(ev: MotionEvent): Boolean {
        if (!thumbEnabled || !isScrollable) {
            if (isDragging) endDrag()
            return false
        }

        val bounds = currentTrackBounds()
        if (bounds.availableTrack <= 0f) {
            if (isDragging) endDrag()
            return false
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (thumbAlpha <= 0.05f && autoHideEnabled) {
                    return false
                }
                if (isPointInThumbHitbox(ev.x, ev.y, bounds)) {
                    beginDrag(ev.y, bounds)
                    return true
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isDragging) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                val fraction = SmoothFastScrollMath.computeTouchFraction(ev.y, touchOffset, bounds)
                applyDragFraction(fraction)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!isDragging) return false
                endDrag()
                return true
            }
        }
        return isDragging
    }

    private fun beginDrag(fingerY: Float, bounds: SmoothFastScrollMath.TrackBounds) {
        isDragging = true
        stopScroll()
        parent?.requestDisallowInterceptTouchEvent(true)
        removeCallbacks(hideRunnable)

        val thumbTop = SmoothFastScrollMath.computeThumbTop(thumbFraction, bounds)
        touchOffset = (fingerY - thumbTop).coerceIn(0f, bounds.thumbHeight)

        captureDragLayoutMetrics(bounds)

        runCatching {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }

        animateThumbAlpha(1f, durationMs = 100L)
        animateDragExpand(1f, durationMs = 120L)
        if (popupEnabled) {
            val count = adapter?.itemCount ?: 0
            val previewPos = (thumbFraction * (count - 1).coerceAtLeast(0)).roundToInt()
            popupText = resolvePopupText(previewPos, count)
            if (popupText.isNotEmpty()) {
                animateBubble(1f, durationMs = 120L)
            }
        }
        onFastScrollStateChangeListener?.invoke(true)
        updateSystemGestureExclusion()
        invalidate()
    }

    private fun applyDragFraction(fraction: Float) {
        thumbFraction = fraction
        val currentAdapter = adapter ?: return
        val itemCount = currentAdapter.itemCount
        if (itemCount <= 0) return

        val spanCount = (layoutManager as? GridLayoutManager)?.spanCount ?: 1
        val target = SmoothFastScrollMath.computeScrollTarget(
            fraction = fraction,
            itemCount = itemCount,
            spanCount = spanCount,
            visibleRowsEstimate = dragVisibleRowsEstimate,
            avgRowHeightPx = dragAvgRowHeightPx,
        )
        pendingPinToBottom = target.pinToBottom

        val lm = layoutManager
        if (lm is LinearLayoutManager) {
            lm.scrollToPositionWithOffset(target.adapterPosition, target.offsetPx)
        } else {
            scrollToPosition(target.adapterPosition)
        }

        if (popupEnabled) {
            val newText = resolvePopupText(target.previewPosition, itemCount)
            if (newText != popupText) {
                popupText = newText
            }
            if (popupText.isNotEmpty() && bubbleProgress < 0.99f && bubbleAnimator?.isRunning != true) {
                animateBubble(1f, durationMs = 120L)
            }
        }

        updateSystemGestureExclusion()
        postInvalidateOnAnimation()
    }

    private fun endDrag() {
        if (!isDragging) return
        isDragging = false
        pendingPinToBottom = false
        parent?.requestDisallowInterceptTouchEvent(false)
        animateDragExpand(0f, durationMs = 180L)
        animateBubble(0f, durationMs = 180L)
        scheduleAutoHide()
        onFastScrollStateChangeListener?.invoke(false)
        updateSystemGestureExclusion()
        invalidate()
    }

    private fun captureDragLayoutMetrics(bounds: SmoothFastScrollMath.TrackBounds) {
        val lm = layoutManager
        val spanCount = (lm as? GridLayoutManager)?.spanCount ?: 1
        var rowSumHeight = 0f
        var rowSamples = 0
        var rowIndex = 0
        while (rowIndex < childCount) {
            val child = getChildAt(rowIndex)
            if (child != null) {
                val decoratedHeight = (lm?.getDecoratedMeasuredHeight(child) ?: child.height)
                    .coerceAtLeast(1)
                rowSumHeight += decoratedHeight
                rowSamples++
            }
            rowIndex += spanCount
        }
        val avgRowHeight = if (rowSamples > 0) {
            (rowSumHeight / rowSamples).coerceAtLeast(1f)
        } else {
            (64f * density)
        }
        val viewportHeight = (height - paddingTop - paddingBottom).coerceAtLeast(1).toFloat()
        dragAvgRowHeightPx = avgRowHeight
        dragVisibleRowsEstimate = (viewportHeight / avgRowHeight).coerceAtLeast(1f)
    }

    private fun syncThumbFromScroll(showIfScrollable: Boolean) {
        if (isDragging) return
        val canUp = canScrollVertically(-1)
        val canDown = canScrollVertically(1)
        val newFraction = SmoothFastScrollMath.computeThumbFractionFromScroll(
            canScrollUp = canUp,
            canScrollDown = canDown,
            scrollOffset = computeVerticalScrollOffset(),
            scrollExtent = computeVerticalScrollExtent(),
            scrollRange = computeVerticalScrollRange(),
        )
        if (newFraction == null) {
            isScrollable = false
            removeCallbacks(hideRunnable)
            if (thumbAlpha > 0f) {
                animateThumbAlpha(0f, durationMs = 140L)
            }
            updateSystemGestureExclusion()
            return
        }

        isScrollable = true
        thumbFraction = newFraction
        if (showIfScrollable || !autoHideEnabled) {
            if (thumbAlpha < 1f) {
                animateThumbAlpha(1f, durationMs = 120L)
            }
            if (autoHideEnabled) {
                scheduleAutoHide()
            }
        }
        updateSystemGestureExclusion()
        invalidate()
    }

    private fun scheduleAutoHide() {
        removeCallbacks(hideRunnable)
        if (autoHideEnabled && !isDragging) {
            postDelayed(hideRunnable, autoHideDelayMs)
        }
    }

    private fun currentTrackBounds(): SmoothFastScrollMath.TrackBounds {
        return SmoothFastScrollMath.computeTrackBounds(
            viewHeight = height,
            paddingTop = paddingTop,
            paddingBottom = paddingBottom,
            topMarginPx = trackVerticalMarginPx,
            bottomMarginPx = trackVerticalMarginPx,
            preferredThumbHeightPx = preferredThumbHeightPx,
            minThumbHeightPx = minThumbHeightPx,
        )
    }

    private fun isPointInThumbHitbox(x: Float, y: Float, bounds: SmoothFastScrollMath.TrackBounds): Boolean {
        val isRtl = ViewCompat.getLayoutDirection(this) == ViewCompat.LAYOUT_DIRECTION_RTL
        val horizontalMatch = if (isRtl) {
            x in 0f..hitWidthPx
        } else {
            x in (width - hitWidthPx)..width.toFloat()
        }
        if (!horizontalMatch) return false

        val thumbTop = SmoothFastScrollMath.computeThumbTop(thumbFraction, bounds)
        val thumbBottom = thumbTop + bounds.thumbHeight
        return y in (thumbTop - hitVerticalPadPx)..(thumbBottom + hitVerticalPadPx)
    }

    private fun resolvePopupText(position: Int, itemCount: Int): String {
        if (itemCount <= 0) return ""
        val clamped = position.coerceIn(0, itemCount - 1)
        val ad = adapter ?: return ""
        return when (ad) {
            is PopupTextProvider -> ad.getPopupText(clamped, itemCount)
            is SectionedAdapter -> runCatching { ad.getSectionName(clamped) }.getOrDefault("")
            else -> ""
        }
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        if (!thumbEnabled || !isScrollable || thumbAlpha <= 0.01f) return
        val bounds = currentTrackBounds()
        if (bounds.thumbHeight <= 0f) return

        val isRtl = ViewCompat.getLayoutDirection(this) == ViewCompat.LAYOUT_DIRECTION_RTL
        val thumbWidth = idleThumbWidthPx + (activeThumbWidthPx - idleThumbWidthPx) * dragExpandProgress
        val thumbRight = if (isRtl) rightEdgeMarginPx + thumbWidth else width - rightEdgeMarginPx
        val thumbLeft = thumbRight - thumbWidth
        val thumbTop = SmoothFastScrollMath.computeThumbTop(thumbFraction, bounds)
        val thumbBottom = thumbTop + bounds.thumbHeight

        if (Color.alpha(trackColor) > 0) {
            trackPaint.alpha = (Color.alpha(trackColor) * thumbAlpha).roundToInt().coerceIn(0, 255)
            tempRectF.set(thumbLeft, bounds.top, thumbRight, bounds.bottom)
            canvas.drawRoundRect(tempRectF, thumbWidth * 0.5f, thumbWidth * 0.5f, trackPaint)
        }

        val blendedColor = ColorUtils.blendARGB(thumbInactiveColor, thumbActiveColor, dragExpandProgress)
        thumbPaint.color = blendedColor
        thumbPaint.alpha = (Color.alpha(blendedColor) * thumbAlpha).roundToInt().coerceIn(0, 255)
        tempRectF.set(thumbLeft, thumbTop, thumbRight, thumbBottom)
        canvas.drawRoundRect(tempRectF, thumbWidth * 0.5f, thumbWidth * 0.5f, thumbPaint)

        if (popupEnabled && bubbleProgress > 0.01f && popupText.isNotEmpty()) {
            drawBubble(canvas, bounds, thumbLeft, thumbRight, thumbTop, thumbBottom, isRtl)
        }
    }

    private fun drawBubble(
        canvas: Canvas,
        bounds: SmoothFastScrollMath.TrackBounds,
        thumbLeft: Float,
        thumbRight: Float,
        thumbTop: Float,
        thumbBottom: Float,
        isRtl: Boolean,
    ) {
        val textWidth = bubbleTextPaint.measureText(popupText)
        val bubbleWidth = max(bubbleMinWidthPx, textWidth + bubbleHorizontalPadPx * 2f)
        val bubbleLeft = if (isRtl) {
            (thumbRight + bubbleGapFromThumbPx).coerceAtMost(width - bubbleEdgePadPx - bubbleWidth)
        } else {
            (thumbLeft - bubbleGapFromThumbPx - bubbleWidth).coerceAtLeast(bubbleEdgePadPx)
        }
        val thumbCenterY = (thumbTop + thumbBottom) * 0.5f
        val minBubbleTop = bounds.top
        val maxBubbleTop = (bounds.bottom - bubbleHeightPx).coerceAtLeast(minBubbleTop)
        val bubbleTop = (thumbCenterY - bubbleHeightPx * 0.5f).coerceIn(minBubbleTop, maxBubbleTop)
        val bubbleRight = bubbleLeft + bubbleWidth
        val bubbleBottom = bubbleTop + bubbleHeightPx
        val cornerRadius = bubbleHeightPx * 0.5f

        val scale = 0.88f + 0.12f * bubbleProgress
        val alphaInt = (255f * bubbleProgress).roundToInt().coerceIn(0, 255)
        val pivotX = if (isRtl) bubbleLeft else bubbleRight
        val pivotY = (bubbleTop + bubbleBottom) * 0.5f

        canvas.save()
        canvas.scale(scale, scale, pivotX, pivotY)

        bubbleBgPaint.alpha = alphaInt
        tempRectF.set(bubbleLeft, bubbleTop, bubbleRight, bubbleBottom)
        canvas.drawRoundRect(tempRectF, cornerRadius, cornerRadius, bubbleBgPaint)

        bubbleStrokePaint.alpha = (Color.alpha(bubbleStrokePaint.color) * bubbleProgress).roundToInt().coerceIn(0, 255)
        canvas.drawRoundRect(tempRectF, cornerRadius, cornerRadius, bubbleStrokePaint)

        bubbleTextPaint.alpha = alphaInt
        val fm = bubbleTextPaint.fontMetrics
        val textBaselineY = pivotY - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(popupText, (bubbleLeft + bubbleRight) * 0.5f, textBaselineY, bubbleTextPaint)

        canvas.restore()
    }

    private fun updateSystemGestureExclusion() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val visible = thumbEnabled && isScrollable && thumbAlpha > 0.05f && width > 0 && height > 0
        if (!visible) {
            if (lastExclusionVisible) {
                lastExclusionVisible = false
                lastExclusionCenterY = Int.MIN_VALUE
                ViewCompat.setSystemGestureExclusionRects(this, emptyList())
            }
            return
        }

        val bounds = currentTrackBounds()
        val centerY = (SmoothFastScrollMath.computeThumbTop(thumbFraction, bounds) + bounds.thumbHeight * 0.5f).roundToInt()
        if (lastExclusionVisible && abs(centerY - lastExclusionCenterY) < exclusionShiftThresholdPx) {
            return
        }

        val isRtl = ViewCompat.getLayoutDirection(this) == ViewCompat.LAYOUT_DIRECTION_RTL
        val left = if (isRtl) 0 else (width - exclusionWidthPx).coerceAtLeast(0)
        val right = if (isRtl) exclusionWidthPx.coerceAtMost(width) else width
        val top = (centerY - exclusionHalfHeightPx).coerceAtLeast(0)
        val bottom = (centerY + exclusionHalfHeightPx).coerceAtMost(height)

        exclusionRect.set(left, top, right, bottom)
        lastExclusionVisible = true
        lastExclusionCenterY = centerY
        ViewCompat.setSystemGestureExclusionRects(this, listOf(exclusionRect))
    }

    private fun animateThumbAlpha(target: Float, durationMs: Long) {
        if (abs(thumbAlpha - target) < 0.01f && thumbAlphaAnimator?.isRunning != true) {
            thumbAlpha = target
            updateSystemGestureExclusion()
            invalidate()
            return
        }
        thumbAlphaAnimator?.cancel()
        thumbAlphaAnimator = ValueAnimator.ofFloat(thumbAlpha, target).apply {
            duration = durationMs
            interpolator = decelerateInterpolator
            addUpdateListener { anim ->
                thumbAlpha = anim.animatedValue as Float
                updateSystemGestureExclusion()
                invalidate()
            }
            start()
        }
    }

    private fun animateDragExpand(target: Float, durationMs: Long) {
        dragExpandAnimator?.cancel()
        dragExpandAnimator = ValueAnimator.ofFloat(dragExpandProgress, target).apply {
            duration = durationMs
            interpolator = decelerateInterpolator
            addUpdateListener { anim ->
                dragExpandProgress = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun animateBubble(target: Float, durationMs: Long) {
        bubbleAnimator?.cancel()
        bubbleAnimator = ValueAnimator.ofFloat(bubbleProgress, target).apply {
            duration = durationMs
            interpolator = decelerateInterpolator
            addUpdateListener { anim ->
                bubbleProgress = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        hasActiveTouch = false
        removeCallbacks(hideRunnable)
        thumbAlphaAnimator?.cancel()
        dragExpandAnimator?.cancel()
        bubbleAnimator?.cancel()
        if (isDragging) {
            isDragging = false
            onFastScrollStateChangeListener?.invoke(false)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && lastExclusionVisible) {
            lastExclusionVisible = false
            ViewCompat.setSystemGestureExclusionRects(this, emptyList())
        }
        super.onDetachedFromWindow()
    }

    private companion object {
        fun resolveThemeColor(context: Context, attrRes: Int, fallback: Int): Int {
            val typedValue = TypedValue()
            return if (context.theme.resolveAttribute(attrRes, typedValue, true)) {
                if (typedValue.resourceId != 0) {
                    runCatching { context.getColor(typedValue.resourceId) }.getOrDefault(typedValue.data)
                } else {
                    typedValue.data
                }
            } else {
                fallback
            }
        }

        fun autoContrastTextColor(@ColorInt bgColor: Int): Int {
            return if (ColorUtils.calculateLuminance(bgColor) > 0.55) {
                0xFF141414.toInt()
            } else {
                Color.WHITE
            }
        }

        fun hasSufficientContrast(@ColorInt fg: Int, @ColorInt bg: Int): Boolean {
            val l1 = ColorUtils.calculateLuminance(fg)
            val l2 = ColorUtils.calculateLuminance(bg)
            val ratio = (max(l1, l2) + 0.05) / (kotlin.math.min(l1, l2) + 0.05)
            return ratio >= 3.0
        }
    }
}
