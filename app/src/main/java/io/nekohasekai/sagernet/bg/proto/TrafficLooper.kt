package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.SpeedDisplayData
import io.nekohasekai.sagernet.aidl.TrafficData
import io.nekohasekai.sagernet.aidl.TrafficDataBatch
import io.nekohasekai.sagernet.bg.ActiveOutboundTracker
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.LiveStatsRecorder
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.bg.TrafficStatsRecorder
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.ConfigBuildResult
import io.nekohasekai.sagernet.fmt.TAG_BYPASS
import io.nekohasekai.sagernet.fmt.TAG_PROXY
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.utils.LandingIpManager
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import libcore.Libcore

class TrafficLooper
    (
    val data: BaseService.Data, private val sc: CoroutineScope
) {

    companion object {
        private const val TRAFFIC_BATCH_SIZE = 500
    }

    // Keep one set of options for the entire session, including its final flush.
    private val baseDelayMs = DataStore.speedInterval.toLong()
    private val wakeLockEnabled = DataStore.acquireWakeLock
    @Volatile
    private var performanceModeCached = DataStore.performancePriorityMode
    @Volatile
    private var trafficHistoryCached = DataStore.trafficHistoryEnabled
    @Volatile
    private var historyBaselineResetNeeded = false
    @Volatile
    private var historyClearPending = false
    val recordHistory: Boolean
        get() = baseDelayMs > 0 && trafficHistoryCached
    private var job: Job? = null
    private val wakeupSignal = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    fun triggerWakeup() {
        wakeupSignal.trySend(Unit)
    }

    fun updatePerformanceMode(enabled: Boolean) {
        performanceModeCached = enabled
    }

    fun updateTrafficHistoryEnabled(enabled: Boolean) {
        val prev = trafficHistoryCached
        if (enabled) {
            historyClearPending = false
            if (!prev) {
                historyBaselineResetNeeded = true
            }
            trafficHistoryCached = true
        } else {
            historyBaselineResetNeeded = false
            historyClearPending = true
            trafficHistoryCached = false
            TrafficStatsRecorder.clearSession()
            LiveStatsRecorder.clear()
        }
        triggerWakeup()
    }

    private val idMap = mutableMapOf<Long, TrafficUpdater.TrafficLooperData>() // id to 1 data
    private val stateMutex = Mutex()
    private var trafficUpdater: TrafficUpdater? = null

    private data class LoopSnapshot(
        val speed: SpeedDisplayData,
        val trafficUpdates: ArrayList<TrafficData>,
    )

    private suspend fun <T> withStateLock(block: suspend () -> T): T {
        stateMutex.lock()
        return try {
            block()
        } finally {
            stateMutex.unlock()
        }
    }

    suspend fun stop() {
        val runningJob = job
        job = null
        if (runningJob != null) {
            runningJob.cancel()
            val joined = withTimeoutOrNull(2000L) {
                runningJob.join()
                true
            }
            if (joined == null) {
                Logs.w("TrafficLooper stop timed out waiting for loop job")
            }
        }
        if (recordHistory) runCatching {
            if (data.proxy?.isInitialized() == true) {
                data.proxy?.box?.drainAppTrafficDeltaJSON(true)?.let { json ->
                    TrafficStatsRecorder.recordAppDeltasJson(json)
                }
            }
            val flushDone = CompletableDeferred<Unit>()
            CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
                runCatching { TrafficStatsRecorder.flushToDb(force = true) }
                flushDone.complete(Unit)
            }
            if (withTimeoutOrNull(2000L) { flushDone.await() } == null) {
                Logs.w("TrafficLooper stop timed out flushing traffic stats")
            }
        }
        if (recordHistory) {
            LiveStatsRecorder.stopped(restart = data.isRestarting)
        } else {
            TrafficStatsRecorder.clearSession()
            LiveStatsRecorder.clear()
        }
        // finally traffic post
        if (baseDelayMs <= 0L) return
        val postCompleted = withTimeoutOrNull(2000L) {
            withStateLock {
                persistChangedProfiles()
                val traffic = mutableMapOf<Long, TrafficData>()
                idMap.forEach { (id, item) ->
                    if (id > 0L) {
                        if (item.rx + item.tx > 0L) {
                            traffic[id] = TrafficData(
                                id = id,
                                rx = item.rx,
                                tx = item.tx,
                            )
                        }
                    }
                }
                data.proxy?.config?.trafficMap?.forEach { (_, ents) ->
                    for (ent in ents) {
                        val item = idMap[ent.id] ?: continue
                        ent.rx = item.rx
                        ent.tx = item.tx
                    }
                }
                if (traffic.isNotEmpty()) {
                    val batches = traffic.values.chunked(TRAFFIC_BATCH_SIZE).map {
                        TrafficDataBatch(ArrayList(it))
                    }
                    data.binder.broadcast { callback ->
                        batches.forEach { callback.cbTrafficUpdate(it) }
                    }
                }
            }
            true
        }
        if (postCompleted == null) {
            Logs.w("TrafficLooper stop timed out posting final traffic")
        }
        Logs.d("finally traffic post done")
    }

    fun start() {
        if (recordHistory) {
            val startName = data.proxy?.profile?.let { prof ->
                ActiveOutboundTracker.getActiveLeafNodeDisplay(prof) ?: prof.displayName()
            }.orEmpty()
            LiveStatsRecorder.started(startName)
            TrafficStatsRecorder.onSessionStart()
        } else {
            TrafficStatsRecorder.clearSession()
            LiveStatsRecorder.clear()
        }
        job = sc.launch { loop() }
    }

    var selectorNowId = -114514L
    var selectorNowFakeTag = ""

    // The state lock keeps each snapshot stable until the whole transaction commits.
    private fun persistChangedProfiles() {
        val changed = idMap.filter { (id, item) ->
            id > 0L && (item.rx != item.lastSavedRx || item.tx != item.lastSavedTx)
        }
        if (changed.isEmpty()) return
        val db = SagerDatabase.instance
        val dao = db.proxyDao()
        db.runInTransaction {
            changed.forEach { (id, item) -> dao.updateTraffic(id, item.rx, item.tx) }
        }
        for (item in changed.values) {
            item.lastSavedRx = item.rx
            item.lastSavedTx = item.tx
        }
    }

    fun getActiveTransmittingMember(memberIds: List<Long>): Long? {
        var bestId: Long? = null
        var bestRate = -1L
        for (id in memberIds) {
            val item = idMap[id] ?: continue
            val rate = item.rxRate + item.txRate
            if (!item.ignore && (item.hasTrafficDelta || rate > 0) && rate > bestRate) {
                bestId = id
                bestRate = rate
            }
        }
        return bestId
    }

    suspend fun selectMain(id: Long) = withStateLock {
        selectMainLocked(id)
    }

    private suspend fun selectMainLocked(id: Long) {
        Logs.d("select traffic count $TAG_PROXY to $id, old id is $selectorNowId")
        val oldData = idMap[selectorNowId]
        val newData = idMap[id] ?: return
        oldData?.apply {
            tag = selectorNowFakeTag
            ignore = true
            // post traffic when switch
            if (baseDelayMs > 0L) {
                if (selectorNowId > 0L && (rx != lastSavedRx || tx != lastSavedTx)) {
                    ProfileManager.updateTraffic(selectorNowId, rx, tx)
                    lastSavedRx = rx
                    lastSavedTx = tx
                }
                data.proxy?.safeConfig?.trafficMap?.get(tag)?.firstOrNull()?.let {
                    it.rx = rx
                    it.tx = tx
                    if (it.id != selectorNowId) {
                        ProfileManager.updateTraffic(it.id, it.rx, it.tx)
                    }
                }
            }
        }
        val currentConfig = data.proxy?.safeConfig
        val balancerMembers = currentConfig?.balancerMemberMap
        // If old proxy was balancer, set old members to ignore = true
        balancerMembers?.get(selectorNowId)?.forEach { memberId ->
            idMap[memberId]?.ignore = true
        }

        val prevId = selectorNowId
        val wasSwitch = oldData != null && prevId > 0L && prevId != id
        selectorNowFakeTag = newData.tag
        selectorNowId = id
        newData.apply {
            tag = TAG_PROXY
            ignore = false
        }

        // If new proxy is balancer, set new members to ignore = false
        balancerMembers?.get(id)?.forEach { memberId ->
            idMap[memberId]?.ignore = false
        }

        trafficUpdater?.rebuild()
        if (wasSwitch && recordHistory) {
            fun resolveDisplay(targetId: Long): String =
                currentConfig?.trafficMap?.values?.asSequence()
                    ?.flatten()
                    ?.firstOrNull { it.id == targetId }
                    ?.displayName()
                    ?: runCatching { SagerDatabase.proxyDao.getById(targetId)?.displayName() }.getOrNull()
                    ?: ""
            LiveStatsRecorder.switched(
                toName = resolveDisplay(id),
                fromName = resolveDisplay(prevId),
            )
        }
    }

    private fun populateMemberParentNames(
        currentConfig: ConfigBuildResult,
        balancerMemberMap: Map<Long, List<Long>>,
        memberParentName: MutableMap<Long, String>,
    ) {
        memberParentName.clear()
        val balancerParentIds = balancerMemberMap.keys
        balancerMemberMap.forEach { (bId, mIds) ->
            val parentName = currentConfig.trafficMap.values.asSequence()
                .flatten()
                .firstOrNull { it.id == bId }
                ?.displayName()
                .orEmpty()
            if (parentName.isNotBlank()) {
                for (mId in mIds) {
                    if (mId != bId && mId !in balancerParentIds) {
                        memberParentName[mId] = parentName
                    }
                }
            }
        }
    }

    private fun computeHistoryTargets(
        id: Long,
        item: TrafficUpdater.TrafficLooperData,
        balancerMemberMap: Map<Long, List<Long>>,
        balancerParentIds: Set<Long>,
    ): Pair<Long, Long> {
        val curRx = (item.rx - item.rxBase).coerceAtLeast(0L)
        val curTx = (item.tx - item.txBase).coerceAtLeast(0L)
        if (id !in balancerParentIds) return curRx to curTx
        var membersCurRx = 0L
        var membersCurTx = 0L
        for (mId in balancerMemberMap[id].orEmpty()) {
            if (mId != id && mId !in balancerParentIds) {
                val mItem = idMap[mId] ?: continue
                membersCurRx += (mItem.rx - mItem.rxBase).coerceAtLeast(0L)
                membersCurTx += (mItem.tx - mItem.txBase).coerceAtLeast(0L)
            }
        }
        return (curRx - membersCurRx).coerceAtLeast(0L) to (curTx - membersCurTx).coerceAtLeast(0L)
    }

    suspend fun resetTraffic(profileIds: LongArray) {
        val targetIds = profileIds.asSequence().filter { it > 0L }.toHashSet()
        if (targetIds.isEmpty()) return

        withStateLock {
            trafficUpdater?.updateAll()
            val changed = linkedMapOf<Long, TrafficData>()
            idMap.forEach { (id, item) ->
                if (id > 0L && id !in targetIds && item.hasTrafficDelta) {
                    changed[id] = TrafficData(id = id, rx = item.rx, tx = item.tx)
                }
            }

            data.proxy?.safeConfig?.trafficMap?.values?.forEach { entities ->
                entities.forEach { entity ->
                    if (entity.id in targetIds) {
                        entity.tx = 0L
                        entity.rx = 0L
                    }
                }
            }
            targetIds.forEach { id ->
                idMap[id]?.apply {
                    tx = 0L
                    rx = 0L
                    historyRx = 0L
                    historyTx = 0L
                    txBase = 0L
                    rxBase = 0L
                    txRate = 0L
                    rxRate = 0L
                    hasTrafficDelta = false
                }
                changed[id] = TrafficData(id = id, rx = 0L, tx = 0L)
            }
            ProfileManager.resetTraffic(targetIds.toLongArray())
            for (id in targetIds) idMap[id]?.apply {
                lastSavedRx = 0L
                lastSavedTx = 0L
            }
            val batches = changed.values.chunked(TRAFFIC_BATCH_SIZE).map {
                TrafficDataBatch(ArrayList(it))
            }
            data.binder.broadcast { callback ->
                if (data.binder.callbackIdOf(callback) ==
                    SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND
                ) {
                    batches.forEach { callback.cbTrafficUpdate(it) }
                }
            }
        }
    }

    private suspend fun loop() {
        val showDirectSpeed = DataStore.showDirectSpeed
        if (baseDelayMs <= 0L) return

        // for display
        val itemBypass = TrafficUpdater.TrafficLooperData(tag = TAG_BYPASS)
        var lastForegroundUI = false
        var lastFlushTime = android.os.SystemClock.elapsedRealtime()
        val appDrainIntervalMs = if (wakeLockEnabled) 5_000L else 15_000L
        val statsFlushIntervalMs = if (wakeLockEnabled) 30_000L else 60_000L
        val profileFlushIntervalMs = if (wakeLockEnabled) 10_000L else 30_000L
        var prevMainRx = 0L
        var prevMainTx = 0L
        var prevBypassRx = 0L
        var prevBypassTx = 0L
        var lastSeenMainRx = 0L
        var lastSeenMainTx = 0L
        var lastSeenBypassRx = 0L
        var lastSeenBypassTx = 0L
        var lastActiveTraffic = true
        val profileMetaCache = HashMap<Long, Pair<String, String>>()
        var lastAppDrainMs = 0L
        val memberParentName = HashMap<Long, String>()
        val balancerMemberIds = HashSet<Long>()
        val cadence = TrafficCadence(baseDelayMs)
        var woke = false
        var lastSpeedSnapshot: SpeedDisplayData? = null

        while (currentCoroutineContext().isActive) {
            val isForegroundUI = data.binder.hasForegroundCallback()
            val becameForeground = isForegroundUI && !lastForegroundUI
            lastForegroundUI = isForegroundUI
            val isInteractive = SagerNet.power.isInteractive

            val proxy = data.proxy
            if (proxy == null) {
                delay(if (isForegroundUI) baseDelayMs else 3000L)
                continue
            }
            if (!proxy.isInitialized()) {
                delay(if (isForegroundUI) minOf(baseDelayMs, 200L) else 500L)
                continue
            }

            val startedAt = android.os.SystemClock.elapsedRealtime()
            val tick = cadence.tick(
                startedAt, isInteractive, isForegroundUI,
                data.notification?.listenPostSpeed == true &&
                    data.state.started && !data.isSmartStopped,
                woke,
                wakeLock = wakeLockEnabled,
                activeTraffic = lastActiveTraffic,
            ) { performanceModeCached }
            val snapshot = withStateLock {
                val currentConfig = proxy.safeConfig ?: return@withStateLock null
                val balancerMemberMap = currentConfig.balancerMemberMap

                if (trafficUpdater == null) {
                    prevMainRx = 0L
                    prevMainTx = 0L
                    prevBypassRx = 0L
                    prevBypassTx = 0L
                    lastSeenMainRx = 0L
                    lastSeenMainTx = 0L
                    lastSeenBypassRx = 0L
                    lastSeenBypassTx = 0L
                    lastActiveTraffic = true
                    profileMetaCache.clear()
                    balancerMemberIds.clear()
                    balancerMemberMap.forEach { (id, members) ->
                        for (member in members) if (member != id) balancerMemberIds.add(member)
                    }
                    if (recordHistory) {
                        populateMemberParentNames(currentConfig, balancerMemberMap, memberParentName)
                    }
                    idMap.clear()
                    idMap[-1] = itemBypass
                    //
                    val tags = hashSetOf(TAG_PROXY, TAG_BYPASS)
                    currentConfig.trafficMap.forEach { (tag, ents) ->
                        tags.add(tag)
                        for (ent in ents) {
                            val item = TrafficUpdater.TrafficLooperData(
                                tag = tag,
                                rx = ent.rx,
                                tx = ent.tx,
                                rxBase = ent.rx,
                                txBase = ent.tx,
                                ignore = currentConfig.selectorGroupId >= 0L,
                                lastSavedRx = ent.rx,
                                lastSavedTx = ent.tx,
                            )
                            idMap[ent.id] = item
                            Logs.d("traffic count $tag to ${ent.id}")
                        }
                    }
                    if (currentConfig.selectorGroupId >= 0L) {
                        selectMainLocked(currentConfig.mainEntId)
                    } else {
                        balancerMemberMap.values.forEach { memberIds ->
                            memberIds.forEach { idMap[it]?.ignore = false }
                        }
                    }
                    //
                    trafficUpdater = TrafficUpdater(
                        items = idMap.values.toList(), queryBatch = proxy.box::queryTrafficBatch,
                    )
                    proxy.box.setV2rayStats(tags.joinToString("\n"))
                }

                trafficUpdater!!.updateAll()
                currentCoroutineContext().ensureActive()

                // Accumulate member traffic into Balancer entity
                balancerMemberMap.forEach { (balancerId, memberIds) ->
                    val balancerItem = idMap[balancerId] ?: return@forEach
                    if (memberIds.isNotEmpty()) {
                        var sumTxRate = 0L
                        var sumRxRate = 0L
                        var sumTxDelta = 0L
                        var sumRxDelta = 0L
                        var hasDelta = false
                        for (memberId in memberIds) {
                            val m = idMap[memberId] ?: continue
                            if (m === balancerItem) continue
                            sumTxRate += m.txRate
                            sumRxRate += m.rxRate
                            sumTxDelta += (m.tx - m.txBase)
                            sumRxDelta += (m.rx - m.rxBase)
                            if (m.hasTrafficDelta) hasDelta = true
                        }
                        if (sumTxRate > 0L || sumRxRate > 0L || sumTxDelta > 0L || sumRxDelta > 0L) {
                            balancerItem.txRate = sumTxRate
                            balancerItem.rxRate = sumRxRate
                            balancerItem.tx = balancerItem.txBase + sumTxDelta
                            balancerItem.rx = balancerItem.rxBase + sumRxDelta
                            if (hasDelta) {
                                balancerItem.hasTrafficDelta = true
                            }
                        } else if (balancerItem.tag == TAG_PROXY || balancerId == selectorNowId) {
                            // Active Balancer proxy: keep real rates queried from TAG_PROXY
                        }
                    }
                }

                // add all non-bypass to "main"
                var mainTxRate = 0L
                var mainRxRate = 0L
                var mainTx = 0L
                var mainRx = 0L
                idMap.forEach { (id, it) ->
                    if (id > 0L && id !in balancerMemberIds) {
                        if (!it.ignore) {
                            mainTxRate += it.txRate
                            mainRxRate += it.rxRate
                        }
                        mainTx += it.tx - it.txBase
                        mainRx += it.rx - it.rxBase
                    }
                }

                val curBypassRx = itemBypass.rx
                val curBypassTx = itemBypass.tx
                val hasAnyByteDelta = mainRx > lastSeenMainRx || mainTx > lastSeenMainTx ||
                    curBypassRx > lastSeenBypassRx || curBypassTx > lastSeenBypassTx
                lastSeenMainRx = mainRx
                lastSeenMainTx = mainTx
                lastSeenBypassRx = curBypassRx
                lastSeenBypassTx = curBypassTx
                val hasActiveRate = mainRxRate > 0L || mainTxRate > 0L ||
                    itemBypass.rxRate > 0L || itemBypass.txRate > 0L
                lastActiveTraffic = hasActiveRate || hasAnyByteDelta

                val now = android.os.SystemClock.elapsedRealtime()
                val historyActive = recordHistory
                if (!historyActive && historyClearPending) {
                    historyClearPending = false
                    profileMetaCache.clear()
                    memberParentName.clear()
                    TrafficStatsRecorder.clearSession()
                    LiveStatsRecorder.clear()
                    runCatching { proxy.box.drainAppTrafficDeltaJSON(false) }
                    runCatching { proxy.box.drainToolboxTrafficDeltasJSON() }
                }
                val justReEnabledHistory = historyActive && historyBaselineResetNeeded
                if (justReEnabledHistory) {
                    historyBaselineResetNeeded = false
                    profileMetaCache.clear()
                    populateMemberParentNames(currentConfig, balancerMemberMap, memberParentName)
                    prevMainRx = mainRx
                    prevMainTx = mainTx
                    prevBypassRx = curBypassRx
                    prevBypassTx = curBypassTx
                    val balancerParentIds = balancerMemberMap.keys
                    idMap.forEach { (id, item) ->
                        if (id > 0L) {
                            val (targetRx, targetTx) = computeHistoryTargets(id, item, balancerMemberMap, balancerParentIds)
                            item.historyRx = targetRx
                            item.historyTx = targetTx
                        }
                    }
                    runCatching {
                        proxy.box.sampleTrafficReport()
                        proxy.box.drainAppTrafficDeltaJSON(false)
                        proxy.box.drainToolboxTrafficDeltasJSON()
                    }
                    lastAppDrainMs = now
                    TrafficStatsRecorder.onSessionStart()
                    LiveStatsRecorder.started(
                        ActiveOutboundTracker.getActiveLeafNodeDisplay(proxy.profile) ?: proxy.profile.displayName()
                    )
                }
                // Keep connection scans, chart samples and disk writes on the tiered cadence.
                // Apply byte deltas in memory on every tick so a stop or switch loses nothing.
                val countConnections = historyActive && !justReEnabledHistory && tick.full && (isInteractive || isForegroundUI) &&
                    LiveStatsRecorder.sampling.shouldSample(
                        now,
                        hasActiveRate,
                        isForegroundUI,
                        wakeLock = wakeLockEnabled,
                    )
                val shouldSampleAppHistory = historyActive && !justReEnabledHistory && (isInteractive || isForegroundUI || hasAnyByteDelta)
                val activeCount = if (tick.full && (shouldSampleAppHistory || countConnections)) {
                    runCatching { proxy.box.sampleConnections(shouldSampleAppHistory, countConnections) }.getOrDefault(-1)
                } else -1
                if (countConnections) LiveStatsRecorder.record(
                    proxyDown = mainRxRate,
                    proxyUp = mainTxRate,
                    directDown = itemBypass.rxRate,
                    directUp = itemBypass.txRate,
                    box = proxy.box,
                    activeConns = activeCount,
                )

                if (historyActive && !justReEnabledHistory) {
                    val dProxyRx = if (mainRx >= prevMainRx) mainRx - prevMainRx else 0L
                    val dProxyTx = if (mainTx >= prevMainTx) mainTx - prevMainTx else 0L
                    prevMainRx = mainRx
                    prevMainTx = mainTx

                    val dDirectRx = if (curBypassRx >= prevBypassRx) curBypassRx - prevBypassRx else 0L
                    val dDirectTx = if (curBypassTx >= prevBypassTx) curBypassTx - prevBypassTx else 0L
                    prevBypassRx = curBypassRx
                    prevBypassTx = curBypassTx

                    TrafficStatsRecorder.recordTrafficDelta(dProxyRx, dProxyTx, dDirectRx, dDirectTx)

                    val balancerParentIds = balancerMemberMap.keys
                    idMap.forEach { (id, item) ->
                        if (id > 0L && (tick.full || item.hasTrafficDelta)) {
                            val (targetRx, targetTx) = computeHistoryTargets(id, item, balancerMemberMap, balancerParentIds)
                            val dRx = (targetRx - item.historyRx).coerceAtLeast(0L)
                            val dTx = (targetTx - item.historyTx).coerceAtLeast(0L)
                            item.historyRx = targetRx
                            item.historyTx = targetTx
                            if (dRx > 0L || dTx > 0L) {
                                val meta = profileMetaCache.getOrPut(id) {
                                    val cachedEnt = currentConfig.trafficMap.values.asSequence()
                                        .flatten()
                                        .firstOrNull { it.id == id }
                                        ?: SagerDatabase.proxyDao.getById(id)
                                    val baseType = cachedEnt?.displayType().orEmpty()
                                    val parentName = memberParentName[id]
                                    val displayTypeWithParent = when {
                                        !parentName.isNullOrBlank() && baseType.isNotBlank() -> "$baseType · $parentName"
                                        !parentName.isNullOrBlank() -> parentName
                                        else -> baseType
                                    }
                                    cachedEnt?.displayName().orEmpty() to displayTypeWithParent
                                }
                                TrafficStatsRecorder.recordProfileDelta(id, meta.first, meta.second, dRx, dTx)
                            }
                        }
                    }

                    if (tick.full && now - lastAppDrainMs >= appDrainIntervalMs) {
                        lastAppDrainMs = now
                        runCatching {
                            proxy.box.drainAppTrafficDeltaJSON(false)
                        }.getOrNull()?.let { json ->
                            TrafficStatsRecorder.recordAppDeltasJson(json)
                        }
                    }
                    if (tick.full) TrafficStatsRecorder.flushToDb(force = false, intervalMs = statsFlushIntervalMs)
                }

                if (tick.full && now - lastFlushTime >= profileFlushIntervalMs) {
                    persistChangedProfiles()
                    lastFlushTime = now
                }

                val trafficUpdates = arrayListOf<TrafficData>()
                if (isForegroundUI) {
                    idMap.forEach { (id, item) ->
                        if (id > 0L && (item.hasTrafficDelta || (becameForeground && (item.rx + item.tx > 0L)))) {
                            trafficUpdates.add(TrafficData(id = id, rx = item.rx, tx = item.tx))
                        }
                    }
                }
                val loopSnapshot = LoopSnapshot(
                    speed = SpeedDisplayData(
                        mainTxRate,
                        mainRxRate,
                        if (showDirectSpeed) itemBypass.txRate else 0L,
                        if (showDirectSpeed) itemBypass.rxRate else 0L,
                        mainTx,
                        mainRx
                    ),
                    trafficUpdates = trafficUpdates,
                )
                if (data.state == BaseService.State.Connected && data.binder.hasForegroundCallback()) {
                    data.binder.broadcast { callback ->
                        if (data.binder.callbackIdOf(callback) ==
                            SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND
                        ) {
                            callback.cbSpeedUpdate(loopSnapshot.speed)
                            if (loopSnapshot.trafficUpdates.isNotEmpty()) {
                                loopSnapshot.trafficUpdates.chunked(TRAFFIC_BATCH_SIZE).forEach {
                                    callback.cbTrafficUpdate(TrafficDataBatch(ArrayList(it)))
                                }
                            }
                        }
                    }
                }
                val prevLeafId = ActiveOutboundTracker.activeLeafProfileId
                val prevLeafName = ActiveOutboundTracker.activeLeafProfileName
                if (tick.full && ActiveOutboundTracker.checkAndUpdate(data)) {
                    LandingIpManager.clearCache()
                    val leafName = ActiveOutboundTracker.getActiveLeafNodeDisplay(proxy.profile)
                        ?: proxy.profile.displayName()
                    if (historyActive) {
                        if (prevLeafId <= 0L && proxy.profile.type == ProxyEntity.TYPE_BALANCER) {
                            LiveStatsRecorder.updateCurrentLeafOnInit(proxy.profile.displayName(), leafName)
                        } else {
                            LiveStatsRecorder.switched(toName = leafName, fromName = prevLeafName)
                        }
                    }
                    val newTitle = ActiveOutboundTracker.formatNotificationTitle(proxy.profile)
                    proxy.displayProfileName = newTitle
                    data.notification?.refresh(newTitle)
                    data.binder.broadcastSelectorUpdate(proxy.profile.id)
                }
                loopSnapshot
            }
            if (snapshot == null) {
                delay(if (isForegroundUI) baseDelayMs else 3000L)
                continue
            }
            currentCoroutineContext().ensureActive()

            val changed = snapshot.speed != lastSpeedSnapshot
            lastSpeedSnapshot = snapshot.speed

            // ServiceNotification: Only post if screen is interactive (saves CPU wakeups while screen is off)
            data.notification?.apply {
                if (listenPostSpeed && isInteractive && (tick.full || changed)) {
                    postNotificationSpeedUpdate(snapshot.speed)
                }
            }

            // Time spent sampling/rendering must not be added to every notification interval.
            val workMs = android.os.SystemClock.elapsedRealtime() - startedAt
            val waitMs = if (isInteractive && !isForegroundUI && (tick.delayMs == baseDelayMs || tick.delayMs == maxOf(baseDelayMs, 2_000L))) {
                (tick.delayMs - workMs).coerceAtLeast(100L)
            } else tick.delayMs
            woke = withTimeoutOrNull(waitMs) { wakeupSignal.receive() } != null
        }
    }
}
