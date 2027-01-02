package io.nekohasekai.sagernet.bg

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.*
import android.app.ActivityManager
import android.widget.Toast
import io.nekohasekai.sagernet.Action
import io.nekohasekai.sagernet.BootReceiver
import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.aidl.ISagerNetServiceCallback
import io.nekohasekai.sagernet.aidl.LiveStatsBatch
import io.nekohasekai.sagernet.bg.proto.ProxyInstance
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.v2ray.encryptionHint
import io.nekohasekai.sagernet.ktx.*
import androidx.core.app.NotificationManagerCompat
import io.nekohasekai.sagernet.plugin.PluginManager
import io.nekohasekai.sagernet.utils.DefaultNetworkListener
import io.nekohasekai.sagernet.utils.LandingIpManager
import io.nekohasekai.sagernet.utils.NetworkIPv6Detector
import io.nekohasekai.sagernet.route.RouteTargetException
import io.nekohasekai.sagernet.utils.NodeTopology
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import libcore.Libcore
import moe.matsuri.nb4a.NativeInterface
import moe.matsuri.nb4a.Protocols
import moe.matsuri.nb4a.utils.Util
import java.io.File
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException

class BaseService {

    enum class State(
        val canStop: Boolean = false,
        val started: Boolean = false,
        val connected: Boolean = false,
    ) {
        /**
         * Idle state is only used by UI and will never be returned by BaseService.
         */
        Idle, Connecting(true, true, false), Connected(true, true, true), Stopping, Stopped, Suspended(true, false, false),
    }

    interface ExpectedException

    class Data internal constructor(private val service: Interface) {
        @Volatile var state = State.Stopped
        @Volatile var proxy: ProxyInstance? = null
        @Volatile var notification: ServiceNotification? = null
        var cacheRecoveryAttempts = 0
        var networkSwitchRetryAttempts = 0
        @Volatile var isSmartStopped = false
        @Volatile var smartStopReason: String? = null
        @Volatile var isRestarting = false
        @Volatile var pendingRestart = false
        @Volatile var manualStopRequested = false
        @Volatile var stoppingSinceElapsedMs: Long = 0L
        var smartAutoStopController: SmartAutoStopController? = null

        var lastScreenOffTime = 0L
        private var lastWake = 0L
        private var resetPending = false

        private var pendingMemberSync: Job? = null

        private fun syncDeletedMembers() {
            val current = proxy ?: return
            pendingMemberSync?.cancel()
            pendingMemberSync = binder.launch(Dispatchers.IO) {
                // Let a burst of deletions settle and any in-progress startup finish.
                delay(100)
                if (state == State.Connecting) connectingJob?.join()
                if (state != State.Connected || proxy !== current) return@launch
                runCatching {
                    val profileId = current.profile.id
                    if (StrategySnapshotHelper.syncDeletedMembers(current)) current.looper?.triggerWakeup()
                    if (StrategySnapshotHelper.hasReplacementMembers(current)) {
                        withContext(Dispatchers.Main) {
                            if (proxy === current && state == State.Connected && !manualStopRequested &&
                                current.profile.id == profileId && DataStore.selectedProxy == profileId
                            ) service.reload()
                        }
                    }
                }.onFailure { Logs.w(it) }
            }
        }

        private fun handleWake(longSleep: Boolean, screenOn: Boolean = false) {
            if (!state.connected || manualStopRequested || isSmartStopped) return
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastWake == 0L || now - lastWake >= 5_000L) {
                lastWake = now
                if (longSleep) proxy?.box?.wake()
                DefaultNetworkListener.refreshAfterWake()
                // SCREEN_ON is signalled by ServiceNotification after it resumes delivery.
                if (!screenOn) proxy?.looper?.triggerWakeup()
            }
            if (resetPending) {
                resetPending = false
                if (DataStore.wakeResetConnections) Libcore.resetAllConnections(true)
            }
        }

        val receiver = broadcastReceiver { ctx, intent ->
            when (intent.action) {
                Intent.ACTION_SHUTDOWN -> service.persistStats()
                Action.RELOAD -> service.reload()
                Action.PROFILES_DELETED -> syncDeletedMembers()
                Action.RESTART -> {
                    Logs.i("BaseService: received Action.RESTART, forcing full stopRunner(restart = true)")
                    service.stopRunner(restart = true)
                }
                Action.SWITCH_NEXT -> service.switchRelative(1)
                Action.SWITCH_PREVIOUS -> service.switchRelative(-1)
                Action.SWITCH_PROFILE -> service.switchProfile(intent.getLongExtra(Action.EXTRA_PROFILE_ID, 0L))
                Action.REFRESH_NOTIFICATION -> {
                    val egressIp = intent.getStringExtra(LandingIpManager.EXTRA_EGRESS_IP)
                    val egressCountry = intent.getStringExtra(LandingIpManager.EXTRA_EGRESS_COUNTRY)
                    val egressCountryCode = intent.getStringExtra(LandingIpManager.EXTRA_EGRESS_COUNTRY_CODE)
                    val egressProfileId = intent.getLongExtra(LandingIpManager.EXTRA_PROFILE_ID, -1L)
                    runOnDefaultDispatcher {
                        if (!egressIp.isNullOrBlank() || !egressCountry.isNullOrBlank() || !egressCountryCode.isNullOrBlank()) {
                            notification?.applyExternalEgressUpdate(egressIp, egressCountry, egressProfileId, egressCountryCode)
                        } else {
                            notification?.refreshLiveUpdate()
                        }
                    }
                }
                Action.REFRESH_SMART_AUTO_STOP -> {
                    smartAutoStopController?.refreshConfig(initialStart = false)
                }
                Action.SMART_RESUME -> {
                    service.smartResume(manual = true)
                }
                // Action.SWITCH_WAKE_LOCK -> runOnDefaultDispatcher { service.switchWakeLock() }
                PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        if (SagerNet.power.isDeviceIdleMode) {
                            // Doze mode: do NOT call proxy?.box?.sleep() / pauseManager.DevicePause().
                            // Pausing TUN inbound during Doze blocks background push notifications & sync,
                            // causing disconnects and socket timeouts when phone is idle for hours.
                            // Instead, only run a memory trim while keeping TUN/network completely alive.
                            resetPending = true
                            Libcore.forceGc()
                        } else {
                            handleWake(longSleep = true)
                        }
                    }
                }

