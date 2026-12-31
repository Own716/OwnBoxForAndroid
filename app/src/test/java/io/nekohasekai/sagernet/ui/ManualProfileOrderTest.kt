package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ManualProfileOrderTest {
    @Test fun sortedViewCanBeSavedAndUndone() {
        val original = listOf(7L, 2L, 9L, 4L)
        val displayed = listOf(2L, 9L, 7L, 4L)
        val saved = manualProfileOrder(original, displayed)
        assertEquals(displayed, saved)
        assertEquals(original, manualProfileOrder(saved, original))
    }

    @Test fun hiddenAndNewNodesKeepTheirSlotsAndMissingNodesStayRemoved() {
        val current = listOf(9L, 10L, 2L, 3L, 4L, 5L)
        val displayed = listOf(5L, 7L, 4L, 9L, 2L)
        assertEquals(listOf(5L, 10L, 4L, 3L, 9L, 2L), manualProfileOrder(current, displayed))
    }

    @Test fun staleOrDuplicateIdsCannotAddNodesFromOtherGroups() {
        val current = listOf(10L, 11L, 12L)
        assertEquals(current, manualProfileOrder(current, emptyList()))
        assertEquals(listOf(12L, 11L, 10L), manualProfileOrder(current, listOf(12L, 12L, 10L, 20L)))
    }
}
