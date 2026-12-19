package io.nekohasekai.sagernet.ui

import org.junit.Assert.*
import org.junit.Test

class LatencyBatchTest {
    @Test fun countsAndRanksOnlyCurrentResults() {
        val batch = LatencyBatch()
        batch.total = 8
        listOf(300, 100, 101, 301, 100).forEachIndexed { i, ms ->
            batch.record(i.toLong(), "Node $i", ms)
        }
        batch.fail(8, LatencyBatch.Failure.TIMEOUT)
        batch.fail(9, LatencyBatch.Failure.REFUSED)
        batch.skip()
        assertEquals(8, batch.finished)
        assertEquals(101, batch.median())
        assertEquals(listOf(1L, 4L, 2L), batch.fastest.map { it.id })
        assertArrayEquals(intArrayOf(0, 2, 1, 0, 0, 1, 1, 0, 0, 0), batch.buckets)
        assertEquals(setOf(8L, 9L), batch.failures)
        assertEquals(1, batch.skipped)
        assertEquals(5, batch.success)
    }

    @Test fun noFastestOrMedianWhenEverythingFailed() {
        val batch = LatencyBatch()
        batch.fail(4, LatencyBatch.Failure.DNS)
        assertEquals(setOf(4L), batch.failures)
        assertNull(batch.median())
        assertTrue(batch.fastest.isEmpty())
    }

    @Test fun failureCategoriesDoNotTreatEveryErrorAsTimeout() {
        assertEquals(LatencyBatch.Failure.TIMEOUT, LatencyBatch.classify(java.net.SocketTimeoutException()))
        assertEquals(LatencyBatch.Failure.DNS, LatencyBatch.classify(java.net.UnknownHostException()))
        assertEquals(LatencyBatch.Failure.REFUSED, LatencyBatch.classify(java.net.ConnectException("ECONNREFUSED")))
        assertEquals(LatencyBatch.Failure.OTHER, LatencyBatch.classify(Exception("TLS error")))
    }
}
