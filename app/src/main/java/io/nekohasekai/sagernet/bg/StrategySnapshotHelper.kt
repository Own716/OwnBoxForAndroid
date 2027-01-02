// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.bg

import io.nekohasekai.sagernet.bg.proto.BoxInstance
import io.nekohasekai.sagernet.bg.proto.ProxyInstance
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.TAG_PROXY
import io.nekohasekai.sagernet.fmt.internal.BalancerMemberResolver
import io.nekohasekai.sagernet.ktx.Logs
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Coordinates live strategy-group snapshots, manual checks, strict pinning,
 * and learned-site resets between Go BoxInstance and Android :bg service.
 */
object StrategySnapshotHelper {

    const val ACTION_CLEAR_LEARNED = -2L

    // A failed query must never be interpreted as a batch of deleted profiles.
    internal fun missingMembers(
        groups: Map<Long, List<Long>>,
        existingIds: (List<Long>) -> List<Long>,
    ): Set<Long> {
        val ids = groups.values.flatMapTo(hashSetOf()) { it }
        val missing = hashSetOf<Long>()
        for (chunk in ids.asSequence().chunked(500)) {
            val present = existingIds(chunk).toHashSet()
            chunk.filterTo(missing) { it !in present }
        }
        return missing
    }

    fun syncDeletedMembers(proxy: ProxyInstance): Boolean {
        val groups = proxy.safeConfig?.balancerMemberMap ?: return false
        if (groups.isEmpty()) return false
        val missing = missingMembers(groups, SagerDatabase.proxyDao::existingIds)
        return missing.isNotEmpty() && removeMembers(proxy, missing)
    }

    // A subscription can replace every old ID in one transaction. Only a
    // rebuild can add the new outbounds if the running strategy has none left.
    fun hasReplacementMembers(proxy: ProxyInstance): Boolean {
        val groups = proxy.config.balancerMemberMap
        if (groups.values.none { it.isEmpty() }) return false
        val id = resolveActiveStrategy(proxy)?.editProfileId ?: return false
        if (groups[id]?.isEmpty() != true) return false
        val bean = SagerDatabase.proxyDao.getById(id)?.balancerBean ?: return false
        return BalancerMemberResolver.resolve(bean, selfId = id).members.isNotEmpty()
    }

    private fun removeMembers(proxy: BoxInstance, missing: Set<Long>): Boolean = synchronized(proxy) {
        val config = proxy.config
        val tags = config.outboundTagProfileMap.filterValues { it in missing }.keys
        if (tags.isEmpty() || !proxy.box.removeStrategyMembers(JSONArray(tags).toString())) {
            return@synchronized false
        }
        // Publish one complete map to the traffic looper and the active-leaf tracker.
        config.balancerMemberMap = config.balancerMemberMap.mapValues { (id, members) ->
            if (members.none { it in missing }) return@mapValues members
            val key = "balancer_$id"
            if (DataStore.getStrategyPinnedProfileId(key) in missing) {
                DataStore.setStrategyPinnedProfileId(key, 0L)
            }
            members.filterNot { it in missing }
        }
        true
    }

    data class ActiveStrategyContext(
        val strategyTag: String,
        val strategyKey: String,
        val kind: String,
        val strategyId: Long,
        val editProfileId: Long,
        val editGroupId: Long,
        val displayGroupName: String,
    )

