package io.nekohasekai.sagernet.fmt.internal

import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase

/**
 * Resolves effective strategy-group member nodes cleanly for both ConfigBuilder and settings UI.
 */
object BalancerMemberResolver {

    data class FilterSpec(
        val balancerType: Int,
        val targetGroupIds: List<Long>,
        val explicitProxyIds: List<Long>,
        val nameExclude: String = "",
        val nameInclude: String = "",
        val selfId: Long = 0L,
        val frontProxyId: Long = 0L,
        val landingProxyId: Long = 0L,
        val countryFilter: String = "",
        val countryMatchMode: String = BalancerBean.COUNTRY_MATCH_SMART,
        val selectionMode: String = BalancerBean.SELECTION_LATENCY,
        val tiers: List<BalancerBean.PriorityTier> = emptyList(),
        val excludedCountries: Set<String> = emptySet(),
        val includedCountries: Set<String> = emptySet(),
        val collectFilterCandidates: Boolean = false,
    )

    data class FilterCandidate(val name: String, val country: String)

    data class ResolutionResult(
        val members: List<ProxyEntity> = emptyList(),
        val groupMatchedCount: Int = 0,
        val extraAddedCount: Int = 0,
        val excludeRegexInvalid: Boolean = false,
        val includeRegexInvalid: Boolean = false,
        val tierRegexInvalid: Boolean = false,
        val tierCounts: List<Int> = emptyList(),
        val memberTierIndices: Map<Long, Int> = emptyMap(),
        val matchedCandidateCount: Int = members.size,
        val availableCount: Int = members.count { it.status != 2 && it.status != 3 },
        // Only the editor needs the pool before exclusions, including previously hidden nodes.
        val inclusionCandidates: List<FilterCandidate> = emptyList(),
        val inclusionMatchedCount: Int = 0,
        val filteredByInclusion: Boolean = false,
        val exclusionCandidates: List<FilterCandidate> = emptyList(),
        val excludedCount: Int = 0,
    ) {
        val totalCount: Int get() = members.size
        val hasRegexError: Boolean get() = excludeRegexInvalid || includeRegexInvalid || tierRegexInvalid
    }

    private data class CompiledTier(
        val groupId: Long,
        val rule: NodeNameFilter,
    )

    fun assignTierIndices(
        entities: List<ProxyEntity>,
        tiers: List<BalancerBean.PriorityTier>,
    ): Pair<Map<Long, Int>, Boolean> {
        if (tiers.isEmpty() || entities.isEmpty()) {
            return emptyMap<Long, Int>() to false
        }
        var anyInvalid = false
        val compiled = tiers.map { t ->
            val rule = NodeNameFilter(BalancerCountries.parse(t.countries), t.nameFilter.orEmpty())
            if (rule.invalidRegex) anyInvalid = true
            CompiledTier(t.groupId, rule)
        }
        val needsCountry = tiers.any { !it.countries.isNullOrBlank() }
        val fallbackTier = tiers.size
        val map = LinkedHashMap<Long, Int>(entities.size)
        for (entity in entities) {
            val name = entity.displayName()
            val code = if (needsCountry) BalancerCountries.identify(name) else ""
            var matched = fallbackTier
            for (i in compiled.indices) {
                val ct = compiled[i]
                if (ct.groupId > 0L && entity.groupId != ct.groupId) continue
                if ((ct.rule.active || ct.rule.invalidRegex) && !ct.rule.matches(name, code)) continue
                matched = i
                break
            }
            map[entity.id] = matched
        }
        return map to anyInvalid
    }

    fun resolve(
        balancer: BalancerBean,
        selfId: Long = 0L,
        frontProxyId: Long = balancer.frontProxy,
        landingProxyId: Long = balancer.landingProxy,
        groupProfilesProvider: (Long) -> List<ProxyEntity> = { gid -> SagerDatabase.proxyDao.getByGroup(gid) },
        entitiesByIdsProvider: (List<Long>) -> List<ProxyEntity> = { ids -> SagerDatabase.proxyDao.getEntities(ids) },
        isGroupDisabled: (Long) -> Boolean = { gid -> if (SagerNet.isInitialized()) DataStore.isGroupDisabled(gid) else false },
        @Suppress("UNUSED_PARAMETER")
        ipCountryProvider: ((ProxyEntity) -> NodeCountryResolver.IpCountryHint?)? = null,
    ): ResolutionResult {
        val targetGids = when {
            !balancer.targetGroupIds.isNullOrEmpty() -> balancer.targetGroupIds.filter { it > 0L }
            balancer.targetGroupId > 0L -> listOf(balancer.targetGroupId)
            else -> emptyList()
        }
        return resolve(
            spec = FilterSpec(
                balancerType = balancer.balancerType,
                targetGroupIds = targetGids,
                explicitProxyIds = balancer.proxies.orEmpty(),
                nameExclude = balancer.nameExclude.orEmpty(),
                nameInclude = balancer.nameInclude.orEmpty(),
                selfId = selfId,
                frontProxyId = frontProxyId,
                landingProxyId = landingProxyId,
                selectionMode = when {
                    balancer.isFallbackMode() -> BalancerBean.SELECTION_FALLBACK
                    balancer.isPriorityMode() -> BalancerBean.SELECTION_PRIORITY
                    else -> BalancerBean.SELECTION_LATENCY
                },
                tiers = balancer.tiers?.mapNotNull { it?.copy() } ?: emptyList(),
                excludedCountries = BalancerCountries.parse(balancer.excludedCountries),
                includedCountries = BalancerCountries.parse(balancer.includedCountries),
            ),
            groupProfilesProvider = groupProfilesProvider,
            entitiesByIdsProvider = entitiesByIdsProvider,
            isGroupDisabled = isGroupDisabled,
        )
    }

