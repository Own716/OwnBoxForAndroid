package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveLatencyOrderTest {
    private val run = LiveLatencyOrder()
    private val nodes = listOf(5L, 4L, 3L, 2L, 1L)

    @Test
    fun fasterResultsMoveAheadBeforeTestCompletes() {
        run.record(3, 1, 70)
        val first = LiveLatencyOrder.sorted(nodes, run.snapshot())
        assertEquals(listOf(3L, 5L, 4L, 2L, 1L), first)
        run.record(2, 1, 25)
        run.record(4, 1, 80)
        assertEquals(listOf(2L, 3L, 4L, 5L, 1L), LiveLatencyOrder.sorted(first, run.snapshot()))
    }

    @Test
    fun failedProbesWithOldPingsAndInvalidResultsStayBehindPendingNodes() {
        run.record(5, 3, 1)
        run.record(4, 2, 10)
        run.record(2, 1, 0)
        run.record(1, 1, 140)
        assertEquals(listOf(1L, 3L, 5L, 4L, 2L), LiveLatencyOrder.sorted(nodes, run.snapshot()))
    }

    @Test
    fun filteredRowsAndEqualDelaysKeepStableOrder() {
        run.record(1, 1, 1)
        run.record(2, 1, 10)
        run.record(3, 1, 10)
        run.record(999, 1, 1)
        assertEquals(listOf(3L, 2L, 5L), LiveLatencyOrder.sorted(listOf(5L, 3L, 2L), run.snapshot()))
    }

    @Test
    fun restartedTestAndInFlightSnapshotsAreIndependent() {
        run.record(3, 1, 90)
        val first = run.snapshot()
        run.record(3, 3, 90)
        assertEquals(3L, LiveLatencyOrder.sorted(nodes, first).first())
        assertEquals(3L, LiveLatencyOrder.sorted(nodes, run.snapshot()).last())
        assertEquals(nodes, LiveLatencyOrder.sorted(nodes, LiveLatencyOrder().snapshot()))
    }
}