    internal fun resolveBalancerStrategyTag(
        currentProfileId: Long,
        currentProfileType: Int,
        configActiveStrategyKind: String,
        configActiveStrategyId: Long,
        configActiveStrategyTag: String,
        balancerTagMap: Map<Long, String>,
    ): Pair<Long, String>? {
        return when (currentProfileType) {
            ProxyEntity.TYPE_BALANCER -> {
                if (currentProfileId <= 0L) return null
                val tag = balancerTagMap[currentProfileId]?.takeIf { it.isNotBlank() }
                    ?: if (currentProfileId == configActiveStrategyId) {
                        configActiveStrategyTag.takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
                if (tag.isNullOrBlank()) null else currentProfileId to tag
            }
            ProxyEntity.TYPE_CHAIN -> {
                if (configActiveStrategyKind == "balancer" && configActiveStrategyId > 0L) {
                    val tag = balancerTagMap[configActiveStrategyId]?.takeIf { it.isNotBlank() }
                        ?: configActiveStrategyTag.takeIf { it.isNotBlank() }
                    if (tag.isNullOrBlank()) null else configActiveStrategyId to tag
                } else {
                    null
                }
            }
            else -> null
        }
    }

    fun resolveActiveStrategy(proxy: ProxyInstance): ActiveStrategyContext? {
        if (!proxy.isInitialized()) return null
        val config = proxy.config
        if (config.activeStrategyKind == "group" && config.activeStrategyTag.isNotBlank()) {
            val gid = config.activeStrategyId
            val grp = if (gid > 0L) runCatching { SagerDatabase.groupDao.getById(gid) }.getOrNull() else null
            return ActiveStrategyContext(
                strategyTag = config.activeStrategyTag.ifBlank { TAG_PROXY },
                strategyKey = "group_$gid",
                kind = "group",
                strategyId = gid,
                editProfileId = 0L,
                editGroupId = gid,
                displayGroupName = grp?.displayName() ?: config.activeStrategyTag,
            )
        }
        val curProfile = proxy.profile
        val resolved = resolveBalancerStrategyTag(
            currentProfileId = curProfile.id,
            currentProfileType = curProfile.type,
            configActiveStrategyKind = config.activeStrategyKind,
            configActiveStrategyId = config.activeStrategyId,
            configActiveStrategyTag = config.activeStrategyTag,
            balancerTagMap = config.balancerTagMap,
        ) ?: return null
        val (balancerId, tag) = resolved
        val displayName = if (curProfile.type == ProxyEntity.TYPE_BALANCER) {
            curProfile.displayName()
        } else {
            val balancerName = runCatching { SagerDatabase.proxyDao.getById(balancerId)?.displayName() }.getOrNull()
            balancerName?.takeIf { it.isNotBlank() } ?: curProfile.displayName()
        }
        return ActiveStrategyContext(
            strategyTag = tag,
            strategyKey = "balancer_$balancerId",
            kind = "balancer",
            strategyId = balancerId,
            editProfileId = balancerId,
            editGroupId = 0L,
            displayGroupName = displayName,
        )
    }

    fun applyPersistedPin(proxy: BoxInstance) {
        val ctx = (proxy as? ProxyInstance)?.let { resolveActiveStrategy(it) } ?: run {
            if (!proxy.isInitialized()) return
            val cfg = proxy.config
            if (cfg.activeStrategyTag.isBlank()) return
            ActiveStrategyContext(
                strategyTag = cfg.activeStrategyTag,
                strategyKey = "${cfg.activeStrategyKind}_${cfg.activeStrategyId}",
                kind = cfg.activeStrategyKind,
                strategyId = cfg.activeStrategyId,
                editProfileId = if (cfg.activeStrategyKind == "balancer") cfg.activeStrategyId else 0L,
                editGroupId = if (cfg.activeStrategyKind == "group") cfg.activeStrategyId else 0L,
                displayGroupName = cfg.activeStrategyTag,
            )
        }
        val pinnedProfileId = DataStore.getStrategyPinnedProfileId(ctx.strategyKey)
        if (pinnedProfileId <= 0L) return

        val rawJson = runCatching { proxy.box.getGroupSnapshotJSON(ctx.strategyTag) }.getOrNull().orEmpty()
        val targetTag = findMemberTagInRawSnapshot(rawJson, proxy, pinnedProfileId)
        if (targetTag != null && runCatching { proxy.box.pinGroupOutbound(ctx.strategyTag, targetTag) }.getOrDefault(false)) {
            Logs.i("StrategySnapshotHelper: restored strict pin $pinnedProfileId -> $targetTag for ${ctx.strategyKey}")
        } else {
            // Clear stale pin if the member was deleted or filtered out of this strategy group.
            DataStore.setStrategyPinnedProfileId(ctx.strategyKey, 0L)
            Logs.i("StrategySnapshotHelper: cleared stale pin $pinnedProfileId for ${ctx.strategyKey}")
        }
    }

    fun getOrCheckSnapshotJson(proxy: ProxyInstance, forceCheck: Boolean): String {
        val ctx = resolveActiveStrategy(proxy) ?: return ""
        val raw = runCatching {
            if (forceCheck) {
                proxy.box.checkGroupOutboundsJSON(ctx.strategyTag)
            } else {
                proxy.box.getGroupSnapshotJSON(ctx.strategyTag)
            }
        }.getOrNull().orEmpty()
        if (raw.isBlank()) return ""
        return enrichSnapshotJson(raw, proxy, ctx)
    }

    fun pinMemberAndSnapshotJson(data: BaseService.Data, memberProfileId: Long): String {
        val proxy = data.proxy ?: return ""
        val ctx = resolveActiveStrategy(proxy) ?: return ""
        when {
            memberProfileId == ACTION_CLEAR_LEARNED -> {
                val cleared = runCatching {
                    proxy.box.pinGroupOutbound(ctx.strategyTag, StrategySnapshot.CLEAR_LEARNED_TAG)
                }.getOrDefault(false)
                if (!cleared) return ""
                return getOrCheckSnapshotJson(proxy, forceCheck = false)
            }

            memberProfileId <= 0L -> {
                val unpinned = runCatching { proxy.box.pinGroupOutbound(ctx.strategyTag, "") }
                    .getOrDefault(false)
                if (!unpinned) return ""
                DataStore.setStrategyPinnedProfileId(ctx.strategyKey, 0L)
            }

            else -> {
                val rawBefore = runCatching { proxy.box.getGroupSnapshotJSON(ctx.strategyTag) }.getOrNull().orEmpty()
                val targetTag = findMemberTagInRawSnapshot(rawBefore, proxy, memberProfileId)
                    ?: return enrichSnapshotJson(rawBefore, proxy, ctx)
                val ok = runCatching { proxy.box.pinGroupOutbound(ctx.strategyTag, targetTag) }.getOrDefault(false)
                if (!ok) {
                    return if (rawBefore.isBlank()) "" else enrichSnapshotJson(rawBefore, proxy, ctx)
                }
                DataStore.setStrategyPinnedProfileId(ctx.strategyKey, memberProfileId)
            }
        }

        val prevLeafId = ActiveOutboundTracker.activeLeafProfileId
        val prevLeafName = ActiveOutboundTracker.activeLeafProfileName
        val updated = ActiveOutboundTracker.checkAndUpdate(data)
        if (updated) {
            val leafName = ActiveOutboundTracker.getActiveLeafNodeDisplay(proxy.profile)
                ?: proxy.profile.displayName()
            if (proxy.looper?.recordHistory == true) {
                if (prevLeafId <= 0L && proxy.profile.type == ProxyEntity.TYPE_BALANCER) {
                    LiveStatsRecorder.updateCurrentLeafOnInit(proxy.profile.displayName(), leafName)
                } else {
                    LiveStatsRecorder.switched(toName = leafName, fromName = prevLeafName)
                }
            }
            proxy.looper?.triggerWakeup()
        }
        val newTitle = if (updated) {
            ActiveOutboundTracker.formatNotificationTitle(proxy.profile).also {
                proxy.displayProfileName = it
            }
        } else {
            null
        }
        val mainId = proxy.profile.id
        data.binder.launch {
            if (newTitle != null) {
                runCatching { data.notification?.refresh(newTitle) }
            }
            data.binder.broadcastSelectorUpdate(mainId)
        }
        return getOrCheckSnapshotJson(proxy, forceCheck = false)
    }

    internal fun findMemberTagInRawSnapshot(
        rawJson: String,
        proxy: BoxInstance,
        memberProfileId: Long,
    ): String? {
        if (memberProfileId <= 0L || rawJson.isBlank()) return null
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val members = root.optJSONArray("members") ?: return null
        val tagProfileMap = proxy.config.outboundTagProfileMap
        for (i in 0 until members.length()) {
            val item = members.optJSONObject(i) ?: continue
            val tag = item.optString("tag")
            if (tag.isNotBlank() && tagProfileMap[tag] == memberProfileId) {
                return tag
            }
        }
        val fallbackTag = proxy.config.profileTagMap[memberProfileId]
        if (!fallbackTag.isNullOrBlank()) {
            for (i in 0 until members.length()) {
                val item = members.optJSONObject(i) ?: continue
                if (item.optString("tag") == fallbackTag) {
                    return fallbackTag
                }
            }
        }
        return null
    }

    internal fun enrichSnapshotJson(
        rawJson: String,
        proxy: BoxInstance,
        ctx: ActiveStrategyContext,
    ): String {
        var raw = runCatching { JSONObject(rawJson) }.getOrNull() ?: return ""
        var rawMembers = raw.optJSONArray("members") ?: JSONArray()
        val tagProfileMap = proxy.config.outboundTagProfileMap
        val reverseProfileTagMap by lazy(LazyThreadSafetyMode.NONE) {
            proxy.config.profileTagMap.entries.asSequence()
                .filter { it.key > 0L }
                .associate { it.value to it.key }
        }

        val memberIds = LinkedHashSet<Long>()
        for (i in 0 until rawMembers.length()) {
            val m = rawMembers.optJSONObject(i) ?: continue
            val tag = m.optString("tag")
            val pid = tagProfileMap[tag] ?: reverseProfileTagMap[tag] ?: 0L
            if (pid > 0L) memberIds.add(pid)
        }
        val entities = runCatching {
            memberIds.asSequence().chunked(500).flatMap { SagerDatabase.proxyDao.getEntities(it) }
                .associateBy { it.id }
        }.getOrNull()
        // A snapshot can race the deletion broadcast. Re-read the core's new
        // selection and counts instead of rendering the old tag as a node name.
        if (entities != null && entities.size < memberIds.size && ctx.kind == "balancer") {
            val missing = memberIds - entities.keys
            runCatching {
                if (removeMembers(proxy, missing)) {
                    raw = JSONObject(proxy.box.getGroupSnapshotJSON(ctx.strategyTag))
                    rawMembers = raw.optJSONArray("members") ?: JSONArray()
                }
            }.onFailure { Logs.w(it) }
        }
        val profiles = entities.orEmpty()

        val activeTag = raw.optString("activeTag")
        val pinnedTag = raw.optString("pinnedTag")
        var activeProfileId = 0L
        var activeName = ""
        var activeDelay = 0
        var pinnedProfileId = 0L
        var pinnedName = ""
        var computedAvailable = 0

        val enrichedMembers = JSONArray()
        for (i in 0 until rawMembers.length()) {
            val m = rawMembers.optJSONObject(i) ?: continue
            val tag = m.optString("tag")
            val pid = tagProfileMap[tag] ?: reverseProfileTagMap[tag] ?: 0L
            val displayName = profiles[pid]?.displayName() ?: tag
            val delay = m.optInt("delay", 0)
            val error = m.optString("error", "")
            val lastCheckMs = m.optLong("lastCheckMs", 0L)
            val role = m.optString("role", "")
            val isActive = (activeTag.isNotBlank() && tag == activeTag) || role == "active"
            val isPinned = pinnedTag.isNotBlank() && tag == pinnedTag
            val checkCount = m.optInt("checkCount", 0)
            val failCount = m.optInt("failCount", 0)
            val suspectUntilMs = m.optLong("suspectUntilMs", 0L)
            val suspectRemainingSec = m.optInt("suspectRemainingSec", 0)
            val tier = m.optInt("tier", 0)

            val memberAvailable = role != "failed" && role != "suspect" && error.isBlank() &&
                (delay > 0 || m.optBoolean("available", false))
            if (memberAvailable) {
                computedAvailable++
            }

            if (isActive) {
                activeProfileId = pid
                activeName = displayName
                activeDelay = if (error.isBlank() && delay > 0) delay else 0
            }
            if (isPinned) {
                pinnedProfileId = pid
                pinnedName = displayName
            }

            enrichedMembers.put(JSONObject().apply {
                put("tag", tag)
                put("profileId", pid)
                put("name", displayName)
                put("delay", delay)
                put("available", memberAvailable)
                put("error", error)
                put("lastCheckMs", lastCheckMs)
                put("active", isActive)
                put("pinned", isPinned)
                put("role", role)
                put("checkCount", checkCount)
                put("failCount", failCount)
                put("suspectUntilMs", suspectUntilMs)
                put("suspectRemainingSec", suspectRemainingSec)
                put("tier", tier)
            })
        }

        if (activeName.isBlank() && activeTag.isNotBlank()) {
            activeProfileId = tagProfileMap[activeTag] ?: reverseProfileTagMap[activeTag] ?: 0L
            activeName = profiles[activeProfileId]?.displayName() ?: activeTag
        }
        if (pinnedName.isBlank() && pinnedTag.isNotBlank()) {
            pinnedProfileId = tagProfileMap[pinnedTag] ?: reverseProfileTagMap[pinnedTag] ?: 0L
            pinnedName = profiles[pinnedProfileId]?.displayName() ?: pinnedTag
        }

        val availCount = raw.optInt("availableCount", -1).takeIf { it >= 0 } ?: computedAvailable
        val totalCount = raw.optInt("totalCount", -1).takeIf { it >= 0 } ?: enrichedMembers.length()

        return JSONObject().apply {
            put("active", true)
            put("strategyKey", ctx.strategyKey)
            put("strategyKind", ctx.kind)
            put("strategyId", ctx.strategyId)
            put("editProfileId", ctx.editProfileId)
            put("editGroupId", ctx.editGroupId)
            put("groupName", ctx.displayGroupName)
            put("groupTag", raw.optString("groupTag", ctx.strategyTag))
            put("strategyType", raw.optString("strategyType", ""))
            put("selectionMode", raw.optString("selectionMode", ""))
            put("balanceEnabled", raw.optBoolean("balanceEnabled", false))
            put("availableCount", availCount)
            put("totalCount", totalCount)
            put("lastSwitchMs", raw.optLong("lastSwitchMs", 0L))
            put("switchReason", raw.optString("switchReason", ""))
            put("nextCheckSec", raw.optInt("nextCheckSec", 0))
            put("learnedSiteCount", raw.optInt("learnedSiteCount", 0))
            put("learnEnabled", raw.optBoolean("learnEnabled", false))
            put("localOffline", raw.optBoolean("localOffline", false))
            put("activeTag", activeTag)
            put("activeProfileId", activeProfileId)
            put("activeName", activeName)
            put("activeDelay", activeDelay)
            put("pinnedTag", pinnedTag)
            put("pinnedProfileId", pinnedProfileId)
            put("pinnedName", pinnedName)
            put("checking", raw.optBoolean("checking", false))
            put("lastCheckMs", raw.optLong("lastCheckMs", 0L))
            put("members", enrichedMembers)
        }.toString()
    }
}
