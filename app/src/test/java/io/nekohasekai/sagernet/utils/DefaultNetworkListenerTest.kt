package io.nekohasekai.sagernet.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.net.InetAddress

class DefaultNetworkListenerTest {

    @Test
    fun buildAddressSignatureFiltersNoiseIsOrderIndependentAndDetectsIpChanges() {
        val v6Addr = InetAddress.getByName("240e:940:602::100")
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
                InetAddress.getByName("240e:940:602::100"),
            )
        )
        assertEquals("10.0.0.2,${v6Addr.hostAddress}", initial)
        assertEquals(initial, reorderedSameWithExtraNoise)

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
}
