package io.nekohasekai.sagernet.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveChartTimingTest {
    @Test fun emptyAndUnchangedChartsNeedNoTimerRedraw() {
        assertFalse(needsLiveChartTick(0, 80_000, 10_000, 60_000))
        assertEquals(10_000L, liveWindowEnd(10_000, 13_500))
        assertFalse(needsLiveChartTick(10_000, 13_500, 10_000, 60_000))
        assertTrue(needsLiveChartTick(11_000, 11_500, 10_000, 60_000))
    }

    @Test fun staleWindowAdvancesThroughLastVisiblePoint() {
        assertEquals(13_501L, liveWindowEnd(10_000, 13_501))
        assertTrue(needsLiveChartTick(10_000, 13_501, 10_000, 60_000))
        assertTrue(needsLiveChartTick(10_000, 70_500, 70_000, 60_000))
        assertFalse(needsLiveChartTick(10_000, 71_000, 70_500, 60_000))
        assertTrue(needsLiveChartTick(10_000, 71_000, 70_500, 120_000))
    }
}
