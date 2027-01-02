// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.widget

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout
import kotlin.math.abs

/** The normal DrawerLayout owns tracking, velocity, scrim and settling for both entry points. */
class HomeDrawerLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : DrawerLayout(context, attrs) {
    var canStartFromList: ((Int, Int) -> Boolean)? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var eligible = false
    private var offset: Float? = null

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                offset = null
                downX = ev.x
                downY = ev.y
                val insets = ViewCompat.getRootWindowInsets(this)?.getInsets(WindowInsetsCompat.Type.systemGestures())
                val guard = (24 * resources.displayMetrics.density).toInt()
                eligible = !isDrawerVisible(GravityCompat.START) &&
                    getDrawerLockMode(GravityCompat.START) == LOCK_MODE_UNLOCKED &&
                    downX > maxOf(guard, insets?.left ?: 0) &&
                    width - downX > maxOf(guard, insets?.right ?: 0) &&
                    canStartFromList?.invoke(ev.rawX.toInt(), ev.rawY.toInt()) == true
            }
            MotionEvent.ACTION_MOVE -> if (eligible) {
                val dx = ev.x - downX
                val dy = abs(ev.y - downY)
                val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
                if (ev.pointerCount != 1 || ev.eventTime - ev.downTime >= ViewConfiguration.getLongPressTimeout() ||
                    dy > slop || abs(dx) > slop) {
                    eligible = false
                    if (ev.pointerCount == 1 && ev.eventTime - ev.downTime < ViewConfiguration.getLongPressTimeout() &&
                        (if (rtl) -dx else dx) > maxOf(slop.toFloat(), dy * 1.6f)) {
                        // Only now prime the native edge drag. The child receives its normal CANCEL.
                        val shift = (if (rtl) width - 1f else 1f) - downX
                        val start = MotionEvent.obtain(ev.downTime, ev.downTime, MotionEvent.ACTION_DOWN,
                            downX + shift, downY, ev.metaState)
                        val move = MotionEvent.obtain(ev)
                        try {
                            super.onInterceptTouchEvent(start)
                            move.offsetLocation(shift, 0f)
                            if (super.onInterceptTouchEvent(move)) {
                                offset = shift
                                return true
                            }
                        } finally {
                            start.recycle()
                            move.recycle()
                        }
                    }
                }
            }
            else -> eligible = false
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val shift = offset ?: return super.onTouchEvent(ev)
        val copy = MotionEvent.obtain(ev)
        return try {
            copy.offsetLocation(shift, 0f)
            super.onTouchEvent(copy)
        } finally {
            copy.recycle()
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) offset = null
        }
    }
}
