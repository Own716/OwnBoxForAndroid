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

    fun request(animate: Boolean = true, closeDrawer: (Boolean) -> Unit) {
        if (pending) return
        pending = true
        if (!drawerVisible()) {
            run()
            return
        }
        closeDrawer(animate)
        // Non-animated close is synchronous. A posted close callback is then a no-op.
        if (!animate) run()
    }

    // Let the last 10% of the native settling animation overlap the page transition.
    // Only signal once per crossing. The posted callback rechecks after layout.
    fun onSlide(offset: Float): Boolean {
        if (!pending) return false
        val wasNearClosed = nearClosed
        nearClosed = offset <= 0.1f
        return nearClosed && !wasNearClosed
    }

    fun cancel() {
        pending = false
        nearClosed = false
    }

    override fun run() {
        if (!pending || (!nearClosed && drawerVisible()) || !canNavigate()) return
        cancel()
        navigate()
    }
}
