package io.nekohasekai.sagernet.utils

/**
 * Pure JVM helper for batch-loading, resolving, and formatting chain proxy topologies.
 */
object ChainDisplayHelper {

    const val MAX_CHAIN_NEST_DEPTH = 6

    enum class ChainHopRole {
        ENTRY,
        MIDDLE,
        EXIT,
        SINGLE,
    }

    data class ChainNodeMeta(
        val id: Long,
        val name: String,
        val type: Int,
        val protocolLabel: String,
        val groupId: Long,
        val groupName: String,
        val ping: Int,
        val status: Int,
        val nestedChainProxies: List<Long>? = null,
    )

    data class ChainHopNode(
        val profileId: Long,
        val name: String,
        val protocolLabel: String,
        val protocolTypeInt: Int,
        val groupName: String,
        val ping: Int,
        val status: Int,
        val missing: Boolean = false,
        val cyclic: Boolean = false,
        val isBalancer: Boolean = false,
        val activeLeafName: String? = null,
        val role: ChainHopRole = ChainHopRole.MIDDLE,
    )

    data class ChainSnapshot(
        val chainId: Long,
        val hops: List<ChainHopNode>,
        val hasMissing: Boolean,
        val hasCycle: Boolean,
    )

    /**
     * Collects all referenced child node metadata across [chains] in bounded BFS levels,
     * issuing at most one batch query per nesting depth to avoid N+1 database lookups.
     */
    fun collectReferencedIds(
        chains: Collection<Pair<Long, List<Long>>>,
        batchLoader: (Collection<Long>) -> Map<Long, ChainNodeMeta>,
    ): Map<Long, ChainNodeMeta> {
        if (chains.isEmpty()) return emptyMap()

        val loaded = LinkedHashMap<Long, ChainNodeMeta>()
        val requestedIds = HashSet<Long>()
        val frontier = LinkedHashSet<Long>()

        for ((_, proxyIds) in chains) {
            for (id in proxyIds) {
                if (id > 0L && requestedIds.add(id)) {
                    frontier.add(id)
                }
            }
        }

        var depth = 0
        while (frontier.isNotEmpty() && depth < MAX_CHAIN_NEST_DEPTH) {
            val currentBatch = frontier.toList()
            frontier.clear()
            val fetched = batchLoader(currentBatch)
            loaded.putAll(fetched)

            for (meta in fetched.values) {
                val nested = meta.nestedChainProxies ?: continue
                for (childId in nested) {
                    if (childId > 0L && requestedIds.add(childId)) {
                        frontier.add(childId)
                    }
                }
            }
            depth++
        }

        return loaded
    }

    /**
     * Collects every referenced node ID (including intermediate nested chains) for dependency tracking.
     */
    fun collectDependencyIds(
        chainId: Long,
        rawProxyIds: List<Long>,
        nodeLookup: (Long) -> ChainNodeMeta?,
        chainTypeInt: Int,
    ): Set<Long> {
        val deps = LinkedHashSet<Long>()
        val visitedChains = HashSet<Long>()
        if (chainId > 0L) visitedChains.add(chainId)

        fun visit(ids: List<Long>, depth: Int) {
            if (depth >= MAX_CHAIN_NEST_DEPTH) return
            for (id in ids) {
                if (id <= 0L) continue
                deps.add(id)
                val meta = nodeLookup(id) ?: continue
                if (meta.type == chainTypeInt && visitedChains.add(meta.id)) {
                    visit(meta.nestedChainProxies.orEmpty(), depth + 1)
                }
            }
        }

        visit(rawProxyIds, 0)
        return deps
    }

