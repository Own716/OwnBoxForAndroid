package io.nekohasekai.sagernet.utils

import org.junit.Assert.*
import org.junit.Test

class IpReportSourcesTest {
    private val ip = "203.0.113.8"
    private fun response(fields: String, key: String = ip, status: String = "ok") =
        """{"status":"$status","$key":{"network":{"type":"Business","provider":"ISP","organisation":"Network"},"detections":{$fields}}}"""
    private fun IpRiskReport.check(key: String) = checks.single { it.key == key }

    @Test fun v3DetectionsDoNotImplyOtherProxyTypes() {
        val signal = IpRiskParser.parseProxyCheck(ip, response(
            """"proxy":true,"vpn":true,"tor":false,"risk":0,"confidence":88""", status = "warning"
        ))!!
        assertEquals("Network", signal.org)
        assertEquals("ISP", signal.provider)
        val report = IpRiskParser.fuseRiskReport(ip, null, null, signal)!!
        assertEquals(IpDisplayRating(0, "ProxyCheck", isFraud = false), report.displayRating)
        assertEquals(88, report.proxyCheckConfidence)
        assertEquals(true, report.check("Anonymizing VPN").hit)
        assertEquals(false, report.check("Tor Exit Node").hit)
        assertEquals(true, report.check("Proxy").hit)
        assertNull(report.check("Datacenter").hit)
        assertNull(report.check("Server").hit)
        assertTrue(report.check("Public Proxy").failed)
        assertTrue(report.blacklistChecks.all { it.failed && it.hit == null })
    }

    @Test fun missingBooleansAndInvalidRatingsStayUnknown() {
        val signal = IpRiskParser.parseProxyCheck(ip, response(
            """"proxy":"false","vpn":null,"risk":101,"hosting":false,"confidence":-1"""
        ))!!
        assertNull(signal.isProxy)
        assertNull(signal.vpn)
        assertNull(signal.confidence)
        val report = IpRiskParser.fuseRiskReport(ip, null, null, signal)!!
        assertNull(report.displayRating)
        assertNull(report.severity)
        assertEquals(false, report.check("Datacenter").hit)
        assertNull(report.isResidentialIp)
        assertNull(IpRiskParser.parseProxyCheck(ip, "<html>"))
        assertNull(IpRiskParser.parseProxyCheck(ip, response("")))
        assertNull(IpRiskParser.parseProxyCheck(ip, response(""""risk":1""", status = "denied")))
    }

    @Test fun onlyResultsForTheRequestedAddressCanContribute() {
        val other = "203.0.113.7"
        assertNull(IpRiskParser.parseProxyCheck(ip, response(""""risk":10""", other)))
        assertNull(IpRiskParser.parseScamalyticsHtml(ip, """{"ip":"$other","score":"0"}"""))
        assertNull(IpRiskParser.parseScamalyticsHtml(ip, "<h1>$other Fraud Risk</h1>Fraud Score: 0"))
        val scam = IpRiskParser.parseScamalyticsHtml(other, "Fraud Score: 0")
        assertNull(IpRiskParser.fuseRiskReport(ip, scam, IpPureRiskSignal(other, 1), ProxyCheckSignal(other, 3)))
        val manual = IpRiskParser.fuseRiskReport(ip, null, IpPureRiskSignal(ip, 7), ProxyCheckSignal(ip, 80), expectIpPure = false)!!
        assertEquals(80, manual.score)
        assertFalse(RiskSource.IPPURE in manual.failedSources)
        assertNull(manual.ippureScore)
        val v6 = IpRiskParser.parseProxyCheck("2001:db8::10", response(""""risk":10""", "2001:0DB8:0:0:0:0:0:10"))
        assertEquals(10, v6?.risk)
    }

    @Test fun conflictingFlagsRemainVisibleAndMissingFieldsDoNotCountAsClean() {
        val scam = IpRiskParser.parseScamalyticsHtml(ip, """
            Fraud Score: 1
            <th class="title">Datacenter</th><th>Datacenter</th><td>Yes</td>
            <th class="title">External Blacklists</th><th><a>IPSum</a></th><td>Yes</td>
        """.trimIndent())!!
        val report = IpRiskParser.fuseRiskReport(ip, scam, null, ProxyCheckSignal(ip, 1, hosting = false))!!
        assertEquals(1, report.score)
        assertTrue(report.hasConflictingResults)
        val dc = report.check("Datacenter")
        assertTrue(dc.conflict)
        assertNull(dc.hit)
        assertEquals(mapOf("Scamalytics" to true, "ProxyCheck" to false), dc.observations)
        assertEquals(1, report.blacklistChecks.count { it.hit == true })
        assertEquals(4, report.blacklistChecks.count { !it.failed && it.hit == null })
        assertTrue(report.isFresh(report.queryTimestamp + 29_999))
        assertFalse(report.isFresh(report.queryTimestamp + 30_000))
        val full = report.copy(checks = report.checks.map { it.copy(hit = it.hit ?: false) })
        assertTrue(full.isFresh(full.queryTimestamp + 299_999))
        assertFalse(full.isFresh(full.queryTimestamp + 300_000))
        assertFalse(full.isFresh(full.queryTimestamp - 1))
    }

    @Test fun secondSourceIsRiskNotFraudAndMissingFeedsExpireSoon() {
        val report = IpRiskParser.fuseRiskReport(ip, null, IpPureRiskSignal(ip, 73), ProxyCheckSignal(ip, 8))!!
        assertEquals(IpDisplayRating(73, "IPPure", isFraud = false), report.displayRating)
        assertEquals(listOf(RiskSource.SCAMALYTICS), report.failedSources)
        assertTrue(report.hasConflictingResults)
        assertFalse(report.isFresh(report.queryTimestamp + 30_000))
    }
}
