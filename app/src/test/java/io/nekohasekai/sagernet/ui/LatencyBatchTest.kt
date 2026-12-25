package io.nekohasekai.sagernet.ui

import org.junit.Assert.*
import org.junit.Test

class LatencyBatchTest {
    @Test fun waitForOneRemainingEndsOnTimeoutOrSkip() {
        val batch = LatencyBatch()
        assertFalse(batch.waitingForLast)
        batch.total = 9
        repeat(7) { batch.record(it.toLong(), "Node $it", 30 + it) }
        assertFalse(batch.waitingForLast)
        batch.skip()
        assertTrue(batch.waitingForLast)
        batch.fail(9, LatencyBatch.Failure.TIMEOUT)
        assertFalse(batch.waitingForLast)
        assertEquals(9, batch.finished)
        assertEquals(1, batch.causes[LatencyBatch.Failure.TIMEOUT.ordinal])
        assertEquals(3, batch.fastest.size)
        val retry = LatencyBatch().apply { total = 1 }
        assertTrue(retry.waitingForLast)
        retry.skip()
        assertFalse(retry.waitingForLast)
    }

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

    @Test fun elapsedSecondsFreezesOnComplete() {
        val batch = LatencyBatch(startedAt = 10_000L)
        assertEquals(0L, batch.elapsedSeconds(9_500L))
        assertEquals(4L, batch.elapsedSeconds(14_900L))
        batch.finishedAt = 17_200L
        batch.complete = true
        assertEquals(7L, batch.elapsedSeconds(99_000L))
    }
}
