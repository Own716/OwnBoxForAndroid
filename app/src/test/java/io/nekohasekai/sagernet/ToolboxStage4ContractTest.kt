package io.nekohasekai.sagernet

import io.nekohasekai.sagernet.utils.ToolboxModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
}