                Action.RESET_UPSTREAM_CONNECTIONS -> {
                    Logs.i("BaseService: Action.RESET_UPSTREAM_CONNECTIONS received, resetting connections and restarting runner")
                    runOnDefaultDispatcher {
                        try {
                            Libcore.resetAllConnections(true)
                        } catch (e: Throwable) {
                            Logs.w(e)
                        }
                        LandingIpManager.clearCache(resetBackoff = true)
                        service.stopRunner(restart = true)
                        runOnMainDispatcher {
                            Util.collapseStatusBar(ctx)
                            Toast.makeText(
                                ctx,
                                ctx.getString(R.string.reset_connections_done),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }

                Action.SWITCH_PERFORMANCE_MODE -> {
                    val enabled = DataStore.performancePriorityMode
                    Logs.i("BaseService: SWITCH_PERFORMANCE_MODE received, enabled=$enabled")
                    proxy?.looper?.updatePerformanceMode(enabled)
                    if (!enabled) {
                        Libcore.forceGc()
                        System.gc()
                    }
                }

                Action.SWITCH_TRAFFIC_HISTORY -> {
                    val enabled = intent.getBooleanExtra(Action.EXTRA_ENABLED, DataStore.trafficHistoryEnabled)
                    Logs.i("BaseService: SWITCH_TRAFFIC_HISTORY received, enabled=$enabled")
                    proxy?.looper?.updateTrafficHistoryEnabled(enabled)
                    if (!enabled) {
                        TrafficStatsRecorder.clearSession()
                        LiveStatsRecorder.clear()
                    }
                }

                Intent.ACTION_SCREEN_OFF -> {
                    // Do NOT call proxy?.box?.sleep() / pauseManager.DevicePause().
                    // Pausing the core on screen off kills idle TCP keepalives and marks connections as dead,
                    // causing Telegram/WeChat to get stuck in "Connecting..." when switching apps or unlocking.
                    // Keep TUN/network completely alive without unnecessary GC thrashing.
                    // Record timestamp for smart passive wake-up: 0 background overhead, 0 extra power drain.
                    resetPending = true
                    lastScreenOffTime = android.os.SystemClock.elapsedRealtime()
                }

                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT -> {
                    val elapsedSinceOff = if (lastScreenOffTime > 0L) {
                        android.os.SystemClock.elapsedRealtime() - lastScreenOffTime
                    } else {
                        0L
                    }
                    lastScreenOffTime = 0L
                    handleWake(
                        longSleep = elapsedSinceOff >= 30_000L,
                        screenOn = intent.action == Intent.ACTION_SCREEN_ON,
                    )
                }

                Action.CLOSE -> service.stopRunner()

                else -> service.stopRunner()
            }
        }
        var closeReceiverRegistered = false

        val binder = Binder(this)
        var connectingJob: Job? = null
        var stopJob: Job? = null

        fun changeState(s: State, msg: String? = null) {
            if (state == s && msg == null) return
            state = s
            stoppingSinceElapsedMs = if (s == State.Stopping) SystemClock.elapsedRealtime() else 0L
            DataStore.serviceState = s
            runCatching { DataStore.serviceConnectedPersisted = (s == State.Connected) }
            binder.stateChanged(s, msg)
            runOnDefaultDispatcher {
                runCatching { io.nekohasekai.sagernet.widget.OwnBoxWidgetProvider.updateWidgets(SagerNet.application) }
            }
            if (s == State.Stopping || s == State.Stopped || s == State.Idle) {
                notification?.listenPostSpeed = false
                if (s == State.Stopped || s == State.Idle) {
                    NotificationManagerCompat.from(SagerNet.application).cancel(ServiceNotification.notificationId)
                    SagerNet.notification.cancel(ServiceNotification.notificationId)
                }
            } else if (s != State.Suspended) {
                runOnDefaultDispatcher {
                    notification?.postStateUpdate(s)
                }
            }
        }
    }

