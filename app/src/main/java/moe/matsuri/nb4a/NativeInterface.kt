package moe.matsuri.nb4a

import android.content.Context
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.bg.BaseService
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.system.OsConstants
import android.os.Build
import android.os.Build.VERSION_CODES
import android.os.SystemClock
import androidx.annotation.RequiresApi
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.ActiveOutboundTracker
import io.nekohasekai.sagernet.bg.LiveStatsRecorder
import io.nekohasekai.sagernet.bg.OwnBoxVpnLease
import io.nekohasekai.sagernet.bg.ServiceNotification
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.utils.DefaultNetworkListener
import io.nekohasekai.sagernet.utils.LandingIpManager
import io.nekohasekai.sagernet.utils.NetworkIPv6Detector
import io.nekohasekai.sagernet.utils.PackageCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import libcore.BoxPlatformInterface
import libcore.InterfaceUpdateListener
import libcore.Libcore
import libcore.NB4AInterface
import libcore.NetworkInterfaceIterator
import libcore.StringIterator
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.InterfaceAddress
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import libcore.NetworkInterface as LibcoreNetworkInterface

class NativeInterface : BoxPlatformInterface, NB4AInterface {

    companion object {
        @Volatile
        private var instance: NativeInterface? = null

        fun clearInterfaceCache() {
            val inst = instance ?: return
            inst.cachedInterfaces = null
            inst.lastInterfaceFetchTime = 0L
        }
    }

    init {
        instance = this
    }

    //  libbox interface

    override fun maySkipProtect(): Boolean = runCatching {
        val isBg = SagerNet.application.isBgProcess
        val leaseHeld = if (isBg) {
            OwnBoxVpnLease.isHeldInCurrentProcess()
        } else {
            OwnBoxVpnLease.isHeld(SagerNet.application)
        }
        shouldSkipProtect(
            isBgProcess = isBg,
            hasActiveVpnService = DataStore.vpnService != null,
            serviceMode = DataStore.serviceMode,
            serviceState = DataStore.serviceState,
            liveServiceState = DataStore.liveServiceState,
            vpnLeaseHeld = leaseHeld,
            serviceConnectedPersisted = DataStore.serviceConnectedPersisted,
        )
    }.getOrDefault(false)

    @Throws(java.io.IOException::class)
    override fun autoDetectInterfaceControl(fd: Int) {
        val vpn = DataStore.vpnService
        if (vpn == null) {
            if (maySkipProtect()) return
            throw java.io.IOException("VPN protection is not available")
        }
        if (DataStore.liveServiceState == BaseService.State.Stopping ||
            !vpn.protect(fd) || vpn !== DataStore.vpnService
        ) throw java.io.IOException("VPN protection failed")
    }

    override fun openTun(singTunOptionsJson: String, tunPlatformOptionsJson: String): Long {
        if (DataStore.vpnService == null) {
            throw Exception("no VpnService")
        }
        return DataStore.vpnService!!.startVpn(singTunOptionsJson, tunPlatformOptionsJson).toLong()
    }

