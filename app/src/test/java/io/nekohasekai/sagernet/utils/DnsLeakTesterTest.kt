package io.nekohasekai.sagernet.utils

import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

class DnsLeakTesterTest {

    @Test
    fun localizedReportFormatsActualResourcesInEnglishAndChinese() {
        val report = DnsLeakReport(
            serviceRunning = true,
            serviceMode = Key.MODE_VPN,
            fakeIp = FakeIpProbeResult(true, true, true, listOf("198.18.0.42")),
            egressIp = "203.0.113.22",
            egressLoc = "JP",
            proxyDns = DnsResolverInfo("203.0.113.53", "JP"),
            systemDns = DnsResolverInfo("192.0.2.53", "CN"),
            verdict = LeakVerdict.LEAK_RISK,
        )
        val resourceNames = R.string::class.java.fields
            .filter { it.name.startsWith("dns_leak_") }
            .associate { it.getInt(null) to it.name }
        for ((directory, locale) in listOf("values" to Locale.US, "values-zh-rCN" to Locale.SIMPLIFIED_CHINESE)) {
            val relative = "src/main/res/$directory/strings.xml"
            val file = listOf(File(relative), File("app", relative)).first(File::isFile)
            val elements = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
                .getElementsByTagName("string")
            val strings = (0 until elements.length).map { elements.item(it) as Element }
                .associate { it.getAttribute("name") to it.textContent }
            fun format(value: DnsLeakReport) = DnsLeakTester.formatLocalizedReport(value) { id, args ->
                String.format(locale, strings.getValue(resourceNames.getValue(id)), *args)
            }

            val enabled = format(report)
            for (detail in listOf("198.18.0.42", "203.0.113.22 (JP)", "203.0.113.53 (JP)", "192.0.2.53 (CN)")) {
                assertTrue("$directory missing $detail", enabled.contains(detail))
            }
            val unverified = format(report.copy(fakeIp = report.fakeIp.copy(active = false, resolvedIps = emptyList())))
            assertTrue(unverified.contains(strings.getValue("dns_leak_no_result")))
            val stopped = format(report.copy(
                serviceRunning = false, egressIp = null, proxyDns = null, systemDns = null,
                verdict = LeakVerdict.DIRECT_NOT_RUNNING,
            ))
            assertTrue(stopped.contains(strings.getValue("dns_leak_verdict_not_running")))
            assertFalse(Regex("%[0-9]+").containsMatchIn(stopped))
            for (name in listOf("dns_leak_direct_egress", "dns_leak_direct_dns")) {
                val label = strings.getValue(name).substringBefore('%').trim()
                assertTrue(stopped.contains(label))
                assertFalse(enabled.contains(label))
            }
        }
    }

    @Test
    fun isFakeIpAddress_validatesExactV4AndV6Cidrs() {
        assertTrue(DnsLeakTester.isFakeIpAddress("198.18.0.1"))
        assertTrue(DnsLeakTester.isFakeIpAddress("198.19.255.254"))
        assertFalse(DnsLeakTester.isFakeIpAddress("198.17.255.254"))
        assertFalse(DnsLeakTester.isFakeIpAddress("198.20.0.1"))
        assertFalse(DnsLeakTester.isFakeIpAddress("142.250.72.206"))

        // fc00::/18 covers fc00:0000:: .. fc00:3fff:ffff:...
        assertTrue(DnsLeakTester.isFakeIpAddress("fc00::1"))
        assertTrue(DnsLeakTester.isFakeIpAddress("fc00:3fff::1"))
        assertTrue(DnsLeakTester.isFakeIpAddress("[fc00:1234::5]"))
        assertFalse(DnsLeakTester.isFakeIpAddress("fc00:4000::1"))
        assertFalse(DnsLeakTester.isFakeIpAddress("fd00::1"))
        assertFalse(DnsLeakTester.isFakeIpAddress("2001:4860:4860::8888"))
        assertFalse(DnsLeakTester.isFakeIpAddress("not-an-ip"))
    }

    @Test
    fun parsers_extractCloudflareTraceAndEdnsIpApi() {
        val trace = DnsLeakTester.parseCloudflareTrace(
            """
            fl=41f123
            ip=18.138.184.7
            ts=1795372948.123
            loc=sg
            """.trimIndent()
        )
        assertEquals("18.138.184.7" to "SG", trace)
        assertNull(DnsLeakTester.parseCloudflareTrace("loc=sg"))

        val edns = DnsLeakTester.parseEdnsIpApiResponse(
            """{"dns":{"geo":"Singapore - Google LLC","ip":"172.217.32.158"}}"""
        )
        assertEquals(DnsResolverInfo("172.217.32.158", "Singapore - Google LLC"), edns)
        assertNull(DnsLeakTester.parseEdnsIpApiResponse("""{"error":"not found"}"""))
    }

