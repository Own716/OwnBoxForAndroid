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
            assertTrue(cadence.tick(0, true, false, true, false, performance = power).full)
            assertFalse(cadence.tick(1000, true, false, true, false, performance = power).full)
            assertTrue(cadence.tick(1100, true, false, true, true, performance = power).full)
            assertEquals(if (performance) 60_000L else 300_000L,
                cadence.tick(1200, false, false, true, false, performance = power).delayMs)
            assertEquals(TrafficCadence.Tick(true, 1000L),
                cadence.tick(1300, true, false, true, false, performance = power))
            assertEquals(if (performance) 5000L else 15_000L,
                cadence.tick(1400, true, false, false, false, performance = power).delayMs)
            assertEquals(TrafficCadence.Tick(true, 1000L),
                cadence.tick(1500, true, true, false, false) { error("foreground read") })
        }
    }

    @Test
    fun wakeLockOffBacksOffWhenIdleAndResetsOnTrafficOrWake() {
        val cadence = TrafficCadence(1000L)
        val normal = { false }
        // Entering live mode with active traffic uses 2s delay and 15s full interval.
        val t0 = cadence.tick(0, interactive = true, foreground = false, notification = true, wake = false, wakeLock = false, activeTraffic = true, performance = normal)
        assertEquals(TrafficCadence.Tick(full = true, delayMs = 2_000L), t0)

        // First idle tick stays at 2s (idleTicks == 1); second idle tick backs off to 5s.
        val t1 = cadence.tick(2_000, interactive = true, foreground = false, notification = true, wake = false, wakeLock = false, activeTraffic = false, performance = normal)
        assertEquals(TrafficCadence.Tick(full = false, delayMs = 2_000L), t1)
        val t2 = cadence.tick(4_000, interactive = true, foreground = false, notification = true, wake = false, wakeLock = false, activeTraffic = false, performance = normal)
        assertEquals(TrafficCadence.Tick(full = false, delayMs = 5_000L), t2)

        // Next full tick triggers at 15s, not 6s.
        assertFalse(cadence.tick(14_999, interactive = true, foreground = false, notification = true, wake = false, wakeLock = false, activeTraffic = false, performance = normal).full)
        assertTrue(cadence.tick(15_000, interactive = true, foreground = false, notification = true, wake = false, wakeLock = false, activeTraffic = false, performance = normal).full)

        // Returning traffic resets delay immediately back to 2s.
        assertEquals(2_000L,
            cadence.tick(17_000, interactive = true, foreground = false, notification = true, wake = false, wakeLock = false, activeTraffic = true, performance = normal).delayMs)

        // Wake resets idle backoff and runs full immediately.
        cadence.tick(19_000, true, false, true, false, wakeLock = false, activeTraffic = false, performance = normal)
        cadence.tick(21_000, true, false, true, false, wakeLock = false, activeTraffic = false, performance = normal)
        assertEquals(TrafficCadence.Tick(full = true, delayMs = 2_000L),
            cadence.tick(22_000, true, false, true, true, wakeLock = false, activeTraffic = false, performance = normal))

        // Non-notification interactive uses 30s; foreground always uses configured interval.
        assertEquals(30_000L,
            cadence.tick(23_000, true, false, false, false, wakeLock = false, activeTraffic = false, performance = normal).delayMs)
        assertEquals(TrafficCadence.Tick(full = true, delayMs = 1_000L),
            cadence.tick(24_000, true, true, false, false, wakeLock = false, activeTraffic = false) { error("foreground read") })

        // Screen-off remains unchanged at 300s (normal) / 60s (perf).
        assertEquals(300_000L,
            cadence.tick(25_000, false, false, true, false, wakeLock = false, activeTraffic = false, performance = normal).delayMs)

        // Performance mode floors: 1s active / 2s idle / 3s full / 5s no-notification / 60s screen-off.
        val perf = { true }
        val pCadence = TrafficCadence(1000L)
        assertEquals(TrafficCadence.Tick(full = true, delayMs = 1_000L),
            pCadence.tick(0, true, false, true, false, wakeLock = false, activeTraffic = true, performance = perf))
        assertEquals(TrafficCadence.Tick(full = false, delayMs = 1_000L),
            pCadence.tick(1_000, true, false, true, false, wakeLock = false, activeTraffic = false, performance = perf))
        assertEquals(TrafficCadence.Tick(full = false, delayMs = 2_000L),
            pCadence.tick(2_000, true, false, true, false, wakeLock = false, activeTraffic = false, performance = perf))
        assertTrue(pCadence.tick(3_000, true, false, true, false, wakeLock = false, activeTraffic = false, performance = perf).full)
        assertEquals(5_000L,
            pCadence.tick(4_000, true, false, false, false, wakeLock = false, activeTraffic = false, performance = perf).delayMs)
        assertEquals(60_000L,
            pCadence.tick(5_000, false, false, true, false, wakeLock = false, activeTraffic = false, performance = perf).delayMs)
    }
}
