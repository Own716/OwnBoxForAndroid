package io.nekohasekai.sagernet.utils

import android.annotation.TargetApi
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.ktx.Logs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.actor
import kotlinx.coroutines.runBlocking
import java.net.UnknownHostException

internal fun buildNetworkCapabilitySignature(
    hasWifi: Boolean,
    hasCellular: Boolean,
    hasEthernet: Boolean,
    hasVpn: Boolean,
    hasInternet: Boolean,
    isValidated: Boolean,
    isNotMetered: Boolean,
    hasCaptivePortal: Boolean,
): Int {
    var mask = 0
    if (hasWifi) mask = mask or (1 shl 0)
    if (hasCellular) mask = mask or (1 shl 1)
    if (hasEthernet) mask = mask or (1 shl 2)
    if (hasVpn) mask = mask or (1 shl 3)
    if (hasInternet) mask = mask or (1 shl 4)
    if (isValidated) mask = mask or (1 shl 5)
    if (isNotMetered) mask = mask or (1 shl 6)
    if (hasCaptivePortal) mask = mask or (1 shl 7)
    return mask
}

object DefaultNetworkListener {
    private sealed class NetworkMessage {
        class Start(val key: Any, val listener: (Network?) -> Unit) : NetworkMessage() {
            val processed = CompletableDeferred<Unit>()
        }
        class Get : NetworkMessage() {
            val response = CompletableDeferred<Network>()
        }

        class Stop(val key: Any) : NetworkMessage()

        class Put(val network: Network) : NetworkMessage()
        class Update(val network: Network) : NetworkMessage()
        class Lost(val network: Network) : NetworkMessage()
        object Refresh : NetworkMessage()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val networkActor = scope.actor<NetworkMessage> {
        val listeners = mutableMapOf<Any, (Network?) -> Unit>()
        var network: Network? = null
        val pendingRequests = arrayListOf<NetworkMessage.Get>()
        for (message in channel) when (message) {
            is NetworkMessage.Start -> {
                try {
                    if (listeners.isEmpty()) register()
                    listeners[message.key] = message.listener
                    if (network != null) message.listener(network)
                    message.processed.complete(Unit)
                } catch (error: Throwable) {
                    val removed = listeners.remove(message.key) != null
                    if (removed && listeners.isEmpty()) runCatching { unregister() }
                    message.processed.completeExceptionally(error)
                }
            }
            is NetworkMessage.Get -> {
                check(listeners.isNotEmpty()) { "Getting network without any listeners is not supported" }
                if (network == null) pendingRequests += message else message.response.complete(
                    network
                )
            }
            is NetworkMessage.Stop -> if (listeners.isNotEmpty() && // was not empty
                listeners.remove(message.key) != null && listeners.isEmpty()
            ) {
                network = null
                unregister()
            }

            is NetworkMessage.Put -> {
                // 诊断：夜间/飞行模式网络事件时间线（与 Go UpdateDefaultInterface 对照）
                // elapsed 覆盖全部 listener 同步执行耗时（Unconfined actor 内联在回调线程跑）
                val start = SystemClock.elapsedRealtime()
                network = message.network
                pendingRequests.forEach { it.response.complete(message.network) }
                pendingRequests.clear()
                listeners.values.forEach { it(network) }
                Logs.i("DefaultNetworkListener Put network=${message.network} listeners=${listeners.size} elapsed=${SystemClock.elapsedRealtime() - start}ms thread=${Thread.currentThread().name}")
            }
            NetworkMessage.Refresh -> network?.let { current ->
                listeners.values.forEach { it(current) }
            }
            is NetworkMessage.Update -> if (network == message.network) {
                // 切网/信号抖动时此事件会风暴（onCapabilitiesChanged），降为 debug
                val start = SystemClock.elapsedRealtime()
                listeners.values.forEach {
                    it(
                        network
                    )
                }
                Logs.d("DefaultNetworkListener Update network=${message.network} listeners=${listeners.size} elapsed=${SystemClock.elapsedRealtime() - start}ms thread=${Thread.currentThread().name}")
            }
            is NetworkMessage.Lost -> if (network == message.network) {
                val start = SystemClock.elapsedRealtime()
                network = null
                listeners.values.forEach { it(null) }
                Logs.i("DefaultNetworkListener Lost network=${message.network} listeners=${listeners.size} elapsed=${SystemClock.elapsedRealtime() - start}ms thread=${Thread.currentThread().name}")
            }
        }
    }

