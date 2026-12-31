package io.nekohasekai.sagernet.bg.proto

/** A single counter reader feeds both notifications and the slower background tasks. */
internal class TrafficCadence(private val intervalMs: Long) {
    private var nextFullAt = 0L
    private var wasLive = false
    private var idleTicks = 0
    private var cachedPerf = false

    data class Tick(val full: Boolean, val delayMs: Long)

    fun tick(
        now: Long,
        interactive: Boolean,
        foreground: Boolean,
        notification: Boolean,
        wake: Boolean,
        wakeLock: Boolean = true,
        activeTraffic: Boolean = true,
        performance: () -> Boolean,
    ): Tick {
        val live = interactive && !foreground && notification
        val full = !live || !wasLive || wake || now >= nextFullAt
        val perf = when {
            foreground -> false
            full -> performance().also { cachedPerf = it }
            else -> cachedPerf
        }
        val justEnteredLive = live && !wasLive
        wasLive = live

        idleTicks = when {
            !live || wake || justEnteredLive || activeTraffic -> 0
            else -> (idleTicks + 1).coerceAtMost(100)
        }

        if (live && full) {
            nextFullAt = now + when {
                perf -> 3_000L
                wakeLock -> 6_000L
                else -> 15_000L
            }
        }
        val delay = when {
            !interactive -> if (perf) 60_000L else 300_000L
            foreground -> intervalMs
            live && wakeLock -> intervalMs
            live -> {
                if (idleTicks >= 2) {
                    if (perf) maxOf(intervalMs, 2_000L) else maxOf(intervalMs, 5_000L)
                } else {
                    if (perf) intervalMs else maxOf(intervalMs, 2_000L)
                }
            }
            else -> when {
                perf -> 5_000L
                wakeLock -> 15_000L
                else -> 30_000L
            }
        }
        return Tick(full, delay)
    }
}
