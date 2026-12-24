package io.nekohasekai.sagernet

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ServiceStartupAndToggleResilienceContractTest {

    private fun source(relative: String): String {
        return sequenceOf(File(relative), File("app", relative), File("../app", relative))
            .firstOrNull { it.exists() }
            ?.readText()
            ?: error("Missing source file: $relative")
    }

    @Test
    fun trafficLooperAvoidsBusySpinAndBoundsShutdown() {
        val src = source("src/main/java/io/nekohasekai/sagernet/bg/proto/TrafficLooper.kt")
        assertFalse(
            "TrafficLooper must delay when proxy is not yet initialized",
            src.contains("if (!proxy.isInitialized()) continue")
        )
        assertTrue(src.contains("if (!proxy.isInitialized()) {"))
        val stopBlock = src.substringAfter("suspend fun stop()").substringBefore("fun start()")
        assertTrue(stopBlock.contains("withTimeoutOrNull(2000L)"))
        assertTrue(stopBlock.contains("if (data.proxy?.isInitialized() == true)"))

        val proxySrc = source("src/main/java/io/nekohasekai/sagernet/bg/proto/ProxyInstance.kt")
        val closeBlock = proxySrc.substringAfter("override fun close()")
        assertTrue(closeBlock.contains("withTimeoutOrNull(2500L)"))
        assertTrue(closeBlock.contains("looper?.stop()"))
    }

    @Test
    fun baseServiceBoundsStopAndCloseAndTracksStuckStopping() {
        val src = source("src/main/java/io/nekohasekai/sagernet/bg/BaseService.kt")
        assertTrue(src.contains("ConcurrentHashMap<ISagerNetServiceCallback, Int>()"))
        assertTrue(src.contains("stoppingSinceElapsedMs"))
        assertTrue(src.contains("forced-recovery-stuck-stopping"))
        assertTrue(src.contains("withTimeoutOrNull(5000L)"))
        assertTrue(src.contains("withTimeoutOrNull(3000L)"))
        assertTrue(src.contains("withTimeoutOrNull(1500L)"))
        assertTrue(src.contains("if (data.proxy !== proxy)"))

        val changeStateBlock = src
            .substringAfter("fun changeState(s: State, msg: String? = null)")
            .substringBefore("class Binder(")
        assertTrue(changeStateBlock.contains("runOnDefaultDispatcher"))
        assertTrue(changeStateBlock.contains("OwnBoxWidgetProvider.updateWidgets"))
    }

    @Test
    fun amneziaWgStartsAfterItsUdpMappingAndAllowsOneRetry() {
        val box = source("src/main/java/io/nekohasekai/sagernet/bg/proto/BoxInstance.kt")
        val mapping = box.indexOf("box.start()")
        val tunnel = box.indexOf("amneziaWGAdapters.values.forEach { it.launch() }")
        assertTrue(mapping >= 0 && tunnel > mapping)
        assertTrue(io.nekohasekai.sagernet.bg.proto.amneziaWGHandshakeTimeoutMillis(3000) >= 6000)
        assertTrue(io.nekohasekai.sagernet.bg.proto.amneziaWGHandshakeTimeoutMillis(60000) <= 10000)
    }

    @Test
    fun widgetsAndTileUseTheRunningServiceAndOnlyConfirmedConnectionsLightUp() {
        val base = "src/main/java/io/nekohasekai/sagernet"
        val tile = source("$base/bg/TileService.kt")
        val widgets = source("$base/widget/OwnBoxWidgets.kt")
        val manifest = source("src/main/AndroidManifest.xml")
        for (name in listOf("ActionReceiver", "Provider", "1x1", "2x2", "4x1", "4x2")) {
            val receiver = manifest.substringAfter("widget.OwnBoxWidget$name\"").substringBefore(">")
            assertTrue(receiver.contains("android:process=\":bg\""))
        }
        assertTrue(widgets.contains("DataStore.liveServiceState"))
        assertFalse(widgets.contains("getRunningServices("))
        assertFalse(widgets.contains("bindService("))
        assertTrue(tile.contains("override fun cbSelectorUpdate(id: Long) = refreshTile()"))
        assertTrue(tile.substringAfter("BaseService.State.Connecting -> {").substringBefore("}")
            .contains("Tile.STATE_INACTIVE"))
        assertTrue(tile.contains("startActivityAndCollapse(ServiceToggleActivity.pendingIntent(this))"))
        assertFalse(source("src/main/res/layout/widget_proxy_4x2.xml").contains("<View"))
        assertTrue(widgets.contains("service.notification !== owner"))
        assertTrue(widgets.contains("manager.partiallyUpdateAppWidget("))
        val resume = source("$base/ui/ConfigurationFragment.kt")
            .substringAfter("override fun onResume()").substringBefore("override fun onPause()")
        assertTrue(resume.contains("refreshProfileState()"))
    }

    @Test
    fun tileServiceAndShortcutDoNotLockOutDuringStoppingOrDeadBinder() {
        val tileSrc = source("src/main/java/io/nekohasekai/sagernet/bg/TileService.kt")
        assertFalse(tileSrc.contains("Tile.STATE_UNAVAILABLE"))
        assertTrue(tileSrc.contains("override fun onBinderDied()"))
        assertTrue(tileSrc.contains("state == BaseService.State.Stopping -> SagerNet.stopService()"))

        val shortcutSrc = source("src/main/java/io/nekohasekai/sagernet/QuickToggleShortcut.kt")
        val stoppingBranch = shortcutSrc
            .substringAfter("state == BaseService.State.Stopping ->")
            .substringBefore("state == BaseService.State.Suspended ->")
        assertTrue(stoppingBranch.contains("SagerNet.stopService()"))
    }

    @Test
    fun serviceButtonAndMainActivityAvoidQueueDeadlockAndMainThreadBinderSync() {
        val buttonSrc = source("src/main/java/io/nekohasekai/sagernet/widget/ServiceButton.kt")
        assertFalse(buttonSrc.contains("animationQueue"))
        assertTrue(buttonSrc.contains("ValueAnimator.areAnimatorsEnabled()"))

        val mainSrc = source("src/main/java/io/nekohasekai/sagernet/ui/MainActivity.kt")
        val fabClick = mainSrc
            .substringAfter("binding.fab.setOnClickListener {")
            .substringBefore("binding.stats.setOnClickListener {")
        assertFalse(
            "MainActivity FAB click should not perform synchronous Binder svc.state IPC on main thread",
            fabClick.contains("svc.state")
        )
        assertTrue(fabClick.contains("state == BaseService.State.Stopping"))

        val onResumeBlock = mainSrc
            .substringAfter("override fun onResume()")
            .substringBefore("private var lastPromptedClipboard")
        assertTrue(onResumeBlock.contains("resyncServiceStateAsync()"))

        val binderDiedBlock = mainSrc
            .substringAfter("override fun onBinderDied()")
            .substringBefore("private fun resyncServiceStateAsync")
        assertTrue(binderDiedBlock.contains("changeState(BaseService.State.Idle"))
    }

    @Test
    fun appStartupMigratesProfilesOffMainThreadWithoutRewritingUserAgents() {
        val src = source("src/main/java/io/nekohasekai/sagernet/SagerNet.kt")
        val mainProcBlock = src
            .substringAfter("if (isMainProcess) {")
            .substringBefore("if (BuildConfig.DEBUG) {")
        val asyncBlock = mainProcBlock.substringAfter("runOnDefaultDispatcher {")
        assertFalse(src.contains("migrateSubscriptionUserAgents("))
        assertFalse(src.contains("updateUnlockedSubscriptionUserAgents("))
        assertFalse(src.contains("defaultSubscriptionUserAgent ="))
        assertTrue(asyncBlock.contains("DataStore.migrateProfilesOnAppUpdate()"))
    }

    @Test
    fun landingIpAndUrlTestOptimizeLatencyAndInstantDisplay() {
        val landingSrc = source("src/main/java/io/nekohasekai/sagernet/utils/LandingIpManager.kt")
        assertTrue(landingSrc.contains("raceFirstNonNull"))
        assertTrue(landingSrc.contains("ipDetailCache"))
        assertTrue(landingSrc.contains("activeCalls"))
        assertTrue(landingSrc.contains("onUpdate?.invoke(preliminaryInfo)"))

        val statsSrc = source("src/main/java/io/nekohasekai/sagernet/widget/StatsBar.kt")
        val refreshFn = statsSrc
            .substringAfter("fun refreshLandingIp(")
            .substringBefore("fun updateSpeed(")
        assertFalse(refreshFn.contains("else 120L"))
        assertTrue(refreshFn.contains("if (forceRefresh && isAutoRefresh)"))

        val boxSrc = File("../libcore/box.go").let { if (it.exists()) it else File("libcore/box.go") }.readText()
        assertTrue(boxSrc.contains("\"net/http/httptrace\""))
        assertTrue(boxSrc.contains("urlTestClients"))
        assertTrue(boxSrc.contains("func (b *BoxInstance) resetUrlTestClients()"))
        val closeFn = boxSrc
            .substringAfter("func (b *BoxInstance) Close() (err error)")
            .substringBefore("func (b *BoxInstance) Sleep()")
        assertTrue(closeFn.contains("b.resetUrlTestClients()"))
        val selectFn = boxSrc
            .substringAfter("func (b *BoxInstance) SelectOutbound(tag string) bool")
            .substringBefore("func (b *BoxInstance) GetActiveOutboundTag")
        assertTrue(selectFn.contains("b.resetUrlTestClients()"))
    }
}
