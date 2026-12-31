package io.nekohasekai.sagernet

import io.nekohasekai.sagernet.bg.ChartSampling
import io.nekohasekai.sagernet.bg.LiveUpdateCard
import io.nekohasekai.sagernet.bg.ServiceNotification
import io.nekohasekai.sagernet.fmt.resolveOutboundTcpKeepAlive
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.widget.OwnBoxWidgetHelper
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.Protocols
import moe.matsuri.nb4a.SingBoxOptions
import moe.matsuri.nb4a.checkEmpty
import moe.matsuri.nb4a.makeSingBoxRule
import moe.matsuri.nb4a.proxy.shadowtls.ShadowTLSBean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PowerOptimizationHelpersTest {

    private fun repoFile(relative: String): File {
        return sequenceOf(File(relative), File("..", relative))
            .firstOrNull { it.exists() } ?: File(relative)
    }

    @Test
    fun resolveOutboundTcpKeepAlive_tiersByWakeLock() {
        assertEquals("45s" to "30s", resolveOutboundTcpKeepAlive(acquireWakeLock = true))
        assertEquals("180s" to "60s", resolveOutboundTcpKeepAlive(acquireWakeLock = false))
    }

    @Test
    fun shouldNotifyStandard_deduplicatesUnchangedWithinRefreshWindow() {
        val base = ServiceNotification.StandardNotificationRender(
            title = "Node A",
            contentText = "↑ 1.0 KB/s ↓ 2.0 KB/s",
            subText = "↑ 10 MB ↓ 20 MB",
            showDirect = false,
        )
        assertTrue(ServiceNotification.shouldNotifyStandard(null, base, elapsedMs = 0L))
        assertFalse(ServiceNotification.shouldNotifyStandard(base, base.copy(), elapsedMs = 29_999L))
        assertTrue(ServiceNotification.shouldNotifyStandard(base, base.copy(), elapsedMs = 30_000L))
        assertTrue(ServiceNotification.shouldNotifyStandard(base, base.copy(title = "Node B"), elapsedMs = 1_000L))
        assertTrue(ServiceNotification.shouldNotifyStandard(base, base.copy(contentText = "↑ 3.0 KB/s ↓ 2.0 KB/s"), elapsedMs = 1_000L))
        assertTrue(ServiceNotification.shouldNotifyStandard(base, base.copy(subText = "↑ 11 MB ↓ 20 MB"), elapsedMs = 1_000L))
        assertTrue(ServiceNotification.shouldNotifyStandard(base, base.copy(showDirect = true), elapsedMs = 1_000L))
    }

    @Test
    fun shouldNotifyLive_deduplicatesIdenticalRenderedCard() {
        val card = LiveUpdateCard(
            collapsed = "2.0 KB/s",
            title = "Node A",
            content = "↑ 1.0 KB/s ↓ 2.0 KB/s",
            summary = "JP",
        )
        val base = ServiceNotification.LiveNotificationRender(
            title = "Node A",
            card = card,
            showCapsule = true,
            focusAllowed = false,
        )
        assertTrue(ServiceNotification.shouldNotifyLive(null, base))
        assertFalse(ServiceNotification.shouldNotifyLive(base, base.copy()))
        assertTrue(ServiceNotification.shouldNotifyLive(base, base.copy(focusAllowed = true)))
        assertTrue(ServiceNotification.shouldNotifyLive(base, base.copy(showCapsule = false)))
        assertTrue(ServiceNotification.shouldNotifyLive(base, base.copy(card = card.copy(collapsed = "3.0 KB/s"))))
    }

    @Test
    fun shouldUpdateWidgetText_onlyUpdatesWhenRenderedTextChanges() {
        assertTrue(OwnBoxWidgetHelper.shouldUpdateWidgetText(null, null, "↑ 0 B/s ↓ 0 B/s", "0 B"))
        assertFalse(OwnBoxWidgetHelper.shouldUpdateWidgetText("↑ 0 B/s ↓ 0 B/s", "0 B", "↑ 0 B/s ↓ 0 B/s", "0 B"))
        assertTrue(OwnBoxWidgetHelper.shouldUpdateWidgetText("↑ 0 B/s ↓ 0 B/s", "0 B", "↑ 1 KB/s ↓ 0 B/s", "0 B"))
        assertTrue(OwnBoxWidgetHelper.shouldUpdateWidgetText("↑ 0 B/s ↓ 0 B/s", "0 B", "↑ 0 B/s ↓ 0 B/s", "1 KB"))
    }

    @Test
    fun chartSampling_usesTieredIdleIntervalByWakeLock() {
        val wakeSampling = ChartSampling()
        assertTrue(wakeSampling.shouldSample(now = 0L, active = false, foreground = false, wakeLock = true))
        assertFalse(wakeSampling.shouldSample(now = 14_999L, active = false, foreground = false, wakeLock = true))
        assertTrue(wakeSampling.shouldSample(now = 15_000L, active = false, foreground = false, wakeLock = true))

        val saverSampling = ChartSampling()
        assertTrue(saverSampling.shouldSample(now = 0L, active = false, foreground = false, wakeLock = false))
        assertFalse(saverSampling.shouldSample(now = 29_999L, active = false, foreground = false, wakeLock = false))
        assertTrue(saverSampling.shouldSample(now = 30_000L, active = false, foreground = false, wakeLock = false))
        // Active traffic and active -> idle edge always sample immediately.
        assertTrue(saverSampling.shouldSample(now = 31_000L, active = true, foreground = false, wakeLock = false))
        assertTrue(saverSampling.shouldSample(now = 32_000L, active = false, foreground = false, wakeLock = false))
        // Foreground keeps 2s idle interval regardless of wakeLock.
        assertFalse(saverSampling.shouldSample(now = 33_999L, active = false, foreground = true, wakeLock = false))
        assertTrue(saverSampling.shouldSample(now = 34_000L, active = false, foreground = true, wakeLock = false))
    }

    @Test
    fun powerOptimizationContracts_preserveStabilityAndFixBinderLeak() {
        val baseService = repoFile("app/src/main/java/io/nekohasekai/sagernet/bg/BaseService.kt").readText()
        val baseServiceCode = baseService.lineSequence()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")
        assertTrue(baseServiceCode.contains("ConcurrentHashMap<IBinder, Int>()"))
        assertTrue(baseServiceCode.contains("else if (callbacks.register(cb))"))
        assertTrue(baseServiceCode.contains("callbackIdMap.remove(callback.asBinder())"))
        val closeBlock = baseServiceCode.substringAfter("override fun close()").substringBefore("override fun ")
        assertTrue(closeBlock.contains("synchronized(callbackLock)"))
        val selectorBlock = baseServiceCode.substringAfter("suspend fun broadcastSelectorUpdate").substringBefore("override fun unregisterCallback")
        assertFalse(selectorBlock.contains("CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND"))
        assertTrue(selectorBlock.contains("CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND"))
        assertTrue(selectorBlock.contains("CONNECTION_ID_TILE"))
        assertTrue(selectorBlock.contains("CONNECTION_ID_STRATEGY_FOREGROUND"))

        // Never close idle connections or pause core on screen-off / Doze.
        assertFalse(baseServiceCode.contains("CloseIdleConnections"))
        assertFalse(baseServiceCode.contains("closeIdleConnections"))
        assertFalse(baseServiceCode.contains("DevicePause()"))
        assertFalse(baseServiceCode.contains("proxy?.box?.sleep()"))

        // Multi-instance invalidation removed from both Room databases.
        val sagerDb = repoFile("app/src/main/java/io/nekohasekai/sagernet/database/SagerDatabase.kt").readText()
        val publicDb = repoFile("app/src/main/java/io/nekohasekai/sagernet/database/preference/PublicDatabase.kt").readText()
        assertFalse(sagerDb.contains("enableMultiInstanceInvalidation"))
        assertFalse(publicDb.contains("enableMultiInstanceInvalidation"))

        // PRAGMA cursors in TrafficStatsDb must be stepped with moveToFirst().
        val trafficDb = repoFile("app/src/main/java/io/nekohasekai/sagernet/database/TrafficStatsDb.kt").readText()
        assertTrue(trafficDb.contains("PRAGMA busy_timeout=3000\", null)?.use { it.moveToFirst() }"))
        assertTrue(trafficDb.contains("PRAGMA synchronous=NORMAL\", null)?.use { it.moveToFirst() }"))

        // Strategy group probers must not pause on wakeLock or screen-off.
        val autoSelectProbe = repoFile("libcore/protocol/autoselect/probe.go").readText()
        assertFalse(autoSelectProbe.contains("acquireWakeLock"))
        assertFalse(autoSelectProbe.contains("wakeLock"))
        assertFalse(autoSelectProbe.contains("screenOff"))
    }

    @Test
    fun ruleDefaultOptions_ipIsPrivateIsNotEmpty() {
        val directRule = SingBoxOptions.Rule_DefaultOptions().apply {
            ip_is_private = true
        }
        assertFalse(directRule.checkEmpty())

        val geoPrivateRule = SingBoxOptions.Rule_DefaultOptions().apply {
            makeSingBoxRule(listOf("geoip:private"), isIP = true)
        }
        assertFalse(geoPrivateRule.checkEmpty())
    }

    @Test
    fun deduplication_distinguishesTrojanAndShadowTlsPasswords() {
        val trojanA = TrojanBean().apply {
            serverAddress = "example.com"
            serverPort = 443
            password = "pw-a"
            sni = "example.com"
        }
        val trojanB = TrojanBean().apply {
            serverAddress = "example.com"
            serverPort = 443
            password = "pw-b"
            sni = "example.com"
        }
        assertNotEquals(
            Protocols.Deduplication(trojanA, trojanA.javaClass.toString()).hash(),
            Protocols.Deduplication(trojanB, trojanB.javaClass.toString()).hash(),
        )

        val stlsA = ShadowTLSBean().apply {
            serverAddress = "example.com"
            serverPort = 443
            password = "pw-a"
            version = 3
            sni = "example.com"
        }
        val stlsB = ShadowTLSBean().apply {
            serverAddress = "example.com"
            serverPort = 443
            password = "pw-b"
            version = 3
            sni = "example.com"
        }
        assertNotEquals(
            Protocols.Deduplication(stlsA, stlsA.javaClass.toString()).hash(),
            Protocols.Deduplication(stlsB, stlsB.javaClass.toString()).hash(),
        )
    }

    @Test
    fun clashTuic_preservesOriginalDomainAsSniWhenIpOverridePresent() = runBlocking {
        val yaml = """
            proxies:
              - name: tuic-ip-override
                type: tuic
                server: example.com
                ip: 1.2.3.4
                port: 443
                uuid: 11111111-1111-1111-1111-111111111111
                password: secret
        """.trimIndent()
        val parsed = checkNotNull(RawUpdater.parseRaw(yaml, strict = true))
        val bean = parsed.single() as TuicBean
        assertEquals("1.2.3.4", bean.serverAddress)
        assertEquals("example.com", bean.sni)
    }

    @Test
    fun auditFixContracts_rulesFirstCreateAndAppListInvert() {
        val dataStore = repoFile("app/src/main/java/io/nekohasekai/sagernet/database/DataStore.kt").readText()
        assertTrue(dataStore.contains("var rulesFirstCreate by configurationStore.boolean(\"rulesFirstCreate\")"))
        assertFalse(dataStore.contains("var rulesFirstCreate by profileCacheStore.boolean(\"rulesFirstCreate\")"))

        val profileManager = repoFile("app/src/main/java/io/nekohasekai/sagernet/database/ProfileManager.kt").readText()
        assertTrue(profileManager.contains("if (!DataStore.rulesFirstCreate) DataStore.rulesFirstCreate = true"))

        val appList = repoFile("app/src/main/java/io/nekohasekai/sagernet/ui/AppListActivity.kt").readText()
        assertTrue(appList.contains("val proxiedUidsOld = proxiedUids.clone()"))
        assertTrue(appList.contains("if (proxiedUidsOld.contains(app.uid))"))

        val serviceNotification = repoFile("app/src/main/java/io/nekohasekai/sagernet/bg/ServiceNotification.kt").readText()
        assertTrue(serviceNotification.contains("liveUpdates.posted(notificationId, ::onFocusReady)"))

        val liveStats = repoFile("app/src/main/java/io/nekohasekai/sagernet/bg/LiveStats.kt").readText()
        assertTrue(liveStats.contains("private var lastSample = -30_000L"))
        assertTrue(liveStats.contains("GAP_MS = 40_000L"))
    }
}

