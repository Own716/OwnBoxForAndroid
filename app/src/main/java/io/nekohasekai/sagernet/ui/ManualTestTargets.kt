package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.bg.proto.supportsTcpPing
import io.nekohasekai.sagernet.database.ProxyEntity

/** Home screen tests operate on profiles, never on the members of a strategy group. */
internal val ProxyEntity.supportsManualTest: Boolean
    get() = type != ProxyEntity.TYPE_BALANCER

internal class ManualTestTargets(
    val profiles: List<ProxyEntity>,
    val strategies: Int,
    val unsupportedTcp: Int,
) {
    val total get() = profiles.size + unsupportedTcp
    val onlyStrategies get() = strategies > 0 && total == 0
}

internal fun manualTestTargets(
    profiles: List<ProxyEntity>,
    selected: Set<Long>?,
    tcp: Boolean = false,
): ManualTestTargets {
    val candidates = ArrayList<ProxyEntity>()
    var strategies = 0
    var unsupportedTcp = 0
    for (profile in profiles) {
        if (selected != null && profile.id !in selected) continue
        when {
            !profile.supportsManualTest -> strategies++
            tcp && !supportsTcpPing(profile) -> unsupportedTcp++
            else -> candidates.add(profile)
        }
    }
    return ManualTestTargets(candidates, strategies, unsupportedTcp)
}
