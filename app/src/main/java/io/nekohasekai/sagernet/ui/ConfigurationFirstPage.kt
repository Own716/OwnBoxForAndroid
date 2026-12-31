package io.nekohasekai.sagernet.ui

/** Only the initial, idle home pager defers neighbours. A picker never waits. */
internal class ConfigurationFirstPage(picker: Boolean) {
    var neighboursEnabled = picker
        private set

    fun startImmediately(page: Long, current: Long?, moving: Boolean): Boolean =
        neighboursEnabled || current == null || page == current || moving

    fun afterDraw(currentListLoaded: Boolean): Boolean {
        if (neighboursEnabled || !currentListLoaded) return false
        neighboursEnabled = true
        return true
    }
}

/** Keep only the previous group's ordered IDs for the lifetime of the activity. */
internal class HomeProfileOrder private constructor(
    internal val groupId: Long,
    internal val ids: List<Long>,
) {
    // Check the freshly filtered and sorted rows, even if the count is unchanged.
    internal inline fun matchingIds(group: Long, count: Int, idAt: (Int) -> Long): List<Long>? {
        if (groupId != group || ids.size != count) return null
        for (i in ids.indices) if (ids[i] != idAt(i)) return null
        return ids
    }

    companion object {
        // Only store a read-only list. Each adapter mutates its own copies.
        fun remember(groupId: Long, ids: List<Long>): HomeProfileOrder? =
            if (groupId > 0L && ids.size in 1..5000) HomeProfileOrder(groupId, ids) else null
    }
}
