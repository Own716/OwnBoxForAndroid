package io.nekohasekai.sagernet.utils

import android.content.Intent
import com.google.common.net.InetAddresses
import io.nekohasekai.sagernet.Action
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.USER_AGENT
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.isIpAddress
import io.nekohasekai.sagernet.widget.WidgetExit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

data class ConnectionIpGeo(
    val ip: String,
    val asn: String,
    val location: String,
    val org: String,
    val isPrivate: Boolean,
    val source: String = "",
    val queryTimestamp: Long = 0L,
)

enum class IpRiskLevel(val label: String, val colorHex: String) {
    CLEAN("极低风险", "#10B981"),
    LOW("低风险", "#3B82F6"),
    MEDIUM("中度风险", "#F59E0B"),
    HIGH("高风险", "#EF4444")
}

data class LandingIpInfo(
    val ip: String,
    val country: String,
    val countryCode: String,
    val countryFlag: String,
    val city: String,
    val region: String,
    val isp: String,
    val org: String,
    val asn: String,
    val durationMs: Long,
    val queryTimestamp: Long = System.currentTimeMillis(),
    val ipVersion: String = if (ip.contains(":")) "IPv6" else "IPv4",
    val levelLabel: String = "未知",
    val typeLabel: String = "未知",
    val hitTag: String = "未知",
    val source: String = "iplocate.io",
    val riskLevel: IpRiskLevel = if (levelLabel == "优") IpRiskLevel.CLEAN else if (levelLabel == "风险") IpRiskLevel.HIGH else IpRiskLevel.LOW,
    val riskScore: Int? = null,
    val networkType: String = typeLabel,
    val threatTags: List<String> = emptyList(),
    val isProxy: Boolean? = null,
    val isVpn: Boolean? = null,
    val isTor: Boolean? = null,
    val isHosting: Boolean? = null,
) {
    fun getMaskedIp(): String {
        return if (ip.contains(":")) {
            val parts = ip.split(":")
            if (parts.size >= 2) "${parts[0]}:${parts[1]}:****:****" else ip
        } else {
            val parts = ip.split(".")
            if (parts.size == 4) "${parts[0]}.${parts[1]}.*.*" else ip
        }
    }

    val briefText: String
        get() = if (durationMs > 0) {
            "$countryFlag $countryCode $ip · HTTP 握手 ${durationMs} 毫秒".trim()
        } else {
            "$countryFlag $countryCode $ip".trim()
        }

    val locationText: String
        get() {
            val parts = mutableListOf<String>()
            if (country.isNotBlank()) parts.add(country)
            if (city.isNotBlank() && city != country) parts.add(city)
            val base = parts.joinToString(" · ")
            return if (countryCode.isNotBlank()) "$countryFlag $base ($countryCode)" else "$countryFlag $base"
        }
}

object LandingIpManager {

    const val CACHE_TTL_MS = 60_000L
    const val EXTRA_EGRESS_IP = "egress_ip"
    const val EXTRA_EGRESS_COUNTRY = "egress_country"
    const val EXTRA_EGRESS_COUNTRY_CODE = "egress_country_code"
    const val EXTRA_PROFILE_ID = "profile_id"
    private const val IP_DETAIL_CACHE_TTL_MS = 300_000L
    internal const val AUTO_FAILURE_BACKOFF_MS = 8_000L

    @Volatile
    private var currentCache: LandingIpInfo? = null

    @Volatile
    var cachedProfileId: Long = -1L
        private set

    @Volatile
    private var isQuerying: Boolean = false

    @Volatile
    private var activeQueryProfileId: Long = -1L

    @Volatile
    private var lastFailureTimeMs: Long = 0L

    private val queryGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()
    private val ipGeoCache = ConcurrentHashMap<String, ConnectionIpGeo>()
    private val ipDetailCache = ConcurrentHashMap<String, LandingIpInfo>()
    private data class RiskKey(val ip: String, val currentEgress: Boolean)
    private val ipRiskCache = ConcurrentHashMap<RiskKey, IpRiskReport>()
    private val ipPureSignalCache = ConcurrentHashMap<String, Pair<Long, IpPureRiskSignal>>()
    private val profileCountryCache = ConcurrentHashMap<Long, String>()

    fun getCachedRiskReport(rawIp: String, isCurrentEgress: Boolean): IpRiskReport? {
        val key = RiskKey(normalizeIpInput(rawIp), isCurrentEgress)
        return ipRiskCache[key]?.takeIf { it.isFresh(System.currentTimeMillis()) }
    }

    private fun resolveProfileAndGroupNames(profileId: Long): Pair<String, String> {
        if (profileId <= 0L || !SagerNet.isInitialized()) return "" to ""
        return runCatching {
            val profile = io.nekohasekai.sagernet.database.ProfileManager.getProfile(profileId)
                ?: return@runCatching "" to ""
            val groupName = if (profile.groupId > 0L) {
                io.nekohasekai.sagernet.database.SagerDatabase.groupDao.getById(profile.groupId)?.displayName().orEmpty()
            } else {
                ""
            }
            profile.displayName() to groupName
        }.getOrDefault("" to "")
    }

    private fun JSONObject.optCleanString(key: String, fallback: String = ""): String {
        if (!has(key) || isNull(key)) return fallback
        val v = optString(key, fallback).trim()
        return if (v.isEmpty() || v.equals("null", ignoreCase = true)) fallback else v
    }

    private fun JSONObject.flag(key: String): Boolean? = optCleanString(key).lowercase(Locale.ROOT).toBooleanStrictOrNull()

    private fun normalizeIpInput(rawIp: String): String {
        var clean = rawIp.trim()
        if (clean.startsWith("[") && clean.contains("]")) {
            clean = clean.substring(1, clean.indexOf(']'))
        } else if (clean.contains(':') && !clean.contains("::")) {
            val parts = clean.split(':')
            if (parts.size == 2 && parts[1].toIntOrNull() != null) {
                clean = parts[0]
            }
        }
        return clean.substringBefore('%').trim()
    }

    private fun notifyLiveUpdateEgress(info: LandingIpInfo, profileId: Long = cachedProfileId) {
        if (!SagerNet.isInitialized()) return
        // Widgets can consume an existing lookup even when live notifications are off.
        runCatching { WidgetExit.publish(app, profileId, info) }
        if (!DataStore.showLandingIp || !DataStore.liveUpdateEnabled || SagerNet.application.isBgProcess) return
        val country = info.country.ifBlank { localizeCountry(info.countryCode, info.countryCode) }
        if (info.ip.isBlank() && country.isBlank()) return
        runCatching {
            val intent = Intent(Action.REFRESH_NOTIFICATION)
                .setPackage(app.packageName)
                .putExtra(EXTRA_EGRESS_IP, info.ip)
                .putExtra(EXTRA_EGRESS_COUNTRY, country)
                .putExtra(EXTRA_EGRESS_COUNTRY_CODE, info.countryCode)
                .putExtra(EXTRA_PROFILE_ID, profileId)
            app.sendBroadcast(intent)
        }
    }

    private fun cancelAllActiveCalls() {
        val snapshot = activeCalls.toList()
        activeCalls.clear()
        snapshot.forEach { runCatching { it.cancel() } }
    }

    private const val PROFILE_LANDING_COUNTRY_KEY_PREFIX = "landing_country_"

    fun getCachedProfileCountry(profileId: Long): String? {
        if (profileId <= 0L) return null
        profileCountryCache[profileId]?.let { return it }
        if (!SagerNet.isInitialized()) return null
        val persisted = runCatching {
            DataStore.configurationStore.getString("$PROFILE_LANDING_COUNTRY_KEY_PREFIX$profileId")
        }.getOrNull()
            ?.trim()
            ?.uppercase(Locale.US)
            ?.let { if (it == "UK") "GB" else it }
            ?: return null
        if (persisted.length == 2 && persisted.all { it in 'A'..'Z' }) {
            profileCountryCache[profileId] = persisted
            return persisted
        }
        return null
    }

