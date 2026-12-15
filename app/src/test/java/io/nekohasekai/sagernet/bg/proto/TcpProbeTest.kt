package io.nekohasekai.sagernet.bg.proto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.ConnectException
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

    @Test fun successfulTcpSkipsVerification() = runBlocking {
        val result = measureLatency({ TcpHandshake(37, "IPv4") }) { error("Unexpected URLTest") }
        assertEquals(37, result.finalSample.ms)
        assertEquals("IPv4", result.finalSample.family)
        assertNull(result.url)
    }

    @Test fun refusalKeepsBothMeasurementsButPublishesOnlyTheVerifiedLatency() = runBlocking {
        var count = 0
        val result = measureLatency({ throw ConnectException("ECONNREFUSED") }) { count++; 331 }
        assertEquals(1, count)
        assertEquals("ECONNREFUSED", result.tcp?.error)
        assertEquals(0, result.tcp?.ms)
        assertTrue(result.tcp!!.at > 0 && result.url!!.at > 0)
        assertEquals(331, result.finalSample.ms)
        assertNull(result.finalSample.error)
    }

    @Test fun failedDnsStillAllowsCoreVerification() = runBlocking {
        val result = measureLatency({ throw UnknownHostException("DNS lookup failed") }) { 307 }
        assertEquals("DNS lookup failed", result.tcp?.error)
        assertEquals(307, result.finalSample.ms)
    }

    @Test fun dualFailureNeverDisplaysStaleLatency() = runBlocking {
        val result = measureLatency({ throw ConnectException("Connection refused") }) {
            throw SocketTimeoutException("URLTest timeout")
        }
        assertEquals(0, result.finalSample.ms)
        assertEquals("Connection refused", result.tcp?.error)
        assertEquals("URLTest timeout", result.finalSample.error)
    }

    @Test fun datagramProfilesOnlyRunUrlTestOnce() = runBlocking {
        var calls = 0
        val result = measureLatency(null) { calls++; 93 }
        assertNull(result.tcp)
        assertEquals(1, calls)
        assertEquals(93, result.finalSample.ms)
    }

    @Test fun cancellationIsNotConvertedIntoAnUnavailableResult() = runBlocking {
        var verified = false
        try {
            measureLatency({ throw CancellationException() }) { verified = true; 150 }
            fail("Cancelled probe returned a result")
        } catch (_: CancellationException) {
            assertTrue(!verified)
        }
        try {
            measureLatency({ throw ConnectException() }) {
                verified = true
                throw CancellationException()
            }
            fail("Cancelled URLTest returned a result")
        } catch (_: CancellationException) {
            assertTrue(verified)
        }
    }
}
