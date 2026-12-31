package io.nekohasekai.sagernet.fmt.internal

import io.nekohasekai.sagernet.SubscriptionFilterMode

/** A region and a name expression are independent ways to match the same node. */
internal class NodeNameFilter(
    private val countries: Set<String>,
    expression: String,
    ignoreCase: Boolean = false,
) {
    private val regex = if (expression.isBlank()) null else runCatching {
        if (ignoreCase) Regex(expression, RegexOption.IGNORE_CASE) else Regex(expression)
    }.getOrNull()
    val invalidRegex = expression.isNotBlank() && regex == null
    val active = countries.isNotEmpty() || regex != null

    fun matches(name: String, country: String? = null): Boolean =
        (countries.isNotEmpty() && (country ?: BalancerCountries.identify(name)) in countries) ||
            regex?.containsMatchIn(name) == true

    companion object {
        /** An empty result from an active rule must never become a delete-all update. */
        fun <T> filterSubscription(
            nodes: List<T>,
            mode: Int,
            saved: String?,
            expression: String?,
            name: (T) -> String,
        ): List<T>? {
            if (mode != SubscriptionFilterMode.INCLUDE && mode != SubscriptionFilterMode.EXCLUDE) return nodes
            val regions = BalancerCountries.parse(saved)
            val rule = NodeNameFilter(regions, expression.orEmpty().trim(), ignoreCase = true)
            // Legacy malformed expressions were ignored. Do not reinterpret them as match-all.
            if (!rule.active) return nodes
            val keepMatches = mode == SubscriptionFilterMode.INCLUDE
            val remaining = nodes.filter { rule.matches(name(it)) == keepMatches }
            return if (nodes.isNotEmpty() && remaining.isEmpty()) null else remaining
        }
    }
}
