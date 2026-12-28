package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.database.ProxyEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualTestTargetsTest {
    private fun node(id: Long, type: Int = ProxyEntity.TYPE_ANYTLS) =
        ProxyEntity(id = id, groupId = 10L, type = type)

    private fun strategy(id: Long) = node(id, ProxyEntity.TYPE_BALANCER)

    @Test fun fourStrategiesHaveNoWorkForEitherLatencyModeOrSpeed() {
        val rows = (1L..4L).map(::strategy)
        for (tcp in listOf(false, true)) {
            val selection = manualTestTargets(rows, null, tcp)
            assertTrue(selection.onlyStrategies)
            assertTrue(selection.profiles.isEmpty())
            assertEquals(4, selection.strategies)
            assertEquals(0, selection.unsupportedTcp)
            assertEquals(0, selection.total)
        }
    }

    @Test fun selectionAndRetriesAreAppliedBeforeClassifyingTheProfiles() {
        val rows = listOf(strategy(1), node(2), strategy(3), node(4))
        val groups = manualTestTargets(rows, setOf(1L, 3L, 99L))
        assertTrue(groups.onlyStrategies)
        assertEquals(2, groups.strategies)
        val retry = manualTestTargets(rows, setOf(4L))
        assertEquals(listOf(4L), retry.profiles.map { it.id })
        assertEquals(0, retry.strategies)
        assertFalse(manualTestTargets(rows, setOf(99L)).onlyStrategies)
        assertFalse(manualTestTargets(emptyList(), null).onlyStrategies)
    }

    @Test fun ordinaryNodesKeepOrderAndProtocolRulesAndGroupsKeepStoredState() {
        val old = strategy(10).apply { status = 3; error = "timeout" }
        val udp = node(2, ProxyEntity.TYPE_TUIC)
        val chain = node(3, ProxyEntity.TYPE_CHAIN)
        val rows = listOf(node(4), old, udp, chain, strategy(20), node(1))
        val url = manualTestTargets(rows, null)
        assertEquals(listOf(4L, 2L, 3L, 1L), url.profiles.map { it.id })
        assertEquals(2, url.strategies)
        assertEquals(0, url.unsupportedTcp)
        assertSame(udp, url.profiles[1])
        val tcp = manualTestTargets(rows, null, tcp = true)
        assertEquals(listOf(4L, 1L), tcp.profiles.map { it.id })
        assertEquals(2, tcp.strategies)
        assertEquals(2, tcp.unsupportedTcp)
        assertEquals(4, tcp.total)
        assertEquals(3, old.status)
        assertEquals("timeout", old.error)
        assertFalse(old.supportsManualTest)
        assertFalse(manualTestTargets(listOf(old, udp), null, tcp = true).onlyStrategies)
    }

    @Test fun strategySkipsDoNotEnterProgressFailuresOrRanking() {
        val selection = manualTestTargets(listOf(node(1), strategy(2), node(3), strategy(4), node(5)), null, true)
        val batch = LatencyBatch().apply {
            total = selection.total
            strategySkipped = selection.strategies
            skipUnsupportedTcp(selection.unsupportedTcp)
        }
        assertEquals(3, batch.total)
        assertEquals(0, batch.finished)
        assertNull(batch.median())
        batch.record(1L, "A", 68)
        batch.record(3L, "B", 38)
        assertTrue(batch.waitingForLast)
        batch.fail(5L, LatencyBatch.Failure.TIMEOUT)
        assertEquals(batch.total, batch.finished)
        assertEquals(2, batch.success)
        assertEquals(2, batch.strategySkipped)
        assertEquals(0, batch.skipped)
        assertEquals(setOf(5L), batch.failures)
        assertEquals(listOf(3L, 1L), batch.fastest.map { it.id })
        assertEquals(53, batch.median())
    }

    @Test fun ordinaryOnlyBatchWithManyNodesRetainsEveryTarget() {
        val rows = (1L..1000L).map { node(it) }
        for (tcp in listOf(false, true)) {
            val targets = manualTestTargets(rows, null, tcp)
            assertEquals(rows.size, targets.total)
            assertEquals(0, targets.strategies)
            assertEquals(0, targets.unsupportedTcp)
            assertTrue(rows.indices.all { targets.profiles[it] === rows[it] })
        }
    }
}
