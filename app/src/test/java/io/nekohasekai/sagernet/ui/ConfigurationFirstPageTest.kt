package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigurationFirstPageTest {
    @Test fun middleGroupGetsFirstFrameAndReleasesItsNeighboursOnce() {
        val gate = ConfigurationFirstPage(picker = false)
        val groups = listOf(-2L, 7L, 9L, 44L, 100L)
        fun eligible() = groups.filter { gate.startImmediately(it, 9L, false) }
        assertEquals(listOf(9L), eligible())
        assertFalse(gate.afterDraw(false))
        assertEquals(listOf(9L), eligible())
        // A successfully loaded empty list also completes the first page.
        assertTrue(gate.afterDraw(true))
        assertEquals(groups, eligible())
        assertFalse(gate.afterDraw(true))
    }

    @Test fun swipingSelectingAndRestoringNeverWaitForTheOldGroup() {
        val gate = ConfigurationFirstPage(picker = false)
        assertFalse(gate.startImmediately(7L, 5L, false))
        assertTrue(gate.startImmediately(7L, 5L, true))
        assertTrue(gate.startImmediately(7L, 7L, false))
        assertTrue(gate.startImmediately(-2L, -2L, false))
        assertTrue(gate.startImmediately(7L, null, false))
        assertFalse(gate.afterDraw(false))
        assertFalse(gate.neighboursEnabled)
    }

    @Test fun pickerAndRecreatedHomeHaveIndependentLoadState() {
        val picker = ConfigurationFirstPage(picker = true)
        assertTrue(picker.startImmediately(-2L, 1L, false))
        assertTrue(picker.startImmediately(2L, -2L, false))
        assertFalse(picker.afterDraw(true))
        val oldHome = ConfigurationFirstPage(false)
        val newHome = ConfigurationFirstPage(false)
        assertTrue(oldHome.afterDraw(true))
        assertFalse(newHome.neighboursEnabled)
    }

    @Test fun reuseRequiresSameGroupAndEveryIdInTheSameOrder() {
        val ids = listOf(9L, 8L, 30L)
        val order = requireNotNull(HomeProfileOrder.remember(2L, ids))
        fun lookup(group: Long, fresh: List<Long>) = order.matchingIds(group, fresh.size) { fresh[it] }
        assertSame(ids, lookup(2L, ids.toList()))
        assertNull(lookup(1L, ids))
        assertNull(lookup(2L, ids.reversed()))
        assertNull(lookup(2L, listOf(9L, 7L, 30L)))
        assertNull(lookup(2L, ids.dropLast(1)))
        assertNull(lookup(2L, ids + 40L))
        val visible = requireNotNull(lookup(2L, ids)).toMutableList()
        visible.clear()
        assertEquals(listOf(9L, 8L, 30L), lookup(2L, ids))
    }

    @Test fun cacheIsBoundedAndDoesNotRetainTheAllGroupsPage() {
        assertNull(HomeProfileOrder.remember(-2L, listOf(3L)))
        assertNull(HomeProfileOrder.remember(7L, emptyList()))
        val ids = (1L..5000L).toList()
        val order = requireNotNull(HomeProfileOrder.remember(7L, ids))
        assertSame(ids, order.matchingIds(7L, ids.size) { ids[it] })
        assertNull(HomeProfileOrder.remember(7L, ids + 5001L))
    }
}
