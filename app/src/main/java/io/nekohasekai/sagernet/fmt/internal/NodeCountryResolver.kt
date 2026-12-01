package io.nekohasekai.sagernet.fmt.internal

import android.os.Looper
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.utils.LandingIpManager
import libcore.Libcore
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Resolves a node's country code from verified landing IP results and offline GeoIP database lookups
 * (direct literal IPs or cached domain DNS resolutions), without blocking the main thread.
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
    private const val MISS_TTL_MS = 5 * 60 * 1000L
    private const val PREFETCH_CONCURRENCY = 8
    private const val PREFETCH_TIMEOUT_MS = 3500L
    private const val MAX_PREFETCH_DOMAINS = 120

    private val hostCache = ConcurrentHashMap<String, CacheEntry>()

    fun normalizeIso(raw: String?): String {
        val upper = raw?.trim()?.uppercase(Locale.US).orEmpty()
        val normalized = if (upper == "UK") "GB" else upper
        return if (normalized.length == 2 && normalized.all { it in 'A'..'Z' }) normalized else ""
    }

    fun clearCache() {
        hostCache.clear()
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
            hostCache[host] = CacheEntry(iso = iso, updatedAtMs = now)
            return if (iso.isNotEmpty()) IpCountryHint(iso = iso) else null
        }

        if (isMainThread()) return null

        val iso = resolveDomainCountry(host)
        hostCache[host] = CacheEntry(iso = iso, updatedAtMs = System.currentTimeMillis())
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
                hostCache[host] = CacheEntry(iso = iso, updatedAtMs = now)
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
                    val iso = resolveDomainCountry(host)
                    hostCache[host] = CacheEntry(iso = iso, updatedAtMs = System.currentTimeMillis())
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
        val raw = runCatching { entity.requireBean().serverAddress?.trim().orEmpty() }.getOrDefault("")
        if (raw.isEmpty()) return ""
        return raw.removePrefix("[").removeSuffix("]").substringBefore('%').trim()
    }

    private fun isMainThread(): Boolean = runCatching {
        Looper.myLooper() == Looper.getMainLooper()
    }.getOrDefault(false)

    private fun resolveDomainCountry(host: String): String {
        val addrs = runCatching {
            val underlying = SagerNet.underlyingNetwork
            if (underlying != null &&
                DataStore.enableFakeDns &&
                DataStore.serviceState.started &&
                DataStore.serviceMode == Key.MODE_VPN
            ) {
                underlying.getAllByName(host).filterNotNull()
            } else {
                InetAddress.getAllByName(host).filterNotNull()
            }
        }.getOrDefault(emptyList())

        for (addr in addrs) {
            if (!isPublicRoutableAddress(addr)) continue
            val ip = addr.hostAddress?.trim().orEmpty()
            if (ip.isEmpty()) continue
            val iso = lookupIpCountry(ip)
            if (iso.isNotEmpty()) return iso
        }
        return ""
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