    class Binder(private var data: Data? = null) : ISagerNetService.Stub(), CoroutineScope,
        AutoCloseable {
        private val callbackLock = Any()

        private val callbacks = object : RemoteCallbackList<ISagerNetServiceCallback>() {
            override fun onCallbackDied(callback: ISagerNetServiceCallback?, cookie: Any?) {
                super.onCallbackDied(callback, cookie)
                if (callback != null) {
                    synchronized(callbackLock) {
                        callbackIdMap.remove(callback.asBinder())
                    }
                }
            }
        }

        val callbackIdMap = ConcurrentHashMap<IBinder, Int>()

        override val coroutineContext = Dispatchers.Main.immediate + Job()

        override fun getState(): Int = (data?.state ?: State.Idle).ordinal
        override fun getProfileName(): String = data?.proxy?.displayProfileName ?: "Idle"

        fun hasForegroundCallback(): Boolean =
            callbackIdMap.containsValue(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND)

        fun callbackIdOf(cb: ISagerNetServiceCallback): Int? =
            callbackIdMap[cb.asBinder()]

        override fun registerCallback(cb: ISagerNetServiceCallback, id: Int) {
            if (id == SagerConnection.CONNECTION_ID_RESTART_BG) {
                Runtime.getRuntime().exit(0)
                return
            }
            val token = cb.asBinder()
            synchronized(callbackLock) {
                if (callbackIdMap.containsKey(token)) {
                    callbackIdMap[token] = id
                } else if (callbacks.register(cb)) {
                    callbackIdMap[token] = id
                }
            }
            if (id == SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND) {
                data?.proxy?.looper?.triggerWakeup()
            }
        }

        private val broadcastMutex = Mutex()

        suspend fun broadcast(work: (ISagerNetServiceCallback) -> Unit) {
            broadcastMutex.withLock {
                val count = callbacks.beginBroadcast()
                try {
                    repeat(count) {
                        try {
                            work(callbacks.getBroadcastItem(it))
                        } catch (_: RemoteException) {
                        } catch (_: Exception) {
                        }
                    }
                } finally {
                    callbacks.finishBroadcast()
                }
            }
        }

        suspend fun broadcastSelectorUpdate(id: Long) {
            broadcast { cb ->
                when (callbackIdOf(cb)) {
                    SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND,
                    SagerConnection.CONNECTION_ID_TILE,
                    SagerConnection.CONNECTION_ID_STRATEGY_FOREGROUND,
                    -> cb.cbSelectorUpdate(id)
                }
            }
        }

        override fun unregisterCallback(cb: ISagerNetServiceCallback) {
            val token = cb.asBinder()
            synchronized(callbackLock) {
                callbackIdMap.remove(token)
                callbacks.unregister(cb)
            }
        }

        override fun resetTraffic(profileIds: LongArray) {
            launch(Dispatchers.Default) {
                data?.proxy?.looper?.resetTraffic(profileIds)
            }
        }

        override fun urlTest(): Int {
            val proxy = data?.proxy ?: error("core not started")
            val box = proxy.box ?: error("core not started")
            val bean = proxy.profile.vmessBean
            try {
                return Libcore.urlTest(box, DataStore.connectionTestURL, DataStore.connectionTestTimeout)
            } catch (e: Exception) {
                val message = e.readableMessage
                val hint = bean?.encryptionHint(message)
                val friendly = Protocols.genFriendlyMsg(message)
                error(if (hint == null) friendly else "$friendly · ${SagerNet.application.getString(hint.message)}")
            }
        }

        override fun urlTestCustomUrl(url: String, timeoutMs: Int): Int {
            if (data?.proxy?.box == null) {
                error("core not started")
            }
            try {
                // urlTestFull 直接经 default outbound 拨号，完全绕过路由规则，杜绝 geosite:cn 等分流劫持
                return Libcore.urlTestFull(
                    data!!.proxy!!.box, url, timeoutMs
                )
            } catch (e: Exception) {
                error(Protocols.genFriendlyMsg(e.readableMessage))
            }
        }

        override fun urlTestActiveAmneziaWG(profileId: Long, url: String, timeoutMs: Int): Int {
            val current = data ?: return 0
            val proxy = current.proxy ?: return 0
            if (current.state != State.Connected || proxy.profile.id != profileId ||
                DataStore.selectedProxy != profileId || proxy.profile.wgBean?.isAwg != true || !proxy.isInitialized()
            ) return 0

            val box = proxy.box
            val latency = Libcore.urlTest(box, url, timeoutMs)
            return if (current.state == State.Connected && current.proxy === proxy &&
                proxy.profile.id == profileId && DataStore.selectedProxy == profileId
            ) latency else 0
        }

        override fun postNotificationSpeed(speed: io.nekohasekai.sagernet.aidl.SpeedDisplayData) {
            launch { data?.notification?.postNotificationSpeedUpdate(speed) }
        }

        override fun getActiveStrategySnapshotJson(): String {
            val currentData = data ?: return ""
            if (currentData.state != State.Connected) return ""
            val proxy = currentData.proxy ?: return ""
            return StrategySnapshotHelper.getOrCheckSnapshotJson(proxy, forceCheck = false)
        }

        override fun checkActiveStrategyNowJson(): String {
            val currentData = data ?: return ""
            if (currentData.state != State.Connected) return ""
            val proxy = currentData.proxy ?: return ""
            return StrategySnapshotHelper.getOrCheckSnapshotJson(proxy, forceCheck = true)
        }

        override fun pinActiveStrategyMember(memberProfileId: Long): String {
            val currentData = data ?: return ""
            if (currentData.state != State.Connected) return ""
            return StrategySnapshotHelper.pinMemberAndSnapshotJson(currentData, memberProfileId)
        }

        override fun getActiveConnectionsJson(): String {
            val currentData = data ?: return ""
            if (currentData.state != State.Connected) return ""
            val box = currentData.proxy?.box ?: return ""
            return runCatching { box.getConnectionsJSON() }.getOrDefault("")
        }

        private val topologyProbeRunning = java.util.concurrent.atomic.AtomicBoolean()

        override fun probeNodeTopologyExitIp(profileId: Long): String = probeNodeTopology(profileId, null)

        override fun probeNodeTopologyJson(profileId: Long, id: String): String = probeNodeTopology(profileId, id)

        private fun probeNodeTopology(profileId: Long, id: String?): String {
            val current = data ?: return "inactive"
            if (current.state != State.Connected || DataStore.selectedProxy != profileId) return "inactive"
            val proxy = current.proxy?.takeIf { it.isInitialized() && it.profile.id == profileId } ?: return "inactive"
            val config = proxy.config
            val tag = config.profileTagMap[profileId] ?: return "unavailable"
            if (tag.isBlank() || tag in setOf("proxy", "direct", "block", "bypass") ||
                proxy.profile.type in setOf(ProxyEntity.TYPE_BALANCER, ProxyEntity.TYPE_CONFIG, ProxyEntity.TYPE_NEKO) ||
                config.profileTagMap.count { it.value == tag } != 1 ||
                config.outboundTagProfileMap[tag]?.let { it != profileId } == true
            ) return "unavailable"
            val box = proxy.box
            if (!topologyProbeRunning.compareAndSet(false, true)) return "busy"
            return try {
                val answer = if (id == null) box.probeTopologyExitIP(tag) else box.probeTopologyExitJSON(tag, id)
                if (data !== current || current.proxy !== proxy || current.state != State.Connected ||
                    proxy.profile.id != profileId || DataStore.selectedProxy != profileId || proxy.box !== box
                ) return "inactive"
                answer.takeIf { it.isNotBlank() } ?: "failed"
            } catch (_: Exception) {
                "failed"
            } finally {
                topologyProbeRunning.set(false)
            }
        }

        override fun getNodeTopologyConnectionsJson(profileId: Long, strategyIds: LongArray): String {
            val current = data ?: return ""
            if (current.state != State.Connected) return ""
            val proxy = current.proxy?.takeIf { it.isInitialized() } ?: return ""
            val currentProfileId = proxy.profile.id
            val config = proxy.config
            val box = proxy.box
            return runCatching {
                val monitor = DataStore.enableConnectionsMonitor
                val active = if (monitor) {
                    box.getConnectionsJSON().takeIf { it.isNotBlank() }
                        ?.let { JSONObject(it).optJSONArray("connections") }
                } else null
                val owners = mutableMapOf<String, MutableSet<Long>>()
                fun record(id: Long, tag: String) {
                    if (id > 0 && tag.isNotBlank() && tag !in setOf("direct", "block", "bypass", "proxy")) {
                        owners.getOrPut(tag) { mutableSetOf() }.add(id)
                    }
                }
                config.profileTagMap.forEach { (id, tag) -> record(id, tag) }
                config.balancerTagMap.forEach { (id, tag) -> record(id, tag) }
                config.outboundTagProfileMap.forEach { (tag, id) -> record(id, tag) }
                val traces = (0 until (active?.length() ?: 0)).mapNotNull { index ->
                    val item = active?.optJSONObject(index) ?: return@mapNotNull null
                    if (!item.optBoolean("active", false)) return@mapNotNull null
                    if (item.optLong("upload") <= 0 && item.optLong("download") <= 0) return@mapNotNull null
                    val chain = item.optJSONArray("chains") ?: return@mapNotNull null
                    val tags = (0 until minOf(chain.length(), 23)).map { chain.optString(it) }.filter { it.isNotBlank() }
                    val measuredGroup = item.optString("strategyGroup")
                    val measuredMember = item.optString("strategyMember")
                    // Native measurement is keyed by this exact connection UUID. Keep
                    // it only when the group was also on the router's recorded chain.
                    if (measuredGroup in tags && measuredMember.isNotBlank() && measuredMember !in tags) {
                        tags + measuredMember
                    } else tags
                }
                val summary = NodeTopology.summarize(profileId, traces.asSequence(), owners)
                val rows = JSONArray()
                summary.rows.forEach { row ->
                    val ids = JSONArray()
                    row.path.forEach { ids.put(it ?: JSONObject.NULL) }
                    rows.put(JSONObject().put("count", row.count).put("ids", ids))
                }
                val strategies = JSONObject()
                for (id in strategyIds.distinct().take(6)) {
                    val tag = config.balancerTagMap[id] ?: continue
                    if (owners[tag]?.singleOrNull() != id) continue
                    // For a different profile, do not show this group's preferred
                    // member unless a trace actually puts it on the viewed route.
                    val relevant = traces.filter { path ->
                        tag in path && (id == profileId || NodeTopology.observed(profileId, path, owners) != null)
                    }
                    if (id != currentProfileId && profileId != currentProfileId && relevant.isEmpty()) continue
                    val snap = box.getGroupSnapshotJSON(tag).takeIf { it.isNotBlank() }?.let { JSONObject(it) } ?: continue
                    if (snap.optString("groupTag") != tag) continue
                    val members = snap.optJSONArray("members") ?: continue
                    val allowed = (0 until members.length()).mapNotNull { members.optJSONObject(it)?.optString("tag") }
                        .filter { it.isNotBlank() }.toSet()
                    val counts = linkedMapOf<Long, Int>()
                    var unknown = 0
                    for (path in relevant) {
                        val member = NodeTopology.strategyMember(tag, path, allowed, owners)
                        if (member == null || member in config.balancerTagMap) unknown++
                        else counts[member] = (counts[member] ?: 0) + 1
                    }
                    val activeTag = snap.optString("activeTag")
                    val pin = snap.optString("pinnedTag")
                    val singleChoice = (!snap.optBoolean("balanceEnabled") &&
                        snap.optString("strategyType") in setOf("autoselect", "leastPing")) ||
                        (pin.isNotBlank() && pin == activeTag)
                    val chosen = if (singleChoice && activeTag in allowed) {
                        owners[activeTag]?.singleOrNull()?.takeUnless { it in config.balancerTagMap }
                    } else null
                    strategies.put(id.toString(), JSONObject()
                        .put("chosen", chosen ?: JSONObject.NULL)
                        .put("multi", !singleChoice)
                        .put("unknown", unknown)
                        .put("members", JSONArray().apply {
                            counts.entries.take(12).forEach { (member, count) ->
                                put(JSONObject().put("id", member).put("count", count))
                            }
                        }))
                }
                if (data !== current || current.proxy !== proxy || current.state != State.Connected ||
                    proxy.profile.id != currentProfileId || proxy.box !== box || monitor != DataStore.enableConnectionsMonitor
                ) return ""
                JSONObject().put("rows", rows).put("total", summary.total)
                    .put("hasTrafficData", active != null).put("strategies", strategies).toString()
            }.getOrDefault("")
        }

        override fun closeActiveConnection(id: String): Boolean {
            val currentData = data ?: return false
            if (currentData.state != State.Connected) return false
            val box = currentData.proxy?.box ?: return false
            return runCatching { box.closeConnection(id) }.getOrDefault(false)
        }

        override fun closeAllActiveConnections() {
            val currentData = data ?: return
            if (currentData.state != State.Connected) return
            val box = currentData.proxy?.box ?: return
            runCatching { box.closeAllConnections() }
        }

        override fun clearClosedConnections() {
            val currentData = data ?: return
            if (currentData.state != State.Connected) return
            val box = currentData.proxy?.box ?: return
            runCatching { box.clearClosedConnections(currentData.proxy?.looper?.recordHistory == true) }
        }

        override fun queryActiveDnsJson(paramsJson: String): String {
            val currentData = data ?: return """{"error":"stopped"}"""
            if (currentData.state != State.Connected) return """{"error":"stopped"}"""
            val box = currentData.proxy?.box ?: return """{"error":"stopped"}"""
            return runCatching { box.queryDnsJSON(paramsJson) }
                .getOrElse { """{"error":"query failed"}""" }
        }

        override fun runActiveNatTestJson(paramsJson: String): String {
            val currentData = data ?: return """{"error":"unavailable"}"""
            if (currentData.state != State.Connected) return """{"error":"unavailable"}"""
            val box = currentData.proxy?.box ?: return """{"error":"unavailable"}"""
            return runCatching { box.runNatTestJSON(paramsJson) }
                .getOrElse { """{"error":"unavailable"}""" }
        }

        override fun cancelActiveNatTest() {
            runCatching { Libcore.cancelNatTest() }
        }

        override fun startActiveToolboxSpeedTest(paramsJson: String): Boolean {
            val currentData = data ?: return false
            if (currentData.state != State.Connected) return false
            val box = currentData.proxy?.box ?: return false
            return runCatching { box.startToolboxSpeedTestAsync(paramsJson) }.getOrDefault(false)
        }

        override fun getActiveToolboxSpeedTestJson(): String {
            val currentData = data ?: return "{}"
            if (currentData.state != State.Connected) return "{}"
            val box = currentData.proxy?.box ?: return "{}"
            return runCatching { box.getToolboxSpeedTestStateJSON() }.getOrDefault("{}")
        }

        override fun cancelActiveToolboxSpeedTest() {
            runCatching { Libcore.cancelToolboxSpeedTest() }
        }

        override fun updateToolboxSpeedNotification(requestId: String, direct: Boolean, txRate: Long, rxRate: Long) {
            launch {
                data?.notification?.updateToolboxSpeed(requestId, direct, txRate, rxRate)
            }
        }

        override fun clearToolboxSpeedNotification(requestId: String) {
            launch {
                data?.notification?.clearToolboxSpeed(requestId)
            }
        }

        override fun probeActiveToolboxSpeedTestJson(paramsJson: String): String {
            val box = if (data?.state == State.Connected) data?.proxy?.box else null
            return if (box != null) {
                runCatching { box.probeToolboxSpeedTestJSON(paramsJson) }.getOrDefault("{}")
            } else {
                """{"error":"route-lost"}"""
            }
        }

        override fun listActiveToolboxSpeedTestServersJson(paramsJson: String): String {
            val box = if (data?.state == State.Connected) data?.proxy?.box else null
            return if (box != null) {
                runCatching { box.listToolboxSpeedTestServersJSON(paramsJson) }.getOrDefault("[]")
            } else {
                """{"status":"route-lost","servers":[]}"""
            }
        }

        override fun cancelToolboxRequest(id: String) {
            Libcore.cancelToolboxRequest(id)
        }

        override fun traceActiveRouteJson(paramsJson: String): String {
            val currentData = data ?: return """{"error":"stopped"}"""
            if (currentData.state != State.Connected) return """{"error":"stopped"}"""
            val box = currentData.proxy?.box ?: return """{"error":"stopped"}"""
            return runCatching { box.traceRouteJSON(paramsJson) }
                .getOrElse { """{"error":"failed"}""" }
        }

        override fun traceActiveDnsJson(paramsJson: String): String {
            val currentData = data ?: return """{"error":"stopped"}"""
            if (currentData.state != State.Connected) return """{"error":"stopped"}"""
            val box = currentData.proxy?.box ?: return """{"error":"stopped"}"""
            return runCatching { box.traceDNSJSON(paramsJson) }
                .getOrElse { """{"error":"failed"}""" }
        }

        override fun refreshRuleSet(tag: String, url: String): String {
            val box = data?.takeIf { it.state == State.Connected }?.proxy?.box ?: return "VPN unavailable"
            return runCatching { Libcore.refreshRuleSet(box, tag, url) }
                .fold({ "" }, { it.readableMessage })
        }

        override fun listLocalRuleSetsJson(): String {
            val box = if (data?.state == State.Connected) data?.proxy?.box else null
            return runCatching { Libcore.listLocalRuleSetsJSON(box) }
                .getOrElse { """{"error":"failed"}""" }
        }

        override fun lookupRuleSetsJson(paramsJson: String): String {
            val box = if (data?.state == State.Connected) data?.proxy?.box else null
            return runCatching { Libcore.lookupRuleSetsJSON(box, paramsJson) }
                .getOrElse { """{"error":"failed"}""" }
        }

        override fun exportRedactedRuntimeConfigFile(): String {
            val snapshot = RuntimeConfigSnapshotStore.currentSnapshot()
                ?: return JSONObject()
                    .put("ok", false)
                    .put("reason", "empty")
                    .toString()
            return try {
                val effective = snapshot.effectiveConfigJson?.takeIf { it.isNotBlank() }
                val usedEffectiveCore = effective != null
                val targetJson = effective ?: snapshot.rawConfigJson
                val redacted = moe.matsuri.nb4a.utils.RuntimeConfigRedactor.redact(targetJson)
                val exportDir = File(SagerNet.application.cacheDir, "export").apply { mkdirs() }
                val file = File(exportDir, "ownbox_runtime_config_${System.currentTimeMillis()}.json")
                file.writeText(redacted.json, Charsets.UTF_8)
                RuntimeConfigSnapshotStore.pruneExportDir(exportDir)
                val stats = redacted.stats
                val statsObj = JSONObject()
                    .put("redactedCredentials", stats.redactedCredentials)
                    .put("redactedServers", stats.redactedServers)
                    .put("redactedPathsAndUrls", stats.redactedPathsAndUrls)
                    .put("redactedTags", stats.redactedTags)
                    .put("outboundCount", stats.outboundCount)
                    .put("endpointCount", stats.endpointCount)
                    .put("dnsServerCount", stats.dnsServerCount)
                    .put("routeRuleCount", stats.routeRuleCount)
                    .put("ruleSetCount", stats.ruleSetCount)
                JSONObject()
                    .put("ok", true)
                    .put("path", file.absolutePath)
                    .put("source", snapshot.source.wireName)
                    .put("usedEffectiveCore", usedEffectiveCore)
                    .put("sizeBytes", file.length())
                    .put("capturedAtMs", snapshot.capturedAtMs)
                    .put("serviceMode", snapshot.serviceMode)
                    .put("profileType", snapshot.profileType)
                    .put("hasAmneziaWG", snapshot.hasAmneziaWG)
                    .put("externalSummary", snapshot.externalSummary)
                    .put("startupError", snapshot.startupError.orEmpty())
                    .put("stats", statsObj)
                    .toString()
            } catch (e: Exception) {
                Logs.w("exportRedactedRuntimeConfigFile failed", e)
                JSONObject()
                    .put("ok", false)
                    .put("reason", "error")
                    .toString()
            }
        }

        private var lastPssReadAtMs = 0L
        private var cachedPssBytes = 0L

        override fun liveStats(session: Long, afterSerial: Long): LiveStatsBatch {
            return LiveStatsRecorder.batch(session, afterSerial)
        }

        override fun getServicePssBytes(): Long {
            val currentData = data ?: return 0L
            if (currentData.state != State.Connected) return 0L
            val now = SystemClock.elapsedRealtime()
            if (cachedPssBytes > 0L && now - lastPssReadAtMs < 4500L) {
                return cachedPssBytes
            }
            val pssKb = Debug.getPss()
            val bytes = if (pssKb > 0L) pssKb * 1024L else 0L
            lastPssReadAtMs = now
            cachedPssBytes = bytes
            return bytes
        }

        private fun drainActiveBoxAppTraffic() {
            val currentData = data ?: return
            if (currentData.state != State.Connected) return
            val proxy = currentData.proxy ?: return
            if (proxy.looper?.recordHistory != true) return
            proxy.box.let { box ->
                runCatching { box.sampleTrafficReport() }.onFailure { Logs.w(it) }
                runCatching { box.drainAppTrafficDeltaJSON(false) }.getOrNull()?.let { json ->
                    TrafficStatsRecorder.recordAppDeltasJson(json)
                }
                runCatching { box.drainToolboxTrafficDeltasJSON() }.getOrNull()?.let { json ->
                    TrafficStatsRecorder.recordToolboxDeltasJson(json)
                }
            }
        }

        override fun getPendingToolboxTrafficJson(): String {
            drainActiveBoxAppTraffic()
            return TrafficStatsRecorder.getPendingToolboxJson()
        }

        override fun flushTrafficStats() {
            if (!DataStore.trafficHistoryEnabled) return
            drainActiveBoxAppTraffic()
            TrafficStatsRecorder.flushToDb(force = true)
        }

        override fun getSessionTrafficStatsJson(): String {
            drainActiveBoxAppTraffic()
            return TrafficStatsRecorder.getSessionJson()
        }

        override fun getPendingTrafficStatsJson(): String {
            drainActiveBoxAppTraffic()
            return TrafficStatsRecorder.getPendingJson()
        }

        override fun clearSessionTrafficStats() {
            TrafficStatsRecorder.clearSession()
        }

        override fun deleteProfileTrafficStats(profileId: Long) {
            TrafficStatsRecorder.removeProfile(profileId)
        }

        fun stateChanged(s: State, msg: String?) = launch {
            val profileName = profileName
            broadcast { it.stateChanged(s.ordinal, profileName, msg) }
        }

        fun missingPlugin(pluginName: String) = launch {
            val profileName = profileName
            broadcast { it.missingPlugin(profileName, pluginName) }
        }

        override fun close() {
            synchronized(callbackLock) {
                callbacks.kill()
                callbackIdMap.clear()
            }
            cancel()
            data = null
        }
    }

