package io.nekohasekai.sagernet

import io.nekohasekai.sagernet.utils.SpeedTestHistoryItem
import io.nekohasekai.sagernet.utils.ToolboxModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolboxStage4ContractTest {

    @Test
    fun parseRouteTraceResultParsesMatchedRuleAndChains() {
        val raw = """
            {
              "target":"api.openai.com",
              "host":"api.openai.com",
              "network":"tcp",
              "port":443,
              "dstIp":"203.0.113.5",
              "resolvedIps":["203.0.113.5"],
              "isFakeIp":false,
              "totalRules":2,
              "checkedRules":2,
              "finalOutbound":"proxy-us",
              "matched":{"index":1,"type":"rule_set","payload":"rule_set=ai","action":"route","outbound":"proxy-us","matched":true,"durationUs":150},
              "steps":[
                {"index":0,"type":"domain_suffix","payload":"suffix(1):cn","action":"route","outbound":"direct","matched":false,"durationUs":20},
                {"index":1,"type":"rule_set","payload":"rule_set=ai","action":"route","outbound":"proxy-us","matched":true,"durationUs":150}
              ],
              "chains":[{"tag":"proxy-us","type":"selector"},{"tag":"US-01","type":"vless"}],
              "matchTimeMs":0.25
            }
        """.trimIndent()
        val parsed = ToolboxModels.parseRouteTraceResult(raw)
        assertNotNull(parsed)
        assertEquals("proxy-us", parsed?.finalOutbound)
        assertEquals(2, parsed?.steps?.size)
        assertEquals("US-01", parsed?.chains?.last()?.tag)
        assertTrue(ToolboxModels.formatRouteTraceReport(parsed!!).contains("proxy-us"))
    }

    @Test
    fun routeTraceDistinguishesSkippedIpRulesFromFailedLookups() {
        val skipped = requireNotNull(ToolboxModels.parseRouteTraceResult(
            """{"target":"test.example","steps":[{"skipped":"no-ip"}],"finalFallback":true,"finalOutbound":"proxy"}""",
        ))
        val report = ToolboxModels.formatRouteTraceReport(skipped)
        assertTrue(report.contains("跳过"))
        assertTrue(report.contains("proxy"))

        val failed = requireNotNull(ToolboxModels.parseRouteTraceResult(
            """{"target":"test.example","error":"resolve_failed","resolveError":"timeout"}""",
        ))
        assertEquals("resolve_failed", failed.error)
        val failureReport = ToolboxModels.formatRouteTraceReport(failed)
        assertTrue(failureReport.contains("解析失败"))
        assertTrue(!failureReport.contains("默认兜底"))
    }

    @Test
    fun parseDnsTraceAndRuleSetLookup() {
        val dnsRaw = """
            {
              "target":"www.example.com",
              "domain":"www.example.com",
              "fakeIpEnabled":true,
              "finalServer":"remote-dns",
              "totalRules":1,
              "matchedServer":"local-dns",
              "resolvedIps":["93.184.216.34"],
              "elapsedMs":12.4
            }
        """.trimIndent()
        val dnsParsed = ToolboxModels.parseDnsTraceResult(dnsRaw)
        assertNotNull(dnsParsed)
        assertTrue(dnsParsed!!.fakeIpEnabled)
        assertEquals("local-dns", dnsParsed.matchedServer)

        val rsRaw = """
            {
              "target":"github.com",
              "host":"github.com",
              "ips":["140.82.114.4"],
              "matches":[
                {"kind":"srs","name":"geosite-github","file":"geosite-github.srs","count":42,"via":"domain","referenced":true}
              ],
              "elapsedMs":5.2
            }
        """.trimIndent()
        val rsParsed = ToolboxModels.parseRuleSetLookupResult(rsRaw)
        assertNotNull(rsParsed)
        assertEquals(1, rsParsed!!.matches.size)
        assertTrue(rsParsed.matches[0].referenced)
        assertEquals("geosite-github", rsParsed.matches[0].name)
    }

    @Test
    fun parseSpeedTestExtendedFieldsServersAndHistoryRoundTrip() {
        val stateRaw = """
            {
              "phase":"done",
              "progress":1.0,
              "protocol":"h3",
              "fallback":true,
              "rpm":420,
              "streams":8,
              "duration":10,
              "download":312.4,
              "upload":88.2,
              "latency":18.5,
              "jitter":2.1,
              "server":{"host":"speed.cloudflare.com","city":"Tokyo","country":"JP","sponsor":"Cloudflare"}
            }
        """.trimIndent()
        val state = ToolboxModels.parseSpeedTestState(stateRaw)
        assertNotNull(state)
        assertEquals("h3", state!!.protocol)
        assertTrue(state.fallback)
        assertEquals(420, state.rpm)
        assertEquals("Tokyo", state.serverCity)

        val serversRaw = """
            [
              {"host":"nrt.example.net","name":"Tokyo","cc":"JP","sponsor":"Cloudflare","latency":21.3},
              {"host":"sin.example.net","name":"Singapore","cc":"SG","sponsor":"Apple","latency":45.0}
            ]
        """.trimIndent()
        val servers = ToolboxModels.parseSpeedTestServers(serversRaw)
        assertEquals(2, servers.size)
        assertEquals("Tokyo", servers[0].name)
        assertEquals("SG", servers[1].cc)

        val history = listOf(
            SpeedTestHistoryItem(
                timestamp = 1735000000000L,
                provider = "cloudflare",
                direct = false,
                outbound = "HK-01",
                serverLabel = "Tokyo",
                exitIp = "203.0.113.10",
                protocol = "h2",
                download = 250.5,
                upload = 90.2,
                latency = 20.0,
                jitter = 1.5,
                bytes = 104857600L,
            ),
        )
        val encoded = ToolboxModels.serializeSpeedTestHistory(history)
        val decoded = ToolboxModels.parseSpeedTestHistory(encoded)
        assertEquals(1, decoded.size)
        assertEquals("HK-01", decoded[0].outbound)
        assertEquals(250.5, decoded[0].download, 0.01)
    }

    @Test
    fun parseIperfBidirScanTargetAgeAndDnsCompare() {
        val iperfRaw = """
            {
              "role":"client",
              "phase":"done",
              "protocol":"tcp",
              "direction":"bidirectional",
              "uploadSpeed":450.2,
              "downloadSpeed":510.8,
              "uploadBytes":562750000,
              "downloadBytes":638500000,
              "peer":"192.168.1.50:5201",
              "parallel":4
            }
        """.trimIndent()
        val iperfState = ToolboxModels.parseIperfState(iperfRaw)
        assertNotNull(iperfState)
        assertEquals("bidirectional", iperfState!!.direction)
        assertEquals(450.2, iperfState.uploadSpeed, 0.01)
        assertEquals(510.8, iperfState.downloadSpeed, 0.01)

        val scanUrl = ToolboxModels.parseIperfScanTarget("iperf3://192.168.1.50:5202")
        assertEquals(Pair("192.168.1.50", 5202), scanUrl)
        val scanCmd = ToolboxModels.parseIperfScanTarget("iperf3 -c 10.0.0.5 -p 5209")
        assertEquals(Pair("10.0.0.5", 5209), scanCmd)
        val scanBare = ToolboxModels.parseIperfScanTarget("192.168.1.88")
        assertEquals(Pair("192.168.1.88", null), scanBare)
        assertNull(ToolboxModels.parseIperfScanTarget("   "))

        val ageRaw = """
            {
              "public":"age1pq1examplepublickey",
              "secret":"AGE-SECRET-KEY-PQ-1EXAMPLE",
              "keyType":"pq"
            }
        """.trimIndent()
        val ageKey = ToolboxModels.parseAgeKeyPair(ageRaw)
        assertNotNull(ageKey)
        assertEquals("pq", ageKey!!.keyType)
        assertEquals("age1pq1examplepublickey", ageKey.publicKey)
        assertEquals("AGE-SECRET-KEY-PQ-1EXAMPLE", ageKey.secretKey)

        val d1 = ToolboxModels.parseDnsQueryResult(
            """{"domain":"example.com","type":"A","mode":"system","rcode":"NOERROR","answers":[{"type":"A","name":"example.com","data":"93.184.216.34","ttl":300}]}""",
        )!!
        val d2 = ToolboxModels.parseDnsQueryResult(
            """{"domain":"example.com","type":"A","mode":"custom","server":"https://1.1.1.1/dns-query","rcode":"NOERROR","answers":[{"type":"A","name":"example.com","data":"93.184.216.34","ttl":120}]}""",
        )!!
        val report = ToolboxModels.formatDnsCompareReport(listOf(d1, d2))
        assertTrue(report.contains("93.184.216.34"))
    }

    @Test
    fun parseSpeedTestV51FieldsAndCountryFlag() {
        val raw = """
            {
              "phase":"done",
              "progress":1.0,
              "provider":"cloudflare",
              "fallback":false,
              "streams":8,
              "duration":10,
              "direct":true,
              "outbound":"DIRECT",
              "exit-ip":"1.2.3.4",
              "server":{"host":"speed.cloudflare.com","country":"HK","city":"Hong Kong","colo":"HKG","sponsor":"Cloudflare"},
              "download":312.4,
              "upload":88.6,
              "download-samples":[120.5,280.1,315.0],
              "upload-samples":[45.0,85.2,90.4]
            }
        """.trimIndent()
        val state = ToolboxModels.parseSpeedTestState(raw)
        assertNotNull(state)
        assertEquals("h1", state!!.protocol)
        assertEquals("HKG", state.serverColo)
        assertEquals(3, state.downloadSamples.size)
        assertEquals(3, state.uploadSamples.size)
        assertEquals("\uD83C\uDDED\uD83C\uDDF0", ToolboxModels.countryCodeToFlag("HK"))
    }
}
