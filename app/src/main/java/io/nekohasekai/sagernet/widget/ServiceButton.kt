package io.nekohasekai.sagernet.widget

import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import android.util.AttributeSet
import android.view.PointerIcon
import android.view.View
import androidx.annotation.DrawableRes
import androidx.appcompat.widget.TooltipCompat
import androidx.vectordrawable.graphics.drawable.AnimatedVectorDrawableCompat
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.progressindicator.BaseProgressIndicator
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService

class ServiceButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) :
    FloatingActionButton(context, attrs, defStyleAttr) {

    private inner class AnimatedState(
        @DrawableRes resId: Int,
    ) {
        val icon: AnimatedVectorDrawableCompat =
            AnimatedVectorDrawableCompat.create(context, resId)!!

        fun start() {
            setImageDrawable(icon)
            icon.start()
        }

        fun stop() = icon.stop()
    }

    private val iconStopped by lazy { AnimatedState(R.drawable.ic_service_stopped) }
    private val iconConnecting by lazy { AnimatedState(R.drawable.ic_service_connecting) }
    private val iconConnected by lazy { AnimatedState(R.drawable.ic_service_connected) }
    private val iconStopping by lazy { AnimatedState(R.drawable.ic_service_stopping) }
    private var currentIcon: AnimatedState? = null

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
        if (state == BaseService.State.Connecting || state == BaseService.State.Stopping) {
            showProgress()
        } else {
            hideProgress(animated = animate && isAttachedToWindow && isShown)
        }
        checked = state == BaseService.State.Connected
        refreshDrawableState()
        val description = context.getText(
            when {
                state == BaseService.State.Suspended -> R.string.smart_auto_stop_resume
                state == BaseService.State.Stopping -> R.string.ui_disconnecting
                state == BaseService.State.Connecting -> android.R.string.cancel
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
        if (currentIcon !== icon) {
            currentIcon?.stop()
            currentIcon = icon
        }
        val animatorsEnabled = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled()
        val canAnimate = animate && isAttachedToWindow && isShown && animatorsEnabled
        if (canAnimate) {
            icon.start()
        } else {
            icon.start()    // force ensureAnimatorSet to be called so that stop() will work
            icon.stop()
        }
    }
}
