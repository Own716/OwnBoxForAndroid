package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.utils.NetworkIPv6Detector

class UrlTest(
    private val overrideLink: String? = null,
    private val service: ISagerNetService? = null,
    private val networkCapabilitiesSnapshot: NetworkIPv6Detector.NetworkIpCapabilities? = null,
) {

    private val timeout = DataStore.connectionTestTimeout

    fun resolveLink(profile: ProxyEntity): String {
        if (!overrideLink.isNullOrBlank()) return overrideLink
        val groupUrl = DataStore.groupUrlTestUrl(profile.groupId).trim()
        if (groupUrl.isNotBlank()) return groupUrl
        return DataStore.connectionTestURL
    }

    suspend fun doTest(profile: ProxyEntity): Int {
        val link = resolveLink(profile)
        val traceName = if (profile.wgBean?.isAwg == true) "AmneziaWG" else profile.displayName()
        Logs.d("URLTest $traceName: start, link=$link, timeout=${timeout}ms")
        if (profile.wgBean?.isAwg == true && DataStore.serviceState.connected &&
            DataStore.currentProfile == profile.id && service != null
        ) {
            // Opening a second tunnel with the same key can move the peer's UDP endpoint.
            val latency = awaitProbeCall { service.urlTestActiveAmneziaWG(profile.id, link, timeout) }
            if (latency > 0) return latency
        }
        return TestInstance(profile, link, timeout, networkCapabilitiesSnapshot).doTest()
    }

    fun totalTimeoutMillis(profile: ProxyEntity): Long =
        urlTestBudgetMillis(timeout, profile.wgBean?.isAwg == true)
}

// Single-URL probing shares one total deadline across warm-up and measurement.
// Keep a modest watchdog buffer for isolated box startup/teardown (and AWG handshake).
internal fun urlTestBudgetMillis(timeout: Int, amnezia: Boolean): Long {
    val requestMillis = if (timeout <= 0) 4000L else timeout.coerceAtLeast(1000).toLong()
    val handshake = if (amnezia) amneziaWGHandshakeTimeoutMillis(timeout) else 0
    return handshake + requestMillis + 2000L
}

internal fun amneziaWGHandshakeTimeoutMillis(timeout: Int): Int = timeout.coerceIn(8000, 10000)
