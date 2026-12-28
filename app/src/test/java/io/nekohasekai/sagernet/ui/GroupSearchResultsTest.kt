package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.fmt.internal.NodeSearchMatcher
import org.junit.Assert.assertEquals
import org.junit.Test

class GroupSearchResultsTest {
    private class Page(vararg entries: Pair<Long, String>) {
        val counts = mutableListOf<Int>()
        private val names = entries.toMap()
        val results = GroupSearchResults { _, count -> counts.add(count) }

        init {
            results.availableIds.addAll(names.keys)
            reload("")
        }

        fun reload(query: String) {
            val matches = results.availableIds.filter { NodeSearchMatcher.matchesAllTokens(names[it], query) }
            results.show(query, matches)
        }

        fun sync(query: String) = results.syncHomeQuery(query, ::reload)
    }

    @Test
    fun clearRestoresCurrentAndPreloadedPagesAndRefreshesCountsImmediately() {
        val current = Page(1L to "香港 01", 2L to "日本")
        val adjacent = Page(3L to "美国", 4L to "新加坡")
        val preloaded = Page(5L to "日本 01", 6L to "日本 02")
        val untouched = Page(7L to "其他")
        current.sync("香港")
        adjacent.sync("香港")
        preloaded.reload("香港")
        assertEquals(listOf(1L), current.results.visibleIds)
        assertEquals(emptyList<Long>(), adjacent.results.visibleIds)
        assertEquals(emptyList<Long>(), preloaded.results.visibleIds)

        for (page in listOf(current, adjacent, preloaded, untouched)) {
            page.sync("")
            page.sync("") // returning to the tab must not reset it twice
            assertEquals("", page.results.appliedQuery)
            assertEquals(page.results.availableIds, page.results.visibleIds)
        }
        assertEquals(listOf(2, 1, 2), current.counts)
        assertEquals(listOf(2, 0, 2), adjacent.counts)
        assertEquals(listOf(2, 0, 2), preloaded.counts)
        assertEquals(listOf(1), untouched.counts)
    }

    @Test
    fun switchingQueryAndClearingWhitespaceUsesLatestVisibleOrderOnly() {
        val page = Page(1L to "香港", 2L to "日本", 3L to "日本 02")
        page.sync("香港")
        page.sync("日本")
        assertEquals(listOf(2L, 3L), page.results.visibleIds)
        // The backing list is refreshed after sorting and applying the hidden-node preference.
        page.results.availableIds.apply {
            clear()
            addAll(listOf(3L, 1L))
        }
        page.reload("日本")
        page.sync("  ")
        assertEquals(listOf(3L, 1L), page.results.visibleIds)
        assertEquals(listOf(3, 1, 2, 1, 2), page.counts)
    }

    @Test
    fun staleWorkerCannotOverwriteClearOrReloadEvenForTheSameKeyword() {
        val page = Page(10L to "香港", 11L to "日本")
        val state = page.results
        state.showIfUnchanged(state.revision, "香港", listOf(10L))
        val beforeClear = state.revision
        page.sync("")
        state.showIfUnchanged(beforeClear, "香港", emptyList())
        assertEquals(listOf(10L, 11L), state.visibleIds)
        page.sync("香港")
        val beforeReload = state.revision
        state.availableIds.remove(10L)
        page.reload("香港")
        state.showIfUnchanged(beforeReload, "香港", listOf(10L))
        assertEquals(emptyList<Long>(), state.visibleIds)
        assertEquals(listOf(2, 1, 2, 1, 0), page.counts)
    }

    @Test
    fun clearingAnEmptyPageResetsItsNoMatchMessageWithoutChangingCount() {
        val page = Page()
        page.sync("香港")
        page.sync("")
        assertEquals("", page.results.appliedQuery)
        assertEquals(listOf(0, 0, 0), page.counts)
    }

    @Test
    fun repeatedTabVisitsDoNotRefilterOrResetLargeLists() {
        val counts = mutableListOf<Int>()
        val page = GroupSearchResults { _, count -> counts.add(count) }
        page.availableIds.addAll(10_000L downTo 1L)
        page.show("香港", listOf(42L))
        page.syncHomeQuery("") { error("Clearing must reuse the available IDs") }
        repeat(10) {
            page.syncHomeQuery("") { error("An unfiltered tab does not need matching") }
        }
        assertEquals(page.availableIds, page.visibleIds)
        assertEquals(listOf(1, 10_000), counts)
    }
}