    override fun useProcFS(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    override fun findConnectionOwner(
        ipProto: Int, srcIp: String, srcPort: Int, destIp: String, destPort: Int
    ): Int {
        return try {
            SagerNet.connectivity.getConnectionOwnerUid(
                ipProto, InetSocketAddress(srcIp, srcPort), InetSocketAddress(destIp, destPort)
            )
        } catch (e: Throwable) {
            -1
        }
    }

    override fun packageNameByUid(uid: Int): String {
        PackageCache.awaitLoadSync()

        if (uid < 0) {
            return ""
        }
        if (uid <= 1000L) {
            return "android"
        }

        val packageNames = PackageCache.uidMap[uid]
        if (!packageNames.isNullOrEmpty()) {
            return packageNames.first()
        }

        return try {
            SagerNet.application.packageManager.getPackagesForUid(uid)?.firstOrNull() ?: ""
        } catch (e: Throwable) {
            ""
        }
    }

    override fun uidByPackageName(packageName: String): Int {
        PackageCache.awaitLoadSync()
        val cached = PackageCache[packageName]
        if (cached != null) return cached
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                SagerNet.application.packageManager.getPackageUid(packageName, 0)
            } else {
                @Suppress("DEPRECATION")
                SagerNet.application.packageManager.getApplicationInfo(packageName, 0).uid
            }
        } catch (e: Throwable) {
            -1
        }
    }

    // TODO: 'getter for connectionInfo: WifiInfo!' is deprecated
    override fun wifiState(): String {
        val wifiManager =
            app.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val connectionInfo = wifiManager.connectionInfo
        return "${connectionInfo.ssid},${connectionInfo.bssid}"
    }

    // 默认接口监视器（sing-box 官方内核强制平台提供）。
    // 复用 DefaultNetworkListener：registerBestMatchingNetworkCallback 避开 VPN 接口，
    // 报告的是物理默认网络（WiFi/蜂窝）。

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
        if (listener == null) return
        val (key, state) = interfaceMonitorRegistry.register(listener)
        // 必须同步注册：官方内核拨号时 DefaultInterface()==nil 会秒报
        // "no available network interface"（见 libcore/interface_monitor.go 批注）。
        // 原先 runOnDefaultDispatcher 异步注册，测试盒 box.Start() 后立刻拨号，
        // 首拨几乎必然抢在首次回调之前 → 批量测速大面积"超时"。
        // DefaultNetworkListener.start 会等待 actor 处理 Start；缓存命中时还会等待
        // 首次回调及 Go updateDefaultInterface 完成后才返回（Go 线程短暂阻塞，可接受）。
        runBlocking {
            DefaultNetworkListener.start(key) { network ->
                checkDefaultInterfaceUpdate(state, listener, network)
            }
        }
        val hasInterface = synchronized(state) { !state.closed && state.name != null }
        if (!hasInterface) {
            SagerNet.resolveActivePhysicalNetwork()?.let {
                checkDefaultInterfaceUpdate(state, listener, it)
            }
        }
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
        if (listener == null) return
        val key = interfaceMonitorRegistry.unregister(listener)
        // 与 start 对称同步化，避免 box.Close 后监听者残留/时序错乱。
        runBlocking {
            DefaultNetworkListener.stop(key)
        }
    }

    private val ifaceRetryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val interfaceMonitorRegistry = InterfaceMonitorRegistry()

    private fun checkDefaultInterfaceUpdate(
        state: InterfaceMonitorRegistry.IfaceReportState,
        listener: InterfaceUpdateListener,
        network: Network?,
    ) {
        val generation = synchronized(state) {
            if (state.closed) return
            state.retryJob?.cancel()
            state.retryJob = null
            state.generation++
            state.generation
        }
        Libcore.setNetworkChangeResetConnections(DataStore.networkChangeResetConnections)
        if (network == null) {
            synchronized(state) {
                if (state.closed || state.generation != generation) return
                state.name = null
                state.index = Int.MIN_VALUE
                state.network = null
                state.addressSignature = null
                clearInterfaceCache()
                listener.updateDefaultInterface("", -1)
            }
            return
        }

        // The first attempt must be synchronous for short-lived URLTest boxes.
        // No sleeping on the shared callback thread when Android is still assigning an interface.
        fun reportIfReady(): Boolean {
            val link = runCatching { SagerNet.connectivity.getLinkProperties(network) }.getOrNull() ?: return false
            val name = link.interfaceName?.takeIf { it.isNotBlank() } ?: return false
            val index = runCatching { NetworkInterface.getByName(name)?.index }.getOrNull()
                ?.takeIf { it > 0 } ?: return false
            val signature = NetworkIPv6Detector.buildAddressSignature(link)
            synchronized(state) {
                if (state.closed || state.generation != generation) return true
                if (state.network == network && state.name == name &&
                    state.index == index && state.addressSignature == signature
                ) return true
                clearInterfaceCache()
                NetworkIPv6Detector.syncToCore(link)
                listener.updateDefaultInterface(name, index)
                state.name = name
                state.index = index
                state.network = network
                state.addressSignature = signature
                return true
            }
        }

        if (reportIfReady()) return
        synchronized(state) {
            if (state.closed || state.generation != generation) return
            state.retryJob = ifaceRetryScope.launch {
                for (waitMs in longArrayOf(100L, 300L, 1600L, 4000L)) {
                    delay(waitMs)
                    if (reportIfReady()) return@launch
                }
                // Only onLost can confirm a loss. An address callback or wake can try again.
                Logs.w("Default interface still pending for network=$network")
            }
        }
    }

    // 平台网络接口枚举（sing-box 官方内核拨号路径强制要求，否则报 no available network interface）。
    // 参考 husi AndroidPlatformInterface.getInterfaces。

    private var cachedInterfaces: List<LibcoreNetworkInterface>? = null
    private var lastInterfaceFetchTime = 0L

    override fun getInterfaces(): NetworkInterfaceIterator {
        val now = SystemClock.elapsedRealtime()
        val cached = cachedInterfaces
        if (cached != null && now - lastInterfaceFetchTime < 1000L) {
            return InterfaceArray(cached.iterator(), cached.size)
        }
        @Suppress("DEPRECATION") val networks = SagerNet.connectivity.allNetworks
        val networkInterfaces = NetworkInterface.getNetworkInterfaces().toList()
        val activeUnderlying = SagerNet.underlyingNetwork
        val candidates = networks.mapNotNull { network ->
            val linkProperties = SagerNet.connectivity.getLinkProperties(network) ?: return@mapNotNull null
            val networkCapabilities = SagerNet.connectivity.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                return@mapNotNull null
            }
            Triple(network, linkProperties, networkCapabilities)
        }
        val hasValidatedInternet = candidates.any { (_, _, caps) ->
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
        val filteredCandidates = if (hasValidatedInternet) {
            candidates.filter { (network, _, caps) ->
                network == activeUnderlying || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
        } else {
            candidates
        }.sortedByDescending { it.first == activeUnderlying }

        val interfaces = mutableListOf<LibcoreNetworkInterface>()
        for ((_, linkProperties, networkCapabilities) in filteredCandidates) {
            val boxInterface = LibcoreNetworkInterface()
            boxInterface.name = linkProperties.interfaceName
            val networkInterface = networkInterfaces.find { it.name == boxInterface.name } ?: continue
            boxInterface.dnsServer = linkProperties.dnsServers.mapNotNull { it.hostAddress }
                .let { it.toStringIterator(it.size) }
            boxInterface.type = when {
                networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Libcore.InterfaceTypeWIFI
                networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Libcore.InterfaceTypeCellular
                networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Libcore.InterfaceTypeEthernet
                else -> Libcore.InterfaceTypeOther
            }
            boxInterface.index = networkInterface.index
            runCatching { boxInterface.mtu = networkInterface.mtu }
                .onFailure { Logs.w("failed to get mtu for interface ${boxInterface.name}: $it") }
            boxInterface.addresses = networkInterface.interfaceAddresses.map { it.toPrefix() }
                .let { it.toStringIterator(it.size) }
            var dumpFlags = 0
            if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                dumpFlags = OsConstants.IFF_UP or OsConstants.IFF_RUNNING
            }
            if (networkInterface.isLoopback) dumpFlags = dumpFlags or OsConstants.IFF_LOOPBACK
            if (networkInterface.isPointToPoint) dumpFlags = dumpFlags or OsConstants.IFF_POINTOPOINT
            if (networkInterface.supportsMulticast()) dumpFlags = dumpFlags or OsConstants.IFF_MULTICAST
            boxInterface.flags = dumpFlags
            boxInterface.metered =
                !networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            interfaces.add(boxInterface)
        }
        cachedInterfaces = interfaces
        lastInterfaceFetchTime = now
        return InterfaceArray(interfaces.iterator(), interfaces.size)
    }

    private class InterfaceArray(
        private val iterator: Iterator<LibcoreNetworkInterface>,
        private val size: Int,
    ) : NetworkInterfaceIterator {
        override fun hasNext(): Boolean = iterator.hasNext()
        override fun next(): LibcoreNetworkInterface = iterator.next()
        override fun length(): Int = size
    }

    // nb4a interface

    override fun ruleSetUnavailable(tag: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val text = if (tag.isEmpty()) app.getString(R.string.clear_remote_rules_failed)
                else app.getString(R.string.rule_set_unavailable, tag)
            android.widget.Toast.makeText(app, text, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    override fun useOfficialAssets(): Boolean {
        return DataStore.rulesProvider == 0
    }

    override fun selector_OnProxySelected(selectorTag: String, tag: String) {
        val currentGroup = DataStore.currentGroup()
        val validTags = setOf("proxy", currentGroup.name?.trim() ?: "")
        if (selectorTag !in validTags && selectorTag != "proxy") {
            Logs.d("other selector: $selectorTag")
            return
        }
        DataStore.baseService?.apply {
            runOnDefaultDispatcher {
                val activeProxy = data.proxy ?: return@runOnDefaultDispatcher
                val id = activeProxy.config.profileTagMap
                    .filterValues { it == tag }.keys.firstOrNull() ?: -1
                if (id <= 0L) return@runOnDefaultDispatcher
                val ent = SagerDatabase.proxyDao.getById(id) ?: return@runOnDefaultDispatcher

                val activeProfile = data.proxy?.profile
                val isBalancer = activeProfile?.type == ProxyEntity.TYPE_BALANCER

                if (isBalancer) {
                    val memberMap = runCatching { data.proxy?.safeConfig?.balancerMemberMap?.get(activeProfile.id) }.getOrNull()
                    if (memberMap != null && id in memberMap) {
                        val prevLeafId = ActiveOutboundTracker.activeLeafProfileId
                        if (prevLeafId == id) {
                            return@runOnDefaultDispatcher
                        }
                        val prevLeafName = ActiveOutboundTracker.activeLeafProfileName
                        ActiveOutboundTracker.updateActiveLeaf(id, ent.displayName())
                        LiveStatsRecorder.switched(toName = ent.displayName(), fromName = prevLeafName)
                        data.proxy?.looper?.triggerWakeup()
                        LandingIpManager.clearCache()
                        val newTitle = ActiveOutboundTracker.formatNotificationTitle(activeProfile!!)
                        data.proxy?.displayProfileName = newTitle
                        data.notification?.refresh(newTitle)
                        ProfileManager.postUpdate(id, true)
                        activeProfile.let { ProfileManager.postUpdate(it.id, true) }
                        data.binder.broadcastSelectorUpdate(activeProfile.id)
                    }
                    return@runOnDefaultDispatcher
                }

                if (data.proxy?.profile?.id == id && DataStore.currentProfile == id && DataStore.selectedProxy == id) {
                    return@runOnDefaultDispatcher
                }
                // traffic & title
                LandingIpManager.clearCache()
                data.proxy?.apply {
                    profile = ent
                    looper?.selectMain(id)
                    looper?.triggerWakeup()
                    displayProfileName = ActiveOutboundTracker.formatNotificationTitle(ent)
                    data.notification?.refresh(displayProfileName)
                }
                DataStore.currentProfile = id
                DataStore.selectedProxy = id
                // post binder
                data.binder.broadcastSelectorUpdate(id)
            }
        }
    }

}

private fun Iterable<String>.toStringIterator(size: Int): StringIterator {
    return object : StringIterator {
        private val it = iterator()
        override fun hasNext(): Boolean = it.hasNext()
        override fun next(): String = it.next()
        override fun length(): Int = size
    }
}

private fun InterfaceAddress.toPrefix(): String {
    return if (address is Inet6Address) {
        "${Inet6Address.getByAddress(address.address).hostAddress}/${networkPrefixLength}"
    } else {
        "${address.hostAddress}/${networkPrefixLength}"
    }
}

internal val IDLE_PROTECT_STATES = setOf(
    BaseService.State.Idle,
    BaseService.State.Stopped,
    BaseService.State.Suspended,
)

internal fun shouldSkipProtect(
    isBgProcess: Boolean,
    hasActiveVpnService: Boolean,
    serviceMode: String,
    serviceState: BaseService.State,
    liveServiceState: BaseService.State,
    vpnLeaseHeld: Boolean?,
    serviceConnectedPersisted: Boolean,
): Boolean {
    if (serviceMode == Key.MODE_PROXY && !hasActiveVpnService) {
        return true
    }
    if (isBgProcess) {
        if (hasActiveVpnService || vpnLeaseHeld == true) return false
        return liveServiceState in IDLE_PROTECT_STATES && serviceState in IDLE_PROTECT_STATES
    }
    if (hasActiveVpnService) return false
    if (serviceState !in IDLE_PROTECT_STATES) return false
    if (liveServiceState !in IDLE_PROTECT_STATES) return false
    return when (vpnLeaseHeld) {
        true -> false
        false -> true
        null -> !serviceConnectedPersisted
    }
}

internal data class InterfaceMonitorKey(val id: Long)

internal fun interfaceMonitorIdOf(listener: InterfaceUpdateListener): Long =
    listener.monitorId().takeIf { it > 0L } ?: -System.identityHashCode(listener).toLong()

internal class InterfaceMonitorRegistry {
    internal class IfaceReportState {
        var name: String? = null
        var index: Int = Int.MIN_VALUE
        var network: Network? = null
        var addressSignature: String? = null
        var generation = 0L
        var retryJob: Job? = null
        var closed: Boolean = false
    }

    private val states = ConcurrentHashMap<Long, IfaceReportState>()

    fun register(listener: InterfaceUpdateListener): Pair<InterfaceMonitorKey, IfaceReportState> {
        val id = interfaceMonitorIdOf(listener)
        val state = IfaceReportState()
        val previous = states.put(id, state)
        if (previous != null) {
            synchronized(previous) {
                previous.closed = true
                previous.generation++
                previous.retryJob?.cancel()
                previous.retryJob = null
            }
        }
        return InterfaceMonitorKey(id) to state
    }

    fun unregister(listener: InterfaceUpdateListener): InterfaceMonitorKey {
        val id = interfaceMonitorIdOf(listener)
        val state = states.remove(id)
        if (state != null) {
            synchronized(state) {
                state.closed = true
                state.generation++
                state.retryJob?.cancel()
                state.retryJob = null
            }
        }
        return InterfaceMonitorKey(id)
    }

    fun activeCount(): Int = states.size
}
