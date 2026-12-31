package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.bg.ChartSampling
import io.nekohasekai.sagernet.bg.LiveSeries
import io.nekohasekai.sagernet.bg.LiveStatsRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TrafficChartsToggleContractTest {

    private fun repoFile(relative: String): File {
        return sequenceOf(File(relative), File("../$relative"), File("app", relative.removePrefix("app/")))
            .firstOrNull { it.exists() }
            ?: error("Missing file: $relative")
    }

    @Test
    fun advancedSettingsPlacesTrafficChartsSwitchRightAfterConnectionsMonitor() {
        val xml = repoFile("app/src/main/res/xml/settings_advanced.xml").readText()
        val connIdx = xml.indexOf("""app:key="enableConnectionsMonitor"""")
        val chartsIdx = xml.indexOf("""app:key="trafficHistoryEnabled"""")
        assertTrue("enableConnectionsMonitor missing", connIdx >= 0)
        assertTrue("trafficHistoryEnabled missing", chartsIdx > connIdx)

        val between = xml.substring(connIdx, chartsIdx)
        val nextPrefs = Regex("<SwitchPreferenceCompat|<Preference|<moe\\.matsuri").findAll(between).count()
        assertEquals("trafficHistoryEnabled must immediately follow enableConnectionsMonitor", 1, nextPrefs)

        val chartsBlock = xml.substring(chartsIdx - 120, chartsIdx + 220)
        assertTrue(chartsBlock.contains("""app:defaultValue="true""""))
        assertTrue(chartsBlock.contains("""app:title="@string/enable_traffic_charts""""))
        assertTrue(chartsBlock.contains("""app:summary="@string/enable_traffic_charts_summary""""))
        assertTrue(chartsBlock.contains("""app:icon="@drawable/ic_baseline_show_chart_24""""))
    }

    @Test
    fun mainActivityAndDocsGateLiveGraphsVisibilityAndNavigation() {
        val main = repoFile("app/src/main/java/io/nekohasekai/sagernet/ui/MainActivity.kt").readText()
        val refreshFn = main.substringAfter("fun refreshNavMenu(").substringBefore("override fun onNewIntent")
        assertTrue(refreshFn.contains("trafficCharts: Boolean = DataStore.trafficHistoryEnabled"))
        assertTrue(refreshFn.contains("val liveGraphs = navigation.menu.findItem(R.id.nav_live_graphs)"))
        assertTrue(refreshFn.contains("liveGraphs?.isVisible == trafficCharts"))
        assertTrue(refreshFn.contains("liveGraphs?.isVisible = trafficCharts"))

        val prefBlock = main.substringAfter("Key.ENABLE_CLASH_API").substringBefore("Key.PROFILE_ID")
        assertTrue(prefBlock.contains("Key.TRAFFIC_HISTORY"))
        assertTrue(prefBlock.contains("DataStore.trafficHistoryEnabled"))

        val navBlock = main.substringAfter("R.id.nav_live_graphs ->").substringBefore("R.id.nav_faq")
        assertTrue(navBlock.contains("if (!DataStore.trafficHistoryEnabled)"))
        assertTrue(navBlock.contains("displayFragment(SettingsFragment())"))

        val docs = repoFile("app/src/main/java/io/nekohasekai/sagernet/ui/DocsFragment.kt").readText()
        assertTrue(docs.contains(""""tool_traffic_chart" -> menuOrSettings(R.id.nav_live_graphs, R.string.menu_traffic_charts)"""))

        val settings = repoFile("app/src/main/java/io/nekohasekai/sagernet/ui/settings/AdvancedSettingsFragment.kt").readText()
        assertTrue(settings.contains("findPreference<SwitchPreferenceCompat>(Key.TRAFFIC_HISTORY)"))
        assertTrue(settings.contains("SagerNet.updateTrafficHistoryEnabled(enabled)"))

        val search = repoFile("app/src/main/java/io/nekohasekai/sagernet/ui/settings/SettingsSearch.kt").readText()
        assertTrue(search.contains(""""trafficHistoryEnabled" ->"""))

        val liveGraphs = repoFile("app/src/main/java/io/nekohasekai/sagernet/ui/LiveGraphsFragment.kt").readText()
        assertTrue(liveGraphs.contains("SagerNet.updateTrafficHistoryEnabled(true)"))
    }

    @Test
    fun broadcastAndTrafficLooperGateAllHistoryRecordingDynamically() {
        val constants = repoFile("app/src/main/java/io/nekohasekai/sagernet/Constants.kt").readText()
        assertTrue(constants.contains("""const val SWITCH_TRAFFIC_HISTORY = "com.ownbox.app.SWITCH_TRAFFIC_HISTORY""""))
        assertTrue(constants.contains("""const val EXTRA_ENABLED = "enabled""""))

        val sagerNet = repoFile("app/src/main/java/io/nekohasekai/sagernet/SagerNet.kt").readText()
        assertTrue(sagerNet.contains("fun updateTrafficHistoryEnabled(enabled: Boolean)"))
        assertTrue(sagerNet.contains("Intent(Action.SWITCH_TRAFFIC_HISTORY)"))

        val baseService = repoFile("app/src/main/java/io/nekohasekai/sagernet/bg/BaseService.kt").readText()
        assertTrue(baseService.contains("addAction(Action.SWITCH_TRAFFIC_HISTORY)"))
        val receiverBlock = baseService.substringAfter("Action.SWITCH_TRAFFIC_HISTORY ->")
            .substringBefore("Intent.ACTION_SCREEN_OFF")
        assertTrue(receiverBlock.contains("proxy?.looper?.updateTrafficHistoryEnabled(enabled)"))
        assertTrue(receiverBlock.contains("TrafficStatsRecorder.clearSession()"))
        assertTrue(receiverBlock.contains("LiveStatsRecorder.clear()"))
        val flushBlock = baseService.substringAfter("override fun flushTrafficStats()")
            .substringBefore("override fun getSessionTrafficStatsJson()")
        assertTrue(flushBlock.contains("if (!DataStore.trafficHistoryEnabled) return"))

        val looper = repoFile("app/src/main/java/io/nekohasekai/sagernet/bg/proto/TrafficLooper.kt").readText()
        assertTrue(looper.contains("val recordHistory: Boolean"))
        assertTrue(looper.contains("fun updateTrafficHistoryEnabled(enabled: Boolean)"))
        assertTrue(looper.contains("val historyActive = recordHistory"))
        assertTrue(looper.contains("val countConnections = historyActive && !justReEnabledHistory"))
        assertTrue(looper.contains("val shouldSampleAppHistory = historyActive && !justReEnabledHistory"))
        assertTrue(looper.contains("if (historyActive && !justReEnabledHistory)"))
        assertTrue(looper.contains("proxy.box.drainAppTrafficDeltaJSON(false)"))
        assertTrue(looper.contains("proxy.box.drainToolboxTrafficDeltasJSON()"))
        assertTrue(looper.contains("if (wasSwitch && recordHistory)"))

        val startBlock = looper.substringAfter("fun start()").substringBefore("var selectorNowId")
        assertTrue(startBlock.contains("if (recordHistory)"))
        assertTrue(startBlock.contains("LiveStatsRecorder.clear()"))

        val activeUpdateBlock = looper.substringAfter("ActiveOutboundTracker.checkAndUpdate(data)")
            .substringBefore("val newTitle")
        assertTrue(activeUpdateBlock.contains("if (historyActive)"))

        val helper = repoFile("app/src/main/java/io/nekohasekai/sagernet/bg/StrategySnapshotHelper.kt").readText()
        assertTrue(helper.contains("if (proxy.looper?.recordHistory == true)"))

        val nativeIface = repoFile("app/src/main/java/moe/matsuri/nb4a/NativeInterface.kt").readText()
        assertTrue(nativeIface.contains("if (data.proxy?.looper?.recordHistory == true)"))
    }

    @Test
    fun liveStatsRecorderClearResetsSeriesMarkersSamplingAndRotatesSession() {
        val series = LiveSeries(8, 2)
        series.push(100L, floatArrayOf(1f, 2f))
        assertEquals(1, series.size)
        series.clear()
        assertEquals(0, series.size)
        assertEquals(0L, series.latestTime)

        val sampling = ChartSampling()
        assertTrue(sampling.shouldSample(now = 0L, active = true, foreground = true))
        assertTrue(sampling.shouldSample(now = 500L, active = false, foreground = true))
        assertFalse(sampling.shouldSample(now = 600L, active = false, foreground = true))
        sampling.reset()
        assertTrue(sampling.shouldSample(now = 600L, active = false, foreground = true))

        val sessionField = LiveStatsRecorder::class.java.getDeclaredField("session").apply { isAccessible = true }
        val serialField = LiveStatsRecorder::class.java.getDeclaredField("serial").apply { isAccessible = true }
        val lastTickField = LiveStatsRecorder::class.java.getDeclaredField("lastTick").apply { isAccessible = true }
        val lastCpuField = LiveStatsRecorder::class.java.getDeclaredField("lastCpuMs").apply { isAccessible = true }
        val restartedField = LiveStatsRecorder::class.java.getDeclaredField("restartedAt").apply { isAccessible = true }
        val nodeField = LiveStatsRecorder::class.java.getDeclaredField("currentNodeName").apply { isAccessible = true }
        val seriesField = LiveStatsRecorder::class.java.getDeclaredField("series").apply { isAccessible = true }
        val markersField = LiveStatsRecorder::class.java.getDeclaredField("markers").apply { isAccessible = true }

        val recorderSeries = seriesField.get(LiveStatsRecorder) as LiveSeries
        @Suppress("UNCHECKED_CAST")
        val recorderMarkers = markersField.get(LiveStatsRecorder) as ArrayList<Any>

        val beforeSession = sessionField.getLong(LiveStatsRecorder)
        recorderSeries.push(1000L, FloatArray(io.nekohasekai.sagernet.aidl.LiveStatsBatch.FIELDS) { 1f })
        serialField.setLong(LiveStatsRecorder, 42L)
        lastTickField.setLong(LiveStatsRecorder, 1000L)
        lastCpuField.setLong(LiveStatsRecorder, 50L)
        restartedField.setLong(LiveStatsRecorder, 900L)
        nodeField.set(LiveStatsRecorder, "HK-01")

        LiveStatsRecorder.clear()

        val afterSession = sessionField.getLong(LiveStatsRecorder)
        assertNotEquals(beforeSession, afterSession)
        assertEquals(0, recorderSeries.size)
        assertEquals(0, recorderMarkers.size)
        assertEquals(0L, serialField.getLong(LiveStatsRecorder))
        assertEquals(0L, lastTickField.getLong(LiveStatsRecorder))
        assertEquals(0L, lastCpuField.getLong(LiveStatsRecorder))
        assertEquals(0L, restartedField.getLong(LiveStatsRecorder))
        assertEquals("", nodeField.get(LiveStatsRecorder))
    }
}
