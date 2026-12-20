package io.nekohasekai.sagernet.bg.proto

/** A single counter reader feeds both notifications and the slower background tasks. */
internal class TrafficCadence(private val intervalMs: Long) {
    private var nextFullAt = 0L
    private var wasLive = false

    data class Tick(val full: Boolean, val delayMs: Long)

    fun tick(
        now: Long, interactive: Boolean, foreground: Boolean, notification: Boolean,
        wake: Boolean, performance: () -> Boolean,
    ): Tick {
        val live = interactive && !foreground && notification
        val full = !live || !wasLive || wake || now >= nextFullAt
        wasLive = live
        if (live && full) nextFullAt = now + if (performance()) 3_000L else 6_000L
        val delay = when {
            !interactive -> if (performance()) 60_000L else 300_000L
            foreground || live -> intervalMs
            else -> if (performance()) 5_000L else 15_000L
        }
        return Tick(full, delay)
    }
}
