package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.ktx.Logs

class UrlTest(
    private val overrideLink: String? = null,
    private val service: ISagerNetService? = null,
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
        return TestInstance(profile, link, timeout).doTest()
    }

    fun totalTimeoutMillis(profile: ProxyEntity): Long =
        urlTestBudgetMillis(timeout, profile.wgBean?.isAwg == true)
}

// libcore/box.go: a failed first GET can be followed by a fallback warm-up and
// measurement. A live AmneziaWG tunnel can also retry a stale connection per host.
// Keep the configured per-request timeout and the reported measurement unchanged.
internal fun urlTestBudgetMillis(timeout: Int, amnezia: Boolean): Long {
    val requestMillis = if (timeout <= 0) 3000L else timeout.coerceAtLeast(1500).toLong()
    val handshake = if (amnezia) amneziaWGHandshakeTimeoutMillis(timeout) else 0
    val requests = if (amnezia) 5 else 3
    return handshake + requestMillis * requests + 2500L
}

internal fun amneziaWGHandshakeTimeoutMillis(timeout: Int): Int = timeout.coerceIn(8000, 10000)
