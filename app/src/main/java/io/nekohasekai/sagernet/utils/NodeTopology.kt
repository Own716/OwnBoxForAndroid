package io.nekohasekai.sagernet.utils

/** A read-only projection. Never used to build or change an outbound. */
internal object NodeTopology {
    enum class Kind { ENDPOINT, CHAIN, STRATEGY, OPAQUE }
    enum class Origin { CONFIGURED, GROUP_FRONT, GROUP_LANDING, MISSING, CYCLE, TRUNCATED }

    data class Node(val id: Long, val kind: Kind, val children: List<Long> = emptyList())
    data class Hop(val id: Long?, val kind: Kind?, val origin: Origin)
    private const val MAX_DEPTH = 6
    private const val MAX_ROWS = 48

    fun configured(root: Node, front: Long, landing: Long, find: (Long) -> Node?): List<Hop> {
        val path = mutableSetOf<Long>()
        var budget = MAX_ROWS
        var truncated = false
        fun visit(node: Node?, depth: Int, origin: Origin): List<Hop> {
            if (budget <= 0) {
                truncated = true
                return emptyList()
            }
            budget--
            if (node == null) return listOf(Hop(null, null, Origin.MISSING))
            if (origin != Origin.CONFIGURED && node.id == root.id) return listOf(Hop(null, null, Origin.CYCLE))
            if (node.kind != Kind.CHAIN) return listOf(Hop(node.id, node.kind, origin))
            if (depth >= MAX_DEPTH) {
                truncated = true
                return emptyList()
            }
            if (node.children.isEmpty()) return listOf(Hop(null, null, Origin.MISSING))
            if (!path.add(node.id)) return listOf(Hop(null, null, Origin.CYCLE))
            val hops = mutableListOf<Hop>()
            for (id in node.children) {
                if (budget <= 0) {
                    truncated = true
                    break
                }
                hops.addAll(visit(find(id), depth + 1, origin))
            }
            path.remove(node.id)
            return hops
        }

        val physical = visit(root, 0, Origin.CONFIGURED).toMutableList()
        val ids = physical.mapNotNullTo(mutableSetOf(root.id)) { it.id }
        fun inherited(id: Long, origin: Origin): List<Hop> {
            if (id <= 0L) return emptyList()
            if (root.kind != Kind.STRATEGY && !ids.add(id)) return emptyList()
            return visit(find(id), 0, origin)
        }
        physical.addAll(0, inherited(front, Origin.GROUP_FRONT))
        physical.addAll(inherited(landing, Origin.GROUP_LANDING))
        if (truncated) physical.add(Hop(null, null, Origin.TRUNCATED))
        return physical
    }

    /**
     * Trust only tags associated with one profile in this core's current config.
     * No match from name, selected profile, destination address or active-leaf guess.
     */
    fun observed(
        profileId: Long,
        tags: List<String>,
        owners: Map<String, Set<Long>>,
    ): List<Long?>? {
        val visible = tags.filter { it.isNotBlank() }.take(24)
            .map { owners[it]?.singleOrNull() }
        return visible.takeIf { profileId in it }
    }

    /**
     * Only a connection that explicitly names both this policy and one of its tagged
     * members can establish actual use. A default or current preference is not traffic.
     */
    fun strategyMember(groupTag: String, tags: List<String>, memberTags: Set<String>, owners: Map<String, Set<Long>>): Long? {
        if (groupTag.isBlank() || groupTag !in tags) return null
        val member = tags.asSequence().filter { it != groupTag && it in memberTags }.distinct().singleOrNull()
            ?: return null
        return owners[member]?.singleOrNull()
    }

    data class ObservedRow(val path: List<Long?>, val count: Int)
    data class ObservedSummary(val rows: List<ObservedRow>, val total: Int)

    fun summarize(profileId: Long, connections: Sequence<List<String>>, owners: Map<String, Set<Long>>): ObservedSummary {
        val rows = linkedMapOf<List<String>, ObservedRow>()
        var total = 0
        for (tags in connections) {
            val match = observed(profileId, tags, owners) ?: continue
            total++
            val previous = rows[tags]
            if (previous != null) rows[tags] = previous.copy(count = previous.count + 1)
            else if (rows.size < 12) rows[tags] = ObservedRow(match, 1)
        }
        return ObservedSummary(rows.values.toList(), total)
    }

    // An imported name can itself contain a URL, hostname or raw address.
    private val credentialUri = Regex("""(?i)[^\s,;<>]+:[^\s,;<>]+@[^\s,;<>]+""")
    private val addressOrLink = Regex(
        """(?i)(?<![\p{L}\p{N}])(?:[^\s,;<>]*://[^\s,;<>]+|www\.[^\s,;<>]+|\[[0-9a-f:.%]+\](?::\d+)?|[0-9a-f.]*:[0-9a-f:.%]*:[0-9a-f:.%]+|(?:(?:[\p{L}\p{N}_-]+\.)+[\p{L}\p{N}_-]+)(?::\d+)?)"""
    )
    private val unsafeCharacters = Regex("[\\p{Cc}\\p{Cf}]")

    fun safeName(name: String, endpoint: String?): String {
        val limited = name.take(1024).replace(credentialUri, "•••")
        val withoutKnownAddress = if (endpoint.isNullOrBlank()) limited else limited.replace(endpoint, "•••", ignoreCase = true)
        return withoutKnownAddress.replace(addressOrLink, "•••")
            .replace(unsafeCharacters, " ").trim().take(240)
    }
}