    interface Interface {
        val data: Data
        val tag: String
        fun createNotification(profileName: String): ServiceNotification

        fun onBind(intent: Intent): IBinder? =
            if (intent.action == Action.SERVICE) data.binder else null

        fun detachService() {
            if (DataStore.baseService !== this) return
            DataStore.baseService = null
            data.changeState(State.Stopped)
        }

        fun switchProfile(id: Long) {
            if (id <= 0L) return
            DataStore.selectedProxy = id
            reload(allowSelector = true)
        }

        fun switchRelative(step: Int) {
            val current = DataStore.selectedProxy.takeIf { it > 0L } ?: data.proxy?.profile?.id ?: return
            val target = io.nekohasekai.sagernet.database.ProfileOrder.neighbour(current, step) ?: return
            switchProfile(target.id)
        }

        fun reload(allowSelector: Boolean = false) {
            if (DataStore.selectedProxy == 0L) {
                stopRunner(false, (this as Context).getString(R.string.profile_empty))
                return
            }
            val requestedId = DataStore.selectedProxy
            if (allowSelector && canReloadSelector(requestedId)) {
                val proxy = data.proxy ?: return
                val box = runCatching { proxy.box }.getOrNull()
                val tag = proxy.config.profileTagMap[requestedId] ?: ""
                if (box != null && tag.isNotBlank()) {
                    try {
                        val selected = box.selectOutbound(tag)
                        if (!selected) {
                            Logs.w("selectOutbound($tag) returned false, restarting service")
                        } else {
                            val newProfileId = requestedId
                            val newProfile = SagerDatabase.proxyDao.getById(newProfileId)
                            if (newProfile != null) {
                                proxy.profile = newProfile
                                proxy.config.mainEntId = newProfileId
                                DataStore.currentProfile = newProfileId
                                runCatching { StrategySnapshotHelper.applyPersistedPin(proxy) }
                                ActiveOutboundTracker.onProfileSwitched(newProfile)
                                runCatching { ActiveOutboundTracker.checkAndUpdate(data) }
                                LandingIpManager.clearCache(resetBackoff = true)
                                val newTitle = ActiveOutboundTracker.formatNotificationTitle(newProfile)
                                proxy.displayProfileName = newTitle
                                runOnDefaultDispatcher {
                                    proxy.looper?.selectMain(newProfileId)
                                    proxy.looper?.triggerWakeup()
                                    data.notification?.refresh(newTitle)
                                    runCatching { io.nekohasekai.sagernet.widget.OwnBoxWidgetProvider.updateWidgets(SagerNet.application) }
                                    data.binder.broadcastSelectorUpdate(newProfileId)
                                }
                            }
                            return
                        }
                    } catch (e: Exception) {
                        Logs.w("Failed to selectOutbound($tag): ${e.message}, restarting service")
                    }
                }
            }
            val s = data.state
            when {
                s == State.Suspended -> {
                    Logs.d("BaseService: ignore reload while suspended by Smart Auto-Stop")
                }
                s == State.Stopped -> startRunner()
                s.canStop -> stopRunner(true)
                else -> {
                    Logs.w("State $s encountered during reload, restarting runner")
                    stopRunner(true)
                }
            }
        }

