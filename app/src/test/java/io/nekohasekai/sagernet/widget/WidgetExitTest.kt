package io.nekohasekai.sagernet.widget

import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetExitTest {
    private val state = WidgetExitState()
    private val sample = WidgetExit(10, 11, 100, "🇭🇰", "192.0.2.8", "192.0.*.*")

    @Test
    fun masksOrClearsAddressOnPrivacyChange() {
        assertEquals("🇭🇰 192.0.2.8", state.resolve(sample, 10, 11, true, true, false))
        assertEquals("🇭🇰 192.0.*.*", state.resolve(null, 10, 11, true, true, true))
        assertEquals("", state.resolve(null, 10, 11, true, false, false))
        assertEquals("", state.resolve(null, 10, 11, true, true, false))
    }

    @Test
    fun discardsOldStrategyLeafAndDisconnectedSession() {
        state.resolve(sample, 10, 11, true, true, false)
        assertEquals("", state.resolve(sample, 10, 12, true, true, false))
        assertEquals("", state.resolve(sample, 20, 11, true, true, false))
        assertEquals("", state.resolve(sample, 10, 11, false, true, false))
        assertEquals("", state.resolve(null, 10, 11, true, true, false))
        state.clear(110)
        assertEquals("", state.resolve(sample, 10, 11, true, true, false))
    }

    @Test
    fun lateDeliveryDoesNotReplaceNewAddress() {
        val newer = sample.copy(timestamp = 120, address = "2001:db8::1", masked = "2001:db8:****:****")
        state.resolve(newer, 10, 11, true, true, false)
        assertEquals("🇭🇰 2001:db8::1", state.resolve(sample, 10, 11, true, true, false))
        assertEquals("🇭🇰 2001:db8:****:****", state.resolve(null, 10, 11, true, true, true))
    }

    @Test
    fun singleNodeWithoutSeparateLeaf() {
        assertEquals("🇭🇰 192.0.2.8", state.resolve(sample.copy(outboundId = 10), 10, 0, true, true, false))
    }
}
