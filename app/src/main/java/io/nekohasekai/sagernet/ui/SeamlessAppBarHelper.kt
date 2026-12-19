package io.nekohasekai.sagernet.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ScrollView
import androidx.core.graphics.ColorUtils
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.appbar.AppBarLayout
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.getColorAttr
import moe.matsuri.nb4a.ui.TelegramGroupedPreferenceDecoration
import kotlin.math.roundToInt

/**
 * Unifies non-home AppBars with the page canvas background and renders a sidebar-style
 * top vertical fade via ViewOverlay as content scrolls underneath.
 * The main Nodes Home Screen (identified by R.id.toolbar_title_view) is intentionally excluded.
 */
object SeamlessAppBarHelper {

    private class DiscoveredScrollables {
        val recyclers = LinkedHashSet<RecyclerView>()
        val scrollViews = LinkedHashSet<View>()
        val appBars = LinkedHashSet<AppBarLayout>()
        var hasNestedAppBar = false
        var pager: ViewPager2? = null
    }

    private class TopFadeDrawable(
        private val colors: IntArray,
        private val positions: FloatArray,
    ) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        private var currentAlpha = 0

        override fun onBoundsChange(bounds: Rect) {
            super.onBoundsChange(bounds)
            if (bounds.isEmpty) {
                paint.shader = null
                return
            }
            paint.shader = LinearGradient(
                0f,
                bounds.top.toFloat(),
                0f,
                bounds.bottom.toFloat(),
                colors,
                positions,
                Shader.TileMode.CLAMP,
            )
        }

        override fun draw(canvas: Canvas) {
            if (currentAlpha <= 0 || bounds.isEmpty) return
            paint.alpha = currentAlpha
            canvas.drawRect(bounds, paint)
        }

        override fun setAlpha(alpha: Int) {
            currentAlpha = alpha.coerceIn(0, 255)
            paint.alpha = currentAlpha
            invalidateSelf()
        }