    fun resolve(
        spec: FilterSpec,
        groupProfilesProvider: (Long) -> List<ProxyEntity> = { gid -> SagerDatabase.proxyDao.getByGroup(gid) },
        entitiesByIdsProvider: (List<Long>) -> List<ProxyEntity> = { ids -> SagerDatabase.proxyDao.getEntities(ids) },
        isGroupDisabled: (Long) -> Boolean = { gid -> if (SagerNet.isInitialized()) DataStore.isGroupDisabled(gid) else false },
        @Suppress("UNUSED_PARAMETER")
        ipCountryProvider: ((ProxyEntity) -> NodeCountryResolver.IpCountryHint?)? = null,
    ): ResolutionResult {
        val inclusions = NodeNameFilter(spec.includedCountries, spec.nameInclude)
        val exclusions = NodeNameFilter(spec.excludedCountries, spec.nameExclude)
        val groupPreview = if (spec.collectFilterCandidates) ArrayList<FilterCandidate>() else null
        var filteredByInclusion = false

        fun isEligibleMember(entity: ProxyEntity): Boolean {
            if (entity.id == spec.selfId && spec.selfId > 0L) return false
            if (entity.id == spec.frontProxyId && spec.frontProxyId > 0L) return false
            if (entity.id == spec.landingProxyId && spec.landingProxyId > 0L) return false
            if (entity.type == ProxyEntity.TYPE_BALANCER) return false
            if (isGroupDisabled(entity.groupId)) return false
            return true
        }

        val candidates = ArrayList<ProxyEntity>()
        val seenIds = HashSet<Long>()
        val fromGroupIds = HashSet<Long>()

        val usesGroup = spec.balancerType == BalancerBean.TYPE_GROUP || spec.balancerType == BalancerBean.TYPE_MIXED
        val usesExplicitList = spec.balancerType == BalancerBean.TYPE_LIST || spec.balancerType == BalancerBean.TYPE_MIXED

        val rawGroupCandidates = if (usesGroup && spec.targetGroupIds.isNotEmpty()) {
            spec.targetGroupIds
                .distinct()
                .flatMap { gid -> groupProfilesProvider(gid) }
        } else {
            emptyList()
        }

        val distinctExplicitIds = if (usesExplicitList && spec.explicitProxyIds.isNotEmpty()) {
            spec.explicitProxyIds.filter { it > 0L }.distinct()
        } else {
            emptyList()
        }
        val explicitById = if (distinctExplicitIds.isNotEmpty()) {
            entitiesByIdsProvider(distinctExplicitIds).associateBy { it.id }
        } else {
            emptyMap()
        }

        if (rawGroupCandidates.isNotEmpty()) {
            for (entity in rawGroupCandidates) {
                if (!seenIds.add(entity.id)) continue
                if (!isEligibleMember(entity)) {
                    seenIds.remove(entity.id)
                    continue
                }
                val name = entity.displayName()
                val country = if (groupPreview != null || spec.includedCountries.isNotEmpty()) {
                    BalancerCountries.identify(name)
                } else ""
                groupPreview?.add(FilterCandidate(name, country))
                if (inclusions.active && !inclusions.matches(name, country)) {
                    filteredByInclusion = true
                    seenIds.remove(entity.id)
                    continue
                }
                candidates.add(entity)
                fromGroupIds.add(entity.id)
            }
        }

        if (distinctExplicitIds.isNotEmpty()) {
            for (id in distinctExplicitIds) {
                val entity = explicitById[id] ?: continue
                if (!seenIds.add(entity.id)) continue
                if (!isEligibleMember(entity)) {
                    seenIds.remove(entity.id)
                    continue
                }
                candidates.add(entity)
            }
        }

        // Apply after group/explicit deduplication, before ordering or assigning tiers.
        val preview = if (spec.collectFilterCandidates) ArrayList<FilterCandidate>(candidates.size) else null
        val originalCount = candidates.size
        val identifyCountries = preview != null || spec.excludedCountries.isNotEmpty()
        if (identifyCountries || spec.nameExclude.isNotBlank()) {
            candidates.removeAll { entity ->
                val name = entity.displayName()
                val code = if (identifyCountries) BalancerCountries.identify(name) else ""
                preview?.add(FilterCandidate(name, code))
                exclusions.matches(name, code)
            }
        }
        val matchedCandidateCount = candidates.size
        val availableCount = candidates.count { it.status != 2 && it.status != 3 }

        val ordered = if (spec.selectionMode == BalancerBean.SELECTION_PRIORITY || spec.selectionMode == BalancerBean.SELECTION_FALLBACK) {
            candidates
        } else {
            sortForColdStart(candidates)
        }

        val activeTiers = if (spec.selectionMode == BalancerBean.SELECTION_PRIORITY) spec.tiers else emptyList()
        var tierRegexInvalid = false
        val memberTierIndices: Map<Long, Int>
        val finalMembers: List<ProxyEntity>
        val tierCounts: List<Int>
        if (activeTiers.isNotEmpty()) {
            val (tierMap, hasInvalid) = assignTierIndices(ordered, activeTiers)
            tierRegexInvalid = hasInvalid
            val bucketCount = activeTiers.size + 1
            val buckets = List(bucketCount) { ArrayList<ProxyEntity>() }
            for (entity in ordered) {
                val tIdx = (tierMap[entity.id] ?: activeTiers.size).coerceIn(0, bucketCount - 1)
                buckets[tIdx].add(entity)
            }
            finalMembers = buckets.flatten()
            val finalCounts = IntArray(bucketCount)
            val finalTierMap = LinkedHashMap<Long, Int>(finalMembers.size)
            for (entity in finalMembers) {
                val tIdx = (tierMap[entity.id] ?: activeTiers.size).coerceIn(0, bucketCount - 1)
                finalCounts[tIdx]++
                finalTierMap[entity.id] = tIdx
            }
            tierCounts = finalCounts.toList()
            memberTierIndices = finalTierMap
        } else {
            finalMembers = ordered
            tierCounts = emptyList()
            memberTierIndices = emptyMap()
        }

        val groupMatchedCount = finalMembers.count { it.id in fromGroupIds }
        val extraAddedCount = finalMembers.size - groupMatchedCount

        return ResolutionResult(
            members = finalMembers,
            groupMatchedCount = groupMatchedCount,
            extraAddedCount = extraAddedCount,
            excludeRegexInvalid = exclusions.invalidRegex,
            includeRegexInvalid = inclusions.invalidRegex,
            inclusionCandidates = groupPreview.orEmpty(),
            inclusionMatchedCount = fromGroupIds.size,
            filteredByInclusion = filteredByInclusion,
            tierRegexInvalid = tierRegexInvalid,
            tierCounts = tierCounts,
            memberTierIndices = memberTierIndices,
            matchedCandidateCount = matchedCandidateCount,
            availableCount = availableCount,
            exclusionCandidates = preview.orEmpty(),
            excludedCount = originalCount - matchedCandidateCount,
        )
    }