    @Test
    fun isDomesticChinaDns_distinguishesMainlandChinaFromGreaterChinaAndForeignResolvers() {
        assertTrue(DnsLeakTester.isDomesticChinaDns("China - China Telecom"))
        assertTrue(DnsLeakTester.isDomesticChinaDns("China - Alibaba (Hangzhou) Technology Co., Ltd."))
        assertTrue(DnsLeakTester.isDomesticChinaDns("CN - China Unicom"))
        assertTrue(DnsLeakTester.isDomesticChinaDns("Shenzhen Tencent Computer Systems"))

        assertFalse(DnsLeakTester.isDomesticChinaDns("Hong Kong - Google LLC"))
        assertFalse(DnsLeakTester.isDomesticChinaDns("Taiwan - Chunghwa Telecom Co. Ltd."))
        assertFalse(DnsLeakTester.isDomesticChinaDns("Macao - CTM"))
        assertFalse(DnsLeakTester.isDomesticChinaDns("Singapore - Google LLC"))
        assertFalse(DnsLeakTester.isDomesticChinaDns("United States - Cloudflare, Inc."))
        assertFalse(DnsLeakTester.isDomesticChinaDns(""))
    }

    @Test
    fun evaluateLeakVerdict_handlesAllScenariosHonestly() {
        assertEquals(
            LeakVerdict.DIRECT_NOT_RUNNING,
            DnsLeakTester.evaluateLeakVerdict(false, "CN", DnsResolverInfo("223.5.5.5", "China - Alibaba"), null),
        )
        assertEquals(
            LeakVerdict.INCONCLUSIVE,
            DnsLeakTester.evaluateLeakVerdict(true, "SG", null, null),
        )
        assertEquals(
            LeakVerdict.LEAK_RISK,
            DnsLeakTester.evaluateLeakVerdict(
                serviceRunning = true,
                proxyEgressLoc = "SG",
                proxyDns = DnsResolverInfo("172.217.32.158", "Singapore - Google LLC"),
                systemDns = DnsResolverInfo("202.96.209.133", "China - China Telecom"),
            ),
        )
        assertEquals(
            LeakVerdict.LEAK_RISK,
            DnsLeakTester.evaluateLeakVerdict(
                serviceRunning = true,
                proxyEgressLoc = "JP",
                proxyDns = DnsResolverInfo("223.5.5.5", "China - AliDNS"),
                systemDns = null,
            ),
        )
        assertEquals(
            LeakVerdict.SAFE,
            DnsLeakTester.evaluateLeakVerdict(
                serviceRunning = true,
                proxyEgressLoc = "SG",
                proxyDns = DnsResolverInfo("172.217.32.158", "Singapore - Google LLC"),
                systemDns = DnsResolverInfo("172.217.32.159", "Singapore - Google LLC"),
            ),
        )
    }

    @Test
    fun evaluateLeakVerdict_requiresClassifiableSamples() {
        val singapore = DnsResolverInfo("172.217.32.158", "Singapore - Google LLC")
        val unknown = DnsResolverInfo("172.217.32.159", "Unknown")
        assertEquals(LeakVerdict.INCONCLUSIVE, DnsLeakTester.evaluateLeakVerdict(true, null, singapore, null))
        assertEquals(LeakVerdict.INCONCLUSIVE, DnsLeakTester.evaluateLeakVerdict(true, "SG", null, singapore))
        assertEquals(LeakVerdict.INCONCLUSIVE, DnsLeakTester.evaluateLeakVerdict(true, "SG", singapore, unknown, true))
        assertEquals(LeakVerdict.SAFE, DnsLeakTester.evaluateLeakVerdict(true, "SG", singapore, null, false))
    }

    @Test
    fun formatReport_explainsModesClearlyWithoutEmojis() {
        val proxyReportText = DnsLeakTester.formatReport(
            DnsLeakReport(
                serviceRunning = true,
                serviceMode = Key.MODE_PROXY,
                fakeIp = FakeIpProbeResult(supportedInMode = false, enabledInSettings = true, active = false),
                egressIp = "18.138.184.7",
                egressLoc = "SG",
                proxyDns = DnsResolverInfo("172.217.32.158", "Singapore - Google LLC"),
                verdict = LeakVerdict.SAFE,
            )
        )
        assertTrue(proxyReportText.contains("仅代理模式"))
        assertTrue(proxyReportText.contains("仅代理模式无 TUN 虚拟网卡，不使用 Fake-IP"))
        assertTrue(proxyReportText.contains("18.138.184.7 (SG)"))
        assertTrue(proxyReportText.contains("172.217.32.158 (Singapore - Google LLC)"))
        assertTrue(proxyReportText.contains("在取得的样本中未发现明显 DNS 泄漏"))
        assertFalse("Diagnostic output must contain no surrogate emojis", proxyReportText.any { Character.isSurrogate(it) })
    }
}