    internal fun recordProfileCountry(profileId: Long, rawCode: String?) {
        if (profileId <= 0L) return
        val normalized = rawCode?.trim()?.uppercase(Locale.US)
            ?.let { if (it == "UK") "GB" else it }
            ?: return
        if (normalized.length == 2 && normalized.all { it in 'A'..'Z' }) {
            val changed = profileCountryCache.put(profileId, normalized) != normalized
            if (changed && SagerNet.isInitialized()) {
                runCatching {
                    DataStore.configurationStore.putString("$PROFILE_LANDING_COUNTRY_KEY_PREFIX$profileId", normalized)
                }
            }
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun clearProfileCountryCacheForTest() {
        profileCountryCache.clear()
    }

    private fun isPrivateOrLocalIp(ip: String): Boolean {
        if (!ip.isIpAddress()) return false
        return try {
            val addr = InetAddress.getByName(ip)
            if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress || addr.isMulticastAddress
            ) {
                return true
            }
            val bytes = addr.address
            if (bytes.size == 4) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                // 100.64.0.0/10 (CGNAT), 198.18.0.0/15 (FakeIP / Benchmarking), 169.254.0.0/16
                (b0 == 100 && b1 in 64..127) ||
                    (b0 == 198 && (b1 == 18 || b1 == 19)) ||
                    (b0 == 169 && b1 == 254)
            } else if (bytes.size == 16) {
                val b0 = bytes[0].toInt() and 0xFF
                // fc00::/7 (Unique Local Address)
                (b0 and 0xFE) == 0xFC
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    suspend fun lookupIpGeo(rawIp: String, allowDirectLookup: Boolean = false): ConnectionIpGeo? {
        val cleanIp = rawIp.trim().removePrefix("[").removeSuffix("]").substringBefore("%").trim()
        if (cleanIp.isEmpty() || !cleanIp.isIpAddress()) return null
        if (isPrivateOrLocalIp(cleanIp)) {
            return ConnectionIpGeo(cleanIp, "", "局域网 / 内网地址", "", isPrivate = true)
        }
        ipGeoCache[cleanIp]?.let { return it }

        return withContext(Dispatchers.IO) {
            val startTime = System.currentTimeMillis()
            val ua = USER_AGENT
            val address = runCatching { InetAddresses.forString(cleanIp) }.getOrNull()
                ?: return@withContext null
            fun verified(info: LandingIpInfo?): LandingIpInfo? {
                return info?.takeIf {
                    runCatching { InetAddresses.forString(it.ip) }.getOrNull() == address
                }
            }
            val info = if (allowDirectLookup && !DataStore.serviceState.connected) {
                verified(queryIpBasicDetail(cleanIp, allowDirectFallback = true).getOrNull())
            } else withTimeoutOrNull(4500L) {
                raceFirstNonNull(
                    listOf(
                        0L to { verified(fetchFromIpLocate(cleanIp, "", ua, startTime)) },
                        200L to { verified(fetchFromGeoJs(cleanIp, "", ua, startTime)) },
                        450L to { verified(fetchFromIpApiCom(cleanIp, "", ua, startTime)) },
                    )
                )
            }
            if (info == null) return@withContext null

            val location = buildString {
                if (info.countryFlag.isNotBlank()) append(info.countryFlag).append(' ')
                val locText = listOf(info.city, info.region, info.country)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString(", ")
                append(locText.ifBlank { info.countryCode.ifBlank { "未知地区" } })
            }.trim()

            val result = ConnectionIpGeo(
                ip = cleanIp,
                asn = info.asn,
                location = location,
                org = info.isp.ifBlank { info.org },
                isPrivate = false,
                source = info.source,
                queryTimestamp = info.queryTimestamp,
            )
            if (ipGeoCache.size > 256) {
                ipGeoCache.clear()
            }
            ipGeoCache[cleanIp] = result
            result
        }
    }

    fun clearCache(resetBackoff: Boolean = false) {
        queryGeneration.incrementAndGet()
        cancelAllActiveCalls()
        evictConnectionPool()
        currentCache = null
        cachedProfileId = -1L
        if (SagerNet.isInitialized() && SagerNet.application.isBgProcess) {
            WidgetExit.invalidate(app)
        }
        activeQueryProfileId = -1L
        isQuerying = false
        if (resetBackoff) {
            lastFailureTimeMs = 0L
        }
    }

    fun getCachedInfo(): LandingIpInfo? = currentCache

    fun getCachedInfo(expectedProfileId: Long, maxAgeMs: Long = CACHE_TTL_MS): LandingIpInfo? {
        val cache = currentCache ?: return null
        if (expectedProfileId <= 0L || cachedProfileId != expectedProfileId) return null
        if (maxAgeMs > 0L && System.currentTimeMillis() - cache.queryTimestamp >= maxAgeMs) return null
        return cache
    }

    @androidx.annotation.VisibleForTesting
    internal fun setCacheForTest(profileId: Long, info: LandingIpInfo) {
        queryGeneration.incrementAndGet()
        currentCache = info
        cachedProfileId = profileId
        recordProfileCountry(profileId, info.countryCode)
    }

    fun isCurrentlyQuerying(): Boolean = isQuerying

    fun updateCachedDuration(duration: Long) {
        currentCache = currentCache?.copy(durationMs = duration)
    }

    fun countryCodeToFlagEmoji(countryCode: String?): String {
        if (countryCode == null || countryCode.length != 2) return "🌐"
        val code = countryCode.uppercase()
        if (!code[0].isLetter() || !code[1].isLetter()) return "🌐"
        val firstChar = Character.codePointAt(code, 0) - 0x41 + 0x1F1E6
        val secondChar = Character.codePointAt(code, 1) - 0x41 + 0x1F1E6
        return String(Character.toChars(firstChar)) + String(Character.toChars(secondChar))
    }

    private fun localizeCountry(countryCode: String, fallbackName: String): String {
        if (countryCode.length != 2) return fallbackName
        return runCatching {
            Locale("", countryCode.uppercase()).getDisplayCountry(Locale.getDefault()).takeIf { it.isNotBlank() }
        }.getOrNull() ?: fallbackName
    }

    fun parseProfileRegion(name: String): Pair<String, String> {
        if (name.isBlank()) return Pair("🌐", "节点出口")
        for (i in 0 until name.length - 1) {
            val cp1 = name.codePointAt(i)
            if (cp1 in 0x1F1E6..0x1F1FF) {
                val charCount1 = Character.charCount(cp1)
                if (i + charCount1 < name.length) {
                    val cp2 = name.codePointAt(i + charCount1)
                    if (cp2 in 0x1F1E6..0x1F1FF) {
                        val flag = String(Character.toChars(cp1)) + String(Character.toChars(cp2))
                        val c1 = (cp1 - 0x1F1E6 + 'A'.code).toChar()
                        val c2 = (cp2 - 0x1F1E6 + 'A'.code).toChar()
                        val code = "$c1$c2"
                        return Pair(flag, code)
                    }
                }
            }
        }
        val lower = RegionExtractor.stripNonRegionMetadata(name).lowercase()
        val hasWord: (String) -> Boolean = { word ->
            Regex("(?i)(^|[^a-z0-9])${Regex.escape(word)}([^a-z0-9]|$)").containsMatchIn(lower)
        }
        return when {
            lower.contains("香港") || lower.contains("hong kong") || hasWord("hk") -> Pair("🇭🇰", "HK")
            lower.contains("日本") || lower.contains("japan") || lower.contains("东京") || lower.contains("大阪") || hasWord("jp") -> Pair("🇯🇵", "JP")
            lower.contains("美国") || lower.contains("united states") || lower.contains("洛杉矶") || lower.contains("硅谷") || lower.contains("纽约") || hasWord("us") || hasWord("usa") -> Pair("🇺🇸", "US")
            lower.contains("台湾") || lower.contains("taiwan") || lower.contains("台北") || hasWord("tw") -> Pair("🇹🇼", "TW")
            lower.contains("新加坡") || lower.contains("singapore") || lower.contains("狮城") || hasWord("sg") -> Pair("🇸🇬", "SG")
            lower.contains("韩国") || lower.contains("korea") || lower.contains("首尔") || hasWord("kr") -> Pair("🇰🇷", "KR")
            lower.contains("英国") || lower.contains("united kingdom") || lower.contains("伦敦") || hasWord("uk") || hasWord("gb") -> Pair("🇬🇧", "GB")
            lower.contains("德国") || lower.contains("germany") || lower.contains("法兰克福") || hasWord("de") -> Pair("🇩🇪", "DE")
            lower.contains("法国") || lower.contains("france") || lower.contains("巴黎") || hasWord("fr") -> Pair("🇫🇷", "FR")
            lower.contains("加拿大") || lower.contains("canada") || hasWord("ca") -> Pair("🇨🇦", "CA")
            lower.contains("澳大利亚") || lower.contains("australia") || lower.contains("悉尼") || hasWord("au") -> Pair("🇦🇺", "AU")
            lower.contains("俄罗斯") || lower.contains("russia") || lower.contains("莫斯科") || hasWord("ru") -> Pair("🇷🇺", "RU")
            lower.contains("土耳其") || lower.contains("turkey") || hasWord("tr") -> Pair("🇹🇷", "TR")
            lower.contains("阿根廷") || lower.contains("argentina") || hasWord("ar") -> Pair("🇦🇷", "AR")
            lower.contains("印度") || lower.contains("india") || hasWord("in") -> Pair("🇮🇳", "IN")
            lower.contains("中国") || lower.contains("china") || hasWord("cn") -> Pair("🇨🇳", "CN")
            else -> Pair("🌐", "节点出口")
        }
    }

    @Volatile
    private var strictBaseClientInstance: OkHttpClient? = null

    private fun getOrCreateStrictBaseClient(): OkHttpClient {
        return strictBaseClientInstance ?: synchronized(this) {
            strictBaseClientInstance ?: OkHttpClient.Builder()
                .connectTimeout(2800L, TimeUnit.MILLISECONDS)
                .readTimeout(2800L, TimeUnit.MILLISECONDS)
                .writeTimeout(2800L, TimeUnit.MILLISECONDS)
                .build()
                .also { strictBaseClientInstance = it }
        }
    }

    internal fun evictConnectionPool() {
        runCatching { strictBaseClientInstance?.connectionPool?.evictAll() }
    }

    private fun buildStrictProxyOkHttpClient(timeoutMs: Long = 2800L): OkHttpClient? {
        if (!DataStore.serviceState.connected) return null
        val builder = getOrCreateStrictBaseClient().newBuilder()
        if (timeoutMs != 2800L) {
            builder.connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        }
        if (!DataStore.mixedInboundDisabled) {
            val mixedPort = DataStore.mixedPort
            if (mixedPort <= 0) return null
            // Route probe traffic over HTTP CONNECT so hostnames resolve inside the core, never via local DNS.
            builder.socketFactory(LandingProbeSocketFactory)
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", mixedPort)))
            if (DataStore.mixedInboundNeedsAuth) {
                val credential = Credentials.basic(DataStore.mixedUsername, DataStore.mixedPassword)
                builder.proxyAuthenticator { _, response ->
                    if (response.request.header("Proxy-Authorization") != null) {
                        null
                    } else {
                        response.request.newBuilder()
                            .header("Proxy-Authorization", credential)
                            .build()
                    }
                }
            }
        } else if (DataStore.serviceMode != Key.MODE_VPN) {
            // In Proxy-only mode without mixed inbound, refuse direct fallback.
            return null
        }
        return builder.build()
    }

    internal suspend fun probeEgress(url: String): String? =
        executeStrictGet(url, USER_AGENT, timeoutMs = 5000L)

    private suspend fun executeStrictGet(url: String, ua: String, myGen: Long? = null, timeoutMs: Long = 2800L): String? {
        coroutineContext.ensureActive()
        if (myGen != null && queryGeneration.get() != myGen) return null
        val client = buildStrictProxyOkHttpClient(timeoutMs) ?: return null
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .build()
        val call = client.newCall(req)
        if (myGen != null) {
            activeCalls.add(call)
        }
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                call.cancel()
                if (myGen != null) {
                    activeCalls.remove(call)
                }
            }
            if (myGen != null && queryGeneration.get() != myGen) {
                call.cancel()
                activeCalls.remove(call)
                if (cont.isActive) cont.resume(null)
                return@suspendCancellableCoroutine
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (myGen != null) {
                        activeCalls.remove(call)
                    }
                    if (cont.isActive) cont.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (myGen != null) {
                        activeCalls.remove(call)
                    }
                    val body = try {
                        response.use { resp ->
                            if (!resp.isSuccessful) null else resp.body?.string()
                        }
                    } catch (_: Throwable) {
                        null
                    }
                    if (cont.isActive) cont.resume(body)
                }
            })
        }
    }

    private suspend fun executeDirectGet(url: String, ua: String, timeoutMs: Long = 5000L): String? {
        coroutineContext.ensureActive()
        val client = getOrCreateStrictBaseClient().newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .build()
        val call = client.newCall(req)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val body = try {
                        response.use { resp ->
                            if (!resp.isSuccessful) null else resp.body?.string()
                        }
                    } catch (_: Throwable) {
                        null
                    }
                    if (cont.isActive) cont.resume(body)
                }
            })
        }
    }

    private suspend fun <T> raceFirstNonNull(
        tasks: List<Pair<Long, suspend () -> T?>>,
    ): T? = coroutineScope {
        if (tasks.isEmpty()) return@coroutineScope null
        val winner = CompletableDeferred<T?>()
        val remaining = AtomicInteger(tasks.size)
        val jobs = tasks.map { (delayMs, block) ->
            launch {
                try {
                    if (delayMs > 0L) delay(delayMs)
                    val value = block()
                    if (value != null) {
                        winner.complete(value)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                } finally {
                    if (remaining.decrementAndGet() == 0 && !winner.isCompleted) {
                        winner.complete(null)
                    }
                }
            }
        }
        try {
            winner.await()
        } finally {
            jobs.forEach { it.cancel() }
        }
    }

    // 第一步：快速解析真实出口 IP 地址（多源交错并发竞速）
    private suspend fun fetchRawEgressIp(ua: String, myGen: Long? = null): Pair<String, String>? {
        val stillValid = { myGen == null || queryGeneration.get() == myGen }

        return raceFirstNonNull(
            listOf(
                // 1. 优先尝试 Cloudflare Anycast trace（全球边缘节点，100ms 极速响应）
                0L to {
                    coroutineContext.ensureActive()
                    if (!stillValid()) null
                    else {
                        val body = executeStrictGet("https://cloudflare.com/cdn-cgi/trace", ua, myGen)
                        if (!body.isNullOrBlank()) {
                            var ip = ""
                            var loc = ""
                            for (line in body.lines()) {
                                val trimmed = line.trim()
                                if (trimmed.startsWith("ip=")) ip = trimmed.substring(3).trim()
                                else if (trimmed.startsWith("loc=")) loc = trimmed.substring(4).trim().uppercase()
                            }
                            if (ip.isNotBlank()) Pair(ip, loc) else null
                        } else null
                    }
                },
                // 2. 350ms 后补发 ip.sb
                350L to {
                    coroutineContext.ensureActive()
                    if (!stillValid()) null
                    else {
                        val body = executeStrictGet("https://api.ip.sb/geoip", ua, myGen)
                        if (!body.isNullOrBlank()) {
                            val json = JSONObject(body)
                            val ip = json.optString("ip").trim()
                            if (ip.isNotBlank()) {
                                val cc = json.optString("country_code").uppercase()
                                Pair(ip, cc)
                            } else null
                        } else null
                    }
                },
                // 3. 350ms 后补发 ident.me (JSON)
                350L to {
                    coroutineContext.ensureActive()
                    if (!stillValid()) null
                    else {
                        val body = executeStrictGet("https://ident.me/json", ua, myGen)
                        if (!body.isNullOrBlank()) {
                            val json = JSONObject(body)
                            val ip = json.optString("ip").trim()
                            if (ip.isNotBlank()) {
                                val cc = json.optString("country_code", json.optString("cc")).uppercase()
                                Pair(ip, cc)
                            } else null
                        } else null
                    }
                },
            )
        )
    }

    // 向 iplocate.io 查询 IP 质量与详细信息（支持单跳自检与指定 IP）
    private suspend fun fetchFromIpLocate(rawIp: String, fallbackCc: String, ua: String, startTime: Long, myGen: Long? = null): LandingIpInfo? {
        try {
            val lookupUrl = if (rawIp.isBlank()) {
                "https://iplocate.io/api/lookup/"
            } else {
                "https://iplocate.io/api/lookup/${URLEncoder.encode(rawIp, "UTF-8")}"
            }
            val body = executeStrictGet(lookupUrl, ua, myGen) ?: return null
            val json = JSONObject(body)
            val ip = json.optString("ip", rawIp).trim()
            if (!ip.isIpAddress() || (rawIp.isNotBlank() && !IpRiskParser.sameAddress(ip, rawIp))) return null

            val privacy = json.optJSONObject("privacy")
            val company = json.optJSONObject("company")
            val asnObj = json.optJSONObject("asn")

            val isHosting = privacy?.flag("is_hosting")
            val isProxy = privacy?.flag("is_proxy")
            val isVpn = privacy?.flag("is_vpn")
            val isTor = privacy?.flag("is_tor")
            val isAbuser = privacy?.flag("is_abuser")

            val companyName = company?.optCleanString("name").orEmpty()
            val asnName = asnObj?.optCleanString("name").orEmpty()
            val org = companyName.ifBlank { asnName }.ifBlank { "未知" }

            val asnNum = asnObj?.optInt("asn", 0) ?: 0
            val asn = if (asnNum > 0) "AS$asnNum" else asnObj?.optCleanString("asn").orEmpty()

            val declaredType = company?.optCleanString("type").orEmpty().ifBlank { asnObj?.optCleanString("type").orEmpty() }
            val typeLabel = when {
                isHosting == true || declaredType.equals("hosting", ignoreCase = true) -> "机房"
                declaredType.equals("business", ignoreCase = true) -> "商业"
                declaredType.equals("mobile", ignoreCase = true) -> "移动网络"
                declaredType.equals("residential", ignoreCase = true) -> "住宅"
                else -> "未知"
            }

            val levelLabel = when {
                isTor == true || isAbuser == true -> "风险"
                isAbuser != null && isTor != null -> "普通"
                else -> "未知"
            }

            val hitTags = mutableListOf<String>()
            if (isTor == true) hitTags.add("Tor")
            if (isAbuser == true) hitTags.add("异常行为")
            if (isVpn == true) hitTags.add("VPN")
            if (isProxy == true) hitTags.add("代理")
            val hitTagLabel = hitTags.joinToString(" / ").ifEmpty { if (isProxy != null && isVpn != null && isTor != null && isAbuser != null) "无" else "未知" }

            val dbCc = IpRiskParser.normalizeCountryCode(json.optCleanString("country_code"))
            val countryCode = IpRiskParser.resolvePreferredCountryCode(dbCc, fallbackCc)
            val isCountryMatched = dbCc.isNotEmpty() && dbCc.equals(countryCode, ignoreCase = true)
            val rawCountry = if (isCountryMatched) json.optCleanString("country").ifBlank { countryCode } else countryCode
            val country = localizeCountry(countryCode, rawCountry)
            val flag = countryCodeToFlagEmoji(countryCode)
            val city = if (isCountryMatched) json.optCleanString("city") else ""
            val state = if (isCountryMatched) json.optCleanString("subdivision") else ""

            val cost = System.currentTimeMillis() - startTime

            return LandingIpInfo(
                ip = ip,
                country = country,
                countryCode = countryCode,
                countryFlag = flag,
                city = city,
                region = state,
                isp = org,
                org = org,
                asn = asn,
                durationMs = cost,
                levelLabel = levelLabel,
                typeLabel = typeLabel,
                hitTag = hitTagLabel,
                source = "iplocate.io",
                riskLevel = if (levelLabel == "优") IpRiskLevel.CLEAN else if (levelLabel == "风险") IpRiskLevel.HIGH else IpRiskLevel.LOW,
                networkType = typeLabel,
                threatTags = hitTags,
                isProxy = isProxy,
                isVpn = isVpn,
                isTor = isTor,
                isHosting = isHosting ?: true.takeIf { typeLabel == "机房" },
            )
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
        }
        return null
    }

    // 向 ip-api.com 查询 IP 质量与归属（支持中文国家/城市与单跳自检）
    private suspend fun fetchFromIpApiCom(rawIp: String, fallbackCc: String, ua: String, startTime: Long, myGen: Long? = null): LandingIpInfo? {
        try {
            val isZh = Locale.getDefault().language.lowercase(Locale.ROOT).startsWith("zh")
            val target = if (rawIp.isBlank()) "" else rawIp
            val langQuery = if (isZh) "&lang=zh-CN" else ""
            val body = executeStrictGet(
                "http://ip-api.com/json/$target?fields=status,query,country,countryCode,regionName,city,isp,org,as,mobile,proxy,hosting$langQuery",
                ua,
                myGen
            ) ?: return null
            val json = JSONObject(body)
            if (json.optString("status") == "success") {
                val resolvedIp = json.optString("query", rawIp).trim()
                if (!resolvedIp.isIpAddress() || (rawIp.isNotBlank() && !IpRiskParser.sameAddress(resolvedIp, rawIp))) return null

                val isHosting = json.flag("hosting")
                val isMobile = json.flag("mobile")
                val isProxy = json.flag("proxy")
                val typeLabel = when {
                    isHosting == true -> "机房"
                    isMobile == true -> "移动网络"
                    else -> "未知"
                }
                val levelLabel = "未知"
                val hitTags = mutableListOf<String>()
                if (isProxy == true) hitTags.add("代理")
                val hitTagLabel = hitTags.joinToString(" / ").ifEmpty { if (isProxy != null) "无" else "未知" }

                val org = json.optCleanString("org").ifBlank { json.optCleanString("isp") }.ifBlank { "未知" }
                val isp = json.optCleanString("isp").ifBlank { org }
                val asRaw = json.optCleanString("as")
                val asn = if (asRaw.startsWith("AS", ignoreCase = true)) {
                    asRaw.split(" ").firstOrNull() ?: asRaw
                } else {
                    asRaw
                }

                val dbCc = IpRiskParser.normalizeCountryCode(json.optCleanString("countryCode"))
                val countryCode = IpRiskParser.resolvePreferredCountryCode(dbCc, fallbackCc)
                val isCountryMatched = dbCc.isNotEmpty() && dbCc.equals(countryCode, ignoreCase = true)
                val rawCountry = if (isCountryMatched) json.optCleanString("country").ifBlank { countryCode } else countryCode
                val country = localizeCountry(countryCode, rawCountry)
                val flag = countryCodeToFlagEmoji(countryCode)
                val city = if (isCountryMatched) json.optCleanString("city") else ""
                val state = if (isCountryMatched) json.optCleanString("regionName") else ""

                val cost = System.currentTimeMillis() - startTime

                return LandingIpInfo(
                    ip = resolvedIp,
                    country = country,
                    countryCode = countryCode,
                    countryFlag = flag,
                    city = city,
                    region = state,
                    isp = isp,
                    org = org,
                    asn = asn,
                    durationMs = cost,
                    levelLabel = levelLabel,
                    typeLabel = typeLabel,
                    hitTag = hitTagLabel,
                    source = "ip-api.com",
                    riskLevel = if (levelLabel == "优") IpRiskLevel.CLEAN else IpRiskLevel.LOW,
                    networkType = typeLabel,
                    threatTags = hitTags,
                    isProxy = isProxy,
                    isHosting = isHosting,
                )
            }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
        }
        return null
    }

    // 向 geojs.io 查询 IP 归属与 ASN（支持单跳自检与指定 IP）
    private suspend fun fetchFromGeoJs(rawIp: String, fallbackCc: String, ua: String, startTime: Long, myGen: Long? = null): LandingIpInfo? {
        try {
            val url = if (rawIp.isBlank()) {
                "https://get.geojs.io/v1/ip/geo.json"
            } else {
                "https://get.geojs.io/v1/ip/geo/${URLEncoder.encode(rawIp, "UTF-8")}.json"
            }
            val body = executeStrictGet(url, ua, myGen) ?: return null
            val json = JSONObject(body)
            val resolvedIp = json.optString("ip", rawIp).trim()
            if (!resolvedIp.isIpAddress() || (rawIp.isNotBlank() && !IpRiskParser.sameAddress(resolvedIp, rawIp))) return null

            val dbCc = IpRiskParser.normalizeCountryCode(json.optCleanString("country_code"))
            val countryCode = IpRiskParser.resolvePreferredCountryCode(dbCc, fallbackCc)
            val isCountryMatched = dbCc.isNotEmpty() && dbCc.equals(countryCode, ignoreCase = true)
            val rawCountry = if (isCountryMatched) json.optCleanString("country").ifBlank { countryCode } else countryCode
            val country = localizeCountry(countryCode, rawCountry)
            val flag = countryCodeToFlagEmoji(countryCode)
            val city = if (isCountryMatched) json.optCleanString("city") else ""
            val state = if (isCountryMatched) json.optCleanString("region") else ""
            val org = json.optCleanString("organization_name")
                .ifBlank { json.optCleanString("organization") }
                .ifBlank { "未知" }
            val asnNum = json.optInt("asn", 0)
            val asn = if (asnNum > 0) "AS$asnNum" else ""
            val cost = System.currentTimeMillis() - startTime

            return LandingIpInfo(
                ip = resolvedIp,
                country = country,
                countryCode = countryCode,
                countryFlag = flag,
                city = city,
                region = state,
                isp = org,
                org = org,
                asn = asn,
                durationMs = cost,
                levelLabel = "未知",
                source = "geojs.io",
            )
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
        }
        return null
    }

    // 向 api.ipquery.io 查询 IP 质量与归属
    private suspend fun fetchFromIpQueryIo(rawIp: String, fallbackCc: String, ua: String, startTime: Long, myGen: Long? = null): LandingIpInfo? {
        try {
            val body = executeStrictGet("https://api.ipquery.io/$rawIp?format=json", ua, myGen) ?: return null
            val json = JSONObject(body)
            val ip = json.optString("ip", rawIp).trim()
            if (!ip.isIpAddress() || (rawIp.isNotBlank() && !IpRiskParser.sameAddress(ip, rawIp))) return null

            val ispObj = json.optJSONObject("isp")
            val asn = ispObj?.optCleanString("asn").orEmpty()
            val org = ispObj?.optCleanString("org", ispObj.optCleanString("isp")).orEmpty().ifBlank { "未知" }

            val locObj = json.optJSONObject("location")
            val dbCc = IpRiskParser.normalizeCountryCode(locObj?.optCleanString("country_code"))
            val countryCode = IpRiskParser.resolvePreferredCountryCode(dbCc, fallbackCc)
            val isCountryMatched = dbCc.isNotEmpty() && dbCc.equals(countryCode, ignoreCase = true)
            val rawCountry = if (isCountryMatched) locObj?.optCleanString("country").orEmpty() else countryCode
            val country = localizeCountry(countryCode, rawCountry)
            val flag = countryCodeToFlagEmoji(countryCode)
            val city = if (isCountryMatched) locObj?.optCleanString("city").orEmpty() else ""
            val state = if (isCountryMatched) locObj?.optCleanString("state").orEmpty() else ""

            val riskObj = json.optJSONObject("risk")
            val isDatacenter = riskObj?.flag("is_datacenter")
            val isVpn = riskObj?.flag("is_vpn")
            val isTor = riskObj?.flag("is_tor")
            val isProxy = riskObj?.flag("is_proxy")
            val isMobile = riskObj?.flag("is_mobile")
            val typeLabel = when {
                isMobile == true -> "移动网络"
                isDatacenter == true -> "机房"
                else -> "未知"
            }
            val levelLabel = if (isTor == true) "风险" else "未知"

            val hitTags = mutableListOf<String>()
            if (isTor == true) hitTags.add("Tor")
            if (isVpn == true) hitTags.add("VPN")
            if (isProxy == true) hitTags.add("代理")
            val hitTagLabel = hitTags.joinToString(" / ").ifEmpty { if (isProxy != null && isVpn != null && isTor != null) "无" else "未知" }

            val cost = System.currentTimeMillis() - startTime

            return LandingIpInfo(
                ip = ip,
                country = country,
                countryCode = countryCode,
                countryFlag = flag,
                city = city,
                region = state,
                isp = org,
                org = org,
                asn = asn,
                durationMs = cost,
                levelLabel = levelLabel,
                typeLabel = typeLabel,
                hitTag = hitTagLabel,
                source = "ipquery.io",
                riskLevel = if (levelLabel == "优") IpRiskLevel.CLEAN else if (levelLabel == "风险") IpRiskLevel.HIGH else IpRiskLevel.LOW,
                networkType = typeLabel,
                threatTags = hitTags,
                isProxy = isProxy,
                isVpn = isVpn,
                isTor = isTor,
                isHosting = isDatacenter,
            )
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
        }
        return null
    }

    private suspend fun fetchIpPureSignal(
        ua: String,
        myGen: Long? = null,
        timeoutMs: Long = 2800L,
    ): IpPureRiskSignal? {
        try {
            val body = executeStrictGet("https://my.ippure.com/v1/info", ua, myGen, timeoutMs) ?: return null
            val json = JSONObject(body)
            val ip = json.optString("ip").trim()
            if (ip.isBlank() || !ip.isIpAddress()) return null
            val asnNum = json.optLong("asn", 0L)
            val asn = if (asnNum > 0L) "AS$asnNum" else json.optString("asn").trim()
            val fraudScore = json.optString("fraudScore").trim().toIntOrNull()?.takeIf { it in 0..100 }
            val isResidential = json.optString("isResidential").lowercase(Locale.US).toBooleanStrictOrNull()
            val isBroadcast = json.optString("isBroadcast").lowercase(Locale.US).toBooleanStrictOrNull()
            val signal = IpPureRiskSignal(
                ip = ip,
                fraudScore = fraudScore,
                isResidential = isResidential,
                isBroadcast = isBroadcast,
                countryCode = IpRiskParser.normalizeCountryCode(json.optCleanString("countryCode")),
                country = json.optCleanString("country"),
                region = json.optCleanString("region"),
                city = json.optCleanString("city"),
                asn = asn,
                org = json.optCleanString("asOrganization"),
            )
            if (ipPureSignalCache.size > 64) {
                ipPureSignalCache.clear()
            }
            ipPureSignalCache[ip] = System.currentTimeMillis() to signal
            return signal
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
        }
        return null
    }

    private suspend fun fetchFromIpPure(
        ua: String,
        startTime: Long,
        myGen: Long? = null,
    ): LandingIpInfo? {
        val sig = fetchIpPureSignal(ua, myGen) ?: return null
        val countryCode = sig.countryCode
        val rawCountry = sig.country.ifBlank { countryCode }
        val country = localizeCountry(countryCode, rawCountry)
        val flag = countryCodeToFlagEmoji(countryCode)
        val typeLabel = when (sig.isResidential) {
            true -> "住宅"
            false -> "非住宅"
            null -> "未知"
        }
        val fScore = sig.fraudScore
        val levelLabel = when {
            fScore == null -> "未知"
            fScore >= 60 -> "风险"
            fScore < 30 -> "优"
            else -> "普通"
        }
        val org = sig.org.ifBlank { "未知" }
        val hitTags = buildList {
            if (sig.isBroadcast == true) add("广播 IP")
            else if (sig.isBroadcast == false) add("原生 IP")
        }
        val hitTagLabel = hitTags.joinToString(" / ").ifEmpty { "未知" }
        return LandingIpInfo(
            ip = sig.ip,
            country = country,
            countryCode = countryCode,
            countryFlag = flag,
            city = sig.city,
            region = sig.region,
            isp = org,
            org = org,
            asn = sig.asn,
            durationMs = System.currentTimeMillis() - startTime,
            levelLabel = levelLabel,
            typeLabel = typeLabel,
            hitTag = hitTagLabel,
            source = "ippure.com",
            riskLevel = when {
                levelLabel == "风险" -> IpRiskLevel.HIGH
                levelLabel == "优" -> IpRiskLevel.CLEAN
                else -> IpRiskLevel.LOW
            },
            riskScore = fScore,
            networkType = typeLabel,
            threatTags = hitTags,
        )
    }

    private suspend fun fetchProxyCheckSignal(
        cleanIp: String,
        ua: String,
        timeoutMs: Long = 4500L,
        directFallback: Boolean = false,
    ): ProxyCheckSignal? {
        try {
            val encoded = URLEncoder.encode(cleanIp, "UTF-8")
            val reqUrl = "https://proxycheck.io/v3/$encoded"
            val body = (if (directFallback) {
                executeDirectGet(reqUrl, ua, timeoutMs = timeoutMs)
            } else {
                executeStrictGet(reqUrl, ua, myGen = null, timeoutMs = timeoutMs)
            }) ?: return null
            return IpRiskParser.parseProxyCheck(cleanIp, body)
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
        }
        return null
    }

    fun parseDirectIpDetailJson(rawJson: String): LandingIpInfo? {
        if (rawJson.isBlank()) return null
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        if (obj.optString("error", "").isNotBlank()) return null
        val ip = obj.optCleanString("ip")
        if (ip.isEmpty() || !ip.isIpAddress()) return null
        val code = obj.optCleanString("countryCode").uppercase(Locale.US).take(2)
        val rawCountry = obj.optCleanString("country")
        val country = if (code.length == 2) localizeCountry(code, rawCountry.ifBlank { code }) else rawCountry
        val flag = if (code.length == 2) countryCodeToFlagEmoji(code) else "🌐"
        return LandingIpInfo(
            ip = ip,
            country = country,
            countryCode = code,
            countryFlag = flag,
            city = obj.optCleanString("city"),
            region = obj.optCleanString("region"),
            isp = obj.optCleanString("isp"),
            org = obj.optCleanString("org"),
            asn = obj.optCleanString("asn"),
            durationMs = obj.optLong("latencyMs", 0L).coerceAtLeast(0L),
            levelLabel = "未知",
            source = obj.optCleanString("source", "direct"),
        )
    }

    suspend fun queryIpBasicDetail(
        rawIp: String,
        forceRefresh: Boolean = false,
        allowDirectFallback: Boolean = false,
    ): Result<LandingIpInfo> = withContext(Dispatchers.IO) {
        val cleanIp = normalizeIpInput(rawIp)
        if (cleanIp.isEmpty() || !cleanIp.isIpAddress()) {
            return@withContext Result.failure(IllegalArgumentException("Invalid IP address"))
        }
        if (isPrivateOrLocalIp(cleanIp)) {
            return@withContext Result.failure(IllegalArgumentException("Private or local IP"))
        }
        if (!forceRefresh) {
            val cached = ipDetailCache[cleanIp]
            if (cached != null && System.currentTimeMillis() - cached.queryTimestamp < IP_DETAIL_CACHE_TTL_MS) {
                return@withContext Result.success(cached)
            }
        }
        if (!DataStore.serviceState.connected) {
            if (!allowDirectFallback) {
                return@withContext Result.failure(IllegalStateException("VPN not connected"))
            }
            val directRaw = runCatching {
                libcore.Libcore.lookupIPDetailDirectJSON(cleanIp, 6000)
            }.getOrDefault("")
            val parsed = parseDirectIpDetailJson(directRaw)?.takeIf { IpRiskParser.sameAddress(it.ip, cleanIp) }
                ?: return@withContext Result.failure(IOException("Direct IP lookup failed"))
            if (ipDetailCache.size > 64) {
                ipDetailCache.clear()
            }
            ipDetailCache[cleanIp] = parsed
            return@withContext Result.success(parsed)
        }
        val startTime = System.currentTimeMillis()
        val ua = USER_AGENT.takeIf { it.isNotBlank() }
            ?: "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
        val info = withTimeoutOrNull(4500L) {
            raceFirstNonNull(
                listOf(
                    0L to { fetchFromIpApiCom(cleanIp, "", ua, startTime, null) },
                    250L to { fetchFromIpLocate(cleanIp, "", ua, startTime, null) },
                    450L to { fetchFromGeoJs(cleanIp, "", ua, startTime, null) },
                    600L to { fetchFromIpQueryIo(cleanIp, "", ua, startTime, null) },
                )
            )
        } ?: return@withContext Result.failure(IOException("IP lookup failed"))
        if (ipDetailCache.size > 64) {
            ipDetailCache.clear()
        }
        ipDetailCache[cleanIp] = info
        Result.success(info)
    }

    suspend fun queryIpRiskReport(
        rawIp: String,
        isCurrentEgress: Boolean = false,
        forceRefresh: Boolean = false,
        allowDirectFallback: Boolean = false,
    ): Result<IpRiskReport> = withContext(Dispatchers.IO) {
        val connected = DataStore.serviceState.connected
        if (!connected && !allowDirectFallback) {
            return@withContext Result.failure(IllegalStateException("VPN not connected"))
        }
        val cleanIp = normalizeIpInput(rawIp)
        if (cleanIp.isEmpty() || !cleanIp.isIpAddress()) {
            return@withContext Result.failure(IllegalArgumentException("Invalid IP address"))
        }
        if (isPrivateOrLocalIp(cleanIp)) {
            return@withContext Result.failure(IllegalArgumentException("Private or local IP"))
        }
        if (!forceRefresh) {
            getCachedRiskReport(cleanIp, isCurrentEgress)?.let { return@withContext Result.success(it) }
        }
        val ua = USER_AGENT.takeIf { it.isNotBlank() }
            ?: "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
        val encoded = URLEncoder.encode(cleanIp, "UTF-8")
        val useDirect = !connected && allowDirectFallback

        val generation = queryGeneration.get()
        val activeProfile = cachedProfileId
        val cacheKey = RiskKey(cleanIp, isCurrentEgress)
        if (forceRefresh) {
            ipRiskCache.remove(cacheKey)
            if (isCurrentEgress) ipPureSignalCache.remove(cleanIp)
        }
        val cachedBasic = (ipDetailCache[cleanIp] ?: currentCache?.takeIf { isCurrentEgress })
            ?.takeIf { IpRiskParser.sameAddress(it.ip, cleanIp) &&
                System.currentTimeMillis() - it.queryTimestamp in 0 until IP_DETAIL_CACHE_TTL_MS }
        val (scamReport, proxyCheckSignal, ipPureSignal) = coroutineScope {
            val scamDeferred = async {
                val url = "https://scamalytics.com/ip/$encoded"
                val html = if (useDirect) {
                    executeDirectGet(url, ua, timeoutMs = 6500L)
                } else {
                    executeStrictGet(url, ua, myGen = null, timeoutMs = 6500L)
                }
                if (html != null) IpRiskParser.parseScamalyticsHtml(cleanIp, html) else null
            }
            val proxyCheckDeferred = async {
                fetchProxyCheckSignal(cleanIp, ua, timeoutMs = 4500L, directFallback = useDirect)
            }
            val ipPureDeferred = if (isCurrentEgress && connected) {
                async {
                    if (!forceRefresh) {
                        val hit = ipPureSignalCache[cleanIp]
                        if (hit?.second?.fraudScore != null && System.currentTimeMillis() - hit.first in 0 until IP_DETAIL_CACHE_TTL_MS) {
                            return@async hit.second
                        }
                    }
                    fetchIpPureSignal(ua, myGen = null, timeoutMs = 4000L)?.takeIf { IpRiskParser.sameAddress(it.ip, cleanIp) }
                }
            } else {
                null
            }
            Triple(
                scamDeferred.await(),
                proxyCheckDeferred.await(),
                ipPureDeferred?.await(),
            )
        }

        ensureActive()
        if (isCurrentEgress && (generation != queryGeneration.get() || activeProfile != cachedProfileId ||
                currentCache?.let { !IpRiskParser.sameAddress(it.ip, cleanIp) } == true)) {
            return@withContext Result.failure(IOException("Exit IP changed"))
        }
        val (activeProfileName, activeGroupName) = resolveProfileAndGroupNames(activeProfile)
        val expectedCc = IpRiskParser.expectedOverseasCountryCode(activeProfileName, activeGroupName)
        val fused = IpRiskParser.fuseRiskReport(
            ip = cleanIp,
            scamalytics = scamReport,
            ipPure = ipPureSignal,
            proxyCheck = proxyCheckSignal,
            basicInfo = cachedBasic,
            expectIpPure = isCurrentEgress && connected,
            expectedCountryCode = expectedCc,
        ) ?: return@withContext Result.failure(IOException("IP risk query failed"))

        val localizedCountry = if (fused.countryCode.isNotBlank()) {
            localizeCountry(fused.countryCode, fused.country.ifBlank { fused.countryCode })
        } else {
            fused.country
        }
        val report = fused.copy(
            country = localizedCountry,
            countryFlag = if (fused.countryCode.isNotBlank()) countryCodeToFlagEmoji(fused.countryCode) else fused.countryFlag,
            queryTimestamp = System.currentTimeMillis(),
        )
        if (ipRiskCache.size > 64) {
            ipRiskCache.clear()
        }
        ipRiskCache[cacheKey] = report

        val current = currentCache
        if (isCurrentEgress && current != null && current.ip == cleanIp && report.countryCode.isNotBlank()) {
            val activePid = activeProfile
            val (pName, gName) = resolveProfileAndGroupNames(activePid)
            val guardCn = IpRiskParser.shouldGuardUnexpectedCn(report.countryCode, pName, gName)
            val activeExpectedCc = IpRiskParser.expectedOverseasCountryCode(pName, gName)
            val agreeingRiskSources = listOf(scamReport?.countryCode, ipPureSignal?.countryCode)
                .map { IpRiskParser.normalizeCountryCode(it) }
                .count { it.isNotEmpty() && it.equals(report.countryCode, ignoreCase = true) }
            val keepCurrentCountry = guardCn || (
                activeExpectedCc.isNotEmpty() &&
                    current.countryCode.equals(activeExpectedCc, ignoreCase = true) &&
                    !report.countryCode.equals(activeExpectedCc, ignoreCase = true) &&
                    agreeingRiskSources < 2
                )
            val updatedLevel = when (report.severity) {
                IpRiskSeverity.HIGH, IpRiskSeverity.VERY_HIGH -> "风险"
                IpRiskSeverity.LOW -> "优"
                IpRiskSeverity.MEDIUM -> "普通"
                null -> current.levelLabel
            }
            val updated = current.copy(
                country = if (keepCurrentCountry) current.country else report.country,
                countryCode = if (keepCurrentCountry) current.countryCode else report.countryCode,
                countryFlag = if (keepCurrentCountry) current.countryFlag else report.countryFlag,
                city = if (keepCurrentCountry) current.city else report.city.ifBlank { current.city },
                region = if (keepCurrentCountry) current.region else report.region.ifBlank { current.region },
                isp = report.isp.ifBlank { current.isp },
                org = report.org.ifBlank { current.org },
                asn = report.asn.ifBlank { current.asn },
                levelLabel = updatedLevel,
                riskLevel = when (report.severity) {
                    IpRiskSeverity.VERY_HIGH, IpRiskSeverity.HIGH -> IpRiskLevel.HIGH
                    IpRiskSeverity.MEDIUM -> IpRiskLevel.MEDIUM
                    IpRiskSeverity.LOW -> IpRiskLevel.LOW
                    null -> current.riskLevel
                },
                riskScore = report.score ?: current.riskScore,
            )
            if (generation != queryGeneration.get() || activePid != cachedProfileId || currentCache !== current) {
                return@withContext Result.success(report)
            }
            currentCache = updated
            if (!keepCurrentCountry && activePid > 0L) {
                recordProfileCountry(activePid, report.countryCode)
            }
            if (!keepCurrentCountry) {
                notifyLiveUpdateEgress(updated, activePid)
            }
        }

        Result.success(report)
    }

    private suspend fun reconcileCountryWithExpected(
        candidate: LandingIpInfo,
        profileName: String,
        groupName: String,
        ua: String,
        startTime: Long,
        myGen: Long,
    ): LandingIpInfo {
        if (!IpRiskParser.shouldCrossCheckCountryMismatch(candidate.countryCode, profileName, groupName)) {
            return candidate
        }
        val expectedCc = IpRiskParser.expectedOverseasCountryCode(profileName, groupName)
        val extras = java.util.concurrent.ConcurrentLinkedQueue<LandingIpInfo>()
        withTimeoutOrNull(2200L) {
            coroutineScope {
                val tasks = buildList<suspend () -> LandingIpInfo?> {
                    if (candidate.source != "ippure.com") {
                        add { fetchFromIpPure(ua, startTime, myGen) }
                    }
                    if (candidate.source != "iplocate.io") {
                        add { fetchFromIpLocate("", "", ua, startTime, myGen) }
                    }
                    if (candidate.source != "geojs.io") {
                        add { fetchFromGeoJs("", "", ua, startTime, myGen) }
                    }
                    if (candidate.source != "ip-api.com") {
                        add { fetchFromIpApiCom("", "", ua, startTime, myGen) }
                    }
                }
                tasks.map { block ->
                    async {
                        val sample = block()?.takeIf {
                            it.countryCode.isNotBlank() &&
                                !IpRiskParser.shouldGuardUnexpectedCn(it.countryCode, profileName, groupName)
                        }
                        if (sample != null) extras.add(sample)
                    }
                }.forEach { it.await() }
            }
        }
        val samples = listOf(candidate) + extras
        val winningCc = IpRiskParser.selectMajorityCountryCode(
            samples.map { it.countryCode },
            expectedCountryCode = expectedCc,
        )
        return samples.firstOrNull { it.countryCode.equals(winningCc, ignoreCase = true) } ?: candidate
    }

    suspend fun queryLandingIp(
        profileId: Long,
        forceRefresh: Boolean = false,
        isAutoRefresh: Boolean = false,
        manual: Boolean = false,
        onUpdate: ((LandingIpInfo) -> Unit)? = null,
    ): Result<LandingIpInfo> = withContext(Dispatchers.IO) {
        // forceRefresh and isAutoRefresh control cache/backoff, not user consent.
        if (!manual && !DataStore.landingIpMode.automatic) {
            return@withContext Result.failure(CancellationException("Automatic exit lookup disabled"))
        }
        if (!DataStore.serviceState.connected) {
            return@withContext Result.failure(IllegalStateException("VPN not connected"))
        }

        val now = System.currentTimeMillis()
        if (isAutoRefresh) {
            val prevFail = lastFailureTimeMs
            if (prevFail > 0L && now - prevFail in 0 until AUTO_FAILURE_BACKOFF_MS) {
                return@withContext Result.failure(IllegalStateException("Landing IP auto-refresh in backoff"))
            }
        } else {
            lastFailureTimeMs = 0L
        }

        if (forceRefresh) {
            queryGeneration.incrementAndGet()
            cancelAllActiveCalls()
            evictConnectionPool()
            currentCache = null
            cachedProfileId = -1L
        } else {
            val cache = getCachedInfo(expectedProfileId = profileId)
            if (cache != null) {
                return@withContext Result.success(cache)
            }
            if (isQuerying && activeQueryProfileId == profileId) {
                return@withContext Result.failure(IllegalStateException("Landing IP query already in progress"))
            }
        }

        val myGen = queryGeneration.incrementAndGet()
        cancelAllActiveCalls()
        activeQueryProfileId = profileId
        isQuerying = true
        val startTime = System.currentTimeMillis()
        val ua = USER_AGENT.takeIf { it.isNotBlank() }
            ?: "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

        try {
            val (profileName, groupName) = resolveProfileAndGroupNames(profileId)
            suspend fun verifyIfUnexpectedCn(candidate: LandingIpInfo): LandingIpInfo? {
                if (!IpRiskParser.shouldGuardUnexpectedCn(candidate.countryCode, profileName, groupName)) {
                    return candidate
                }
                evictConnectionPool()
                delay(250L)
                if (!isActive || queryGeneration.get() != myGen) return null
                val recheck = withTimeoutOrNull(2800L) {
                    raceFirstNonNull(
                        listOf(
                            0L to { fetchFromIpPure(ua, startTime, myGen) },
                            200L to { fetchFromGeoJs("", "", ua, startTime, myGen) },
                            400L to { fetchFromIpLocate("", "", ua, startTime, myGen) },
                        )
                    )
                }
                return when {
                    recheck == null -> null
                    !recheck.countryCode.equals("CN", ignoreCase = true) -> recheck
                    recheck.ip == candidate.ip -> recheck
                    else -> null
                }
            }

            // 第一步：优先从纯 HTTPS 专业地理与纯净度库单跳并发测出真实出口 IP + 准确国家/城市/运营商；
            // 仅在主库全部超时时才用边缘节点接口拿 IP 并补查地理库，绝不用边缘节点猜测覆盖专业库。
            val directInfo = withTimeoutOrNull(2600L) {
                raceFirstNonNull(
                    listOf(
                        0L to { fetchFromIpPure(ua, startTime, myGen) },
                        200L to { fetchFromIpLocate("", "", ua, startTime, myGen) },
                        420L to { fetchFromGeoJs("", "", ua, startTime, myGen) },
                    )
                )
            }
            if (!isActive || queryGeneration.get() != myGen) {
                return@withContext Result.failure(IllegalStateException("Landing IP query superseded"))
            }

            if (directInfo != null) {
                val safeDirect = verifyIfUnexpectedCn(directInfo)
                if (!isActive || queryGeneration.get() != myGen) {
                    return@withContext Result.failure(IllegalStateException("Landing IP query superseded"))
                }
                if (safeDirect == null) {
                    lastFailureTimeMs = System.currentTimeMillis()
                    return@withContext Result.failure(IllegalStateException("Unexpected CN egress anomaly blocked"))
                }
                val reconciledDirect = reconcileCountryWithExpected(safeDirect, profileName, groupName, ua, startTime, myGen)
                if (!isActive || queryGeneration.get() != myGen) {
                    return@withContext Result.failure(IllegalStateException("Landing IP query superseded"))
                }
                if (ipDetailCache.size > 64) {
                    ipDetailCache.clear()
                }
                ipDetailCache[reconciledDirect.ip] = reconciledDirect
                lastFailureTimeMs = 0L
                currentCache = reconciledDirect
                cachedProfileId = profileId
                recordProfileCountry(profileId, reconciledDirect.countryCode)
                onUpdate?.invoke(reconciledDirect)
                notifyLiveUpdateEgress(reconciledDirect, profileId)
                return@withContext Result.success(reconciledDirect)
            }

            // 备用链路：先并发解析纯出口 IP，再查专业地理库核验国家与详细信息
            val ipPair = withTimeoutOrNull(3000L) { fetchRawEgressIp(ua, myGen) }
            if (!isActive || queryGeneration.get() != myGen) {
                return@withContext Result.failure(IllegalStateException("Landing IP query superseded"))
            }
            val rawIp = ipPair?.first.orEmpty()
            val traceCc = IpRiskParser.normalizeCountryCode(ipPair?.second)

            if (rawIp.isBlank()) {
                lastFailureTimeMs = System.currentTimeMillis()
                return@withContext Result.failure(Exception("无法连接或获取出口 IP"))
            }

            val cachedDetail = ipDetailCache[rawIp]
            if (!forceRefresh && cachedDetail != null &&
                System.currentTimeMillis() - cachedDetail.queryTimestamp < IP_DETAIL_CACHE_TTL_MS
            ) {
                val reusedCandidate = cachedDetail.copy(
                    durationMs = System.currentTimeMillis() - startTime,
                    queryTimestamp = System.currentTimeMillis(),
                )
                val safeReused = verifyIfUnexpectedCn(reusedCandidate)
                if (!isActive || queryGeneration.get() != myGen) {
                    return@withContext Result.failure(IllegalStateException("Landing IP query superseded"))
                }
                if (safeReused == null) {
                    lastFailureTimeMs = System.currentTimeMillis()
                    return@withContext Result.failure(IllegalStateException("Unexpected CN egress anomaly blocked"))
                }
                val reconciledReused = reconcileCountryWithExpected(safeReused, profileName, groupName, ua, startTime, myGen)
                if (!isActive || queryGeneration.get() != myGen) {
                    return@withContext Result.failure(IllegalStateException("Landing IP query superseded"))
                }
                lastFailureTimeMs = 0L
                currentCache = reconciledReused
                cachedProfileId = profileId
                recordProfileCountry(profileId, reconciledReused.countryCode)
                onUpdate?.invoke(reconciledReused)
                notifyLiveUpdateEgress(reconciledReused, profileId)
                return@withContext Result.success(reconciledReused)
            }

            // 未经专业库核验前只先展示 IP 本身，绝不提前展示或写入未核验的边缘节点国家猜测
            val preliminaryInfo = LandingIpInfo(
                ip = rawIp,
                country = "",
                countryCode = "",
                countryFlag = "",
                city = "",
                region = "",
                isp = "未知",
                org = "未知",
                asn = "未知",
                durationMs = System.currentTimeMillis() - startTime,
                levelLabel = "未知",
                source = "ident.me",
            )
            onUpdate?.invoke(preliminaryInfo)

            var verifiedInfo = withTimeoutOrNull(2800L) {
                raceFirstNonNull(
                    listOf(
                        0L to { fetchFromIpLocate(rawIp, traceCc, ua, startTime, myGen) },
                        220L to { fetchFromGeoJs(rawIp, traceCc, ua, startTime, myGen) },
                        420L to { fetchFromIpQueryIo(rawIp, traceCc, ua, startTime, myGen) },
                        620L to { fetchFromIpApiCom(rawIp, traceCc, ua, startTime, myGen) },
                    )
                )
            }
            if (!isActive || queryGeneration.get() != myGen) {
                return@withContext Result.failure(IllegalStateException("Landing IP query superseded"))
            }

            if (verifiedInfo != null) {
                if (ipDetailCache.size > 64) {
                    ipDetailCache.clear()
                }
                ipDetailCache[rawIp] = verifiedInfo
            } else {
                verifiedInfo = preliminaryInfo.copy(
                    country = if (traceCc.isNotBlank()) localizeCountry(traceCc, traceCc) else "",
                    countryCode = traceCc,
                    countryFlag = countryCodeToFlagEmoji(traceCc),
                    durationMs = System.currentTimeMillis() - startTime,
                )
            }

            val safeFinal = verifyIfUnexpectedCn(verifiedInfo)
            if (!isActive || queryGeneration.get() != myGen) {
                return@withContext Result.failure(IllegalStateException("Landing IP query superseded"))
            }
            if (safeFinal == null) {
                lastFailureTimeMs = System.currentTimeMillis()
                return@withContext Result.failure(IllegalStateException("Unexpected CN egress anomaly blocked"))
            }
            val reconciledFinal = reconcileCountryWithExpected(safeFinal, profileName, groupName, ua, startTime, myGen)
            if (!isActive || queryGeneration.get() != myGen) {
                return@withContext Result.failure(IllegalStateException("Landing IP query superseded"))
            }
            lastFailureTimeMs = 0L
            currentCache = reconciledFinal
            cachedProfileId = profileId
            recordProfileCountry(profileId, reconciledFinal.countryCode)
            onUpdate?.invoke(reconciledFinal)
            notifyLiveUpdateEgress(reconciledFinal, profileId)
            Result.success(reconciledFinal)
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            if (queryGeneration.get() == myGen) {
                lastFailureTimeMs = System.currentTimeMillis()
            }
            Result.failure(e)
        } finally {
            if (queryGeneration.get() == myGen) {
                cancelAllActiveCalls()
                isQuerying = false
                activeQueryProfileId = -1L
            }
        }
    }

    /**
     * Silently checks the live egress IP on fresh connections without blanking existing UI cache.
     * Used when opening the detail sheet so dynamic residential/relay IP rotations are caught promptly.
     */
    suspend fun reverifyLiveEgress(profileId: Long): Result<LandingIpInfo> = withContext(Dispatchers.IO) {
        if (!DataStore.serviceState.connected) {
            return@withContext Result.failure(IllegalStateException("VPN not connected"))
        }
        val myGen = queryGeneration.get()
        val startTime = System.currentTimeMillis()
        val ua = USER_AGENT.takeIf { it.isNotBlank() }
            ?: "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

        evictConnectionPool()
        var candidate = withTimeoutOrNull(3000L) {
            raceFirstNonNull(
                listOf(
                    0L to { fetchFromIpPure(ua, startTime, myGen) },
                    200L to { fetchFromIpLocate("", "", ua, startTime, myGen) },
                    420L to { fetchFromGeoJs("", "", ua, startTime, myGen) },
                )
            )
        } ?: return@withContext Result.failure(IOException("Live egress check timed out"))

        if (!isActive || queryGeneration.get() != myGen) {
            return@withContext Result.failure(IllegalStateException("Live egress check superseded"))
        }

        val (profileName, groupName) = resolveProfileAndGroupNames(profileId)
        if (IpRiskParser.shouldGuardUnexpectedCn(candidate.countryCode, profileName, groupName)) {
            evictConnectionPool()
            delay(250L)
            val recheck = withTimeoutOrNull(2800L) {
                raceFirstNonNull(
                    listOf(
                        0L to { fetchFromIpPure(ua, startTime, myGen) },
                        200L to { fetchFromIpLocate("", "", ua, startTime, myGen) },
                        420L to { fetchFromGeoJs("", "", ua, startTime, myGen) },
                    )
                )
            }
            candidate = when {
                recheck == null -> return@withContext Result.failure(IllegalStateException("Unexpected CN egress anomaly blocked"))
                !recheck.countryCode.equals("CN", ignoreCase = true) -> recheck
                recheck.ip == candidate.ip -> recheck
                else -> return@withContext Result.failure(IllegalStateException("Unexpected CN egress anomaly blocked"))
            }
        }

        candidate = reconcileCountryWithExpected(candidate, profileName, groupName, ua, startTime, myGen)
        if (!isActive || queryGeneration.get() != myGen) {
            return@withContext Result.failure(IllegalStateException("Live egress check superseded"))
        }

        if (ipDetailCache.size > 64) {
            ipDetailCache.clear()
        }
        ipDetailCache[candidate.ip] = candidate
        lastFailureTimeMs = 0L
        currentCache = candidate
        cachedProfileId = profileId
        recordProfileCountry(profileId, candidate.countryCode)
        notifyLiveUpdateEgress(candidate, profileId)
        Result.success(candidate)
    }
}
