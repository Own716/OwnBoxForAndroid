package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LatencySkipTest {
    @Test fun skippedProfilesDoNotAffectFastestOrFailureCounts() {
        val batch = LatencyBatch()
        batch.total = 4
        batch.skipUnsupportedTcp(2)
        batch.skip()
        batch.record(10L, "Test", 110)
        assertEquals(4, batch.finished)
        assertEquals(3, batch.skipped)
        assertEquals(2, batch.tcpUnsupported)
        assertTrue(batch.failures.isEmpty())
        assertEquals(110, batch.median())
    }
}
