package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.AttributeSet
import android.view.PointerIcon
import android.view.View
import androidx.annotation.DrawableRes
import androidx.appcompat.widget.TooltipCompat
import androidx.vectordrawable.graphics.drawable.Animatable2Compat
import androidx.vectordrawable.graphics.drawable.AnimatedVectorDrawableCompat
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.progressindicator.BaseProgressIndicator
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService
import java.util.*

class ServiceButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) :
    FloatingActionButton(context, attrs, defStyleAttr) {

    private val callback = object : Animatable2Compat.AnimationCallback() {
        override fun onAnimationEnd(drawable: Drawable) {
            super.onAnimationEnd(drawable)
            var next = animationQueue.peek() ?: return
            if (next.icon.current == drawable) {
                animationQueue.pop()
                next = animationQueue.peek() ?: return
            }
            next.start()
        }
    }

    private inner class AnimatedState(
        @DrawableRes resId: Int,
        private val onStart: ServiceButton.() -> Unit = { hideProgress() }
    ) {
        val icon: AnimatedVectorDrawableCompat =
            AnimatedVectorDrawableCompat.create(context, resId)!!.apply {
                registerAnimationCallback(this@ServiceButton.callback)
            }

        fun start() {
            setImageDrawable(icon)
            icon.start()
            this@ServiceButton.onStart()
        }

        fun stop() = icon.stop()
    }

    private val iconStopped by lazy { AnimatedState(R.drawable.ic_service_stopped) }
    private val iconConnecting by lazy {
        AnimatedState(R.drawable.ic_service_connecting) {
            showProgress()
        }
    }
    private val iconConnected by lazy { AnimatedState(R.drawable.ic_service_connected) }
    private val iconStopping by lazy { AnimatedState(R.drawable.ic_service_stopping) }
    private val animationQueue = ArrayDeque<AnimatedState>()

    private var checked = false
    private lateinit var progress: BaseProgressIndicator<*>
    fun initProgress(progress: BaseProgressIndicator<*>) {
        this.progress = progress
    }

    fun syncProgressSize(fabDiameterPx: Int, ringWidthPx: Int) {
        if (!::progress.isInitialized) return
        progress.trackThickness = ringWidthPx
        val desiredSize = fabDiameterPx + ringWidthPx
        val circular = progress as? com.google.android.material.progressindicator.CircularProgressIndicator
        if (circular != null) {
            circular.indicatorInset = 0
            if (circular.indicatorSize != desiredSize) {
                circular.indicatorSize = desiredSize
            }
        }
        val lp = progress.layoutParams
        if (lp != null && (lp.width != desiredSize || lp.height != desiredSize)) {
            lp.width = desiredSize
            lp.height = desiredSize
            progress.layoutParams = lp
        }
    }

    fun showProgress() {
        if (!::progress.isInitialized) return
        progress.animate().cancel()
        if (progress.visibility != View.VISIBLE) {
            progress.alpha = 0f
            progress.isIndeterminate = true
        }
        progress.visibility = View.VISIBLE
        progress.show()
        progress.animate()
            .alpha(1f)
            .setDuration(150L)
            .setListener(null)
            .start()
    }

    fun hideProgress(animated: Boolean = true) {
        if (!::progress.isInitialized) return
        progress.animate().cancel()
        if (!animated || progress.visibility != View.VISIBLE || progress.alpha <= 0.01f) {
            progress.alpha = 0f
            progress.hide()
            progress.visibility = View.INVISIBLE
            return
        }
        progress.animate()
            .alpha(0f)
            .setDuration(150L)
            .withEndAction {
                progress.hide()
                progress.visibility = View.INVISIBLE
            }
            .start()
    }

    override fun onCreateDrawableState(extraSpace: Int): IntArray {
        val drawableState = super.onCreateDrawableState(extraSpace + 1)
        if (checked) View.mergeDrawableStates(
            drawableState,
            intArrayOf(android.R.attr.state_checked)
        )
        return drawableState
    }

    fun changeState(state: BaseService.State, previousState: BaseService.State, animate: Boolean) {
        when (state) {
            BaseService.State.Connecting -> changeState(iconConnecting, animate)
            BaseService.State.Connected -> changeState(iconConnected, animate)
            BaseService.State.Stopping -> {
                changeState(iconStopping, animate && previousState == BaseService.State.Connected)
            }
            else -> changeState(iconStopped, animate)
        }
        checked = state == BaseService.State.Connected
        refreshDrawableState()
        val description = context.getText(
            when {
                state == BaseService.State.Suspended -> R.string.smart_auto_stop_resume
                state.canStop -> R.string.stop
                else -> R.string.connect
            }
        )
        contentDescription = description
        TooltipCompat.setTooltipText(this, description)
        isEnabled = true
        if (Build.VERSION.SDK_INT >= 24) pointerIcon = PointerIcon.getSystemIcon(
            context,
            PointerIcon.TYPE_HAND
        )
    }

    private fun changeState(icon: AnimatedState, animate: Boolean) {
        fun counters(a: AnimatedState, b: AnimatedState): Boolean =
            a == iconStopped && b == iconConnecting ||
                    a == iconConnecting && b == iconStopped ||
                    a == iconConnected && b == iconStopping ||
                    a == iconStopping && b == iconConnected
        if (animate) {
            if (animationQueue.size < 2 || !counters(animationQueue.last, icon)) {
                animationQueue.add(icon)
                if (animationQueue.size == 1) icon.start()
            } else animationQueue.removeLast()
        } else {
            animationQueue.peekFirst()?.stop()
            animationQueue.clear()
            icon.start()    // force ensureAnimatorSet to be called so that stop() will work
            icon.stop()
        }
    }
}
