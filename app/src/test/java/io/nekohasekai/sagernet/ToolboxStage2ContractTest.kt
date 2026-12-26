package io.nekohasekai.sagernet

import io.nekohasekai.sagernet.utils.ToolboxModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolboxStage2ContractTest {
    @Test
    fun speedReportOmitsUnknownJitterWithOnlyOneLatencySample() {
        val state = requireNotNull(ToolboxModels.parseSpeedTestState("""{"phase":"done","latency":31,"jitter":-1}"""))
        val report = ToolboxModels.formatSpeedTestReport(state)
        assertTrue(report, report.contains("空载延迟"))
        assertTrue(report, !report.contains("抖动"))
        assertTrue(ToolboxModels.formatSpeedTestReport(state.copy(jitter = 0.0)).contains("抖动"))
    }

    @Test
    fun speedTestParsingAndReportFormatting() {
        val json = """
            {
              "phase": "done",
              "progress": 1.0,
              "provider": "cloudflare",
              "direct": false,
              "outbound": "Proxy-HK",
              "exit-ip": "203.0.113.88",
              "server": {"host": "speed.cloudflare.com", "city": "Hong Kong", "country": "HK", "sponsor": "Cloudflare"},
              "speed": 0.0,
              "latency": 32.4,
              "jitter": 2.1,
              "download": 245.6,
              "upload": 88.2,
              "download-peak": 311.25,
              "upload-peak": 99.5,
              "download-latency": 54.0,
              "upload-latency": 61.5,
              "bytes": 157286400,
              "samples": [120.5, 210.3, 245.6]
            }
        """.trimIndent()

        val state = ToolboxModels.parseSpeedTestState(json)
        assertNotNull(state)
        assertEquals(245.6, state!!.download, 0.01)
        assertEquals(88.2, state.upload, 0.01)
        assertEquals(311.25, state.downloadPeak, 0.01)
        assertEquals(99.5, state.uploadPeak, 0.01)
        assertEquals(3, state.samples.size)
        assertEquals("150.0 MB", ToolboxModels.formatBytes(state.bytes))

        val report = ToolboxModels.formatSpeedTestReport(state)
        assertTrue(report.contains("245.60 Mbps"))
        assertTrue(report.contains("311.25 Mbps"))
        assertTrue(report.contains("99.50 Mbps"))
        val legacy = ToolboxModels.parseSpeedTestState("""{"phase":"done","download":10}""")!!
        assertEquals(0.0, legacy.downloadPeak, 0.0)
        assertEquals(0.0, legacy.uploadPeak, 0.0)
        assertTrue(report.contains("203.0.113.88"))
        assertTrue(report.contains("Proxy-HK"))
    }

    @Test
    fun iperfParsingAndReportFormatting() {
        val json = """
            {
              "role": "client",
              "phase": "done",
              "peer": "192.168.1.1:5201",
              "protocol": "udp",
              "direction": "upload",
              "parallel": 4,
              "duration": 10.0,
              "elapsed": 10.0,
              "speed": 0.0,
              "avgSpeed": 96.4,
              "bytes": 120500000,
              "jitter": 1.35,
              "lost-packets": 2,
              "packets": 8250,
              "samples": [90.1, 95.8, 96.4],
              "intervals": [
                {"sec": 1, "speed": 95.0, "bytes": 11875000}
              ]
            }
        """.trimIndent()

        val state = ToolboxModels.parseIperfState(json)
        assertNotNull(state)
        assertEquals("udp", state!!.protocol)
        assertEquals(96.4, state.avgSpeed, 0.01)
        assertEquals(2L, state.lostPackets)
        assertEquals(1, state.intervals.size)

        val report = ToolboxModels.formatIperfReport(state)
        assertTrue(report.contains("192.168.1.1:5201"))
        assertTrue(report.contains("96.40 Mbps"))
    }

    @Test
    fun ageModelsParsing() {
        val kp = ToolboxModels.parseAgeKeyPair("""{"public":"age1abc","secret":"AGE-SECRET-KEY-1XYZ","error":""}""")
        assertNotNull(kp)
        assertEquals("age1abc", kp!!.publicKey)
        assertEquals("AGE-SECRET-KEY-1XYZ", kp.secretKey)

        val res = ToolboxModels.parseAgeCryptResult("""{"data":"hello","error":""}""")
        assertNotNull(res)
        assertEquals("hello", res!!.data)

        val fileRes = ToolboxModels.parseAgeFileCryptResult("""{"bytes":4096,"error":""}""")
        assertNotNull(fileRes)
        assertEquals(4096L, fileRes!!.bytes)
    }
}
