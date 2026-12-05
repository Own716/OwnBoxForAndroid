package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LanSharingClientTrackerTest {

    private fun sourceFile(relative: String): File {
        return sequenceOf(File(relative), File("app", relative), File("../app", relative))
            .firstOrNull { it.exists() } ?: File(relative)
    }

    @Test
    fun normalizeIp_stripsMappedIpv6BracketsAndZone() {
        assertEquals("192.168.1.15", LanSharingClientTracker.normalizeIp(" ::ffff:192.168.1.15 "))
        assertEquals("192.168.1.15", LanSharingClientTracker.normalizeIp("[::FFFF:192.168.1.15]"))
        assertEquals("fe80::1", LanSharingClientTracker.normalizeIp("[FE80::1%wlan0]"))
        assertEquals("10.0.0.8", LanSharingClientTracker.normalizeIp("10.0.0.8"))
    }

    @Test
    fun isSharedProxyInbound_allowsMixedHttpSocksAndRejectsTun() {
        assertTrue(LanSharingClientTracker.isSharedProxyInbound("mixed-in", "mixed/mixed-in"))
        assertTrue(LanSharingClientTracker.isSharedProxyInbound("mixed", "mixed"))
        assertTrue(LanSharingClientTracker.isSharedProxyInbound("http-in", "http"))
        assertTrue(LanSharingClientTracker.isSharedProxyInbound("socks-in", "socks"))

        assertFalse(LanSharingClientTracker.isSharedProxyInbound("tun-in", "tun/tun-in"))
        assertFalse(LanSharingClientTracker.isSharedProxyInbound("tun", ""))
        assertFalse(LanSharingClientTracker.isSharedProxyInbound("", ""))
    }

    @Test
    fun isLocalAddress_filtersLoopbackTunAndLocalInterfaces() {
        val localIps = setOf("192.168.50.10", "fe80::abc%wlan0")

        assertTrue(LanSharingClientTracker.isLocalAddress(""))
        assertTrue(LanSharingClientTracker.isLocalAddress("127.0.0.1"))
        assertTrue(LanSharingClientTracker.isLocalAddress("::1"))
        assertTrue(LanSharingClientTracker.isLocalAddress("172.19.0.1"))
        assertTrue(LanSharingClientTracker.isLocalAddress("fdfe:dcba:9876::1"))
        assertTrue(LanSharingClientTracker.isLocalAddress("192.168.50.10", localIps = localIps))
        assertTrue(LanSharingClientTracker.isLocalAddress("fe80::abc", localIps = localIps))
        assertTrue(LanSharingClientTracker.isLocalAddress("192.168.1.22", detectedWifiIp = "192.168.1.22"))
        assertTrue(LanSharingClientTracker.isLocalAddress("192.168.43.1", detectedHotspotIp = "192.168.43.1"))

        assertFalse(
            LanSharingClientTracker.isLocalAddress(
                "192.168.1.50",
                localIps = localIps,
                detectedWifiIp = "192.168.1.22",
                detectedHotspotIp = "192.168.43.1",
            )
        )
        assertFalse(
            LanSharingClientTracker.isLocalAddress(
                "10.0.0.8",
                localIps = localIps,
                detectedWifiIp = "192.168.1.22",
                detectedHotspotIp = "192.168.43.1",
            )
        )
    }

    @Test
    fun isHotspotClientIp_distinguishesWifiSubnetsWhenHotspotInactive() {
        // Home ASUS router 192.168.50.x must NOT be labeled hotspot when hotspot is off
        assertFalse(
            LanSharingClientTracker.isHotspotClientIp(
                rawIp = "192.168.50.25",
                hotspotActive = false,
                detectedHotspotIp = "192.168.43.1",
                detectedWifiIp = "192.168.50.10",
            )
        )

        // When hotspot is active, hotspot subnet is true while Wi-Fi subnet is false
        assertTrue(
            LanSharingClientTracker.isHotspotClientIp(
                rawIp = "192.168.43.88",
                hotspotActive = true,
                detectedHotspotIp = "192.168.43.1",
                detectedWifiIp = "192.168.1.10",
            )
        )
        assertFalse(
            LanSharingClientTracker.isHotspotClientIp(
                rawIp = "192.168.1.50",
                hotspotActive = true,
                detectedHotspotIp = "192.168.43.1",
                detectedWifiIp = "192.168.1.10",
            )
        )
    }

    @Test
    fun aggregator_tracksActiveAndClosedNativeConnectionsAndExcludesTun() {
        val nowMs = 1_700_000_000_000L
        val nativeJson = """
            {
              "uploadTotal": 5000,
              "downloadTotal": 9000,
              "connections": [
                {
                  "id": "c-tun",
                  "inbound": "tun-in",
                  "inboundType": "tun/tun-in",
                  "sourceIP": "172.19.0.1",
                  "host": "self.example.com",
                  "port": 443,
                  "upload": 100,
                  "download": 200,
                  "startMs": ${nowMs - 2000},
                  "active": true
                },
                {
                  "id": "c-local-v6",
                  "inbound": "tun-in",
                  "inboundType": "tun/tun-in",
                  "sourceIP": "fdfe:dcba:9876::1",
                  "host": "self6.example.com",
                  "port": 443,
                  "upload": 100,
                  "download": 200,
                  "startMs": ${nowMs - 2000},
                  "active": true
                },
                {
                  "id": "c-pc-1",
                  "inbound": "mixed-in",
                  "inboundType": "mixed/mixed-in",
                  "sourceIP": "192.168.50.88",
                  "host": "api.github.com",
                  "port": 443,
                  "upload": 1200,
                  "download": 4800,
                  "startMs": ${nowMs - 3000},
                  "active": true
                }
              ],
              "closedConnections": [
                {
                  "id": "c-pc-short",
                  "inbound": "mixed-in",
                  "inboundType": "mixed/mixed-in",
                  "sourceIP": "::ffff:192.168.50.88",
                  "host": "example.org",
                  "port": 80,
                  "upload": 300,
                  "download": 700,
                  "startMs": ${nowMs - 5000},
                  "closedMs": ${nowMs - 1000},
                  "active": false
                },
                {
                  "id": "c-mac-closed",
                  "inbound": "mixed-in",
                  "inboundType": "mixed/mixed-in",
                  "sourceIP": "192.168.50.99",
                  "destinationIP": "1.1.1.1",
                  "port": 443,
                  "upload": 500,
                  "download": 1500,
                  "startMs": ${nowMs - 8000},
                  "closedMs": ${nowMs - 4000},
                  "active": false
                }
              ]
            }
        """.trimIndent()

        val parsed = LanSharingClientTracker.parseNativeConnectionsJson(nativeJson, nowMs)
        val aggregator = LanClientAggregator(idleTimeoutMs = 600_000L)
        val result = aggregator.update(
            connections = parsed,
            arpClients = setOf("192.168.50.1"), // router gateway in ARP must be ignored when hotspot is off
            hotspotActive = false,
            detectedHotspotIp = "192.168.43.1",
            detectedWifiIp = "192.168.50.10",
            localIps = setOf("192.168.50.10", "172.19.0.1"),
            nowMs = nowMs,
        )

        assertEquals(2, result.size)
        val pc = result[0]
        assertEquals("192.168.50.88", pc.ip)
        assertEquals(1, pc.activeConnections)
        assertEquals(1500L, pc.uploadBytes)
        assertEquals(5500L, pc.downloadBytes)
        assertEquals("api.github.com:443", pc.lastHost)
        assertFalse(pc.isHotspot)

        val mac = result[1]
        assertEquals("192.168.50.99", mac.ip)
        assertEquals(0, mac.activeConnections)
        assertEquals(500L, mac.uploadBytes)
        assertEquals(1500L, mac.downloadBytes)
        assertEquals("1.1.1.1:443", mac.lastHost)
        assertFalse(mac.isHotspot)
    }

    @Test
    fun clashParser_mergesMappedIpv4AndPrunesExpiredDevices() {
        val t0 = 1_700_000_000_000L
        val clashJson1 = """
            {
              "connections": [
                {
                  "id": "clash-1",
                  "upload": 400,
                  "download": 1600,
                  "metadata": {
                    "type": "mixed/mixed-in",
                    "sourceIP": "::ffff:192.168.1.20",
                    "host": "www.google.com",
                    "destinationPort": "443"
                  }
                }
              ]
            }
        """.trimIndent()
        val clashJson2 = """
            {
              "connections": [
                {
                  "id": "clash-1",
                  "upload": 900,
                  "download": 2600,
                  "metadata": {
                    "type": "mixed",
                    "sourceIP": "192.168.1.20",
                    "destinationHost": "mail.google.com",
                    "destinationPort": "443"
                  }
                }
              ]
            }
        """.trimIndent()

        val aggregator = LanClientAggregator(idleTimeoutMs = 60_000L)
        val first = aggregator.update(
            connections = LanSharingClientTracker.parseClashConnectionsJson(clashJson1, t0),
            hotspotActive = false,
            detectedHotspotIp = null,
            detectedWifiIp = "192.168.1.10",
            nowMs = t0,
        )
        assertEquals(1, first.size)
        assertEquals("192.168.1.20", first[0].ip)
        assertEquals("www.google.com:443", first[0].lastHost)
        assertEquals(400L, first[0].uploadBytes)
        assertEquals(1600L, first[0].downloadBytes)

        // Updated traffic on the same connection should take maxOf without double counting
        val second = aggregator.update(
            connections = LanSharingClientTracker.parseClashConnectionsJson(clashJson2, t0 + 2_000L),
            hotspotActive = false,
            detectedHotspotIp = null,
            detectedWifiIp = "192.168.1.10",
            nowMs = t0 + 2_000L,
        )
        assertEquals(1, second.size)
        assertEquals(900L, second[0].uploadBytes)
        assertEquals(2600L, second[0].downloadBytes)
        assertEquals("mail.google.com:443", second[0].lastHost)

        // Within idle timeout: kept as idle
        val idle = aggregator.update(
            connections = emptyList(),
            hotspotActive = false,
            detectedHotspotIp = null,
            detectedWifiIp = "192.168.1.10",
            nowMs = t0 + 30_000L,
        )
        assertEquals(1, idle.size)
        assertEquals(0, idle[0].activeConnections)

        // Past idle timeout: pruned
        val expired = aggregator.update(
            connections = emptyList(),
            hotspotActive = false,
            detectedHotspotIp = null,
            detectedWifiIp = "192.168.1.10",
            nowMs = t0 + 70_000L,
        )
        assertTrue(expired.isEmpty())
    }

    @Test
    fun lanSharingActivity_usesNativeSnapshotAndAuthenticatedClashFallback() {
        val src = sourceFile("src/main/java/io/nekohasekai/sagernet/ui/LanSharingActivity.kt").readText()
        assertTrue("LanSharingActivity must prefer native getActiveConnectionsJson()", src.contains("getActiveConnectionsJson()"))
        assertTrue("Clash API fallback must pass Bearer clashApiSecret header", src.contains("DataStore.clashApiSecret") && src.contains("Bearer \$secret"))
        assertFalse("Broken direct destinationHost parsing must not remain in LanSharingActivity", src.contains("optString(\"destinationHost\")"))
        assertTrue("Refresh must trigger forceRefresh=true", src.contains("pollClientDevices(forceRefresh = true)"))
        assertTrue("Poll must clear when allowAccess is off", src.contains("!DataStore.serviceState.connected || !DataStore.allowAccess"))
        assertTrue("Device card traffic must format real-time speed with R.string.speed", src.contains("R.string.speed") && src.contains("dev.uploadSpeedBps") && src.contains("dev.downloadSpeedBps"))
    }

    @Test
    fun aggregator_forceRefreshClearsDisconnectedDevicesAndCalculatesRealTimeSpeed() {
        val t0 = 1_700_000_000_000L
        val aggregator = LanClientAggregator()

        val activeConn1 = ParsedLanConnection(
            id = "c-live",
            sourceIp = "192.168.50.88",
            inbound = "mixed-in",
            inboundType = "mixed/mixed-in",
            host = "example.com:443",
            upload = 1000L,
            download = 2000L,
            active = true,
            timestampMs = t0,
        )
        val snap1 = aggregator.update(
            connections = listOf(activeConn1),
            hotspotActive = false,
            detectedHotspotIp = null,
            detectedWifiIp = "192.168.50.10",
            nowMs = t0,
        )
        assertEquals(1, snap1.size)
        assertEquals(0L, snap1[0].uploadSpeedBps)
        assertEquals(0L, snap1[0].downloadSpeedBps)

        // 2 seconds later: +2000 up, +8000 down => 1000 B/s up, 4000 B/s down
        val activeConn2 = activeConn1.copy(upload = 3000L, download = 10_000L, timestampMs = t0 + 2_000L)
        val snap2 = aggregator.update(
            connections = listOf(activeConn2),
            hotspotActive = false,
            detectedHotspotIp = null,
            detectedWifiIp = "192.168.50.10",
            nowMs = t0 + 2_000L,
        )
        assertEquals(1000L, snap2[0].uploadSpeedBps)
        assertEquals(4000L, snap2[0].downloadSpeedBps)

        // Next 2 seconds with no byte delta: speed resets to 0
        val snap3 = aggregator.update(
            connections = listOf(activeConn2),
            hotspotActive = false,
            detectedHotspotIp = null,
            detectedWifiIp = "192.168.50.10",
            nowMs = t0 + 4_000L,
        )
        assertEquals(0L, snap3[0].uploadSpeedBps)
        assertEquals(0L, snap3[0].downloadSpeedBps)

        // Connection closes; within 15s default idle window it stays briefly, then expires at +16s
        val closedBeforeCutoff = activeConn2.copy(active = false, timestampMs = t0 + 5_000L)
        val idleSnap = aggregator.update(
            connections = listOf(closedBeforeCutoff),
            hotspotActive = false,
            detectedHotspotIp = null,
            detectedWifiIp = "192.168.50.10",
            nowMs = t0 + 8_000L,
        )
        assertEquals(1, idleSnap.size)
        assertEquals(0, idleSnap[0].activeConnections)

        // Manual forceRefresh immediately removes disconnected device and suppresses stale closed connection
        val forced = aggregator.update(
            connections = listOf(closedBeforeCutoff),
            hotspotActive = false,
            detectedHotspotIp = null,
            detectedWifiIp = "192.168.50.10",
            nowMs = t0 + 9_000L,
            forceRefresh = true,
        )
        assertTrue(forced.isEmpty())

        // Subsequent automatic poll still ignores stale closed connection from before manual refresh cutoff
        val afterRefreshPoll = aggregator.update(
            connections = listOf(closedBeforeCutoff),
            hotspotActive = false,
            detectedHotspotIp = null,
            detectedWifiIp = "192.168.50.10",
            nowMs = t0 + 11_000L,
        )
        assertTrue(afterRefreshPoll.isEmpty())

        // Genuinely new short connection closed AFTER manual refresh is still captured, and expires after 15s
        val newShortClosed = ParsedLanConnection(
            id = "c-new-short",
            sourceIp = "192.168.50.88",
            inbound = "mixed-in",
            inboundType = "mixed/mixed-in",
            host = "api.github.com:443",
            upload = 500L,
            download = 1500L,
            active = false,
            timestampMs = t0 + 12_000L,
        )
        val capturedNew = aggregator.update(
            connections = listOf(closedBeforeCutoff, newShortClosed),
            hotspotActive = false,
            detectedHotspotIp = null,
            detectedWifiIp = "192.168.50.10",
            nowMs = t0 + 13_000L,
        )
        assertEquals(1, capturedNew.size)

        val autoExpired = aggregator.update(
            connections = emptyList(),
            hotspotActive = false,
            detectedHotspotIp = null,
            detectedWifiIp = "192.168.50.10",
            nowMs = t0 + 29_000L,
        )
        assertTrue(autoExpired.isEmpty())
    }
}