        override fun getAlpha(): Int = currentAlpha

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private class Controller(
        val rootView: View,
        val host: ViewGroup,
        val mainAppBar: AppBarLayout,
        val fadeDrawable: Drawable,
        val fadeHeightPx: Int,
        val rampPx: Float,
    ) {
        private val attachedRecyclers = LinkedHashMap<RecyclerView, RecyclerView.OnScrollListener>()
        private val attachedScrollViews = LinkedHashMap<View, ViewTreeObserver.OnScrollChangedListener>()
        private val attachedAppBars = LinkedHashMap<AppBarLayout, AppBarLayout.OnOffsetChangedListener>()
        private val appBarOffsets = LinkedHashMap<AppBarLayout, Int>()
        private var attachedPager: ViewPager2? = null
        private var pagerCallback: ViewPager2.OnPageChangeCallback? = null

        private val hostRect = Rect()
        private val pagerRect = Rect()
        private val viewRect = Rect()

        private var hasNestedAppBar = false
        private var currentFadeTop = -1
        private var lastBoundsWidth = -1

        var hostLayoutListener: View.OnLayoutChangeListener? = null
        var appBarLayoutListener: View.OnLayoutChangeListener? = null
        var globalLayoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
        var attachListener: View.OnAttachStateChangeListener? = null
        private var cleanedUp = false

        fun syncListeners() {
            if (cleanedUp) return
            val found = DiscoveredScrollables()
            if (hasCollapsibleChild(mainAppBar)) {
                found.appBars.add(mainAppBar)
            }
            collectScrollables(host, mainAppBar, found)
            hasNestedAppBar = found.hasNestedAppBar

            // Detach removed / detached RecyclerViews
            val rvIter = attachedRecyclers.entries.iterator()
            while (rvIter.hasNext()) {
                val (rv, listener) = rvIter.next()
                if (rv !in found.recyclers || !rv.isAttachedToWindow) {
                    rv.removeOnScrollListener(listener)
                    rvIter.remove()
                }
            }
            for (rv in found.recyclers) {
                if (rv !in attachedRecyclers) {
                    val listener = object : RecyclerView.OnScrollListener() {
                        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                            updateFadeState()
                        }
                    }
                    rv.addOnScrollListener(listener)
                    attachedRecyclers[rv] = listener
                }
            }

            // Detach removed / detached ScrollViews & NestedScrollViews
            val svIter = attachedScrollViews.entries.iterator()
            while (svIter.hasNext()) {
                val (sv, listener) = svIter.next()
                if (sv !in found.scrollViews || !sv.isAttachedToWindow) {
                    val vto = sv.viewTreeObserver
                    if (vto.isAlive) vto.removeOnScrollChangedListener(listener)
                    svIter.remove()
                }
            }
            for (sv in found.scrollViews) {
                if (sv !in attachedScrollViews) {
                    val listener = ViewTreeObserver.OnScrollChangedListener {
                        updateFadeState()
                    }
                    sv.viewTreeObserver.addOnScrollChangedListener(listener)
                    attachedScrollViews[sv] = listener
                }
            }

            // Detach removed / detached AppBarLayouts (collapsing main or nested)
            val abIter = attachedAppBars.entries.iterator()
            while (abIter.hasNext()) {
                val (ab, listener) = abIter.next()
                if (ab !in found.appBars || !ab.isAttachedToWindow) {
                    ab.removeOnOffsetChangedListener(listener)
                    appBarOffsets.remove(ab)
                    abIter.remove()
                }
            }
            for (ab in found.appBars) {
                if (ab !in attachedAppBars) {
                    val listener = AppBarLayout.OnOffsetChangedListener { _, verticalOffset ->
                        appBarOffsets[ab] = verticalOffset
                        updateBounds()
                        updateFadeState()
                    }
                    ab.addOnOffsetChangedListener(listener)
                    attachedAppBars[ab] = listener
                }
            }

            // Hook ViewPager2 page change callback
            if (attachedPager !== found.pager) {
                attachedPager?.let { old ->
                    pagerCallback?.let { old.unregisterOnPageChangeCallback(it) }
                }
                attachedPager = found.pager
                pagerCallback = null
                found.pager?.let { pager ->
                    val cb = object : ViewPager2.OnPageChangeCallback() {
                        override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                            updateFadeState()
                        }

                        override fun onPageSelected(position: Int) {
                            host.post {
                                syncListeners()
                                updateBounds()
                                updateFadeState()
                            }
                        }

                        override fun onPageScrollStateChanged(state: Int) {
                            if (state == ViewPager2.SCROLL_STATE_IDLE) {
                                host.post {
                                    syncListeners()
                                    updateBounds()
                                    updateFadeState()
                                }
                            }
                        }
                    }
                    pager.registerOnPageChangeCallback(cb)
                    pagerCallback = cb
                }
            }
        }

        private fun isActiveInViewport(v: View): Boolean {
            if (!v.isAttachedToWindow || !v.isShown) return false
            val pager = attachedPager ?: return true
            if (!isDescendantOf(v, pager)) return true
            if (!pager.getGlobalVisibleRect(pagerRect) || !v.getGlobalVisibleRect(viewRect)) return false
            val centerX = viewRect.centerX()
            return viewRect.width() > 0 && centerX in pagerRect.left..pagerRect.right
        }

        private fun computeScrollOffset(v: View): Int {
            return when {
                v is RecyclerView -> {
                    val raw = v.computeVerticalScrollOffset()
                    val base = if (raw == 0 && v.canScrollVertically(-1)) rampPx.roundToInt() else raw
                    val overscroll = (v.getTag(R.id.motion_tag_overscroll_offset) as? Float) ?: 0f
                    val pullUpPx = if (overscroll < 0f) (-overscroll).roundToInt() else 0
                    maxOf(base, pullUpPx)
                }
                v is NestedScrollView -> v.scrollY
                v is ScrollView -> v.scrollY
                v.id == R.id.editor -> v.scrollY
                else -> 0
            }
        }

        fun updateBounds() {
            if (cleanedUp || host.width <= 0 || mainAppBar.bottom <= 0) return

            val fadeTop = resolveFadeTop()
            if (fadeTop == currentFadeTop && host.width == lastBoundsWidth) return
            currentFadeTop = fadeTop
            lastBoundsWidth = host.width
            fadeDrawable.setBounds(0, fadeTop, host.width, fadeTop + fadeHeightPx)
            host.invalidate()
        }

        private fun resolveFadeTop(): Int {
            val minTop = mainAppBar.bottom
            if (hasNestedAppBar) return minTop

            val toolsTabParent = rootView.findViewById<View?>(R.id.tools_tab)?.parent as? View
            if (toolsTabParent != null && toolsTabParent.parent === host && toolsTabParent.bottom > 0) {
                return maxOf(minTop, toolsTabParent.bottom)
            }

            // Pick the primary active vertical scrollable to place the fade directly at its top edge.
            var bestWithOffset: View? = null
            var bestOffset = 0
            var firstScrollable: View? = null
            var firstVisible: View? = null

            val candidates = ArrayList<View>(attachedRecyclers.size + attachedScrollViews.size)
            candidates.addAll(attachedRecyclers.keys)
            candidates.addAll(attachedScrollViews.keys)

            for (v in candidates) {
                if (!isActiveInViewport(v)) continue
                if (firstVisible == null) firstVisible = v
                val offset = computeScrollOffset(v)
                if (offset > bestOffset) {
                    bestOffset = offset
                    bestWithOffset = v
                }
                if (firstScrollable == null && (v.canScrollVertically(1) || v.canScrollVertically(-1))) {
                    firstScrollable = v
                }
            }

            val chosen = bestWithOffset ?: firstScrollable ?: firstVisible ?: return minTop
            val topInHost = computeTopRelativeToHost(chosen) ?: return minTop
            return maxOf(minTop, topInHost)
        }

        private fun computeTopRelativeToHost(target: View): Int? {
            if (host.getGlobalVisibleRect(hostRect) && target.getGlobalVisibleRect(viewRect)) {
                return (viewRect.top - hostRect.top).coerceAtLeast(0)
            }
            var top = 0
            var current: View? = target
            while (current != null && current !== host) {
                top += current.top
                val p = current.parent
                current = if (p is View) p else return null
            }
            return if (current === host) top.coerceAtLeast(0) else null
        }

        fun updateFadeState() {
            if (cleanedUp) return
            var maxOffset = 0

            for (ab in attachedAppBars.keys) {
                if (!ab.isAttachedToWindow || !ab.isShown) continue
                val off = -(appBarOffsets[ab] ?: 0)
                if (off > maxOffset) maxOffset = off
            }
            for (rv in attachedRecyclers.keys) {
                if (!isActiveInViewport(rv)) continue
                val off = computeScrollOffset(rv)
                if (off > maxOffset) maxOffset = off
            }
            for (sv in attachedScrollViews.keys) {
                if (!isActiveInViewport(sv)) continue
                val off = computeScrollOffset(sv)
                if (off > maxOffset) maxOffset = off
            }

            updateAlphaFromOffset(maxOffset)
        }

        private fun updateAlphaFromOffset(offsetPx: Int) {
            val fraction = (offsetPx.toFloat() / rampPx).coerceIn(0f, 1f)
            val newAlpha = (fraction * 255f).roundToInt()
            if (fadeDrawable.alpha != newAlpha) {
                fadeDrawable.alpha = newAlpha
                host.invalidate()
            }
        }

        fun cleanup() {
            if (cleanedUp) return
            cleanedUp = true

            for ((rv, listener) in attachedRecyclers) {
                rv.removeOnScrollListener(listener)
            }
            attachedRecyclers.clear()

            for ((sv, listener) in attachedScrollViews) {
                val vto = sv.viewTreeObserver
                if (vto.isAlive) vto.removeOnScrollChangedListener(listener)
            }
            attachedScrollViews.clear()

            for ((ab, listener) in attachedAppBars) {
                ab.removeOnOffsetChangedListener(listener)
            }
            attachedAppBars.clear()
            appBarOffsets.clear()

            attachedPager?.let { pager ->
                pagerCallback?.let { pager.unregisterOnPageChangeCallback(it) }
            }
            attachedPager = null
            pagerCallback = null

            hostLayoutListener?.let { host.removeOnLayoutChangeListener(it) }
            appBarLayoutListener?.let { mainAppBar.removeOnLayoutChangeListener(it) }
            globalLayoutListener?.let { listener ->
                val vto = host.viewTreeObserver
                if (vto.isAlive) vto.removeOnGlobalLayoutListener(listener)
            }
            attachListener?.let { host.removeOnAttachStateChangeListener(it) }

            host.overlay.remove(fadeDrawable)
            hostLayoutListener = null
            appBarLayoutListener = null
            globalLayoutListener = null
            attachListener = null
        }
    }

    fun attach(rootView: View, appbar: AppBarLayout) {
        if (rootView.findViewById<View?>(R.id.toolbar_title_view) != null) return

        val host = appbar.parent as? ViewGroup ?: return
        val canvasColor = resolveCanvasColor(rootView, host)

        appbar.isLiftOnScroll = false
        appbar.stateListAnimator = null
        appbar.elevation = 0f
        appbar.setBackgroundColor(canvasColor)

        // Avoid overlaying a gradient fade on top of embedded WebView content.
        if (rootView.findViewById<View?>(R.id.webview) != null) {
            (appbar.getTag(R.id.appbar) as? Controller)?.cleanup()
            appbar.setTag(R.id.appbar, null)
            return
        }

        val density = rootView.resources.displayMetrics.density
        val isDarkCanvas = ColorUtils.calculateLuminance(canvasColor) < 0.25
        val fadeHeightPx = ((if (isDarkCanvas) 40f else 42f) * density).roundToInt()
        val rampPx = 10f * density
        val positions = floatArrayOf(0f, 0.22f, 0.34f, 0.47f, 0.60f, 0.73f, 0.86f, 1.0f)
        val fadeColors = if (isDarkCanvas) {
            intArrayOf(
                canvasColor,
                canvasColor,
                ColorUtils.setAlphaComponent(canvasColor, 232),
                ColorUtils.setAlphaComponent(canvasColor, 184),
                ColorUtils.setAlphaComponent(canvasColor, 122),
                ColorUtils.setAlphaComponent(canvasColor, 62),
                ColorUtils.setAlphaComponent(canvasColor, 20),
                ColorUtils.setAlphaComponent(canvasColor, 0),
            )
        } else {
            intArrayOf(
                canvasColor,
                canvasColor,
                ColorUtils.setAlphaComponent(canvasColor, 240),
                ColorUtils.setAlphaComponent(canvasColor, 198),
                ColorUtils.setAlphaComponent(canvasColor, 138),
                ColorUtils.setAlphaComponent(canvasColor, 76),
                ColorUtils.setAlphaComponent(canvasColor, 26),
                ColorUtils.setAlphaComponent(canvasColor, 0),
            )
        }

        (appbar.getTag(R.id.appbar) as? Controller)?.cleanup()

        val fadeDrawable = TopFadeDrawable(fadeColors, positions).apply {
            alpha = 0
        }

        val controller = Controller(rootView, host, appbar, fadeDrawable, fadeHeightPx, rampPx)
        host.overlay.add(fadeDrawable)

        val hostListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            controller.syncListeners()
            controller.updateBounds()
            controller.updateFadeState()
        }
        val appBarListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            controller.updateBounds()
        }
        val globalListener = ViewTreeObserver.OnGlobalLayoutListener {
            controller.syncListeners()
            controller.updateBounds()
            controller.updateFadeState()
        }
        val attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                controller.syncListeners()
                controller.updateBounds()
                controller.updateFadeState()
            }

            override fun onViewDetachedFromWindow(v: View) {
                controller.cleanup()
                appbar.setTag(R.id.appbar, null)
            }
        }

        controller.hostLayoutListener = hostListener
        controller.appBarLayoutListener = appBarListener
        controller.globalLayoutListener = globalListener
        controller.attachListener = attachListener

        host.addOnLayoutChangeListener(hostListener)
        appbar.addOnLayoutChangeListener(appBarListener)
        host.viewTreeObserver.addOnGlobalLayoutListener(globalListener)
        host.addOnAttachStateChangeListener(attachListener)

        appbar.setTag(R.id.appbar, controller)
        host.post {
            controller.syncListeners()
            controller.updateBounds()
            controller.updateFadeState()
        }
    }

    fun refreshScrollTarget(rootView: View) {
        if (rootView.findViewById<View?>(R.id.toolbar_title_view) != null) return
        val appbar = rootView.findViewById<AppBarLayout?>(R.id.appbar) ?: return
        val controller = appbar.getTag(R.id.appbar) as? Controller ?: return
        controller.syncListeners()
        controller.updateBounds()
        controller.updateFadeState()
    }

    fun onOverscrollChanged(view: View) {
        val root = view.rootView ?: return
        if (root.findViewById<View?>(R.id.toolbar_title_view) != null) return
        val appbar = root.findViewById<AppBarLayout?>(R.id.appbar) ?: return
        val controller = appbar.getTag(R.id.appbar) as? Controller ?: return
        controller.updateFadeState()
    }

    private fun resolveCanvasColor(rootView: View, host: ViewGroup): Int {
        opaqueBackgroundColor(rootView)?.let { return it }
        opaqueBackgroundColor(host)?.let { return it }
        if (rootView.findViewById<View?>(R.id.settings) != null) {
            val bg = TelegramGroupedPreferenceDecoration.resolvedBgColor(rootView.context)
            rootView.setBackgroundColor(bg)
            return bg
        }
        return rootView.context.getColorAttr(android.R.attr.colorBackground)
    }

    private fun opaqueBackgroundColor(view: View): Int? {
        val bg = view.background as? ColorDrawable ?: return null
        return if (Color.alpha(bg.color) == 255) bg.color else null
    }

    private fun hasCollapsibleChild(appbar: AppBarLayout): Boolean {
        for (i in 0 until appbar.childCount) {
            val lp = appbar.getChildAt(i).layoutParams as? AppBarLayout.LayoutParams ?: continue
            if (lp.scrollFlags and AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL != 0) return true
        }
        return false
    }

    private fun isDescendantOf(view: View, ancestor: View): Boolean {
        var current = view.parent
        while (current != null) {
            if (current === ancestor) return true
            current = current.parent
        }
        return false
    }

    private fun collectScrollables(view: View, mainAppBar: AppBarLayout, out: DiscoveredScrollables) {
        if (view.visibility != View.VISIBLE) return
        if (view !is ViewGroup) return
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i)
            if (child === mainAppBar || child.id == R.id.appbar || child.visibility != View.VISIBLE) continue
            when (child) {
                is AppBarLayout -> {
                    out.hasNestedAppBar = true
                    out.appBars.add(child)
                }
                is ViewPager2 -> {
                    if (out.pager == null) out.pager = child
                }
                is NestedScrollView -> out.scrollViews.add(child)
                is ScrollView -> out.scrollViews.add(child)
                is RecyclerView -> {
                    val isPagerInternal = child.parent is ViewPager2
                    val isKeyboard = child.id == R.id.extended_keyboard
                    val canScrollVert = child.layoutManager?.canScrollVertically() ?: true
                    if (!isPagerInternal && !isKeyboard && canScrollVert) {
                        out.recyclers.add(child)
                    }
                }
                else -> if (child.id == R.id.editor) {
                    out.scrollViews.add(child)
                }
            }
            collectScrollables(child, mainAppBar, out)
        }
    }
}
