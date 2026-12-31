package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.bg.ChartSampling
import io.nekohasekai.sagernet.bg.proto.TrafficUpdater.TrafficLooperData
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficUpdaterTest {
    private fun batch(vararg counters: Long): ByteArray =
        ByteBuffer.allocate(counters.size * 8).apply { counters.forEach { putLong(it) } }.array()

    @Test
    fun oneReadPerDistinctTagAndInterval() {
        val proxy = TrafficLooperData("proxy")
        val alias = TrafficLooperData("proxy")
        val direct = TrafficLooperData("bypass")
        val inactive = TrafficLooperData("off", ignore = true)
        var calls = 0
        val updater = TrafficUpdater(listOf(proxy, inactive, direct, alias)) { tags ->
            assertEquals("proxy\nbypass", tags)
            if (++calls == 1) batch(1L shl 40, 32, 0, 0) else batch(50, 20, 1, 3)
        }
        updater.updateAll(1_000)
        assertEquals(0L, proxy.txRate)
        updater.updateAll(1_500)
        assertEquals(2, calls)
        assertEquals((1L shl 40) + 50, proxy.tx)
        assertEquals(proxy.tx, alias.tx)
        assertEquals(100L, alias.txRate)
        assertEquals(40L, proxy.rxRate)
        assertEquals(6L, direct.rxRate)
        assertFalse(inactive.hasTrafficDelta)
        assertEquals(-1L, inactive.lastUpdate)
    }

    @Test
    fun proxyAndDirectReturnToZeroIndependentlyBetweenBackgroundScans() {
        val proxy = TrafficLooperData("proxy")
        val direct = TrafficLooperData("bypass")
        val samples = listOf(
            batch(0, 0, 0, 0), batch(50, 20, 10, 30), batch(0, 0, 15, 40), batch(0, 0, 0, 0),
        ).iterator()
        val updater = TrafficUpdater(listOf(proxy, direct)) { samples.next() }
        val cadence = TrafficCadence(1000L)
        for (time in 0L..3000L step 1000L) {
            assertEquals(time == 0L, cadence.tick(time, true, false, true, false) { false }.full)
            updater.updateAll(time)
            if (time == 2000L) {
                assertEquals(0L, proxy.txRate + proxy.rxRate)
                assertEquals(55L, direct.txRate + direct.rxRate)
            }
        }
        assertFalse(samples.hasNext())
        assertEquals(0L, direct.txRate + direct.rxRate)
        assertEquals(70L, proxy.tx + proxy.rx)
        assertEquals(95L, direct.tx + direct.rx)
    }

    @Test
    fun switchDoesNotCreditOldNodeAndZeroIntervalKeepsBytes() {
        val old = TrafficLooperData("proxy")
        val next = TrafficLooperData("idle", ignore = true)
        val updater = TrafficUpdater(listOf(old, next)) {
            assertEquals("proxy", it)
            batch(10, 15)
        }
        updater.updateAll(100)
        old.ignore = true
        old.tag = "idle"
        next.ignore = false
        next.tag = "proxy"
        updater.rebuild()
        updater.updateAll(200)
        updater.updateAll(200)
        assertFalse(old.hasTrafficDelta)
        assertEquals(10L, old.tx)
        assertEquals(30L, next.rx)
        assertEquals(0L, next.rxRate)
    }

    @Test
    fun idleSamplingPreservesBurstsAndReactsToChartReads() {
        val sampling = ChartSampling()
        assertTrue(sampling.shouldSample(0, false, false))
        assertFalse(sampling.shouldSample(6_000, false, false))
        assertTrue(sampling.shouldSample(15_000, false, false))
        assertTrue(sampling.shouldSample(15_100, true, false))
        assertTrue(sampling.shouldSample(15_200, false, false))
        assertFalse(sampling.shouldSample(15_300, false, true))
        sampling.onRead(15_400)
        assertTrue(sampling.shouldSample(15_500, false, true))
        assertTrue(sampling.shouldSample(17_300, false, true))
        assertFalse(sampling.shouldSample(17_500, false, true))
        assertTrue(sampling.shouldSample(19_300, false, true))
    }
}