    suspend fun start(key: Any, listener: (Network?) -> Unit) {
        val message = NetworkMessage.Start(key, listener)
        networkActor.send(message)
        // send 只保证消息进入 actor，不保证 Start 分支和缓存网络的首次回调已经完成。
        // 必须等待 processed，否则并发创建测试 Box 时 Go monitor 可能以 default=nil 返回，
        // 随后的首拨会抢在 updateDefaultInterface(wlan0, index) 之前并立即失败。
        message.processed.await()
    }

    suspend fun get() = if (fallback) @TargetApi(23) {
        SagerNet.connectivity.activeNetwork
            ?: throw UnknownHostException() // failed to listen, return current if available
    } else NetworkMessage.Get().run {
        networkActor.send(this)
        response.await()
    }

    fun refreshAfterWake() {
        scope.launch(Dispatchers.Default) { networkActor.send(NetworkMessage.Refresh) }
    }

    suspend fun stop(key: Any) = networkActor.send(NetworkMessage.Stop(key))

    internal fun buildCapabilitySignature(
        hasWifi: Boolean,
        hasCellular: Boolean,
        hasEthernet: Boolean,
        hasVpn: Boolean,
        hasInternet: Boolean,
        isValidated: Boolean,
        isNotMetered: Boolean,
        hasCaptivePortal: Boolean,
    ): Int = buildNetworkCapabilitySignature(
        hasWifi = hasWifi,
        hasCellular = hasCellular,
        hasEthernet = hasEthernet,
        hasVpn = hasVpn,
        hasInternet = hasInternet,
        isValidated = isValidated,
        isNotMetered = isNotMetered,
        hasCaptivePortal = hasCaptivePortal,
    )

    private fun capabilitySignature(caps: NetworkCapabilities): Int = buildCapabilitySignature(
        hasWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
        hasCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
        hasEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
        hasVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
        hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
        isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        isNotMetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
        hasCaptivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
    )

    // NB: API 26 以下跑在 ConnectivityThread；26+ 经 register 传 callbackHandler
    // 派发到专用 worker 线程（曾用 mainHandler 派发到进程主线程，
    // 测速多监听器 + onCapabilitiesChanged 风暴时主线程被秒级阻塞 → 界面卡死）
    private object Callback : ConnectivityManager.NetworkCallback() {
        private var pendingUpdateRunnable: Runnable? = null
        private var lastUpdateNetwork: Network? = null
        private var lastUpdateTime = 0L

        @Volatile
        private var lastCapabilityNetwork: Network? = null

        @Volatile
        private var lastCapabilitySignature: Int? = null

        @Volatile
        private var lastKnownPublicIPv6: Boolean? = null

        @Volatile
        private var lastKnownInterfaceName: String? = null

        @Volatile
        private var lastKnownAddressSignature: String? = null

        private fun cancelPendingUpdate() {
            pendingUpdateRunnable?.let {
                callbackHandler.removeCallbacks(it)
                pendingUpdateRunnable = null
            }
        }

        override fun onAvailable(network: Network) {
            cancelPendingUpdate()
            lastUpdateNetwork = network
            lastUpdateTime = SystemClock.elapsedRealtime()
            lastCapabilityNetwork = network
            lastCapabilitySignature = runCatching {
                SagerNet.connectivity.getNetworkCapabilities(network)?.let(::capabilitySignature)
            }.getOrNull()
            val lp = runCatching { SagerNet.connectivity.getLinkProperties(network) }.getOrNull()
            lastKnownPublicIPv6 = lp?.let { NetworkIPv6Detector.inspectLinkProperties(it).hasPublicIPv6 }
            lastKnownInterfaceName = lp?.interfaceName
            lastKnownAddressSignature = lp?.let { NetworkIPv6Detector.buildAddressSignature(it) }
            if (lp != null) {
                NetworkIPv6Detector.syncToCore(lp)
            }
            Logs.d("DefaultNetworkListener onAvailable enter network=$network thread=${Thread.currentThread().name}")
            runBlocking { networkActor.send(NetworkMessage.Put(network)) }
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            if (lastUpdateNetwork != null && lastUpdateNetwork != network) return
            val hasPublicIPv6 = NetworkIPv6Detector.inspectLinkProperties(linkProperties).hasPublicIPv6
            val newIfaceName = linkProperties.interfaceName
            val newAddrSignature = NetworkIPv6Detector.buildAddressSignature(linkProperties)
            val ipv6Changed = lastKnownPublicIPv6 != hasPublicIPv6
            val ifaceChanged = !newIfaceName.isNullOrBlank() && lastKnownInterfaceName != newIfaceName
            val addrChanged = lastKnownAddressSignature != newAddrSignature
            if (!ipv6Changed && !ifaceChanged && !addrChanged) return
            lastKnownPublicIPv6 = hasPublicIPv6
            if (!newIfaceName.isNullOrBlank()) {
                lastKnownInterfaceName = newIfaceName
            }
            lastKnownAddressSignature = newAddrSignature
            NetworkIPv6Detector.syncToCore(linkProperties)
            Logs.i("DefaultNetworkListener onLinkPropertiesChanged network=$network iface=$newIfaceName hasPublicIPv6=$hasPublicIPv6 addrChanged=$addrChanged")
            if ((ifaceChanged || addrChanged) && (lastUpdateNetwork == null || lastUpdateNetwork == network)) {
                runBlocking { networkActor.send(NetworkMessage.Update(network)) }
            }
        }