        fun canReloadSelector(profileId: Long): Boolean {
            val proxy = data.proxy ?: return false
            runCatching { proxy.box }.getOrNull() ?: return false
            if (data.state != State.Connected) return false
            if (proxy.config.selectorGroupId < 0L) return false
            if (profileId <= 0L) return false
            if (proxy.config.balancerMemberMap[profileId]?.isEmpty() == true) return false
            // A newly selected AWG peer must confirm its own handshake before we report Connected.
            if (profileId != proxy.profile.id && SagerDatabase.proxyDao.getById(profileId)?.wgBean?.isAwg == true) return false
            val tag = proxy.config.profileTagMap[profileId]
            return !tag.isNullOrBlank()
        }

        suspend fun startProcesses() {
            data.proxy!!.launch()
        }

        fun startRunner() {
            this as Context
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(Intent(this, javaClass))
            else startService(Intent(this, javaClass))
        }

        fun deleteCorruptedCacheDb() {
            val context = this as Context
            val candidates = mutableListOf<File>()

            runCatching {
                candidates.add(File(context.cacheDir, "cache.db"))
                context.cacheDir.listFiles { f -> f.name.startsWith("cache.db") }?.let { candidates.addAll(it) }
            }
            runCatching {
                candidates.add(File(context.filesDir, "cache.db"))
                context.filesDir.listFiles { f -> f.name.startsWith("cache.db") }?.let { candidates.addAll(it) }
            }
            runCatching {
                candidates.add(File(context.noBackupFilesDir, "cache.db"))
                context.noBackupFilesDir.listFiles { f -> f.name.startsWith("cache.db") }?.let { candidates.addAll(it) }
            }
            runCatching {
                context.filesDir.parentFile?.let { parent ->
                    val parentCache = File(parent, "cache")
                    if (parentCache.exists()) {
                        candidates.add(File(parentCache, "cache.db"))
                        parentCache.listFiles { f -> f.name.startsWith("cache.db") }?.let { candidates.addAll(it) }
                    }
                }
            }

            candidates.distinctBy { it.absolutePath }.forEach { file ->
                runCatching {
                    if (file.exists()) {
                        val deleted = file.delete()
                        Logs.i("Auto-recovery: delete cache file ${file.absolutePath}, success=$deleted")
                    }
                }.onFailure {
                    Logs.w("Auto-recovery: failed to delete ${file.absolutePath}", it)
                }
            }
        }

        suspend fun killProcesses(): Throwable? {
            val proxy = data.proxy
            val serviceId = Integer.toHexString(System.identityHashCode(data))
            val proxyId = proxy?.let { Integer.toHexString(System.identityHashCode(it)) } ?: "none"
            var cleanupError: Throwable? = null
            fun recordCleanupFailure(stage: String, error: Throwable) {
                if (cleanupError == null) {
                    cleanupError = error
                } else if (cleanupError !== error) {
                    cleanupError?.addSuppressed(error)
                }
                Logs.w(
                    "ServiceLifecycleTrace serviceId=$serviceId proxyId=$proxyId " +
                        "profileId=${proxy?.profile?.id ?: -1L} stage=$stage failed " +
                        "type=${error.javaClass.name} message=${error.message}"
                )
            }
            Logs.i(
                "ServiceLifecycleTrace serviceId=$serviceId proxyId=$proxyId " +
                    "profileId=${proxy?.profile?.id ?: -1L} stage=kill begin"
            )
            try {
                if (proxy != null) {
                    val closeDone = CompletableDeferred<Result<Unit>>()
                    CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
                        closeDone.complete(runCatching { proxy.close() })
                    }
                    val result = withTimeoutOrNull(5000L) { closeDone.await() }
                    if (result == null) {
                        val error = TimeoutException("proxy.close timed out after 5000ms")
                        recordCleanupFailure("proxy-close", error)
                    } else {
                        val error = result.exceptionOrNull()
                        if (error != null) {
                            recordCleanupFailure("proxy-close", error)
                        } else {
                            Logs.i(
                                "ServiceLifecycleTrace serviceId=$serviceId proxyId=$proxyId " +
                                    "profileId=${proxy.profile.id} stage=proxy-close success"
                            )
                        }
                    }
                }
            } catch (error: Throwable) {
                recordCleanupFailure("proxy-close", error)
            }

