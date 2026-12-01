package io.nekohasekai.sagernet.fmt.internal

import android.net.Network
import android.net.NetworkCapabilities
import android.os.Looper
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.utils.LandingIpManager
import libcore.Libcore
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Resolves a node's country code from verified landing IP results and offline GeoIP database lookups
 * (direct literal IPs or cached physical-network domain DNS resolutions), without blocking the main thread.
 */
object NodeCountryResolver {

    data class IpCountryHint(
        val iso: String,
        val isVerifiedLanding: Boolean = false,
    )

    private data class CacheEntry(
        val iso: String,
        val updatedAtMs: Long,
    )

    private const val HIT_TTL_MS = 30 * 60 * 1000L
    private const val MISS_TTL_MS = 30 * 1000L
    private const val IP_CACHE_TTL_MS = 2 * 60 * 1000L
    private const val PREFETCH_CONCURRENCY = 8
    private const val PREFETCH_TIMEOUT_MS = 3500L
    private const val MAX_PREFETCH_DOMAINS = 120

    private val hostCache = ConcurrentHashMap<String, CacheEntry>()
    private val hostIpCache = ConcurrentHashMap<String, Pair<List<String>, Long>>()

    fun normalizeIso(raw: String?): String {
        val upper = raw?.trim()?.uppercase(Locale.US).orEmpty()
        val normalized = if (upper == "UK") "GB" else upper
        return if (normalized.length == 2 && normalized.all { it in 'A'..'Z' }) normalized else ""
    }

    fun clearCache() {
        hostCache.clear()
        hostIpCache.clear()
    }

    /**
     * Resolves clean public IPs for a server domain via the non-VPN physical network interface
     * with a short process-wide cache so batch URL tests avoid cold DoH handshakes while rejecting
     * poisoned loopback/FakeIP answers.
     */
    fun resolveHostPublicIps(rawHost: String): List<String> {
        val host = rawHost.trim().removePrefix("[").removeSuffix("]").substringBefore('%').trim()
        if (host.isEmpty() || isLiteralIpAddress(host) || !SagerNet.isInitialized() || isMainThread()) {
            return emptyList()
        }
        val now = System.currentTimeMillis()
        hostIpCache[host]?.let { (ips, updatedAtMs) ->
            if (ips.isNotEmpty() && now - updatedAtMs < IP_CACHE_TTL_MS) {
                return ips
            }
        }
        val physicalNet = findPhysicalNetwork() ?: return emptyList()
        val resolvedAddresses = runCatching {
            physicalNet.getAllByName(host).filterNotNull()
        }.getOrDefault(emptyList())
        if (resolvedAddresses.isEmpty()) return emptyList()

        val publicIps = resolvedAddresses.mapNotNull { addr ->
            if (!isPublicRoutableAddress(addr)) {
                null
            } else {
                addr.hostAddress
                    ?.trim()
                    ?.removePrefix("[")
                    ?.removeSuffix("]")
                    ?.substringBefore('%')
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }
        }.distinct()

        if (publicIps.isNotEmpty()) {
            hostIpCache[host] = publicIps to System.currentTimeMillis()
        }
        return publicIps
    }

    fun resolveCountry(entity: ProxyEntity): IpCountryHint? {
        val verifiedIso = normalizeIso(LandingIpManager.getCachedProfileCountry(entity.id))
        if (verifiedIso.isNotEmpty()) {
            return IpCountryHint(iso = verifiedIso, isVerifiedLanding = true)
        }

        val host = extractHost(entity)
        if (host.isEmpty() || !SagerNet.isInitialized()) return null

        val now = System.currentTimeMillis()
        hostCache[host]?.let { entry ->
            val ttl = if (entry.iso.isNotEmpty()) HIT_TTL_MS else MISS_TTL_MS
            if (now - entry.updatedAtMs < ttl) {
                return if (entry.iso.isNotEmpty()) IpCountryHint(iso = entry.iso) else null
            }
        }

        if (isLiteralIpAddress(host)) {
            val iso = lookupIpCountry(host)
            if (iso.isNotEmpty() || isGeoipDbReady()) {
                hostCache[host] = CacheEntry(iso = iso, updatedAtMs = now)
            }
            return if (iso.isNotEmpty()) IpCountryHint(iso = iso) else null
        }

        if (isMainThread()) return null

        val (iso, cacheable) = resolveDomainCountry(host)
        if (cacheable) {
            hostCache[host] = CacheEntry(iso = iso, updatedAtMs = System.currentTimeMillis())
        }
        return if (iso.isNotEmpty()) IpCountryHint(iso = iso) else null
    }

