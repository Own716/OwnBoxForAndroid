package io.nekohasekai.sagernet.utils

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IpRiskParserTest {

    @Test
    fun primaryScoreDoesNotInheritTheHostingFloor() {
        val ip = "203.0.113.6"
        val scam = IpRiskParser.parseScamalyticsHtml(ip, "Fraud Score: 0")!!
        val pure = IpPureRiskSignal(ip, fraudScore = 10, isResidential = false, isBroadcast = false)
        val report = IpRiskParser.fuseRiskReport(ip, scam, pure, ProxyCheckSignal(ip, risk = 0, type = "Hosting", hosting = true))!!
        assertEquals(0, report.score)
        assertEquals(IpDisplayRating(0, "Scamalytics"), report.displayRating)
        assertEquals(IpRiskSeverity.LOW, report.displayRating?.severity)
        assertTrue(report.checks.any { it.key == "Datacenter" && it.hit == true })
        val nonResidential = IpRiskParser.fuseRiskReport(ip, scam, pure, null)!!
        assertFalse(nonResidential.checks.any { it.key == "Datacenter" && it.hit == true })
    }

    @Test
    fun fraudScoresAndRiskOnlySignalsStayDistinct() {
        val ip = "203.0.113.7"
        val scam = IpRiskParser.parseScamalyticsHtml(ip, "Fraud Score: 92")!!
        val report = IpRiskParser.fuseRiskReport(ip, scam, IpPureRiskSignal(ip, 8), ProxyCheckSignal(ip, risk = 0))!!
        assertEquals(IpDisplayRating(92, "Scamalytics"), report.displayRating)
        assertTrue(report.hasConflictingResults)
        assertEquals(8, report.ippureScore)
        assertEquals(IpDisplayRating(0, "ProxyCheck", isFraud = false),
            IpRiskParser.fuseRiskReport(ip, null, null, ProxyCheckSignal(ip, risk = 0))?.displayRating)
        assertNull(IpRiskParser.parseScamalyticsHtml(ip, "Fraud Score: 101"))
        assertNull(IpRiskParser.fuseRiskReport(ip, null, IpPureRiskSignal(ip, -1), ProxyCheckSignal(ip, 120)))
        assertNull(IpRiskParser.fuseRiskReport(ip, null, IpPureRiskSignal(ip), null))
    }

    @Test
    fun `resolvePreferredCountryCode always prioritizes authoritative GeoIP DB over trace guess`() {
        assertEquals("SG", IpRiskParser.resolvePreferredCountryCode("SG", "HK"))
        assertEquals("GB", IpRiskParser.resolvePreferredCountryCode("uk", "HK"))
        assertEquals("JP", IpRiskParser.resolvePreferredCountryCode("jp", "XX"))
        assertEquals("HK", IpRiskParser.resolvePreferredCountryCode("", "HK"))
        assertEquals("HK", IpRiskParser.resolvePreferredCountryCode("XX", "hk"))
        assertEquals("", IpRiskParser.resolvePreferredCountryCode("invalid", "XX"))
    }

    @Test
    fun `parseScamalyticsHtml parses residential proxy report matching Singapore ISP fixture`() {
        val html = """
            <html>
            <body>
            <div class="score_bar">
                <div class="score">Fraud Score: 1</div>
            </div>
            <pre>
            {
              "ip":"202.156.27.240",
              "score":"1",
              "risk":"low"
            }
            </pre>
            <div class="panel_title">Low Risk</div>
            <div class="panel_body">Own test analysis note for <b>StarHub</b> traffic.</div>
            <table>
                <tr><th class="title">Operator</th></tr>
                <tr><th>Hostname</th><td>n/a</td></tr>
                <tr><th>ASN</th><td>4657</td></tr>
                <tr><th>ISP Name</th><td>StarHub Cable Vision Ltd</td></tr>
                <tr><th>Organization Name</th><td>SGCABLEVISION</td></tr>
                <tr><th class="title">Location</th></tr>
                <tr><th>Country Name</th><td>Singapore</td></tr>
                <tr><th>Country Code</th><td>SG</td></tr>
                <tr><th>State / Province</th><td>n/a</td></tr>
                <tr><th>City</th><td>Singapore (Queenstown Estate)</td></tr>
                <tr><th class="title">Datacenter</th></tr>
                <tr><th>Datacenter</th><td>Unknown</td></tr>
                <tr><th class="title">External Blacklists</th></tr>
                <tr><th>Firehol</th><td>No</td></tr>
                <tr><th>IP2ProxyLite</th><td>No</td></tr>
                <tr><th>IPsum</th><td>No</td></tr>
                <tr><th>Spamhaus</th><td>No</td></tr>
                <tr><th>X4Bnet Spambot</th><td>No</td></tr>
                <tr><th class="title">Proxies</th></tr>
                <tr><th>Anonymizing VPN</th><td>No</td></tr>
                <tr><th>Tor Exit Node</th><td>No</td></tr>
                <tr><th>Server</th><td>No</td></tr>
                <tr><th>Public Proxy</th><td>No</td></tr>
                <tr><th>Web Proxy</th><td>No</td></tr>
                <tr><th>Search Engine Robot</th><td>No</td></tr>
                <tr><th class="title">Residential Proxy</th></tr>
                <tr><th>Residential Proxy</th><td>Yes</td></tr>
            </table>
            </body>
            </html>
        """.trimIndent()

        val report = IpRiskParser.parseScamalyticsHtml("202.156.27.240", html)
        assertNotNull(report)
        report!!
        assertEquals(1, report.score)
        assertEquals(IpRiskSeverity.LOW, report.severity)
        assertEquals("SG", report.countryCode)
        assertEquals("Singapore", report.country)
        assertEquals("Singapore (Queenstown Estate)", report.city)
        assertEquals("AS4657", report.asn)
        assertEquals("StarHub Cable Vision Ltd", report.isp)
        assertEquals("SGCABLEVISION", report.org)
        assertTrue(report.analysisNote.contains("StarHub"))

        val dc = report.checks.first { it.key == "Datacenter" }
        val resProxy = report.checks.first { it.key == "Residential Proxy" }
        assertNull(dc.hit)
        assertEquals(true, resProxy.hit)
        assertEquals(5, report.checks.count { it.group == IpRiskGroup.BLACKLIST })
        assertTrue(report.checks.filter { it.group == IpRiskGroup.BLACKLIST }.all { it.hit == false })
        assertEquals(6, report.checks.count { it.group == IpRiskGroup.PROXY })
        assertTrue(report.checks.filter { it.group == IpRiskGroup.PROXY }.all { it.hit == false })
    }

    @Test
    fun `parseScamalyticsHtml keeps server independent of datacenter and parses high risk`() {
        val html = """
            <html>
            <body>
            <div class="score">Fraud Score: 88</div>
            <div class="panel_title">High Risk</div>
            <table>
                <tr><th class="title">Operator</th></tr>
                <tr><th>ASN</th><td>AS9009</td></tr>
                <tr><th class="title">Location</th></tr>
                <tr><th>Country Name</th><td>Japan</td></tr>
                <tr><th>Country Code</th><td>JP</td></tr>
                <tr><th class="title">Datacenter</th></tr>
                <tr><th>Datacenter</th><td>Unknown</td></tr>
                <tr><th class="title">External Blacklists</th></tr>
                <tr><th>Firehol</th><td>Yes</td></tr>
                <tr><th class="title">Proxies</th></tr>
                <tr><th>Anonymizing VPN</th><td>Yes</td></tr>
                <tr><th>Server</th><td>Yes</td></tr>
            </table>
            </body>
            </html>
        """.trimIndent()

        val report = IpRiskParser.parseScamalyticsHtml("1.2.3.4", html)!!
        assertEquals(88, report.score)
        assertEquals(IpRiskSeverity.HIGH, report.severity)
        assertEquals("AS9009", report.asn)
        assertNull(report.checks.first { it.key == "Datacenter" }.hit)
        assertEquals(true, report.checks.first { it.key == "Firehol" }.hit)
        assertEquals(true, report.checks.first { it.key == "Anonymizing VPN" }.hit)
        assertFalse(report.checks.any { it.key == "Public Proxy" && it.hit == true })
    }

    @Test
    fun `parseScamalyticsHtml returns null for empty or scoreless html`() {
        assertNull(IpRiskParser.parseScamalyticsHtml("1.1.1.1", ""))
        assertNull(IpRiskParser.parseScamalyticsHtml("1.1.1.1", "<html><body>Cloudflare challenge</body></html>"))
    }

    @Test
    fun `parseScamalyticsHtml captures residential proxy sub-score and provider`() {
        val html = """
            <html><body>
            <div class="score">Fraud Score: 0</div>
            <div class="panel_title">Low Risk</div>
            <table>
                <tr><th class="title">Operator</th></tr>
                <tr><th>ASN</th><td>4657</td></tr>
                <tr><th class="title">Location</th></tr>
                <tr><th>Country Code</th><td>SG</td></tr>
                <tr><th>Country Name</th><td>Singapore</td></tr>
                <tr><th class="title">Datacenter</th></tr>
                <tr><th>Datacenter</th><td>Unknown</td></tr>
                <tr><th class="title">Residential Proxy</th></tr>
                <tr><th>Residential Proxy</th><td>Yes</td></tr>
                <tr><th>Datacenter</th><td>No</td></tr>
                <tr><th>Last Proxy Provider</th><td>ProxySeller residential</td></tr>
                <tr><th>Score</th><td>51</td></tr>
            </table>
            </body></html>
        """.trimIndent()

        val report = IpRiskParser.parseScamalyticsHtml("202.156.27.240", html)!!
        assertEquals(0, report.scamalyticsScore)
        assertEquals(51, report.residentialProxyScore)
        assertEquals("ProxySeller residential", report.residentialProxyProvider)
        assertEquals(false, report.checks.first { it.key == "Datacenter" }.hit)

        val fused = IpRiskParser.fuseRiskReport(
            ip = "202.156.27.240",
            scamalytics = report,
            ipPure = IpPureRiskSignal(ip = "202.156.27.240", fraudScore = 4, isResidential = true, isBroadcast = false),
            proxyCheck = ProxyCheckSignal(ip = "202.156.27.240", risk = 0, isProxy = false, type = "Residential"),
            basicInfo = LandingIpInfo(
                ip = "202.156.27.240",
                country = "Singapore",
                countryCode = "SG",
                countryFlag = "🇸🇬",
                city = "Singapore",
                region = "",
                isp = "StarHub",
                org = "StarHub",
                asn = "AS4657",
                durationMs = 100,
                source = "geojs.io",
                isHosting = true,
            ),
        )!!
        assertEquals(false, fused.checks.first { it.key == "Datacenter" }.hit)
        assertEquals(true, fused.checks.first { it.key == "Residential Proxy" }.hit)
        assertEquals(0, fused.score)
        assertEquals(IpRiskSeverity.LOW, fused.severity)
        assertEquals(false, fused.isBroadcastIp)
        assertEquals(listOf(RiskSource.SCAMALYTICS, RiskSource.IPPURE, RiskSource.PROXYCHECK), fused.sources)
        assertEquals(51, fused.residentialProxyScore)
    }

    @Test
    fun `clean StarHub native residential 202_156_27_111 evaluates as zero low risk with no hits`() {
        val report = IpRiskParser.fuseRiskReport(
            ip = "202.156.27.111",
            scamalytics = IpRiskReport(
                ip = "202.156.27.111",
                country = "Singapore",
                countryCode = "SG",
                countryFlag = "🇸🇬",
                region = "",
                city = "Singapore (Queenstown Estate)",
                asn = "AS4657",
                isp = "StarHub Cable Vision Ltd",
                org = "SGCABLEVISION",
                hostname = "",
                checks = listOf(
                    IpRiskCheckItem(IpRiskGroup.DATACENTER, "Datacenter", "数据中心", null),
                    IpRiskCheckItem(IpRiskGroup.DATACENTER, "Residential Proxy", "住宅代理", false),
                ),
                analysisNote = "",
                scamalyticsScore = 0,
            ),
            ipPure = IpPureRiskSignal(ip = "202.156.27.111", fraudScore = 0, isResidential = true, isBroadcast = false),
            proxyCheck = ProxyCheckSignal(ip = "202.156.27.111", risk = 0, isProxy = false, type = "Residential"),
        )!!
        assertEquals(0, report.score)
        assertEquals(IpRiskSeverity.LOW, report.severity)
        assertNull(report.checks.first { it.key == "Datacenter" }.hit)
        assertTrue(report.checks.none { it.hit == true })
    }

    @Test
    fun `fuseRiskReport preserves source scores for clean residential, cloud VPS and blacklisted Tor`() {
        val cleanRes = IpRiskParser.fuseRiskReport(
            ip = "218.102.23.228",
            scamalytics = IpRiskReport(
                ip = "218.102.23.228",
                country = "Hong Kong",
                countryCode = "HK",
                countryFlag = "🇭🇰",
                region = "",
                city = "",
                asn = "AS4760",
                isp = "HKT",
                org = "HKT",
                hostname = "",
                checks = listOf(
                    IpRiskCheckItem(IpRiskGroup.DATACENTER, "Datacenter", "数据中心", null),
                    IpRiskCheckItem(IpRiskGroup.DATACENTER, "Residential Proxy", "住宅代理", false),
                ),
                analysisNote = "",
                scamalyticsScore = 1,
            ),
            ipPure = IpPureRiskSignal(ip = "218.102.23.228", fraudScore = 3, isResidential = true, isBroadcast = false),
            proxyCheck = ProxyCheckSignal(ip = "218.102.23.228", risk = 0, isProxy = false, type = "Business"),
        )!!
        assertEquals(1, cleanRes.score)
        assertEquals(IpRiskSeverity.LOW, cleanRes.severity)

        val cloudVps = IpRiskParser.fuseRiskReport(
            ip = "47.242.1.1",
            scamalytics = IpRiskReport(
                ip = "47.242.1.1",
                country = "Hong Kong",
                countryCode = "HK",
                countryFlag = "🇭🇰",
                region = "",
                city = "",
                asn = "AS45102",
                isp = "Alibaba Cloud",
                org = "Alibaba Cloud",
                hostname = "",
                checks = listOf(
                    IpRiskCheckItem(IpRiskGroup.DATACENTER, "Datacenter", "数据中心", null),
                    IpRiskCheckItem(IpRiskGroup.PROXY, "Server", "服务器", true),
                ),
                analysisNote = "",
                scamalyticsScore = 0,
            ),
            ipPure = null,
            proxyCheck = ProxyCheckSignal(ip = "47.242.1.1", risk = 66, isProxy = true, type = "VPN"),
        )!!
        assertEquals(0, cloudVps.score)
        assertEquals(IpRiskSeverity.LOW, cloudVps.severity)
        assertEquals("Scamalytics · ProxyCheck", cloudVps.source)

        val blacklistedTor = IpRiskParser.fuseRiskReport(
            ip = "185.220.101.1",
            scamalytics = IpRiskReport(
                ip = "185.220.101.1",
                country = "Germany",
                countryCode = "DE",
                countryFlag = "🇩🇪",
                region = "",
                city = "",
                asn = "AS205100",
                isp = "Tor",
                org = "Tor",
                hostname = "",
                checks = listOf(
                    IpRiskCheckItem(IpRiskGroup.BLACKLIST, "Firehol", "Firehol", true),
                    IpRiskCheckItem(IpRiskGroup.PROXY, "Tor Exit Node", "Tor 出口节点", true),
                ),
                analysisNote = "",
                scamalyticsScore = 92,
            ),
            ipPure = null,
            proxyCheck = ProxyCheckSignal(ip = "185.220.101.1", risk = 100, isProxy = true, type = "TOR"),
        )!!
        assertEquals(92, blacklistedTor.score)
        assertEquals(IpRiskSeverity.VERY_HIGH, blacklistedTor.severity)
    }

    @Test
    fun `shouldGuardUnexpectedCn protects overseas nodes while allowing China Mainland and unnamed nodes`() {
        assertTrue(IpRiskParser.shouldGuardUnexpectedCn("CN", "🇯🇵 日本 01 [高速]"))
        assertTrue(IpRiskParser.shouldGuardUnexpectedCn("cn", "节点 A", "新加坡专线组"))
        assertTrue(IpRiskParser.shouldGuardUnexpectedCn("CN", "Tokyo-BGP-JP"))

        // Explicit China Mainland / return-home nodes must NEVER be guarded
        assertFalse(IpRiskParser.shouldGuardUnexpectedCn("CN", "🇨🇳 中国上海 01"))
        assertFalse(IpRiskParser.shouldGuardUnexpectedCn("CN", "回国专线 CN2"))
        // Unnamed/generic nodes must NEVER be guarded
        assertFalse(IpRiskParser.shouldGuardUnexpectedCn("CN", "自建节点 01"))
        assertFalse(IpRiskParser.shouldGuardUnexpectedCn("CN", "Server-Alpha"))
        // Normal overseas results must NEVER be guarded
        assertFalse(IpRiskParser.shouldGuardUnexpectedCn("JP", "🇯🇵 日本 01"))
        assertFalse(IpRiskParser.shouldGuardUnexpectedCn("SG", "新加坡家宽"))
    }

    @Test
    fun `landing ip probe isolation contracts are preserved in ConfigBuilder and LandingIpManager`() {
        fun locate(rel: String): File = listOf(File(rel), File("app/$rel")).first { it.exists() }
        val cbSrc = locate("src/main/java/io/nekohasekai/sagernet/fmt/ConfigBuilder.kt").readText()
        assertTrue(cbSrc.contains("LANDING_IP_PROBE_DOMAINS"))
        assertTrue(cbSrc.contains("domain = LANDING_IP_PROBE_DOMAINS"))

        val managerSrc = locate("src/main/java/io/nekohasekai/sagernet/utils/LandingIpManager.kt").readText()
        assertTrue(managerSrc.contains("Proxy(Proxy.Type.HTTP, InetSocketAddress(\"127.0.0.1\", mixedPort))"))
        assertTrue(managerSrc.contains("else if (DataStore.serviceMode != Key.MODE_VPN)"))
    }

    @Test
    fun `expectedOverseasCountryCode ignores data units while preserving real UK and GB nodes`() {
        assertEquals("", IpRiskParser.expectedOverseasCountryCode("剩余流量：36.7 GB", "吹雪云"))
        assertEquals("", IpRiskParser.expectedOverseasCountryCode("100GB 剩余"))
        assertEquals("", IpRiskParser.expectedOverseasCountryCode("10Gbps 专线"))
        assertEquals("GB", IpRiskParser.expectedOverseasCountryCode("🇬🇧 GB-01"))
        assertEquals("GB", IpRiskParser.expectedOverseasCountryCode("GB 专线 01"))
        assertEquals("SG", IpRiskParser.expectedOverseasCountryCode("新加坡家宽原生 IP"))
    }

    @Test
    fun `selectMajorityCountryCode and fuseRiskReport prevent minority HK outlier from overriding SG`() {
        assertEquals("SG", IpRiskParser.selectMajorityCountryCode(listOf("HK", "SG", "SG")))
        assertEquals("SG", IpRiskParser.selectMajorityCountryCode(listOf("HK", "SG"), expectedCountryCode = "SG"))
        assertEquals("JP", IpRiskParser.selectMajorityCountryCode(listOf("JP", "JP", "US"), expectedCountryCode = "SG"))
        assertEquals("SG", IpRiskParser.selectMajorityCountryCode(listOf("HK", "SG", "SG", "SG", "SG")))

        assertTrue(IpRiskParser.shouldCrossCheckCountryMismatch("HK", "新加坡家宽原生 IP"))
        assertFalse(IpRiskParser.shouldCrossCheckCountryMismatch("SG", "新加坡家宽原生 IP"))
        assertFalse(IpRiskParser.shouldCrossCheckCountryMismatch("HK", "剩余流量：36.7 GB"))

        val fused = IpRiskParser.fuseRiskReport(
            ip = "202.156.27.111",
            scamalytics = IpRiskReport(
                ip = "202.156.27.111",
                country = "Hong Kong",
                countryCode = "HK",
                countryFlag = "🇭🇰",
                region = "Hong Kong",
                city = "Hong Kong",
                asn = "AS4657",
                isp = "StarHub",
                org = "StarHub",
                hostname = "",
                checks = emptyList(),
                analysisNote = "",
                scamalyticsScore = 0,
            ),
            ipPure = IpPureRiskSignal(
                ip = "202.156.27.111",
                fraudScore = 2,
                isResidential = true,
                isBroadcast = false,
                countryCode = "SG",
                country = "Singapore",
                region = "",
                city = "",
            ),
            proxyCheck = null,
            basicInfo = LandingIpInfo(
                ip = "202.156.27.111",
                country = "Singapore",
                countryCode = "SG",
                countryFlag = "🇸🇬",
                city = "Singapore",
                region = "Central Singapore",
                isp = "StarHub",
                org = "StarHub",
                asn = "AS4657",
                durationMs = 80,
                source = "iplocate.io",
            ),
            expectedCountryCode = "SG",
        )!!
        assertEquals("SG", fused.countryCode)
        assertEquals("Singapore", fused.country)
        assertEquals("Singapore", fused.city)
        assertEquals("Central Singapore", fused.region)
    }
}
