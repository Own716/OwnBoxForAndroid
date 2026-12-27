package io.nekohasekai.sagernet.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProfileCardMetricsTest {
    @Test
    fun byteTotalsKeepBothCountersAndClearTogether() {
        fun totals(tx: Long, rx: Long) = ProfileCardMetrics.traffic(tx, rx) { "$it B" }
        assertEquals("↑71 B  ↓210 B", totals(71, 210))
        assertEquals("↑0 B  ↓9 B", totals(0, 9))
        assertEquals("↑8 B  ↓0 B", totals(8, 0))
        assertNull(totals(0, 0))
    }

    @Test
    fun onlyMeasuredDirectionsAppearInRates() {
        assertEquals("↑35.6 ↓146.4 Mbps", ProfileCardMetrics.rates(35_600_000, 146_400_000))
        assertEquals("↑1.0 Mbps", ProfileCardMetrics.rates(1_000_000, 0))
        assertEquals("↓42.0 Mbps", ProfileCardMetrics.rates(0, 42_000_000))
        assertNull(ProfileCardMetrics.rates(0, 0))
    }
}
