package moe.matsuri.nb4a

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeInterfaceCacheTest {
    @Test fun cachedEntryCreatesIndependentStringIteratorsEveryTime() {
        val entry = CachedInterfaceEntry(
            name = "wlan0",
            dnsServers = listOf("1.1.1.1", "8.8.8.8"),
            type = 1,
            index = 12,
            mtu = 1500,
            addresses = listOf("192.168.1.2/24", "2001:db8::2/64"),
            flags = 3,
            metered = false,
        )

        val firstDnsIt = entry.createDnsIterator()
        val firstAddrIt = entry.createAddressesIterator()
        val firstDns = buildList {
            while (firstDnsIt.hasNext()) add(firstDnsIt.next())
        }
        val firstAddrs = buildList {
            while (firstAddrIt.hasNext()) add(firstAddrIt.next())
        }
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), firstDns)
        assertEquals(listOf("192.168.1.2/24", "2001:db8::2/64"), firstAddrs)
        assertFalse(firstDnsIt.hasNext())
        assertFalse(firstAddrIt.hasNext())

        val secondDnsIt = entry.createDnsIterator()
        val secondAddrIt = entry.createAddressesIterator()
        assertTrue(secondDnsIt.hasNext())
        assertTrue(secondAddrIt.hasNext())
        val secondDns = buildList {
            while (secondDnsIt.hasNext()) add(secondDnsIt.next())
        }
        val secondAddrs = buildList {
            while (secondAddrIt.hasNext()) add(secondAddrIt.next())
        }
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), secondDns)
        assertEquals(listOf("192.168.1.2/24", "2001:db8::2/64"), secondAddrs)
    }
}