        override fun onCapabilitiesChanged(
            network: Network, networkCapabilities: NetworkCapabilities
        ) {
            val sig = capabilitySignature(networkCapabilities)
            if (lastCapabilityNetwork == network && lastCapabilitySignature == sig) {
                return
            }
            lastCapabilityNetwork = network
            lastCapabilitySignature = sig
            val now = SystemClock.elapsedRealtime()
            // 500ms 防抖：若短时间内针对同一网络连续触发网络属性变化，进行合并防抖
            if (lastUpdateNetwork == network && now - lastUpdateTime < 500L) {
                cancelPendingUpdate()
                val runnable = Runnable {
                    lastUpdateTime = SystemClock.elapsedRealtime()
                    runBlocking { networkActor.send(NetworkMessage.Update(network)) }
                }
                pendingUpdateRunnable = runnable
                callbackHandler.postDelayed(runnable, 500L - (now - lastUpdateTime))
                return
            }

            cancelPendingUpdate()
            lastUpdateNetwork = network
            lastUpdateTime = now
            Logs.d("DefaultNetworkListener onCapabilitiesChanged enter network=$network thread=${Thread.currentThread().name}")
            runBlocking { networkActor.send(NetworkMessage.Update(network)) }
        }

        override fun onLost(network: Network) {
            cancelPendingUpdate()
            lastUpdateNetwork = null
            lastUpdateTime = 0L
            lastCapabilityNetwork = null
            lastCapabilitySignature = null
            lastKnownPublicIPv6 = null
            lastKnownInterfaceName = null
            lastKnownAddressSignature = null
            Logs.d("DefaultNetworkListener onLost enter network=$network thread=${Thread.currentThread().name}")
            runBlocking { networkActor.send(NetworkMessage.Lost(network)) }
        }
    }

    private var fallback = false
    private val request = NetworkRequest.Builder().apply {
        addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
        addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        if (Build.VERSION.SDK_INT == 23) {  // workarounds for OEM bugs
            removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            removeCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        }
    }.build()
    private val callbackThread = HandlerThread("DefaultNetworkListener").apply { start() }
    private val callbackHandler = Handler(callbackThread.looper)

    /**
     * Unfortunately registerDefaultNetworkCallback is going to return VPN interface since Android P DP1:
     * https://android.googlesource.com/platform/frameworks/base/+/dda156ab0c5d66ad82bdcf76cda07cbc0a9c8a2e
     *
     * This makes doing a requestNetwork with REQUEST necessary so that we don't get ALL possible networks that
     * satisfies default network capabilities but only THE default network. Unfortunately, we need to have
     * android.permission.CHANGE_NETWORK_STATE to be able to call requestNetwork.
     *
     * Source: https://android.googlesource.com/platform/frameworks/base/+/2df4c7d/services/core/java/com/android/server/ConnectivityService.java#887
     */
    private fun register() {
        try {
            fallback = false
            when (Build.VERSION.SDK_INT) {
                in 31..Int.MAX_VALUE -> @TargetApi(31) {
                    SagerNet.connectivity.registerBestMatchingNetworkCallback(
                        request, Callback, callbackHandler
                    )
                }
                in 28 until 31 -> @TargetApi(28) {  // we want REQUEST here instead of LISTEN
                    SagerNet.connectivity.requestNetwork(request, Callback, callbackHandler)
                }
                in 26 until 28 -> @TargetApi(26) {
                    SagerNet.connectivity.registerDefaultNetworkCallback(Callback, callbackHandler)
                }
                in 24 until 26 -> @TargetApi(24) {
                    SagerNet.connectivity.registerDefaultNetworkCallback(Callback)
                }
                else -> {
                    SagerNet.connectivity.requestNetwork(request, Callback)
                    // known bug on API 23: https://stackoverflow.com/a/33509180/2245107
                }
            }
        } catch (e: Exception) {
            Logs.w(e)
            fallback = true
        }
    }

    private fun unregister() = SagerNet.connectivity.unregisterNetworkCallback(Callback)
}
