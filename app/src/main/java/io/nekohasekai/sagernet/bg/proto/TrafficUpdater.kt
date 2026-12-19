package io.nekohasekai.sagernet.bg.proto

import java.nio.ByteBuffer

class TrafficUpdater(
    private val items: List<TrafficLooperData>,
    private val queryBatch: (String) -> ByteArray,
) {

    class TrafficLooperData(
        // Don't associate proxyEntity
        var tag: String,
        var tx: Long = 0,
        var rx: Long = 0,
        var txBase: Long = 0,
        var rxBase: Long = 0,
        var txRate: Long = 0,
        var rxRate: Long = 0,
        var lastUpdate: Long = -1,
        var ignore: Boolean = false,
        var hasTrafficDelta: Boolean = false,
        var lastSavedRx: Long = 0,
        var lastSavedTx: Long = 0,
        var historyRx: Long = 0,
        var historyTx: Long = 0,
    )

    // The selector can change both tag and ignore. Rebuild only on a switch,
    // never consume a disabled counter, and fan out each reset-on-read delta once.
    private var tags = ""
    private var groups: List<List<TrafficLooperData>> = emptyList()

    init {
        rebuild()
    }

    fun rebuild() {
        val active = linkedMapOf<String, MutableList<TrafficLooperData>>()
        for (item in items) {
            item.hasTrafficDelta = false
            item.rxRate = 0
            item.txRate = 0
            if (!item.ignore) active.getOrPut(item.tag) { arrayListOf() }.add(item)
        }
        tags = active.keys.joinToString("\n")
        groups = active.values.toList()
    }

    fun updateAll(now: Long = android.os.SystemClock.elapsedRealtime()) {
        if (groups.isEmpty()) return
        val counters = ByteBuffer.wrap(queryBatch(tags))
        // QueryTrafficBatch returns two big-endian int64 values per distinct tag.
        check(counters.remaining() == groups.size * 16)
        for (group in groups) {
            val tx = counters.long
            val rx = counters.long
            val previous = group.first().lastUpdate
            val interval = now - previous
            val validInterval = previous >= 0 && interval > 0
            val txRate = if (validInterval) tx * 1000 / interval else 0L
            val rxRate = if (validInterval) rx * 1000 / interval else 0L
            for (i in group.indices) {
                val item = group[i]
                item.tx += tx
                item.rx += rx
                item.txRate = txRate
                item.rxRate = rxRate
                item.lastUpdate = now
                item.hasTrafficDelta = tx != 0L || rx != 0L
            }
        }
    }
}
