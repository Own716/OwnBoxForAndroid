package io.nekohasekai.sagernet.bg.proto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CancellationException

class TcpProbeTest {
    private val four = InetAddress.getByName("127.0.0.1")
    private val six = InetAddress.getByName("::1")
    private val another = InetAddress.getByName("127.0.0.2")

    @Test fun familiesAlternateWithoutDuplicateConnections() {
        val answers = listOf(four, another, four, six, six)
        assertEquals(listOf(six, four, another), orderedCandidates(answers, "prefer_ipv6"))
        assertEquals(listOf(four, six, another), orderedCandidates(answers, "prefer_ipv4"))
    }

    @Test fun strictPoliciesNeverCrossFamilies() {
        assertEquals(listOf(four), orderedCandidates(listOf(six, four), "ipv4_only"))
        assertEquals(listOf(six), orderedCandidates(listOf(six, four), "ipv6_only"))
        assertTrue(orderedCandidates(listOf(six), "ipv4_only").isEmpty())
        assertTrue(orderedCandidates(listOf(four), "ipv6_only").isEmpty())
    }

    @Test fun refusedIPv6AndSecondIPv4AreRetriedWithFreshSockets() {
        ServerSocket(0, 1, four).use { server ->
            val failures = mutableListOf<String>()
            val sockets = mutableListOf<java.net.Socket>()
            val result = tcpHandshake(
                listOf(six, another, four), server.localPort, 2000,
                { sockets += it }, {}, { family, _ -> failures += family },
            )
            assertEquals(listOf("IPv6", "IPv4"), failures)
            assertEquals("IPv4", result.family)
            assertTrue(result.ms > 0)
            assertEquals(3, sockets.distinct().size)
            assertTrue(sockets.all { it.isClosed })
        }
    }

    @Test fun refusedIPv4FallsBackToAnIPv6Listener() {
        val listener = try {
            ServerSocket(0, 1, six)
        } catch (e: java.io.IOException) {
            org.junit.Assume.assumeNoException("IPv6 loopback is unavailable", e)
            return
        }
        listener.use { server ->
            val result = tcpHandshake(listOf(four, six), server.localPort, 2000, {}, {}, { _, _ -> })
            assertEquals("IPv6", result.family)
        }
    }

    @Test fun handshakeClosesWithoutSendingApplicationData() {
        ServerSocket(0, 1, four).use { server ->
            val result = tcpHandshake(listOf(four), server.localPort, 1500, {}, {}, { _, _ -> })
            assertTrue(result.ms > 0)
            server.soTimeout = 1500
            server.accept().use { peer ->
                peer.soTimeout = 1500
                assertEquals(-1, peer.getInputStream().read())
            }
        }
    }

    @Test fun exhaustedCandidatesPropagateTheConnectionFailure() {
        val port = ServerSocket(0, 1, four).use { it.localPort }
        var rejected = 0
        try {
            tcpHandshake(listOf(four, another), port, 1500, {}, {}, { _, _ -> rejected++ })
            fail("Expected closed ports to fail")
        } catch (e: IOException) {
            assertTrue(e !is SocketTimeoutException)
            assertEquals(2, rejected)
        }
    }

    @Test(expected = UnknownHostException::class)
    fun noAllowedAddressDoesNotOpenASocket() {
        tcpHandshake(orderedCandidates(listOf(six), "ipv4_only"), 443, 1000,
            { fail("Must not dial a forbidden family") }, {}, { _, _ -> })
    }

    @Test(expected = CancellationException::class)
    fun cancellationStopsBeforeTheFirstConnect() {
        tcpHandshake(listOf(four, six), 443, 1000,
            { fail("Cancelled") }, { throw CancellationException() }, { _, _ -> })
    }

    @Test fun tcpActionHasNoOtherTestOrLatencyBadge() {
        val root = File("src/main/java/io/nekohasekai/sagernet")
        val ui = root.resolve("ui/ConfigurationFragment.kt").readText()
        val entry = ui.substringAfter("fun tcpPingTest(").substringBefore("private fun startLatencyTest(")
        val batch = ui.substringAfter("inner class LatencyTest(").substringBefore("fun urlTestSingle(")
        val tcpBranch = batch.substringAfter("profile.ping = if (ping != null)").substringBefore("else {")
        val sources = listOf(entry, tcpBranch, root.resolve("bg/proto/TcpPing.kt").readText(),
            root.resolve("bg/proto/TcpProbe.kt").readText())
        assertTrue(entry.contains("startLatencyTest(true, targetProfileIds)"))
        assertTrue(batch.contains("val ping = if (tcp) io.nekohasekai.sagernet.bg.proto.TcpPing() else null"))
        assertTrue(batch.contains("val urlTest = if (tcp) null else UrlTest("))
        assertTrue(tcpBranch.contains("ping.doTest(profile)"))
        assertTrue(batch.contains("profile.ping = 0"))
        assertTrue(sources.none { it.contains("urltest", ignoreCase = true) || it.contains("TestInstance(") })
        assertTrue(!ui.contains("· URL") && !ui.contains("LatencyHistory"))
    }
}