    private fun isInformationalPlaceholderName(name: String): Boolean {
        if (name.isBlank()) return false
        val lower = name.lowercase()
        val keywords = arrayOf(
            "剩余流量", "到期", "过期", "套餐", "官网", "网址", "群组", "频道",
            "重置", "维护", "公告", "通知", "客服", "续费", "更新订阅", "距离下次",
            "expire", "traffic", "reset", "website", "channel"
        )
        return keywords.any { lower.contains(it) }
    }

    /**
     * Orders strategy members for cold-start latency strategies so healthy lowest-ping nodes
     * take index 0 before the first background URLTest probe completes.
     */
    fun sortForColdStart(entities: List<ProxyEntity>): List<ProxyEntity> {
        if (entities.size <= 1) return entities
        return entities.sortedWith(
            compareBy<ProxyEntity> { entity ->
                val isPlaceholder = entity.ping <= 0 && isInformationalPlaceholderName(entity.displayName())
                when {
                    entity.status == 1 && entity.ping > 0 -> 0
                    entity.status != 2 && entity.status != 3 && entity.status >= 0 && entity.ping > 0 -> 1
                    entity.status != 2 && entity.status != 3 && entity.status >= 0 && !isPlaceholder -> 2
                    isPlaceholder -> 4
                    else -> 3
                }
            }.thenBy { entity ->
                if (entity.ping > 0 && entity.status != 2 && entity.status != 3 && entity.status >= 0) {
                    entity.ping
                } else {
                    Int.MAX_VALUE
                }
            },
        )
    }
}
