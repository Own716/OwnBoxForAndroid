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

    fun totalTimeoutMillis(profile: ProxyEntity): Long {
        val requestMillis = timeout.coerceAtLeast(1500).toLong()
        if (profile.wgBean?.isAwg != true) return timeout * 2L + 2500L
        // A failed primary request can be followed by fallback warm-up and measurement.
        return amneziaWGHandshakeTimeoutMillis(timeout) + requestMillis * 3 + 2500L
    }
}

internal fun amneziaWGHandshakeTimeoutMillis(timeout: Int): Int = timeout.coerceIn(8000, 10000)
