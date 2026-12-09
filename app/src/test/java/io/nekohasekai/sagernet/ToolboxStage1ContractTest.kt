package io.nekohasekai.sagernet

import io.nekohasekai.sagernet.utils.ToolboxModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolboxStage1ContractTest {

    @Test
    fun localPingStateParsingAndStatsComputation() {
        val json = """
            {
              "session": 3,
              "phase": "done",
              "target": "1.1.1.1",
              "address": "1.1.1.1",
              "protocol": "tcp",
              "port": 443,
              "size": 0,
              "count": 4,
              "interval": 1000,
              "sent": 4,
              "elapsed": 3.1,
              "replies": [
                {"seq": 1, "status": "ok", "rtt": 10.0, "ttl": 56, "bytes": 0},
                {"seq": 2, "status": "ok", "rtt": 14.0, "ttl": 56, "bytes": 0},
                {"seq": 3, "status": "timeout", "rtt": 0.0, "ttl": 0, "bytes": 0},
                {"seq": 4, "status": "ok", "rtt": 18.0, "ttl": 56, "bytes": 0}
              ]
            }
        """.trimIndent()

        val state = ToolboxModels.parseLocalPingState(json)
        assertNotNull(state)
        assertEquals("done", state!!.phase)
        assertEquals(4, state.replies.size)

        val stats = ToolboxModels.computeLocalPingStats(state.replies)
        assertEquals(4, stats.sent)
        assertEquals(3, stats.received)
        assertEquals(1, stats.lost)
        assertEquals(25.0, stats.lossPercent, 0.01)
        assertEquals(10.0, stats.minRtt!!, 0.01)
        assertEquals(14.0, stats.avgRtt!!, 0.01)
        assertEquals(18.0, stats.maxRtt!!, 0.01)
        assertEquals(4.0, stats.jitter!!, 0.01)

        val report = ToolboxModels.formatLocalPingReport(state, state.replies)
        assertTrue(report.contains("1.1.1.1"))
        assertTrue(report.contains("TCP:443"))
        assertTrue(report.contains("请求超时"))
    }

    @Test
    fun tracerouteParsingAndLossComputation() {
        val json = """
            {
              "session": 1,
              "phase": "done",
              "target": "dns.google",
              "address": "8.8.8.8",
              "max-hops": 30,
              "count": 5,
              "interval": 1000,
              "round": 5,
              "reached": 2,
              "elapsed": 4.2,
              "hops": [
                {"ttl": 1, "addrs": ["192.168.1.1"], "sent": 5, "received": 4, "last": 2.0, "best": 1.5, "worst": 3.0, "avg": 2.1, "stdev": 0.5, "unreachable": false},
                {"ttl": 2, "addrs": ["8.8.8.8"], "sent": 5, "received": 5, "last": 12.0, "best": 10.0, "worst": 15.0, "avg": 12.2, "stdev": 1.2, "unreachable": false}
              ]
            }
        """.trimIndent()

        val state = ToolboxModels.parseTracerouteState(json)
        assertNotNull(state)
        assertEquals(2, state!!.reached)
        assertEquals(20.0, state.hops[0].lossPercent, 0.01)
        assertEquals(0.0, state.hops[1].lossPercent, 0.01)

        val report = ToolboxModels.formatTracerouteReport(state)
        assertTrue(report.contains("192.168.1.1"))
        assertTrue(report.contains("8.8.8.8"))
    }

    @Test
    fun dnsQueryResultParsingAndReport() {
        val json = """
            {
              "domain": "example.com",
              "type": "A",
              "mode": "follow",
              "server": "sing-box",
              "direct": false,
              "rcode": "NOERROR",
              "elapsed": 18.4,
              "route": "fake-ip",
              "outbound": "Proxy",
              "answers": [
                {"name": "example.com", "type": "A", "ttl": 60, "data": "198.18.0.12"}
              ]
            }
        """.trimIndent()

        val res = ToolboxModels.parseDnsQueryResult(json)
        assertNotNull(res)
        assertEquals("NOERROR", res!!.rcode)
        assertEquals("fake-ip", res.route)
        assertEquals("198.18.0.12", res.answers[0].data)

        val report = ToolboxModels.formatDnsQueryReport(res)
        assertTrue(report.contains("example.com"))
        assertTrue(report.contains("198.18.0.12"))
        assertTrue(report.contains("fake-ip"))
    }

    @Test
    fun natTestParsingLabelsAndReport() {
        val json = """
            {
              "phase": "done",
              "progress": 1.0,
              "server": "stun.cloudflare.com:3478",
              "address": "162.159.207.0:3478",
              "direct": true,
              "outbound": "DIRECT",
              "nat-type": "port-restricted",
              "mapping": "independent",
              "filtering": "address-port",
              "public": false,
              "rfc5780": true,
              "external-ip": "203.0.113.10",
              "external-port": 40000,
              "local-ip": "192.168.1.5",
              "local-port": 40000,
              "port-preserved": 1,
              "latency": 22.5,
              "jitter": 1.2,
              "packet-loss": 0.02
            }
        """.trimIndent()

        val state = ToolboxModels.parseNatTestState(json)
        assertNotNull(state)
        assertEquals("port-restricted", state!!.natType)
        assertEquals(1, state.portPreserved)
        assertFalse(state.isPublic)
        assertTrue(state.rfc5780)
        assertTrue(ToolboxModels.natTypeLabel(state.natType).contains("Port Restricted"))
        assertTrue(ToolboxModels.natBehaviorLabel(state.mapping).contains("Endpoint-Independent"))

        val report = ToolboxModels.formatNatTestReport(state)
        assertTrue(report.contains("203.0.113.10:40000"))
        assertTrue(report.contains("2.0%"))

        assertNull(ToolboxModels.parseNatTestState(""))
    }
}