    /**
     * Flattens and resolves chain hops in traffic flow order (Entry -> Exit),
     * handling missing nodes, nested chains, active balancer nodes, and cycles safely.
     */
    fun resolveHops(
        chainId: Long,
        rawProxyIds: List<Long>,
        nodeLookup: (Long) -> ChainNodeMeta?,
        activeBalancerLeafLookup: (Long) -> String? = { null },
        balancerTypeInt: Int,
        chainTypeInt: Int,
        missingLabel: String,
        cycleLabel: String,
    ): ChainSnapshot {
        val rawHops = ArrayList<ChainHopNode>()
        var hasMissing = false
        var hasCycle = false
        val visitedChains = HashSet<Long>()
        if (chainId > 0L) {
            visitedChains.add(chainId)
        }

        fun appendCyclicHop(profileId: Long) {
            hasCycle = true
            rawHops.add(
                ChainHopNode(
                    profileId = profileId,
                    name = cycleLabel,
                    protocolLabel = "",
                    protocolTypeInt = -1,
                    groupName = "",
                    ping = 0,
                    status = 0,
                    cyclic = true,
                )
            )
        }

        fun expand(proxyIds: List<Long>, depth: Int) {
            for (id in proxyIds) {
                if (id <= 0L) {
                    hasMissing = true
                    rawHops.add(
                        ChainHopNode(
                            profileId = id,
                            name = missingLabel,
                            protocolLabel = "",
                            protocolTypeInt = -1,
                            groupName = "",
                            ping = 0,
                            status = 0,
                            missing = true,
                        )
                    )
                    continue
                }
                val meta = nodeLookup(id)
                if (meta == null) {
                    hasMissing = true
                    rawHops.add(
                        ChainHopNode(
                            profileId = id,
                            name = missingLabel,
                            protocolLabel = "",
                            protocolTypeInt = -1,
                            groupName = "",
                            ping = 0,
                            status = 0,
                            missing = true,
                        )
                    )
                    continue
                }
                if (meta.type == chainTypeInt) {
                    if (depth >= MAX_CHAIN_NEST_DEPTH || !visitedChains.add(meta.id)) {
                        appendCyclicHop(meta.id)
                        continue
                    }
                    expand(meta.nestedChainProxies.orEmpty(), depth + 1)
                    visitedChains.remove(meta.id)
                    continue
                }
                val isBalancer = meta.type == balancerTypeInt
                val activeLeaf = if (isBalancer) {
                    activeBalancerLeafLookup(meta.id)?.trim()?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
                rawHops.add(
                    ChainHopNode(
                        profileId = meta.id,
                        name = meta.name,
                        protocolLabel = meta.protocolLabel,
                        protocolTypeInt = meta.type,
                        groupName = meta.groupName,
                        ping = meta.ping,
                        status = meta.status,
                        isBalancer = isBalancer,
                        activeLeafName = activeLeaf,
                    )
                )
            }
        }

        expand(rawProxyIds, 0)

        val assigned = rawHops.mapIndexed { index, hop ->
            val role = when {
                rawHops.size == 1 -> ChainHopRole.SINGLE
                index == 0 -> ChainHopRole.ENTRY
                index == rawHops.lastIndex -> ChainHopRole.EXIT
                else -> ChainHopRole.MIDDLE
            }
            hop.copy(role = role)
        }

        return ChainSnapshot(
            chainId = chainId,
            hops = assigned,
            hasMissing = hasMissing,
            hasCycle = hasCycle,
        )
    }

    /**
     * Overlays live active balancer leaf names onto an already-resolved snapshot without DB access.
     */
    fun withActiveBalancerLeaf(
        snapshot: ChainSnapshot,
        activeLeafLookup: (Long) -> String?,
    ): ChainSnapshot {
        if (snapshot.hops.none { it.isBalancer }) return snapshot
        var changed = false
        val updated = snapshot.hops.map { hop ->
            if (!hop.isBalancer) {
                hop
            } else {
                val resolvedLeaf = activeLeafLookup(hop.profileId)?.trim()?.takeIf { it.isNotBlank() }
                if (resolvedLeaf != hop.activeLeafName) {
                    changed = true
                    hop.copy(activeLeafName = resolvedLeaf)
                } else {
                    hop
                }
            }
        }
        return if (changed) snapshot.copy(hops = updated) else snapshot
    }

    /**
     * Formats a concise single-line summary of the chain topology for node cards.
     */
    fun formatSummary(
        snapshot: ChainSnapshot,
        isNarrow: Boolean,
        hopsCountFormatter: (Int) -> String,
    ): String {
        val hops = snapshot.hops
        if (hops.isEmpty()) return ""

        val hopBudget = if (isNarrow) 16 else 28
        return when (hops.size) {
            1 -> formatHopLabel(hops[0], hopBudget * 2)
            2 -> "${formatHopLabel(hops[0], hopBudget)} → ${formatHopLabel(hops[1], hopBudget)}"
            else -> {
                val endBudget = if (isNarrow) 12 else 22
                val first = formatHopLabel(hops.first(), endBudget)
                val last = formatHopLabel(hops.last(), endBudget)
                "$first → … → $last ${hopsCountFormatter(hops.size)}"
            }
        }
    }

    private fun formatHopLabel(hop: ChainHopNode, maxChars: Int): String {
        val baseName = hop.name.trim()
        val leafName = hop.activeLeafName?.trim()?.takeIf { it.isNotBlank() }
        if (hop.isBalancer && leafName != null) {
            return if (baseName.isNotBlank() && !baseName.equals(leafName, ignoreCase = true)) {
                val baseBudget = (maxChars * 0.45f).toInt().coerceAtLeast(6)
                val leafBudget = (maxChars * 0.55f).toInt().coerceAtLeast(6)
                "${truncateSmart(baseName, baseBudget)}(${truncateSmart(leafName, leafBudget)})"
            } else {
                truncateSmart(leafName, maxChars)
            }
        }
        return truncateSmart(baseName, maxChars)
    }

    internal fun truncateSmart(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        if (maxChars <= 1) return "…"
        return if (maxChars >= 10) {
            val headLen = (maxChars - 4).coerceAtLeast(1)
            val tailLen = 3
            "${text.take(headLen)}…${text.takeLast(tailLen)}"
        } else {
            "${text.take(maxChars - 1)}…"
        }
    }
}