            releaseWakeLock()?.let { error ->
                recordCleanupFailure("wake-lock-release", error)
            }

            try {
                val stopped = withTimeoutOrNull(1500L) {
                    DefaultNetworkListener.stop(this)
                    true
                }
                if (stopped == null) {
                    val error = TimeoutException("DefaultNetworkListener.stop timed out after 1500ms")
                    recordCleanupFailure("network-listener-stop", error)
                }
            } catch (error: Throwable) {
                recordCleanupFailure("network-listener-stop", error)
            }

            Logs.i(
                "ServiceLifecycleTrace serviceId=$serviceId proxyId=$proxyId " +
                    "profileId=${proxy?.profile?.id ?: -1L} stage=kill done " +
                    "hasCleanupError=${cleanupError != null}"
            )
            return cleanupError
        }

        fun stopRunner(restart: Boolean = false, msg: String? = null) {
            val serviceId = Integer.toHexString(System.identityHashCode(data))
            val proxy = data.proxy
            val proxyId = proxy?.let { Integer.toHexString(System.identityHashCode(it)) } ?: "none"
            val caller = Thread.currentThread().stackTrace.firstOrNull { frame ->
                frame.className != Thread::class.java.name && frame.methodName != "stopRunner"
            }?.let { frame -> "${frame.className}.${frame.methodName}:${frame.lineNumber}" }
                ?: "unknown"
            Logs.i(
                "ServiceStopTrace serviceId=$serviceId proxyId=$proxyId restart=$restart " +
                    "state=${data.state} profileId=${proxy?.profile?.id ?: -1L} " +
                    "hasMessage=${msg != null} caller=$caller"
            )
            if (data.state == State.Stopping) {
                val stuckElapsedMs = if (data.stoppingSinceElapsedMs > 0L) {
                    SystemClock.elapsedRealtime() - data.stoppingSinceElapsedMs
                } else 0L
                if (stuckElapsedMs < 8000L) {
                    if (restart) {
                        data.pendingRestart = true
                        data.manualStopRequested = false
                    } else {
                        data.pendingRestart = false
                        data.isRestarting = false
                        data.manualStopRequested = true
                    }
                    Logs.i(
                        "ServiceStopTrace serviceId=$serviceId proxyId=$proxyId " +
                            "stage=ignored-already-stopping pendingRestart=${data.pendingRestart}"
                    )
                    return
                }
                Logs.w(
                    "ServiceStopTrace serviceId=$serviceId proxyId=$proxyId " +
                        "stage=forced-recovery-stuck-stopping elapsedMs=$stuckElapsedMs"
                )
                data.stopJob?.cancel()
                data.stopJob = null
            }

            LandingIpManager.clearCache(resetBackoff = true)
            DataStore.mixedInboundAuthed = false
            data.pendingRestart = restart
            if (!restart) {
                DataStore.baseService = null
                DataStore.vpnService = null
                data.manualStopRequested = true
                data.cacheRecoveryAttempts = 0
                data.networkSwitchRetryAttempts = 0
                data.isSmartStopped = false
                data.smartStopReason = null
                runCatching { data.smartAutoStopController?.stop() }
                data.smartAutoStopController = null
            } else {
                data.manualStopRequested = false
            }

            this as Service
            data.isRestarting = restart

            // A failed handshake is final even while the tunnel is still being disposed.
            val startStop = SystemClock.elapsedRealtime()
            val awg = proxy?.profile?.wgBean?.isAwg == true
            fun mark(stage: String) {
                if (awg) Logs.i("AWG lifecycle stage=$stage elapsedMs=" + (SystemClock.elapsedRealtime() - startStop))
            }
            val reportNow = awg && data.state == State.Connecting && !restart && msg != null
            data.changeState(State.Stopping, if (reportNow) msg else null)
            val originalMessage = msg.takeUnless { reportNow }
            mark("stop-requested")

            data.stopJob = runOnMainDispatcher {
                var cleanupError: Throwable? = null
                fun recordCleanupFailure(stage: String, error: Throwable) {
                    if (cleanupError == null) {
                        cleanupError = error
                    } else if (cleanupError !== error) {
                        cleanupError?.addSuppressed(error)
                    }
                    Logs.w(
                        "ServiceStopTrace serviceId=$serviceId proxyId=$proxyId " +
                            "stage=$stage failed type=${error.javaClass.name} " +
                            "message=${error.message}"
                    )
                }

                try {
                    val activeConnectingJob = data.connectingJob
                    data.connectingJob = null
                    if (activeConnectingJob != null) {
                        activeConnectingJob.cancel()
                        val joined = withTimeoutOrNull(3000L) {
                            activeConnectingJob.join()
                            true
                        }
                        if (joined == null) {
                            recordCleanupFailure(
                                "connecting-job-cancel",
                                TimeoutException("connectingJob cancel/join timed out after 3000ms")
                            )
                        }
                    }
                } catch (error: Throwable) {
                    recordCleanupFailure("connecting-job-cancel", error)
                }

                mark("connect-job-finished")
                try {
                    data.notification?.destroy()
                } catch (error: Throwable) {
                    recordCleanupFailure("notification-destroy", error)
                } finally {
                    data.notification = null
                    NotificationManagerCompat.from(SagerNet.application).cancel(ServiceNotification.notificationId)
                    SagerNet.notification.cancel(ServiceNotification.notificationId)
                }

                try {
                    mark("notification-closed")
                    killProcesses()?.let { recordCleanupFailure("process-cleanup", it) }
                    mark("processes-closed")
                } catch (error: Throwable) {
                    recordCleanupFailure("process-cleanup-boundary", error)
                } finally {
                    runCatching { ActiveOutboundTracker.reset() }
                    data.proxy = null
                    data.isRestarting = false
                }

                cleanupError?.let { error ->
                    Logs.w(
                        "ServiceStopTrace serviceId=$serviceId proxyId=$proxyId " +
                            "stage=cleanup failed type=${error.javaClass.name} " +
                            "message=${error.message} suppressed=${error.suppressed.size} " +
                            "originalMessagePreserved=${originalMessage != null}"
                    )
                }

                val shouldRestartBeforeDelay = (restart || data.pendingRestart) && !data.manualStopRequested
                if (shouldRestartBeforeDelay) {
                    delay(100)
                }
                val shouldRestart = (restart || data.pendingRestart) && !data.manualStopRequested
                data.pendingRestart = false

                if (!shouldRestart) {
                    RuntimeConfigSnapshotStore.markStopped()
                    DataStore.baseService = null
                    DataStore.vpnService = null
                    try {
                        if (data.closeReceiverRegistered) {
                            unregisterReceiver(data.receiver)
                        }
                    } catch (error: Throwable) {
                        recordCleanupFailure("receiver-unregister", error)
                    } finally {
                        data.closeReceiverRegistered = false
                    }
                }

                try {
                    mark("stopped")
                    data.changeState(State.Stopped, originalMessage)
                } catch (error: Throwable) {
                    recordCleanupFailure("state-stopped", error)
                }
                Logs.i(
                    "ServiceStopTrace serviceId=$serviceId proxyId=$proxyId " +
                        "stage=stopped restart=$shouldRestart hasCleanupError=${cleanupError != null}"
                )

                try {
                    // stop the service if nothing has bound to it
                    if (shouldRestart) {
                        data.state = State.Stopped
                        startRunner()
                    } else {
                        stopSelf()
                    }
                } catch (error: Throwable) {
                    recordCleanupFailure("service-finish", error)
                } finally {
                    if (data.stopJob === coroutineContext[Job]) {
                        data.stopJob = null
                    }
                }
            }
        }

        fun persistStats() {
            // TODO NEW save app stats?
        }

