package io.nekohasekai.sagernet

import io.nekohasekai.sagernet.utils.ToolboxModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolboxStage3ContractTest {

    @Test
    fun normalizeIpLookupTargetStripsSchemePortAndPath() {
        assertEquals("example.com", ToolboxModels.normalizeIpLookupTarget("https://Example.COM:8443/path?a=1"))
        assertEquals("2001:db8::1", ToolboxModels.normalizeIpLookupTarget("[2001:db8::1]:443/test"))
        assertEquals("8.8.8.8", ToolboxModels.normalizeIpLookupTarget("8.8.8.8:53"))
        assertNull(ToolboxModels.normalizeIpLookupTarget("not valid host"))
    }

    @Test
    fun classifyIpAddressDetectsPrivateLoopbackAndPublic() {
        assertEquals(ToolboxModels.IpAddressClass.LOOPBACK, ToolboxModels.classifyIpAddress("127.0.0.1"))
        assertEquals(ToolboxModels.IpAddressClass.PRIVATE, ToolboxModels.classifyIpAddress("192.168.1.1"))
        assertEquals(ToolboxModels.IpAddressClass.CGNAT, ToolboxModels.classifyIpAddress("100.64.1.2"))
        assertEquals(ToolboxModels.IpAddressClass.BENCHMARK, ToolboxModels.classifyIpAddress("198.18.0.1"))
        assertEquals(ToolboxModels.IpAddressClass.PUBLIC, ToolboxModels.classifyIpAddress("1.1.1.1"))
    }

    @Test
    fun parsePendingToolboxTrafficParsesHostsRulesAndHours() {
        val raw = """
            {
              "day":"2026-12-09",
              "hosts":[{"host":"github.com","proxyRx":1024,"proxyTx":512,"directRx":0,"directTx":0,"hits":3}],
              "rules":[{"rule":"rule-set => proxy","proxyRx":1024,"proxyTx":512,"directRx":0,"directTx":0,"hits":3}],
              "hourly":[{"hour":14,"proxyRx":1024,"proxyTx":512,"directRx":128,"directTx":64}]
            }
        """.trimIndent()
        val parsed = ToolboxModels.parsePendingToolboxTraffic(raw)
        assertEquals("2026-12-09", parsed.day)
        assertEquals(1, parsed.hosts.size)
        assertEquals("github.com", parsed.hosts[0].host)
        assertEquals(3L, parsed.hosts[0].hits)
        assertEquals(1, parsed.rules.size)
        assertEquals(1, parsed.hours.size)
        assertTrue(parsed.hours[0].hour == 14)
    }
}