    fun prefetchCountries(entities: Collection<ProxyEntity>) {
        if (entities.isEmpty() || !SagerNet.isInitialized() || isMainThread()) return

        val now = System.currentTimeMillis()
        val domains = LinkedHashSet<String>()
        for (entity in entities) {
            if (normalizeIso(LandingIpManager.getCachedProfileCountry(entity.id)).isNotEmpty()) continue
            val host = extractHost(entity)
            if (host.isEmpty()) continue
            val cached = hostCache[host]
            if (cached != null) {
                val ttl = if (cached.iso.isNotEmpty()) HIT_TTL_MS else MISS_TTL_MS
                if (now - cached.updatedAtMs < ttl) continue
            }
            if (isLiteralIpAddress(host)) {
                val iso = lookupIpCountry(host)
                if (iso.isNotEmpty() || isGeoipDbReady()) {
                    hostCache[host] = CacheEntry(iso = iso, updatedAtMs = now)
                }
            } else if (domains.size < MAX_PREFETCH_DOMAINS) {
                domains.add(host)
            }
        }

        if (domains.isEmpty()) return

        val workers = minOf(PREFETCH_CONCURRENCY, domains.size)
        val pool = Executors.newFixedThreadPool(workers)
        try {
            for (host in domains) {
                pool.execute {
                    val (iso, cacheable) = resolveDomainCountry(host)
                    if (cacheable) {
                        hostCache[host] = CacheEntry(iso = iso, updatedAtMs = System.currentTimeMillis())
                    }
                }
            }
        } finally {
            pool.shutdown()
            runCatching {
                pool.awaitTermination(PREFETCH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
        }
    }

    private fun extractHost(entity: ProxyEntity): String {
        var current: ProxyEntity? = entity
        val visited = HashSet<Long>()
        while (current != null && current.type == ProxyEntity.TYPE_CHAIN) {
            if (current.id > 0L && !visited.add(current.id)) break
            val exitId = runCatching { (current.requireBean() as? ChainBean)?.proxies?.lastOrNull() }.getOrNull()
            current = if (exitId != null && exitId > 0L) {
                runCatching { SagerDatabase.proxyDao.getById(exitId) }.getOrNull()
            } else {
                null
            }
        }
        val raw = runCatching { current?.requireBean()?.serverAddress?.trim().orEmpty() }.getOrDefault("")
        if (raw.isEmpty()) return ""
        return raw.removePrefix("[").removeSuffix("]").substringBefore('%').trim()
    }

    private fun isMainThread(): Boolean = runCatching {
        Looper.myLooper() == Looper.getMainLooper()
    }.getOrDefault(false)

    private fun isGeoipDbReady(): Boolean = runCatching {
        Libcore.hasGeoipDb()
    }.getOrDefault(false)

    private fun findPhysicalNetwork(): Network? {
        if (!SagerNet.isInitialized()) return null
        val underlying = SagerNet.underlyingNetwork
        val cm = runCatching { SagerNet.connectivity }.getOrNull() ?: return underlying
        if (underlying != null) {
            val caps = runCatching { cm.getNetworkCapabilities(underlying) }.getOrNull()
            if (caps != null &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            ) {
                return underlying
            }
        }
        var fallbackCandidate: Network? = null
        val networks = runCatching { cm.allNetworks }.getOrNull().orEmpty()
        for (net in networks) {
            val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull() ?: continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                return net
            }
            if (fallbackCandidate == null) {
                fallbackCandidate = net
            }
        }
        return fallbackCandidate ?: underlying
    }

    private fun resolveDomainCountry(host: String): Pair<String, Boolean> {
        var resolvedAddresses: List<InetAddress> = emptyList()
        val physicalNet = findPhysicalNetwork()
        if (physicalNet != null) {
            resolvedAddresses = runCatching {
                physicalNet.getAllByName(host).filterNotNull()
            }.getOrDefault(emptyList())
        }
        if (resolvedAddresses.isEmpty()) {
            resolvedAddresses = runCatching {
                InetAddress.getAllByName(host).filterNotNull()
            }.getOrDefault(emptyList())
        }
        if (resolvedAddresses.isEmpty()) {
            // Never cache transient DNS failures or process-isolated lookup misses.
            return "" to false
        }

        var sawPublicIp = false
        for (addr in resolvedAddresses) {
            if (!isPublicRoutableAddress(addr)) continue
            val ip = addr.hostAddress
                ?.trim()
                ?.removePrefix("[")
                ?.removeSuffix("]")
                ?.substringBefore('%')
                ?.trim()
                .orEmpty()
            if (ip.isEmpty()) continue
            sawPublicIp = true
            val iso = lookupIpCountry(ip)
            if (iso.isNotEmpty()) return iso to true
        }
        if (!sawPublicIp) {
            // Only FakeIP/CGNAT/local addresses returned (e.g. VPN interception) — never negative cache.
            return "" to false
        }
        return "" to isGeoipDbReady()
    }

    private fun lookupIpCountry(ip: String): String = runCatching {
        normalizeIso(Libcore.lookupGeoIPCountry(ip))
    }.getOrDefault("")

    private fun isPublicRoutableAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress ||
            addr.isLinkLocalAddress || addr.isSiteLocalAddress || addr.isMulticastAddress
        ) {
            return false
        }
        val bytes = addr.address
        if (bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 100 && b1 in 64..127) return false // CGNAT
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return false // FakeIP
            if (b0 == 169 && b1 == 254) return false // Link-local
        } else if (bytes.size == 16) {
            val b0 = bytes[0].toInt() and 0xFF
            if ((b0 and 0xFE) == 0xFC) return false // ULA / FakeIP v6
        }
        return true
    }

    internal fun isLiteralIpAddress(host: String): Boolean {
        if (host.isEmpty()) return false
        if (host.indexOf(':') >= 0) {
            return host.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
        }
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            val v = part.toIntOrNull() ?: return@all false
            v in 0..255
        }
    }
}
