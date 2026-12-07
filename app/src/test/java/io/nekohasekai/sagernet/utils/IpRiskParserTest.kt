package io.nekohasekai.sagernet.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IpRiskParserTest {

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
    fun `parseScamalyticsHtml promotes datacenter when server proxy is hit and parses high risk`() {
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
        assertEquals(true, report.checks.first { it.key == "Datacenter" }.hit)
        assertEquals(true, report.checks.first { it.key == "Firehol" }.hit)
        assertEquals(true, report.checks.first { it.key == "Anonymizing VPN" }.hit)
        assertFalse(report.checks.any { it.key == "Public Proxy" && it.hit == true })
    }

    @Test
    fun `parseScamalyticsHtml returns null for empty or scoreless html`() {
        assertNull(IpRiskParser.parseScamalyticsHtml("1.1.1.1", ""))
        assertNull(IpRiskParser.parseScamalyticsHtml("1.1.1.1", "<html><body>Cloudflare challenge</body></html>"))
    }
}
