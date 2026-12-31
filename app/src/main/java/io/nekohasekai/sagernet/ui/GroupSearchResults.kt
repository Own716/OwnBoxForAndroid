package io.nekohasekai.sagernet.ui

/** One instance per pager page, including pages loaded while a search is active. */
internal class GroupSearchResults(private val onChanged: (previousQuery: String, count: Int) -> Unit) {
    // The backing list already respects this group's order and hidden-node settings.
    val availableIds = mutableListOf<Long>()
    var visibleIds = mutableListOf<Long>()
    var appliedQuery = ""
        private set
    var revision = 0L
        private set

    fun show(query: String, matches: List<Long>) {
        val previous = appliedQuery
        revision++
        appliedQuery = query
        visibleIds.clear()
        visibleIds.addAll(matches)
        onChanged(previous, visibleIds.size)
    }

    // A reload may finish while a worker is matching an older snapshot of the same query.
    fun showIfUnchanged(snapshot: Long, query: String, matches: List<Long>) {
        if (revision == snapshot) show(query, matches)
    }

    fun syncHomeQuery(query: String, filter: (String) -> Unit) {
        if (query == appliedQuery) return
        if (query.isBlank()) {
            if (appliedQuery.isNotBlank()) show("", availableIds)
        } else {
            filter(query)
        }
    }
}
