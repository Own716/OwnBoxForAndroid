package io.nekohasekai.sagernet.ui

/** One pending return at most. Drawer callbacks can arrive during a layout pass. */
internal class ConfigurationReturn(
    private val drawerVisible: () -> Boolean,
    private val canNavigate: () -> Boolean,
    private val navigate: () -> Unit,
) : Runnable {
    var pending = false
        private set

    fun request(closeDrawer: () -> Unit) {
        if (pending) return
        pending = true
        // System back has no drawer animation to wait for.
        if (drawerVisible()) closeDrawer() else run()
    }

    fun cancel() {
        pending = false
    }

    override fun run() {
        if (!pending || drawerVisible() || !canNavigate()) return
        pending = false
        navigate()
    }
}
