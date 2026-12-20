package io.nekohasekai.sagernet.bg.proto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficCadenceTest {
    @Test
    fun visibleNotificationsFollowSettingWithoutPollingConnectionsOnEverySample() {
        for (interval in listOf(500L, 1000L, 3000L, 10000L)) {
            for (performance in listOf(false, true)) {
                val cadence = TrafficCadence(interval)
                var reads = 0
                val runs = (0L..30_000L step interval).filter { now ->
                    val tick = cadence.tick(now, true, false, true, false) { reads++; performance }
                    assertEquals(interval, tick.delayMs)
                    tick.full
                }
                val period = maxOf(interval, if (performance) 3000L else 6000L)
                assertEquals((0L..30_000L step period).toList(), runs)
                assertEquals(runs.size, reads)
            }
        }
    }

    @Test
    fun screenOffAndInactiveNotificationKeepLongIntervalsAndWakeResumesImmediately() {
        for (performance in listOf(false, true)) {
            val cadence = TrafficCadence(1000L)
            val power = { performance }
            assertTrue(cadence.tick(0, true, false, true, false, power).full)
            assertFalse(cadence.tick(1000, true, false, true, false, power).full)
            assertTrue(cadence.tick(1100, true, false, true, true, power).full)
            assertEquals(if (performance) 60_000L else 300_000L,
                cadence.tick(1200, false, false, true, false, power).delayMs)
            assertEquals(TrafficCadence.Tick(true, 1000L),
                cadence.tick(1300, true, false, true, false, power))
            assertEquals(if (performance) 5000L else 15_000L,
                cadence.tick(1400, true, false, false, false, power).delayMs)
            assertEquals(TrafficCadence.Tick(true, 1000L),
                cadence.tick(1500, true, true, false, false) { error("foreground read") })
        }
    }
}
