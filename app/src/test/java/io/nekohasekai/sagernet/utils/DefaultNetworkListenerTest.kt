package io.nekohasekai.sagernet.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.net.Inet6Address
import java.net.InetAddress

class DefaultNetworkListenerTest {

    @Test
    fun buildAddressSignatureFiltersNoiseCollapsesIpv6PrivacyAndDetectsRealChanges() {
        val v6Addr = InetAddress.getByName("240e:940:602::100") as Inet6Address
        val expectedV6Prefix = NetworkIPv6Detector.normalizeIPv6Prefix64(v6Addr)
        assertEquals("240e:940:602:0:0:0:0:0/64", expectedV6Prefix)

        val initial = NetworkIPv6Detector.buildAddressSignature(
            listOf(
                v6Addr,
                InetAddress.getByName("fe80::1"),
                InetAddress.getByName("fd12::1"),
                InetAddress.getByName("127.0.0.1"),
                InetAddress.getByName("169.254.1.1"),
                InetAddress.getByName("224.0.0.1"),
                InetAddress.getByName("10.0.0.2"),
            )
        )
        val reorderedSameWithExtraNoise = NetworkIPv6Detector.buildAddressSignature(
            listOf(
                InetAddress.getByName("10.0.0.2"),
                InetAddress.getByName("::1"),
                InetAddress.getByName("ff02::1"),
                InetAddress.getByName("fe80::99"),
                InetAddress.getByName("240e:940:602:0:aaaa:bbbb:cccc:dddd"),
                InetAddress.getByName("240e:940:602:0:1111:2222:3333:4444"),
            )
        )
        assertEquals("10.0.0.2,$expectedV6Prefix", initial)
        assertEquals(initial, reorderedSameWithExtraNoise)

        val changedIpv6Prefix = NetworkIPv6Detector.buildAddressSignature(
            listOf(
                InetAddress.getByName("10.0.0.2"),
                InetAddress.getByName("240e:940:603::100"),
            )
        )
        assertNotEquals(initial, changedIpv6Prefix)

        val changedIpv4 = NetworkIPv6Detector.buildAddressSignature(
            listOf(
                InetAddress.getByName("10.0.0.8"),
                InetAddress.getByName("240e:940:602::100"),
            )
        )
        assertNotEquals(initial, changedIpv4)

        val changedIpv6Only = NetworkIPv6Detector.buildAddressSignature(
            listOf(
                InetAddress.getByName("10.0.0.2"),
            )
        )
        assertNotEquals(initial, changedIpv6Only)
    }

    @Test
    fun buildCapabilitySignatureTracksTransportsAndKeyCapabilitiesOnly() {
        val base = buildNetworkCapabilitySignature(
            hasWifi = true,
            hasCellular = false,
            hasEthernet = false,
            hasVpn = false,
            hasInternet = true,
            isValidated = true,
            isNotMetered = true,
            hasCaptivePortal = false,
        )
        val same = buildNetworkCapabilitySignature(
            hasWifi = true,
            hasCellular = false,
            hasEthernet = false,
            hasVpn = false,
            hasInternet = true,
            isValidated = true,
            isNotMetered = true,
            hasCaptivePortal = false,
        )
        assertEquals(base, same)

        assertNotEquals(base, buildNetworkCapabilitySignature(false, false, false, false, true, true, true, false))
        assertNotEquals(base, buildNetworkCapabilitySignature(true, true, false, false, true, true, true, false))
        assertNotEquals(base, buildNetworkCapabilitySignature(true, false, true, false, true, true, true, false))
        assertNotEquals(base, buildNetworkCapabilitySignature(true, false, false, true, true, true, true, false))
        assertNotEquals(base, buildNetworkCapabilitySignature(true, false, false, false, false, true, true, false))
        assertNotEquals(base, buildNetworkCapabilitySignature(true, false, false, false, true, false, true, false))
        assertNotEquals(base, buildNetworkCapabilitySignature(true, false, false, false, true, true, false, false))
        assertNotEquals(base, buildNetworkCapabilitySignature(true, false, false, false, true, true, true, true))
    }
}
