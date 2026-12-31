package io.nekohasekai.sagernet.ui

/** Only reorder the slots occupied by the displayed nodes. A subscription can change during a drag. */
internal fun manualProfileOrder(current: List<Long>, displayed: List<Long>): List<Long> {
    val existing = current.toHashSet()
    val requested = displayed.filterTo(linkedSetOf()) { it in existing }
    val next = requested.iterator()
    return current.map { if (it in requested) next.next() else it }
}
