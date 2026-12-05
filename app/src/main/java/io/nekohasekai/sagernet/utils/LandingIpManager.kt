package io.nekohasekai.sagernet.utils

import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.USER_AGENT
import io.nekohasekai.sagernet.ktx.isIpAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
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
    val levelLabel: String = "普通", // 优 / 普通 / 风险
    val typeLabel: String = "机房",  // 住宅 / 机房 / 商业 / 移动网络
    val hitTag: String = "无",       // 无 / VPN / 代理 / Tor
    val source: String = "iplocate.io",
    val riskLevel: IpRiskLevel = if (levelLabel == "优") IpRiskLevel.CLEAN else if (levelLabel == "风险") IpRiskLevel.HIGH else IpRiskLevel.LOW,
    val riskScore: Int = if (levelLabel == "优") 10 else if (levelLabel == "风险") 85 else 45,
    val networkType: String = typeLabel,
    val threatTags: List<String> = if (hitTag == "无") listOf(typeLabel) else listOf(hitTag),
    val isProxy: Boolean = false,
    val isVpn: Boolean = false,
    val isTor: Boolean = false,
    val isHosting: Boolean = (typeLabel == "机房"),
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
    private const val IP_DETAIL_CACHE_TTL_MS = 300_000L
    private const val AUTO_FAILURE_BACKOFF_MS = 8_000L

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
    private val profileCountryCache = ConcurrentHashMap<Long, String>()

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
            DataStore.profileCacheStore.getString("$PROFILE_LANDING_COUNTRY_KEY_PREFIX$profileId")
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

    private fun recordProfileCountry(profileId: Long, rawCode: String?) {
        if (profileId <= 0L) return
        val normalized = rawCode?.trim()?.uppercase(Locale.US)
            ?.let { if (it == "UK") "GB" else it }
            ?: return
        if (normalized.length == 2 && normalized.all { it in 'A'..'Z' }) {
            profileCountryCache[profileId] = normalized
            if (SagerNet.isInitialized()) {
                runCatching {
                    DataStore.profileCacheStore.putString("$PROFILE_LANDING_COUNTRY_KEY_PREFIX$profileId", normalized)
                }
            }
        }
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

    suspend fun lookupIpGeo(rawIp: String): ConnectionIpGeo? {
        val cleanIp = rawIp.trim().removePrefix("[").removeSuffix("]").substringBefore("%").trim()
        if (cleanIp.isEmpty() || !cleanIp.isIpAddress()) return null
        if (isPrivateOrLocalIp(cleanIp)) {
            return ConnectionIpGeo(cleanIp, "", "局域网 / 内网地址", "", isPrivate = true)
        }
        ipGeoCache[cleanIp]?.let { return it }

        return withContext(Dispatchers.IO) {
            val startTime = System.currentTimeMillis()
            val ua = USER_AGENT
            val info = withTimeoutOrNull(4500L) {
                fetchFromIpLocate(cleanIp, "", ua, startTime)
                    ?: fetchFromIpApiCom(cleanIp, "", ua, startTime)
            } ?: return@withContext null

            val location = buildString {
                if (info.countryFlag.isNotBlank()) append(info.countryFlag).append(' ')
                val locText = listOf(info.city, info.country)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString(", ")
                append(locText.ifBlank { info.countryCode.ifBlank { "未知地区" } })
            }.trim()

            val result = ConnectionIpGeo(
                ip = cleanIp,
                asn = info.asn,
                location = location,
                org = info.org.ifBlank { info.isp },
                isPrivate = false,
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
        val lower = name.lowercase()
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

    fun getProfileFallbackDisplay(profileId: Long): String {
        val profile = runCatching {
            io.nekohasekai.sagernet.database.ProfileManager.getProfile(profileId)
        }.getOrNull()
        val name = profile?.displayName().orEmpty()
        val (flag, region) = parseProfileRegion(name)
        return "$flag $region (点击重试)"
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

    private fun buildStrictProxyOkHttpClient(): OkHttpClient? {
        if (!DataStore.serviceState.connected) return null
        val builder = getOrCreateStrictBaseClient().newBuilder()
        if (!DataStore.mixedInboundDisabled) {
            val mixedPort = DataStore.mixedPort
            if (mixedPort <= 0) return null
            if (DataStore.mixedInboundNeedsAuth) {
                val credential = Credentials.basic(DataStore.mixedUsername, DataStore.mixedPassword)
                builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", mixedPort)))
                builder.proxyAuthenticator { _, response ->
                    if (response.request.header("Proxy-Authorization") != null) {
                        null
                    } else {
                        response.request.newBuilder()
                            .header("Proxy-Authorization", credential)
                            .build()
                    }
                }
            } else {
                builder.proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", mixedPort)))
            }
        } else if (DataStore.serviceMode != Key.MODE_VPN) {
            return null
        }
        return builder.build()
    }

    private suspend fun executeStrictGet(url: String, ua: String, myGen: Long? = null): String? {
        coroutineContext.ensureActive()
        if (myGen != null && queryGeneration.get() != myGen) return null
        val client = buildStrictProxyOkHttpClient() ?: return null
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

    // 第二步：向 iplocate.io 查询 IP 质量与详细信息（对齐 FlClash _fromIpLocate）
    private suspend fun fetchFromIpLocate(rawIp: String, fallbackCc: String, ua: String, startTime: Long, myGen: Long? = null): LandingIpInfo? {
        try {
            val body = executeStrictGet("https://iplocate.io/api/lookup/$rawIp", ua, myGen) ?: return null
            val json = JSONObject(body)
            val ip = json.optString("ip", rawIp).trim()
            if (ip.isBlank()) return null

            val privacy = json.optJSONObject("privacy")
            val company = json.optJSONObject("company")
            val asnObj = json.optJSONObject("asn")

            val isHosting = privacy?.optBoolean("is_hosting", false) ?: false
            val isProxy = privacy?.optBoolean("is_proxy", false) ?: false
            val isVpn = privacy?.optBoolean("is_vpn", false) ?: false
            val isTor = privacy?.optBoolean("is_tor", false) ?: false
            val isAbuser = privacy?.optBoolean("is_abuser", false) ?: false

            val companyName = company?.optString("name").orEmpty()
            val asnName = asnObj?.optString("name").orEmpty()
            val org = companyName.ifBlank { asnName }.ifBlank { "未知" }

            val asnNum = asnObj?.optInt("asn", 0) ?: 0
            val asn = if (asnNum > 0) "AS$asnNum" else asnObj?.optString("asn").orEmpty()

            val declaredType = company?.optString("type").orEmpty().ifBlank { asnObj?.optString("type").orEmpty() }
            val typeLabel = when {
                isHosting || declaredType.equals("hosting", ignoreCase = true) -> "机房"
                declaredType.equals("business", ignoreCase = true) -> "商业"
                declaredType.equals("mobile", ignoreCase = true) -> "移动网络"
                else -> "住宅"
            }

            // 对齐 FlClash 等级算法：住宅/移动/商业 -> 优；机房 -> 普通；Tor/Abuser -> 风险
            val levelLabel = when {
                isTor || isAbuser -> "风险"
                typeLabel == "机房" -> "普通"
                else -> "优"
            }

            val hitTags = mutableListOf<String>()
            if (isTor) hitTags.add("Tor")
            if (isAbuser) hitTags.add("异常行为")
            if (isVpn) hitTags.add("VPN")
            if (isProxy) hitTags.add("代理")
            val hitTagLabel = if (hitTags.isEmpty()) "无" else hitTags.joinToString(" / ")

            val dbCc = json.optString("country_code").uppercase()
            val countryCode = if (fallbackCc.isNotBlank() && fallbackCc.length == 2 && fallbackCc != "XX") {
                fallbackCc
            } else {
                dbCc.ifBlank { fallbackCc }
            }
            val isCountryMatched = dbCc.equals(countryCode, ignoreCase = true)
            val rawCountry = if (isCountryMatched) json.optString("country").ifBlank { countryCode } else countryCode
            val country = localizeCountry(countryCode, rawCountry)
            val flag = countryCodeToFlagEmoji(countryCode)
            val city = if (isCountryMatched) json.optString("city").orEmpty() else ""
            val state = if (isCountryMatched) json.optString("subdivision").orEmpty() else ""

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
                riskScore = if (levelLabel == "优") 10 else if (levelLabel == "风险") 85 else 45,
                networkType = typeLabel,
                threatTags = if (hitTagLabel == "无") listOf(typeLabel) else hitTags,
                isProxy = isProxy,
                isVpn = isVpn,
                isTor = isTor,
                isHosting = (typeLabel == "机房"),
            )
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
        }
        return null
    }

    // 备选第二步：向 ip-api.com 查询 IP 质量与归属（对齐 FlClash _fromIpApiCom）
    private suspend fun fetchFromIpApiCom(rawIp: String, fallbackCc: String, ua: String, startTime: Long, myGen: Long? = null): LandingIpInfo? {
        try {
            val body = executeStrictGet(
                "http://ip-api.com/json/$rawIp?fields=status,country,countryCode,regionName,city,isp,org,as,mobile,proxy,hosting",
                ua,
                myGen
            ) ?: return null
            val json = JSONObject(body)
            if (json.optString("status") == "success") {
                val isHosting = json.optBoolean("hosting", false)
                val isMobile = json.optBoolean("mobile", false)
                val isProxy = json.optBoolean("proxy", false)

                val typeLabel = when {
                    isHosting -> "机房"
                    isMobile -> "移动网络"
                    else -> "住宅"
                }

                val levelLabel = when {
                    typeLabel == "机房" -> "普通"
                    else -> "优"
                }

                val hitTags = mutableListOf<String>()
                if (isProxy) hitTags.add("代理")
                val hitTagLabel = if (hitTags.isEmpty()) "无" else hitTags.joinToString(" / ")

                val org = json.optString("org", json.optString("isp")).ifBlank { "未知" }
                val asRaw = json.optString("as").trim()
                val asn = if (asRaw.startsWith("AS")) asRaw.split(" ").firstOrNull() ?: asRaw else asRaw

                val dbCc = json.optString("countryCode").uppercase()
                val countryCode = if (fallbackCc.isNotBlank() && fallbackCc.length == 2 && fallbackCc != "XX") {
                    fallbackCc
                } else {
                    dbCc.ifBlank { fallbackCc }
                }
                val isCountryMatched = dbCc.equals(countryCode, ignoreCase = true)
                val rawCountry = if (isCountryMatched) json.optString("country").ifBlank { countryCode } else countryCode
                val country = localizeCountry(countryCode, rawCountry)
                val flag = countryCodeToFlagEmoji(countryCode)
                val city = if (isCountryMatched) json.optString("city").orEmpty() else ""
                val state = if (isCountryMatched) json.optString("regionName").orEmpty() else ""

                val cost = System.currentTimeMillis() - startTime

                return LandingIpInfo(
                    ip = rawIp,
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
                    source = "ip-api.com",
                    riskLevel = if (levelLabel == "优") IpRiskLevel.CLEAN else IpRiskLevel.LOW,
                    riskScore = if (levelLabel == "优") 10 else 45,
                    networkType = typeLabel,
                    threatTags = if (hitTagLabel == "无") listOf(typeLabel) else hitTags,
                    isProxy = isProxy,
                    isVpn = false,
                    isTor = false,
                    isHosting = isHosting,
                )
            }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
        }
        return null
    }

    // 备选第三步：向 api.ipquery.io 查询 IP 质量与归属（对齐 FlClash _fromIpQuery）
    private suspend fun fetchFromIpQueryIo(rawIp: String, fallbackCc: String, ua: String, startTime: Long, myGen: Long? = null): LandingIpInfo? {
        try {
            val body = executeStrictGet("https://api.ipquery.io/$rawIp?format=json", ua, myGen) ?: return null
            val json = JSONObject(body)
            val ip = json.optString("ip", rawIp).trim()
            if (ip.isBlank()) return null

            val ispObj = json.optJSONObject("isp")
            val asn = ispObj?.optString("asn").orEmpty()
            val org = ispObj?.optString("org", ispObj.optString("isp")).orEmpty().ifBlank { "未知" }

            val locObj = json.optJSONObject("location")
            val dbCc = locObj?.optString("country_code").orEmpty().uppercase()
            val countryCode = if (fallbackCc.isNotBlank() && fallbackCc.length == 2 && fallbackCc != "XX") {
                fallbackCc
            } else {
                dbCc.ifBlank { fallbackCc }
            }
            val isCountryMatched = dbCc.equals(countryCode, ignoreCase = true)
            val rawCountry = if (isCountryMatched) locObj?.optString("country").orEmpty() else countryCode
            val country = localizeCountry(countryCode, rawCountry)
            val flag = countryCodeToFlagEmoji(countryCode)
            val city = if (isCountryMatched) locObj?.optString("city").orEmpty() else ""
            val state = if (isCountryMatched) locObj?.optString("state").orEmpty() else ""

            val riskObj = json.optJSONObject("risk")
            val isDatacenter = riskObj?.optBoolean("is_datacenter", false) ?: false
            val isVpn = riskObj?.optBoolean("is_vpn", false) ?: false
            val isTor = riskObj?.optBoolean("is_tor", false) ?: false
            val isProxy = riskObj?.optBoolean("is_proxy", false) ?: false
            val isMobile = riskObj?.optBoolean("is_mobile", false) ?: false

            val typeLabel = when {
                isMobile -> "移动网络"
                isDatacenter -> "机房"
                else -> "住宅"
            }

            val levelLabel = when {
                isTor -> "风险"
                typeLabel == "机房" -> "普通"
                else -> "优"
            }

            val hitTags = mutableListOf<String>()
            if (isTor) hitTags.add("Tor")
            if (isVpn) hitTags.add("VPN")
            if (isProxy) hitTags.add("代理")
            val hitTagLabel = if (hitTags.isEmpty()) "无" else hitTags.joinToString(" / ")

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
                riskScore = if (levelLabel == "优") 10 else if (levelLabel == "风险") 85 else 45,
                networkType = typeLabel,
                threatTags = if (hitTagLabel == "无") listOf(typeLabel) else hitTags,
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

    suspend fun queryLandingIp(
        profileId: Long,
        forceRefresh: Boolean = false,
        isAutoRefresh: Boolean = false,
        onUpdate: ((LandingIpInfo) -> Unit)? = null,
    ): Result<LandingIpInfo> = withContext(Dispatchers.IO) {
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
            // 第一步：先快速拿到真实出口 IP 字符串与国家（多源交错竞速，优先 Anycast 毫秒响应）
            val ipPair = withTimeoutOrNull(3000L) { fetchRawEgressIp(ua, myGen) }
            if (!isActive || queryGeneration.get() != myGen) {
                return@withContext Result.failure(IllegalStateException("Landing IP query superseded"))
            }
            val rawIp = ipPair?.first.orEmpty()
            val rawCc = ipPair?.second.orEmpty()

            if (rawIp.isBlank()) {
                lastFailureTimeMs = System.currentTimeMillis()
                return@withContext Result.failure(Exception("无法连接或获取出口 IP"))
            }

            // 同 IP 详情缓存命中：出口 IP 没变且 5 分钟内查过详情时直接秒出
            val cachedDetail = ipDetailCache[rawIp]
            if (cachedDetail != null &&
                System.currentTimeMillis() - cachedDetail.queryTimestamp < IP_DETAIL_CACHE_TTL_MS
            ) {
                val reusedInfo = cachedDetail.copy(
                    durationMs = System.currentTimeMillis() - startTime,
                    queryTimestamp = System.currentTimeMillis(),
                )
                lastFailureTimeMs = 0L
                currentCache = reusedInfo
                cachedProfileId = profileId
                recordProfileCountry(profileId, reusedInfo.countryCode)
                onUpdate?.invoke(reusedInfo)
                return@withContext Result.success(reusedInfo)
            }

            // 拿到真实 IP 与国家代码后立刻先上屏，不再死等第二步第三方详情查询
            val prelimFlag = countryCodeToFlagEmoji(rawCc)
            val prelimCountry = localizeCountry(rawCc, rawCc)
            val preliminaryInfo = LandingIpInfo(
                ip = rawIp,
                country = prelimCountry,
                countryCode = rawCc,
                countryFlag = prelimFlag,
                city = "",
                region = "",
                isp = "未知",
                org = "未知",
                asn = "未知",
                durationMs = System.currentTimeMillis() - startTime,
                levelLabel = "普通",
                typeLabel = "住宅",
                hitTag = "无",
                source = "cloudflare",
                riskLevel = IpRiskLevel.LOW,
                riskScore = 20,
                networkType = "住宅",
                threatTags = listOf("住宅"),
            )
            currentCache = preliminaryInfo
            cachedProfileId = profileId
            recordProfileCountry(profileId, rawCc)
            onUpdate?.invoke(preliminaryInfo)

            // 第二步：多梯队质量查询交错并发竞速（优先 iplocate.io，400ms 未回补发 ip-api.com，600ms 补发 ipquery.io）
            var info = withTimeoutOrNull(2500L) {
                raceFirstNonNull(
                    listOf(
                        0L to { fetchFromIpLocate(rawIp, rawCc, ua, startTime, myGen) },
                        400L to { fetchFromIpApiCom(rawIp, rawCc, ua, startTime, myGen) },
                        600L to { fetchFromIpQueryIo(rawIp, rawCc, ua, startTime, myGen) },
                    )
                )
            }
            if (!isActive || queryGeneration.get() != myGen) {
                return@withContext Result.failure(IllegalStateException("Landing IP query superseded"))
            }

            if (info != null) {
                if (ipDetailCache.size > 64) {
                    ipDetailCache.clear()
                }
                ipDetailCache[rawIp] = info
            } else {
                info = preliminaryInfo.copy(
                    durationMs = System.currentTimeMillis() - startTime,
                    source = "ident.me",
                )
            }

            if (!isActive || queryGeneration.get() != myGen) {
                return@withContext Result.failure(IllegalStateException("Landing IP query superseded"))
            }
            lastFailureTimeMs = 0L
            currentCache = info
            cachedProfileId = profileId
            recordProfileCountry(profileId, info.countryCode)
            onUpdate?.invoke(info)
            Result.success(info)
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
}
