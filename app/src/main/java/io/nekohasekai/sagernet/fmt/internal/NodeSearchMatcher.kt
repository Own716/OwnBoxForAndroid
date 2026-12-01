package io.nekohasekai.sagernet.fmt.internal

import io.nekohasekai.sagernet.database.ProxyEntity

/**
 * Literal case-insensitive whitespace-tokenized matcher for node and group search bars.
 */
object NodeSearchMatcher {

    private val WHITESPACE_REGEX = Regex("\\s+")

    /**
     * Splits a raw user query into non-empty search tokens separated by whitespace.
     */
    fun tokenizeQuery(query: String): List<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        return trimmed.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
    }

    /**
     * Returns true when [text] contains every token in [query] using case-insensitive substring match.
     * Deliberately avoids fuzzy/synonym/alias expansion so search returns only what was queried.
     */
    fun matchesAllTokens(text: String?, query: String): Boolean {
        val tokens = tokenizeQuery(query)
        if (tokens.isEmpty()) return true
        val target = text.orEmpty()
        if (target.isEmpty()) return false
        return tokens.all { token -> target.contains(token, ignoreCase = true) }
    }

    /**
     * Checks whether a [ProxyEntity] matches the given search filter and availability toggle.
     * When [nameOnly] is true, only the display name is searched so hidden addresses cannot leak unrelated nodes.
     */
    fun matchesProfileSearch(
        entity: ProxyEntity,
        query: String,
        nameOnly: Boolean,
        hideUnavailable: Boolean = false,
    ): Boolean {
        if (hideUnavailable && (entity.status == 2 || entity.status == 3)) {
            return false
        }
        val tokens = tokenizeQuery(query)
        if (tokens.isEmpty()) return true
        val name = entity.displayName().orEmpty()
        if (nameOnly) {
            return tokens.all { token -> name.contains(token, ignoreCase = true) }
        }
        val type = entity.displayType().orEmpty()
        val address = entity.displayAddress().orEmpty()
        return tokens.all { token ->
            name.contains(token, ignoreCase = true) ||
                type.contains(token, ignoreCase = true) ||
                address.contains(token, ignoreCase = true)
        }
    }

    /**
     * Matches a group card when either [groupName] or any member name in [memberNames] satisfies [query].
     */
    fun matchesGroupSearch(
        groupName: String,
        memberNames: Collection<String>,
        query: String,
    ): Boolean {
        if (tokenizeQuery(query).isEmpty()) return true
        if (matchesAllTokens(groupName, query)) return true
        return memberNames.any { matchesAllTokens(it, query) }
    }
}
