package io.nekohasekai.sagernet.ui

/** One pending return at most. Drawer callbacks can arrive during a layout pass. */
internal class ConfigurationReturn(
    private val drawerVisible: () -> Boolean,
    private val canNavigate: () -> Boolean,
    private val navigate: () -> Unit,
) : Runnable {
    var pending = false
        private set
    private var nearClosed = false

    // A late, repeated or reversed frame disables the early start for this request.
    private var frameBudgetMs = 0L
    private var previousFrameMs = 0L
    private var previousOffset = 1f
    private var smoothIntervals = 0

    fun request(
        animate: Boolean = true,
        refreshRateHz: Float = 0f,
        closeDrawer: (Boolean) -> Unit,
    ) {
        if (pending) return
        pending = true
        if (!drawerVisible()) {
            run()
            return
        }
        // Round up for millisecond timestamps and allow nominal 59.94 Hz displays.
        frameBudgetMs = if (animate && refreshRateHz >= 59f && refreshRateHz.isFinite()) {
            kotlin.math.ceil(1000.0 / refreshRateHz).toLong()
        } else 0L
        closeDrawer(animate)
        // Non-animated close is synchronous. A posted close callback is then a no-op.
        if (!animate) run()
    }

    // Keep the original last 10% on slow or unmeasured slides. Only a smooth
    // close can start slightly earlier. Never build the page inside a draw callback.
    fun onSlide(offset: Float, frameTimeMs: Long = 0L): Boolean {
        if (!pending) return false
        if (frameBudgetMs > 0L) {
            val interval = frameTimeMs - previousFrameMs
            if (frameTimeMs <= 0L || offset >= previousOffset ||
                (previousFrameMs > 0L && (interval <= 0L || interval > frameBudgetMs))
            ) {
                frameBudgetMs = 0L
            } else if (previousFrameMs > 0L) {
                smoothIntervals++
            }
            previousFrameMs = frameTimeMs
            previousOffset = offset
        }
        val wasNearClosed = nearClosed
        val smoothClose = frameBudgetMs > 0L && smoothIntervals >= 4
        nearClosed = offset <= 0.10f || (smoothClose && offset <= 0.15f)
        return nearClosed && !wasNearClosed
    }

    fun cancel() {
        pending = false
        nearClosed = false
        frameBudgetMs = 0L
        previousFrameMs = 0L
        previousOffset = 1f
        smoothIntervals = 0
    }

    override fun run() {
        if (!pending || (!nearClosed && drawerVisible()) || !canNavigate()) return
        cancel()
        navigate()
    }
}
