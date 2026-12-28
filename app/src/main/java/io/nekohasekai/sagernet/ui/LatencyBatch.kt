package io.nekohasekai.sagernet.ui

/** Main-thread summary of just this batch. Never mix in stale node results. */
internal class LatencyBatch(val startedAt: Long = 0L) {
    enum class Failure { TIMEOUT, DNS, REFUSED, OTHER }

    var total = 0
    var complete = false
    var finishedAt = 0L
    var success = 0
        private set
    // Strategy groups never enter the test queue or its progress denominator.
    var strategySkipped = 0
    var tcpUnsupported = 0
        private set
    var skipped = 0
        private set

    fun elapsedSeconds(now: Long): Long {
        val end = if (complete && finishedAt > 0L) finishedAt else now
        return ((end - startedAt).coerceAtLeast(0L)) / 1000L
    }
    val failures = linkedSetOf<Long>()
    val causes = IntArray(Failure.entries.size)
    val buckets = IntArray(10)
    private val times = mutableListOf<Int>()
    val finished get() = success + failures.size + skipped
    val waitingForLast get() = !complete && total > 0 && total - finished == 1
    val fastest = mutableListOf<Hit>()
    data class Hit(val id: Long, val name: String, val ms: Int)

    fun record(id: Long, name: String, ms: Int) {
        success++
        times.add(ms)
        val i = limits.indexOfFirst { ms <= it }
        buckets[i]++
        val pos = fastest.indexOfFirst { it.ms > ms }.let { if (it < 0) fastest.size else it }
        if (pos < 3) {
            fastest.add(pos, Hit(id, name, ms))
            if (fastest.size > 3) fastest.removeAt(3)
        }
    }

    fun fail(id: Long, failure: Failure) {
        if (failures.add(id)) causes[failure.ordinal]++
    }

    fun skip() { skipped++ }

    fun skipUnsupportedTcp(count: Int) {
        tcpUnsupported += count
        skipped += count
    }

    fun median(): Int? {
        if (times.isEmpty()) return null
        val sorted = times.sorted()
        return ((sorted[(success - 1) / 2].toLong() + sorted[success / 2] + 1) / 2).toInt()
    }

    companion object {
        val limits = intArrayOf(50, 100, 150, 200, 250, 300, 500, 1000, 2000, Int.MAX_VALUE)

        fun classify(error: Throwable): Failure {
            val message = error.message.orEmpty().lowercase()
            return when {
                error is java.net.UnknownHostException || "no such host" in message ||
                    "dns lookup" in message -> Failure.DNS
                error is java.net.SocketTimeoutException || error is java.util.concurrent.TimeoutException ||
                    "timeout" in message || "timed out" in message || "deadline exceeded" in message -> Failure.TIMEOUT
                "refused" in message || "econnrefused" in message -> Failure.REFUSED
                else -> Failure.OTHER
            }
        }
    }
}