        fun smartSuspend(matchedLabel: String) {
            if (data.state != State.Connecting && data.state != State.Connected) return
            this as Service
            data.isRestarting = false
            data.isSmartStopped = true
            data.smartStopReason = matchedLabel
            val fallbackTitle = (data.proxy?.profile ?: SagerDatabase.proxyDao.getById(DataStore.selectedProxy))
                ?.let { ActiveOutboundTracker.formatNotificationTitle(it) }
                ?: getString(R.string.app_name)
            runOnMainDispatcher {
                try {
                    val activeConnectingJob = data.connectingJob
                    data.connectingJob = null
                    if (activeConnectingJob != null) {
                        activeConnectingJob.cancel()
                        withTimeoutOrNull(3000L) {
                            activeConnectingJob.join()
                        } ?: Logs.w("SmartAutoStop: connectingJob cancel timed out after 3000ms")
                    }
                } catch (e: Throwable) {
                    Logs.w("SmartAutoStop: connectingJob cancel error", e)
                }
                ActiveOutboundTracker.reset()
                if (data.notification == null) {
                    data.notification = createNotification(fallbackTitle)
                }
                data.notification?.listenPostSpeed = false
                try {
                    killProcesses()
                } catch (e: Throwable) {
                    Logs.w("SmartAutoStop: killProcesses error", e)
                } finally {
                    data.proxy = null
                }
                data.changeState(State.Suspended)
                data.notification?.postSuspendedState(matchedLabel)
            }
        }

        fun smartResume(manual: Boolean) {
            if (data.state != State.Suspended && !data.isSmartStopped) return
            this as Context
            if (manual) {
                data.smartAutoStopController?.onManualOverride()
            }
            data.isSmartStopped = false
            data.smartStopReason = null
            if (this is VpnService && android.net.VpnService.prepare(this) != null) {
                if (manual) {
                    startActivity(
                        Intent(this, io.nekohasekai.sagernet.ui.VpnRequestActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    stopRunner(false, null)
                } else {
                    stopRunner(false, getString(R.string.vpn_permission_denied))
                }
                return
            }
            runCatching { data.notification?.detachWithoutCancel() }
            data.notification = null
            data.state = State.Stopped
            startRunner()
        }

        // networks
        var upstreamInterfaceName: String?

        suspend fun preInit() {
            try {
                Libcore.setNetworkChangeResetConnections(DataStore.networkChangeResetConnections)
            } catch (e: Throwable) {
                Logs.w(e)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val active = SagerNet.underlyingNetwork ?: SagerNet.connectivity.activeNetwork
                if (active != null) {
                    if (SagerNet.underlyingNetwork == null) {
                        SagerNet.underlyingNetwork = active
                    }
                    val activeLink = SagerNet.connectivity.getLinkProperties(active)
                    if (upstreamInterfaceName == null) {
                        upstreamInterfaceName = activeLink?.interfaceName
                    }
                    NetworkIPv6Detector.syncToCore(activeLink)
                } else {
                    NetworkIPv6Detector.syncToCore(null)
                }
            } else {
                NetworkIPv6Detector.syncToCore(null)
            }
            // 只负责 underlyingNetwork / 网卡名跟踪，供 VpnService.setUnderlyingNetworks。
            // 「网络变化时重置出站」由 DataStore.networkChangeResetConnections 控制，
            // 经 NativeInterface → Libcore.setNetworkChangeResetConnections →
            // interfaceMonitor 是否 callback → 官方 ResetNetwork 生效；
            // 此处不再叠调 resetAllConnections（避免与内核双路径各拆一次）。
            // 「唤醒时重置」见 receiver 内 DataStore.wakeResetConnections。
            DefaultNetworkListener.start(this) { network ->
                if (network == null) {
                    SagerNet.underlyingNetwork = null
                    upstreamInterfaceName = null
                    NativeInterface.clearInterfaceCache()
                    NetworkIPv6Detector.syncToCore(null)
                    DataStore.vpnService?.updateUnderlyingNetwork()
                    return@start
                }
                val link = SagerNet.connectivity.getLinkProperties(network)
                val oldNetwork = SagerNet.underlyingNetwork
                SagerNet.underlyingNetwork = network
                NetworkIPv6Detector.syncToCore(link)
                DataStore.vpnService?.updateUnderlyingNetwork()
                val oldName = upstreamInterfaceName
                val newName = link?.interfaceName
                if (newName != null) {
                    val isRealNetworkSwitch =
                        (oldName != null && oldName != newName) || (oldNetwork != null && oldNetwork != network)
                    upstreamInterfaceName = newName
                    if (isRealNetworkSwitch) {
                        Logs.d("Network changed: $oldName -> $newName (network $oldNetwork -> $network)")
                        try {
                            Libcore.setNetworkChangeResetConnections(DataStore.networkChangeResetConnections)
                        } catch (e: Throwable) {
                            Logs.w(e)
                        }
                        NativeInterface.clearInterfaceCache()
                        if (data.state == State.Connecting) {
                            if (data.manualStopRequested || data.isSmartStopped) {
                                return@start
                            }
                            Logs.i("Network changed during Connecting state: cancelling old handshake and retrying on new network")
                            val staleJob = data.connectingJob
                            data.connectingJob = null
                            staleJob?.cancel()
                            val staleProxy = data.proxy
                            data.proxy = null
                            runOnDefaultDispatcher {
                                runCatching { staleProxy?.close() }
                            }
                            data.state = State.Stopped
                            startRunner()
                            return@start
                        }
                    }
                }
            }
        }

        var wakeLock: PowerManager.WakeLock?
        var wifiLock: WifiManager.WifiLock?
        fun acquireWakeLock()

        fun releaseWakeLock(): Throwable? {
            val cpuErr = WakeLockHelper.releaseCpuWakeLock(wakeLock)
            wakeLock = null
            val wifiErr = WakeLockHelper.releaseWifiLock(wifiLock)
            wifiLock = null
            return cpuErr ?: wifiErr
        }

        suspend fun lateInit() {
            releaseWakeLock()

            if (DataStore.acquireWakeLock) {
                acquireWakeLock()
                data.notification?.postNotificationWakeLockStatus(true)
            } else {
                data.notification?.postNotificationWakeLockStatus(false)
            }
        }

        fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
            DataStore.baseService = this

            val data = data
            when (data.state) {
                State.Stopping -> {
                    data.pendingRestart = true
                    data.manualStopRequested = false
                    return Service.START_STICKY
                }
                State.Suspended -> {
                    smartResume(manual = true)
                    return Service.START_STICKY
                }
                State.Stopped -> {}
                else -> return Service.START_STICKY
            }
            var profile = SagerDatabase.proxyDao.getById(DataStore.selectedProxy)
            if (profile == null) {
                profile = SagerDatabase.proxyDao.getAll().firstOrNull()?.also {
                    DataStore.selectedProxy = it.id
                }
            }
            this as Context
            if (profile == null) { // gracefully shutdown: https://stackoverflow.com/q/47337857/2245107
                data.notification = createNotification("")
                stopRunner(false, getString(R.string.profile_empty))
                return Service.START_NOT_STICKY
            }

            val proxy = ProxyInstance(profile, this)
            data.proxy = proxy
            BootReceiver.enabled = DataStore.persistAcrossReboot
            if (!data.closeReceiverRegistered) {
                val filter = IntentFilter().apply {
                    addAction(Action.RELOAD)
                    addAction(Action.PROFILES_DELETED)
                    addAction(Action.RESTART)
                    addAction(Intent.ACTION_SHUTDOWN)
                    addAction(Action.CLOSE)
                    addAction(Action.SWITCH_NEXT)
                    addAction(Action.SWITCH_PREVIOUS)
                    addAction(Action.SWITCH_PROFILE)
                    addAction(Action.REFRESH_NOTIFICATION)
                    addAction(Action.REFRESH_SMART_AUTO_STOP)
                    addAction(Action.SMART_RESUME)
                    // addAction(Action.SWITCH_WAKE_LOCK)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
                    }
                    addAction(Action.RESET_UPSTREAM_CONNECTIONS)
                    addAction(Action.SWITCH_PERFORMANCE_MODE)
                    addAction(Action.SWITCH_TRAFFIC_HISTORY)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_USER_PRESENT)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(
                        data.receiver,
                        filter,
                        "$packageName.SERVICE",
                        null,
                        Context.RECEIVER_EXPORTED
                    )
                } else {
                    registerReceiver(
                        data.receiver,
                        filter,
                        "$packageName.SERVICE",
                        null
                    )
                }
                data.closeReceiverRegistered = true
            }

