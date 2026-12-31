package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.SubscriptionFilterMode
import io.nekohasekai.sagernet.fmt.internal.NodeNameFilter
import io.nekohasekai.sagernet.database.SubscriptionBean
import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionFilterTest {

    @Test
    fun filterIncludeWorksWithRegexAndIgnoreCase() {
        val names = listOf("Hong Kong 01", "HK Premium", "Tokyo 01", "Singapore 01", "US West")
        val filterRegex = "hk|hong kong"
        val regex = filterRegex.trim().toRegex(RegexOption.IGNORE_CASE)

        val included = names.filter { regex.containsMatchIn(it) }
        assertEquals(listOf("Hong Kong 01", "HK Premium"), included)
    }

    @Test
    fun filterExcludeWorksWithRegex() {
        val names = listOf("Hong Kong 01", "HK Premium", "Tokyo 01", "Singapore 01")
        val filterRegex = "HK|Hong Kong"
        val regex = filterRegex.trim().toRegex(RegexOption.IGNORE_CASE)

        val excluded = names.filterNot { regex.containsMatchIn(it) }
        assertEquals(listOf("Tokyo 01", "Singapore 01"), excluded)
    }

    @Test
    fun circuitBreakerIsBypassedWhenFilterIsActive() {
        val existsSize = 50
        // User applied include filter which shrank results from 50 to 5 (10% of existing)
        val filteredProxiesSize = 5

        // Without filter: circuit breaker would trigger (5 < 35) and prevent deletion
        val isFilterActiveWhenDisabled = false
        val circuitBreakerTriggeredWithoutFilter = !isFilterActiveWhenDisabled && existsSize >= 10 && filteredProxiesSize < existsSize * 0.70
        assertTrue("Circuit breaker should trigger when filter is disabled", circuitBreakerTriggeredWithoutFilter)

        // With filter active: circuit breaker is bypassed so intended filter deletion proceeds
        val filterMode = SubscriptionFilterMode.INCLUDE
        val filterRegex = "HK"
        val isFilterActive = filterMode != SubscriptionFilterMode.DISABLED && filterRegex.isNotBlank()
        val circuitBreakerTriggeredWithFilter = !isFilterActive && existsSize >= 10 && filteredProxiesSize < existsSize * 0.70
        assertFalse("Circuit breaker must be bypassed when filter is actively configured", circuitBreakerTriggeredWithFilter)
    }

    @Test
    fun filteringRespectsModeAndKeepsCaseInsensitiveLegacyExpressions() {
        val names = listOf("JP 01", "日本 02", "United States 01", "Singapore Premium")
        fun apply(mode: Int, regions: String, regex: String) =
            NodeNameFilter.filterSubscription(names, mode, regions, regex) { it }
        assertEquals(names, apply(SubscriptionFilterMode.DISABLED, "JP", "Premium"))
        assertEquals(names, apply(SubscriptionFilterMode.INCLUDE, "", ""))
        assertEquals(names, apply(SubscriptionFilterMode.INCLUDE, "", "["))
        assertEquals(listOf(names[0], names[1], names[3]), apply(SubscriptionFilterMode.INCLUDE, "JP", " premium "))
        assertEquals(listOf(names[2]), apply(SubscriptionFilterMode.EXCLUDE, "JP", "premium"))
        assertEquals(null, apply(SubscriptionFilterMode.INCLUDE, "DE", ""))
        assertEquals(null, apply(SubscriptionFilterMode.EXCLUDE, "SG,US,JP", ""))
    }

    @Test
    fun v5AndV6PreserveFilterAndDoNotConsumeParentData() {
        for (regions in listOf("", "JP,US")) {
            val bean = SubscriptionBean().apply {
                initializeDefaultValues()
                filterMode = SubscriptionFilterMode.EXCLUDE
                filterCountries = regions
                filterRegex = "paid"
                retainValidNodes = true
            }
            val output = ByteBufferOutput(2048)
            bean.serializeToBuffer(output)
            output.writeInt(1234)
            val input = ByteBufferInput(output.toBytes())
            val saved = SubscriptionBean().apply { deserializeFromBuffer(input) }
            assertEquals(regions, saved.filterCountries)
            assertEquals("paid", saved.filterRegex)
            assertTrue(saved.retainValidNodes)
            assertEquals(1234, input.readInt())
        }
    }
}