            if (data.smartAutoStopController == null) {
                data.smartAutoStopController = SmartAutoStopController(this)
            }
            data.smartAutoStopController?.start()

            data.manualStopRequested = false
            val startedAt = SystemClock.elapsedRealtime()
            data.changeState(State.Connecting)
            data.connectingJob = runOnMainDispatcher {
                try {
                    data.notification = createNotification(ActiveOutboundTracker.formatNotificationTitle(profile))

                    withContext(Dispatchers.Default) {
                        Executable.killAll()    // clean up old processes (skips /proc scan unless external plugins ran)
                        preInit()
                        proxy.init()
                        DataStore.currentProfile = profile.id

                        proxy.processes = GuardedProcessPool {
                            Logs.w(it)
                            stopRunner(false, it.readableMessage)
                        }

                        startProcesses()
                        ensureActive()
                        if (proxy.profile.wgBean?.isAwg == true) {
                            Logs.i("AWG lifecycle stage=adapter-ready elapsedMs=" + (SystemClock.elapsedRealtime() - startedAt))
                        }
                        proxy.awaitAmneziaWGHandshake(12_000)
                        ensureActive()
                    }
                    if (data.proxy !== proxy) {
                        runOnDefaultDispatcher { runCatching { proxy.close() } }
                        return@runOnMainDispatcher
                    }
                    if (data.isSmartStopped || data.manualStopRequested) {
                        killProcesses()
                        data.proxy = null
                        return@runOnMainDispatcher
                    }
                    data.cacheRecoveryAttempts = 0
                    data.networkSwitchRetryAttempts = 0
                    (this@Interface as? VpnService)?.notifyUnderlyingNetworkReady()
                        ?: DataStore.vpnService?.updateUnderlyingNetwork()
                    RuntimeConfigSnapshotStore.markConnected()
                    data.changeState(State.Connected)
                    if (DataStore.ipv6Mode == IPv6Mode.ONLY &&
                        !NetworkIPv6Detector.inspectDefaultPhysicalNetwork().hasPublicIPv6
                    ) {
                        Toast.makeText(
                            this@Interface,
                            R.string.ipv6_only_no_public_ipv6_warning,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    lateInit()
                } catch (_: CancellationException) { // if the job was cancelled, it is canceller's responsibility to call stopRunner
                    if (data.proxy !== proxy) {
                        runOnDefaultDispatcher { runCatching { proxy.close() } }
                    }
                } catch (_: UnknownHostException) {
                    if (data.proxy !== proxy) {
                        runOnDefaultDispatcher { runCatching { proxy.close() } }
                        return@runOnMainDispatcher
                    }
                    if (data.networkSwitchRetryAttempts < 3 && !data.manualStopRequested && !data.isSmartStopped) {
                        data.networkSwitchRetryAttempts++
                        Logs.w("Network switch / transient DNS failure in startRunner: retrying in 600ms (attempt ${data.networkSwitchRetryAttempts}/3)...")
                        runCatching {
                            withContext(Dispatchers.IO) {
                                proxy.close()
                            }
                        }
                        data.proxy = null
                        delay(600)
                        if (!data.manualStopRequested && !data.isSmartStopped) {
                            data.state = State.Stopped
                            startRunner()
                        }
                        return@runOnMainDispatcher
                    }
                    RuntimeConfigSnapshotStore.markFailed(
                        getString(R.string.invalid_server),
                        runCatching { Libcore.getLastEffectiveConfigJSON() }.getOrNull(),
                    )
                    stopRunner(false, getString(R.string.invalid_server))
                } catch (e: PluginManager.PluginNotFoundException) {
                    if (data.proxy !== proxy) {
                        runOnDefaultDispatcher { runCatching { proxy.close() } }
                        return@runOnMainDispatcher
                    }
                    Toast.makeText(this@Interface, e.readableMessage, Toast.LENGTH_SHORT).show()
                    Logs.w(e)
                    data.binder.missingPlugin(e.plugin)
                    stopRunner(false, null)
                } catch (exc: Throwable) {
                    if (data.proxy !== proxy) {
                        runOnDefaultDispatcher { runCatching { proxy.close() } }
                        return@runOnMainDispatcher
                    }
                    if (exc is RouteTargetException) {
                        // A rule name must never trigger the cache or network recovery heuristics.
                        RuntimeConfigSnapshotStore.markFailed(
                            exc.serviceMessage,
                            runCatching { Libcore.getLastEffectiveConfigJSON() }.getOrNull(),
                        )
                        if (data.connectingJob === coroutineContext[Job]) data.connectingJob = null
                        stopRunner(false, exc.serviceMessage)
                        return@runOnMainDispatcher
                    }
                    val msg = exc.readableMessage
                    val isCacheCorrupt = msg.contains("invalid freelist page", ignoreCase = true) ||
                            msg.contains("initialize cache-file: timeout", ignoreCase = true) ||
                            msg.contains("initialize cache-file", ignoreCase = true) ||
                            msg.contains("freelist", ignoreCase = true) ||
                            (msg.contains("cache.db", ignoreCase = true) && msg.contains("panic", ignoreCase = true))

                    if (isCacheCorrupt && data.cacheRecoveryAttempts < 1 && !data.manualStopRequested && !data.isSmartStopped) {
                        data.cacheRecoveryAttempts++
                        Logs.w("Auto-recovery: detected corrupted cache database ($msg). Purging cache.db and retrying once...")
                        deleteCorruptedCacheDb()
                        runCatching {
                            withContext(Dispatchers.IO) {
                                proxy.close()
                            }
                        }
                        data.proxy = null
                        delay(200)
                        if (!data.manualStopRequested && !data.isSmartStopped) {
                            data.state = State.Stopped
                            startRunner()
                        }
                        return@runOnMainDispatcher
                    }
                    data.cacheRecoveryAttempts = 0

                    val isNetworkTransient = msg.contains("network unreachable", ignoreCase = true) ||
                            msg.contains("host unreachable", ignoreCase = true) ||
                            msg.contains("no route to host", ignoreCase = true) ||
                            msg.contains("connection refused", ignoreCase = true) ||
                            msg.contains("i/o timeout", ignoreCase = true) ||
                            msg.contains("timed out", ignoreCase = true) ||
                            msg.contains("connection reset", ignoreCase = true)
                    if (isNetworkTransient && data.networkSwitchRetryAttempts < 3 && !data.manualStopRequested && !data.isSmartStopped) {
                        data.networkSwitchRetryAttempts++
                        Logs.w("Network transient failure in startRunner ($msg): retrying in 600ms (attempt ${data.networkSwitchRetryAttempts}/3)...")
                        runCatching {
                            withContext(Dispatchers.IO) {
                                proxy.close()
                            }
                        }
                        data.proxy = null
                        delay(600)
                        if (!data.manualStopRequested && !data.isSmartStopped) {
                            data.state = State.Stopped
                            startRunner()
                        }
                        return@runOnMainDispatcher
                    }

                    if (exc.javaClass.name.endsWith("proxyerror")) {
                        // error from golang
                        Logs.w(exc.readableMessage)
                    } else {
                        Logs.w(exc)
                    }
                    // This job has no more work. Do not cancel/join it from its own failure path.
                    RuntimeConfigSnapshotStore.markFailed(
                        exc.readableMessage,
                        runCatching { Libcore.getLastEffectiveConfigJSON() }.getOrNull(),
                    )
                    if (data.connectingJob === coroutineContext[Job]) data.connectingJob = null
                    stopRunner(
                        false, "${getString(R.string.service_failed).trimEnd(' ', ':', '：')}: ${exc.readableMessage}"
                    )
                } finally {
                    if (data.connectingJob === coroutineContext[Job]) {
                        data.connectingJob = null
                    }
                }
            }
            return Service.START_STICKY
        }
    }

}
